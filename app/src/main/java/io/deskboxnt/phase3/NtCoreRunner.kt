package io.deskboxnt.phase3

import android.content.Context
import android.os.Process as AndroidProcess
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NtCoreRunner(private val context: Context) {
    private data class ProcessIdentity(
        val pid: Int,
        val uid: Int,
        val startTimeTicks: Long,
    )

    private class ActiveProcess(
        val process: Process,
        val root: ProcessIdentity?,
    ) {
        val terminationLock = Any()
        private val identitiesLock = Any()
        private val knownIdentities = linkedSetOf<ProcessIdentity>()

        fun remember(identities: Iterable<ProcessIdentity>) = synchronized(identitiesLock) {
            knownIdentities.addAll(identities)
        }

        fun known(): List<ProcessIdentity> = synchronized(identitiesLock) {
            knownIdentities.toList()
        }
    }

    private val processLock = Any()
    private var activeProcess: ActiveProcess? = null
    private var cancelRequested = false
    private var escalationStarted = false

    fun cancel() {
        val active = synchronized(processLock) {
            cancelRequested = true
            val current = activeProcess ?: return
            if (escalationStarted) return
            escalationStarted = true
            current
        }
        Thread({
            terminateProcessTree(active, CANCEL_GRACE_MILLIS)
        }, "DeskBoxNT-ntcore-killer").apply {
            isDaemon = true
            start()
        }
    }

    fun run(root: File, runId: Long): NtCoreResult {
        requireWindowsRoot(root)
        val engine = File(context.applicationInfo.nativeLibraryDir, "libntcore.so")
        require(engine.isFile && engine.canExecute()) {
            "The packaged NT engine is missing or not executable."
        }
        require(runId > 0) { "The Phase 3 run token is invalid." }
        val guest = installGuestTest(runId)
        Arm64PeValidator.validate(guest)

        val diagnosticDirectory = File(context.filesDir, "diagnostics").apply { mkdirs() }
        val stderrFile = File(diagnosticDirectory, "phase3-host-stderr-$runId.log")
        if (stderrFile.exists()) stderrFile.delete()
        val identityFile = File(guest.parentFile, "ntcore.identity")
        if (identityFile.exists() && !identityFile.delete()) {
            throw IllegalStateException("Could not clear the stale NT process identity file.")
        }

        val command = listOf(
            engine.absolutePath,
            "--root", root.absolutePath,
            "--cwd", "C:\\Windows\\System32",
            "--system",
            "--console",
            "-v",
            guest.absolutePath,
        )
        val processBuilder = ProcessBuilder(command)
            .apply {
                environment()["POCKETNT_GPU"] = "0"
                environment()["POCKETNT_LOG_LIMIT"] = "1048576"
                environment()["DESKBOXNT_ISOLATE_PROCESS_GROUP"] = "1"
                environment()["DESKBOXNT_IDENTITY_FILE"] = identityFile.absolutePath
                environment()["TMPDIR"] = context.cacheDir.absolutePath
            }
        val process: Process
        try {
            synchronized(processLock) {
                check(activeProcess == null) { "Another Phase 3 test is already running." }
                check(!cancelRequested) { "The Phase 3 test was cancelled before launch." }
                val spawningTid = AndroidProcess.myTid()
                val childrenBeforeLaunch = directChildren(spawningTid)
                process = processBuilder.start()
                val root = discoverSpawnedProcess(
                    spawningTid,
                    childrenBeforeLaunch,
                    process,
                    identityFile,
                )
                activeProcess = ActiveProcess(process, root)
            }
        } catch (error: Exception) {
            runCatching { identityFile.delete() }
            runCatching { guest.delete() }
            runCatching { guest.parentFile?.delete() }
            throw error
        }
        val active = synchronized(processLock) { requireNotNull(activeProcess) }
        if (active.root == null) {
            val stopped = terminateProcessTree(active, CANCEL_GRACE_MILLIS)
            if (stopped) clearActiveProcess(process)
            runCatching { identityFile.delete() }
            runCatching { guest.delete() }
            runCatching { guest.parentFile?.delete() }
            throw IllegalStateException(
                if (stopped) {
                    "Could not establish a stable PID identity for the Phase 3 child."
                } else {
                    "Could not identify or fully terminate the Phase 3 child process tree."
                },
            )
        }
        active.remember(listOf(active.root))
        refreshProcessTree(active)

        val stdout = BoundedCapture(MAX_OUTPUT_BYTES)
        val stderr = BoundedCapture(MAX_LOG_BYTES)
        val readers = Executors.newFixedThreadPool(2)
        val stdoutTask = readers.submit { stdout.drain(process.inputStream) }
        val stderrTask = readers.submit { stderr.drain(process.errorStream) }

        try {
            val started = System.nanoTime()
            val deadline = started + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
            var timedOut = false
            var exited = false
            while (!exited && System.nanoTime() < deadline) {
                refreshProcessTree(active)
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos <= 0L) break
                exited = process.waitFor(
                    minOf(TimeUnit.MILLISECONDS.toNanos(PROCESS_TREE_POLL_MILLIS), remainingNanos),
                    TimeUnit.NANOSECONDS,
                )
            }
            refreshProcessTree(active)
            if (!exited) {
                timedOut = true
                terminateProcessTree(active, TIMEOUT_GRACE_MILLIS)
            }
            stdoutTask.get(5, TimeUnit.SECONDS)
            stderrTask.get(5, TimeUnit.SECONDS)
            val duration = (System.nanoTime() - started) / 1_000_000L
            val exitCode = if (process.isAlive) -1 else process.exitValue()
            val text = stdout.text()
            val passed = !timedOut && exitCode == 0 && text.contains(PASS_MARKER)
            return NtCoreResult(
                passed = passed,
                timedOut = timedOut,
                exitCode = exitCode,
                output = text,
                durationMillis = duration,
                hostStderrFile = stderrFile.absolutePath,
            )
        } finally {
            val quiescent = if (
                process.isAlive ||
                processGroupExists(active) ||
                liveKnownProcesses(active).isNotEmpty()
            ) {
                terminateProcessTree(active, CANCEL_GRACE_MILLIS)
            } else {
                true
            }
            readers.shutdownNow()
            runCatching { writeSynced(stderrFile, stderr.bytes()) }
            runCatching { pruneDiagnosticLogs(diagnosticDirectory, stderrFile) }
            runCatching { identityFile.delete() }
            runCatching { guest.delete() }
            runCatching { guest.parentFile?.delete() }
            if (quiescent) clearActiveProcess(process)
            if (!quiescent) {
                throw IllegalStateException(
                    "The Phase 3 process tree survived forced termination; new runs remain fenced.",
                )
            }
        }
    }

    fun isQuiescent(): Boolean {
        val active = synchronized(processLock) { activeProcess } ?: return true
        if (active.root == null) return !active.process.isAlive
        return !active.process.isAlive &&
            !processGroupExists(active) &&
            liveKnownProcesses(active).isEmpty()
    }

    fun retryCleanup(): Boolean {
        val active = synchronized(processLock) { activeProcess } ?: return true
        val quiescent = terminateProcessTree(active, 0L)
        if (quiescent) clearActiveProcess(active.process)
        return quiescent
    }

    private fun clearActiveProcess(process: Process) {
        synchronized(processLock) {
            if (activeProcess?.process === process) activeProcess = null
        }
    }

    private fun discoverSpawnedProcess(
        spawningTid: Int,
        childrenBeforeLaunch: Set<Int>,
        process: Process,
        identityFile: File,
    ): ProcessIdentity? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PID_DISCOVERY_MILLIS)
        do {
            val published = readPublishedIdentity(identityFile)
            if (published != null) {
                val current = processIdentity(published.pid)
                if (current == published && processGroupId(published.pid) == published.pid) {
                    return published
                }
                if (current == null && !process.isAlive) return published
            }
            val spawned = directChildren(spawningTid)
                .asSequence()
                .filterNot(childrenBeforeLaunch::contains)
                .mapNotNull(::processIdentity)
                .firstOrNull {
                    it.uid == AndroidProcess.myUid() && processGroupId(it.pid) == it.pid
                }
            if (spawned != null) return spawned
            if (!process.isAlive) return readPublishedIdentity(identityFile)
            try {
                Thread.sleep(PID_DISCOVERY_POLL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        } while (System.nanoTime() < deadline)
        return readPublishedIdentity(identityFile)
    }

    private fun readPublishedIdentity(file: File): ProcessIdentity? = runCatching {
        val fields = file.readText().trim().split(Regex("\\s+"))
        if (fields.size != 2) return@runCatching null
        val pid = fields[0].toIntOrNull()?.takeIf { it > 0 } ?: return@runCatching null
        val startTime = fields[1].toLongOrNull()?.takeIf { it >= 0L } ?: return@runCatching null
        ProcessIdentity(pid, AndroidProcess.myUid(), startTime)
    }.getOrNull()

    private fun directChildren(tid: Int): Set<Int> = readChildrenFile(
        File("/proc/self/task/$tid/children"),
    ).toSet()

    private fun processTree(root: ProcessIdentity): List<ProcessIdentity> {
        val result = mutableListOf<ProcessIdentity>()
        val seen = mutableSetOf<ProcessIdentity>()
        fun visit(expected: ProcessIdentity) {
            val current = processIdentity(expected.pid)
            if (current != expected || current.uid != AndroidProcess.myUid() || !seen.add(current)) return
            result += current
            childPids(current.pid).mapNotNull(::processIdentity).forEach(::visit)
        }
        visit(root)
        return result
    }

    private fun refreshProcessTree(active: ActiveProcess): List<ProcessIdentity> {
        val current = active.root?.let(::processTree).orEmpty()
        active.remember(current)
        return current
    }

    private fun liveKnownProcesses(active: ActiveProcess): List<ProcessIdentity> =
        active.known().filter { processIdentity(it.pid) == it && it.uid == AndroidProcess.myUid() }

    private fun childPids(pid: Int): Set<Int> = runCatching {
        File("/proc/$pid/task").listFiles()
            ?.asSequence()
            ?.filter(File::isDirectory)
            ?.flatMap { readChildrenFile(File(it, "children")).asSequence() }
            ?.toSet()
            .orEmpty()
    }.getOrDefault(emptySet())

    private fun readChildrenFile(file: File): List<Int> = runCatching {
        file.readText()
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull(String::toIntOrNull)
    }.getOrDefault(emptyList())

    private fun processIdentity(pid: Int): ProcessIdentity? = runCatching {
        if (pid <= 0) return@runCatching null
        val uid = File("/proc/$pid/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Uid:") }
                ?.substringAfter(':')
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.firstOrNull()
                ?.toIntOrNull()
        } ?: return@runCatching null
        val stat = File("/proc/$pid/stat").readText()
        val commandEnd = stat.lastIndexOf(')')
        if (commandEnd < 0 || commandEnd + 2 >= stat.length) return@runCatching null
        val fieldsAfterCommand = stat.substring(commandEnd + 2).trim().split(Regex("\\s+"))
        val startTime = fieldsAfterCommand.getOrNull(PROC_STAT_START_TIME_INDEX)?.toLongOrNull()
            ?: return@runCatching null
        ProcessIdentity(pid, uid, startTime)
    }.getOrNull()

    private fun processGroupId(pid: Int): Int? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        val commandEnd = stat.lastIndexOf(')')
        if (commandEnd < 0 || commandEnd + 2 >= stat.length) return@runCatching null
        stat.substring(commandEnd + 2)
            .trim()
            .split(Regex("\\s+"))
            .getOrNull(PROC_STAT_PROCESS_GROUP_INDEX)
            ?.toIntOrNull()
    }.getOrNull()

    private fun terminateProcessTree(active: ActiveProcess, graceMillis: Long): Boolean {
        synchronized(active.terminationLock) {
            if (active.root == null) {
                var interrupted = false
                active.process.destroy()
                try {
                    active.process.waitFor(graceMillis, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
                if (active.process.isAlive) {
                    active.process.destroyForcibly()
                    try {
                        active.process.waitFor(TERMINATION_CONFIRM_MILLIS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
                if (interrupted) Thread.currentThread().interrupt()
                return !active.process.isAlive
            }

            val initial = (liveKnownProcesses(active) + refreshProcessTree(active)).distinct()
            if (!active.process.isAlive && !processGroupExists(active) && initial.isEmpty()) return true

            signalProcessGroup(active, OsConstants.SIGTERM)
            initial.asReversed().forEach { signalOwnProcess(it, OsConstants.SIGTERM) }
            active.process.destroy()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(graceMillis)
            var interrupted = false
            try {
                active.process.waitFor(graceMillis, TimeUnit.MILLISECONDS)
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos > 0) {
                    TimeUnit.NANOSECONDS.sleep(remainingNanos)
                }
            } catch (_: InterruptedException) {
                interrupted = true
            }

            val remaining = (
                initial + refreshProcessTree(active) + liveKnownProcesses(active)
            ).distinct()
            signalProcessGroup(active, OsConstants.SIGKILL)
            remaining.asReversed().forEach { signalOwnProcess(it, OsConstants.SIGKILL) }
            if (active.process.isAlive) {
                active.process.destroyForcibly()
            }

            val confirmationDeadline = System.nanoTime() +
                TimeUnit.MILLISECONDS.toNanos(TERMINATION_CONFIRM_MILLIS)
            var quiescent: Boolean
            do {
                refreshProcessTree(active)
                quiescent = !active.process.isAlive &&
                    !processGroupExists(active) &&
                    liveKnownProcesses(active).isEmpty()
                if (quiescent || System.nanoTime() >= confirmationDeadline) break
                try {
                    Thread.sleep(TERMINATION_POLL_MILLIS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            } while (true)

            if (interrupted) Thread.currentThread().interrupt()
            return quiescent
        }
    }

    private fun processGroupExists(active: ActiveProcess): Boolean {
        val groupId = active.root?.pid ?: return true
        return try {
            Os.kill(-groupId, 0)
            true
        } catch (error: ErrnoException) {
            error.errno != OsConstants.ESRCH
        }
    }

    private fun signalProcessGroup(active: ActiveProcess, signal: Int) {
        val root = active.root ?: return
        runCatching { Os.kill(-root.pid, signal) }
    }

    private fun signalOwnProcess(target: ProcessIdentity, signal: Int) {
        if (target.uid != AndroidProcess.myUid() || processIdentity(target.pid) != target) return
        runCatching { Os.kill(target.pid, signal) }
    }

    private fun pruneDiagnosticLogs(directory: File, current: File) {
        File(directory, "phase3-host-stderr.log").delete()
        val logs = directory.listFiles()
            ?.filter { it.isFile && it.name.matches(DIAGNOSTIC_LOG_NAME) }
            .orEmpty()
            .sortedByDescending {
                if (it.absolutePath == current.absolutePath) Long.MAX_VALUE else it.lastModified()
            }
        logs.drop(MAX_DIAGNOSTIC_LOGS).forEach(File::delete)
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    private class BoundedCapture(private val maximum: Int) {
        private val lock = Any()
        private val output = ByteArrayOutputStream(minOf(maximum, 64 * 1024))

        fun drain(input: InputStream) {
            input.use { stream ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    synchronized(lock) {
                        val room = maximum - output.size()
                        if (room > 0) output.write(buffer, 0, minOf(room, read))
                    }
                }
            }
        }

        fun bytes(): ByteArray = synchronized(lock) { output.toByteArray() }
        fun text(): String = bytes().toString(Charsets.UTF_8)
    }

    private fun installGuestTest(runId: Long): File {
        val directory = File(
            context.noBackupFilesDir,
            "phase3/run-$runId-${AndroidProcess.myPid()}",
        ).apply {
            check(isDirectory || mkdirs()) { "Could not create the per-run guest directory." }
        }
        val destination = File(directory, "phase3-arm64.exe")
        val temporary = File(directory, "phase3-arm64.exe.new")
        context.assets.open("phase3/phase3-arm64.exe").use { input ->
            FileOutputStream(temporary).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        try {
            Files.move(
                temporary.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (error: AtomicMoveNotSupportedException) {
            temporary.delete()
            throw IllegalStateException("The device cannot atomically install the guest test.", error)
        }
        return destination
    }

    private fun requireWindowsRoot(root: File) {
        require(root.isDirectory) { "The active Windows generation is missing." }
        val ntdll = File(root, "Windows/System32/ntdll.dll")
        require(ntdll.isFile && ntdll.length() > 64 * 1024) {
            "The active generation has no plausible Windows ARM64 ntdll.dll."
        }
    }

    companion object {
        private const val TIMEOUT_SECONDS = 120L
        private const val TIMEOUT_GRACE_MILLIS = 2_000L
        private const val CANCEL_GRACE_MILLIS = 750L
        private const val TERMINATION_CONFIRM_MILLIS = 2_000L
        private const val TERMINATION_POLL_MILLIS = 50L
        private const val PID_DISCOVERY_MILLIS = 250L
        private const val PID_DISCOVERY_POLL_MILLIS = 5L
        private const val PROCESS_TREE_POLL_MILLIS = 250L
        private const val PROC_STAT_PROCESS_GROUP_INDEX = 2
        private const val PROC_STAT_START_TIME_INDEX = 19
        private const val MAX_OUTPUT_BYTES = 128 * 1024
        private const val MAX_LOG_BYTES = 1024 * 1024
        private const val MAX_DIAGNOSTIC_LOGS = 3
        private val DIAGNOSTIC_LOG_NAME = Regex("phase3-host-stderr-[0-9]+\\.log")
        const val PASS_MARKER = "DESKBOXNT_PHASE3_ARM64_OK"
    }
}

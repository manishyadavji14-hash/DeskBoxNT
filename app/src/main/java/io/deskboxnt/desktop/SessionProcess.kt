package io.deskboxnt.desktop

import android.content.Context
import android.os.Process as AndroidProcess
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The NT core as the session host (`--session`): one long-lived child that composes the Windows desktop into shared memory and
 * serves it on an abstract socket that only this app's UID can connect to. Like the Phase 3 runner, the child isolates itself in
 * a process group and publishes its PID and start time, so stopping it reaches every Windows process and nothing else.
 */
class SessionProcess(private val context: Context) {
    data class Launch(
        val root: File,
        val width: Int,
        val height: Int,
        val dpi: Int,
        val refreshHertz: Int,
        /** Whether Windows draws Direct3D with the phone's GPU (pntgpu); without it WARP draws on the CPU. */
        val gpu: Boolean = false,
        /** Only Vulkan's older ways to draw give the right picture on this phone (GpuProbe). */
        val gpuOld: Boolean = false,
        val version: String = "",
    )

    private data class Identity(val pid: Int, val startTicks: Long)

    private val lock = Any()
    private var process: Process? = null
    private var identity: Identity? = null
    private var socketName: String? = null

    val logFile: File get() = File(context.filesDir, "diagnostics/session.log")
    val sharedFolder: File get() = File(context.filesDir, "shared")

    /** Starts the session host and returns its socket name. */
    fun start(launch: Launch): String = synchronized(lock) {
        check(process?.isAlive != true) { "A Windows session is already running." }
        val engine = File(context.applicationInfo.nativeLibraryDir, "libntcore.so")
        require(engine.isFile && engine.canExecute()) { "The packaged NT engine is missing or not executable." }
        require(File(launch.root, "Windows/System32/ntdll.dll").isFile) { "The active Windows generation is missing." }

        val runDirectory = File(context.noBackupFilesDir, "session").apply { mkdirs() }
        val identityFile = File(runDirectory, "ntcore.identity")
        if (identityFile.exists() && !identityFile.delete()) error("Could not clear the stale session identity.")
        logFile.parentFile?.mkdirs()
        rotateLog()
        runCatching {
            logFile.appendText(
                "[app] DeskBoxNT ${launch.version}, ${launch.width}x${launch.height} at ${launch.dpi} DPI, " +
                    (if (launch.gpu) "with the GPU" else "without the GPU") + (if (launch.gpuOld) " (older way)" else "") + "\n",
            )
        }
        sharedFolder.mkdirs()

        val name = "deskboxnt.${AndroidProcess.myPid()}.${System.nanoTime()}"
        val command = listOf(
            engine.absolutePath,
            "--root", launch.root.absolutePath,
            // A drive of its own for exchanging files; adding it also hides Z:, the whole Android file system, from listings.
            "--drive", "D=${sharedFolder.absolutePath}=DeskBoxNT",
            "--log", logFile.absolutePath,
            "-v",
            "--no-console",
            "--session", name,
        )
        val builder = ProcessBuilder(command)
            .directory(context.filesDir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        builder.environment().apply {
            put("TMPDIR", context.cacheDir.absolutePath)
            put("POCKETNT_SCREEN_SIZE", "${launch.width}x${launch.height}")
            put("POCKETNT_DPI", launch.dpi.toString())
            put("POCKETNT_HZ", launch.refreshHertz.toString())
            put("POCKETNT_PRIVATE_GROUP", "1")
            put("POCKETNT_LOG_LIMIT", LOG_LIMIT_BYTES.toString())
            put("POCKETNT_CRASHES", File(context.filesDir, "diagnostics/session-crashes.txt").absolutePath)
            if (!launch.gpu) put("POCKETNT_GPU", "0")
            if (launch.gpuOld) put("POCKETNT_GPU_OLD", "1")
            if (launch.version.isNotEmpty()) put("POCKETNT_VERSION", launch.version)
            put("POCKETNT_LOGTIME", "1")
            put("POCKETNT_SERVICES", SERVICES)
            put("DESKBOXNT_ISOLATE_PROCESS_GROUP", "1")
            put("DESKBOXNT_IDENTITY_FILE", identityFile.absolutePath)
        }
        val started = builder.start()
        process = started
        socketName = name
        identity = awaitIdentity(identityFile, started)
        if (identity == null) {
            stopLocked()
            error("The NT core did not report its process group.")
        }
        name
    }

    fun isRunning(): Boolean = synchronized(lock) { process?.isAlive == true }

    fun exitCode(): Int? = synchronized(lock) {
        process?.takeUnless(Process::isAlive)?.exitValue()
    }

    /** Waits for the host to end by itself; returns its exit code, or null if it is still running. */
    fun awaitExit(timeoutMillis: Long): Int? {
        val running = synchronized(lock) { process } ?: return null
        return if (running.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) running.exitValue() else null
    }

    fun stop() = synchronized(lock) { stopLocked() }

    /** Pauses or resumes every Windows process, while nobody looks at the desktop. */
    fun setFrozen(frozen: Boolean): Boolean = synchronized(lock) {
        val group = identity ?: return false
        if (!sameProcess(group)) return false
        signalGroup(group.pid, if (frozen) OsConstants.SIGSTOP else OsConstants.SIGCONT)
    }

    private fun stopLocked() {
        val running = process ?: return
        val group = identity
        if (group != null) {
            signalGroup(group.pid, OsConstants.SIGCONT)
            signalGroup(group.pid, OsConstants.SIGTERM)
        }
        running.destroy()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(GRACE_MILLIS)
        while (System.nanoTime() < deadline && (running.isAlive || (group != null && groupExists(group.pid)))) {
            Thread.sleep(POLL_MILLIS)
        }
        if (group != null) signalGroup(group.pid, OsConstants.SIGKILL)
        if (running.isAlive) running.destroyForcibly()
        running.waitFor(GRACE_MILLIS, TimeUnit.MILLISECONDS)
        process = null
        identity = null
        socketName = null
    }

    /**
     * Ends NT core processes that an earlier app process left behind when Android killed it: children of this app UID running
     * the packaged engine whose parent is no longer this process. A live Phase 3 run in this process is excluded by the fence.
     */
    fun killStrays() {
        val engine = File(context.applicationInfo.nativeLibraryDir, "libntcore.so")
        val own = AndroidProcess.myPid()
        val enginePath = engine.canonicalPath
        File("/proc").listFiles()?.forEach { entry ->
            val pid = entry.name.toIntOrNull() ?: return@forEach
            if (pid == own) return@forEach
            val exe = runCatching { File(entry, "exe").canonicalPath }.getOrNull() ?: return@forEach
            if (exe != enginePath) return@forEach
            val stat = runCatching { File(entry, "stat").readText() }.getOrNull() ?: return@forEach
            val parent = stat.substring(stat.lastIndexOf(')') + 2).trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull()
            if (parent == own) return@forEach
            try {
                Os.kill(pid, OsConstants.SIGKILL)
            } catch (_: ErrnoException) {
            }
        }
    }

    private fun awaitIdentity(file: File, started: Process): Identity? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(IDENTITY_WAIT_MILLIS)
        while (System.nanoTime() < deadline) {
            val fields = runCatching { file.readText().trim().split(Regex("\\s+")) }.getOrNull()
            if (fields != null && fields.size == 2) {
                val pid = fields[0].toIntOrNull()
                val ticks = fields[1].toLongOrNull()
                if (pid != null && pid > 0 && ticks != null) {
                    val candidate = Identity(pid, ticks)
                    if (sameProcess(candidate) && processGroupOf(pid) == pid) return candidate
                }
            }
            if (!started.isAlive) return null
            Thread.sleep(POLL_MILLIS)
        }
        return null
    }

    private fun sameProcess(identity: Identity): Boolean {
        val stat = runCatching { File("/proc/${identity.pid}/stat").readText() }.getOrNull() ?: return false
        val fields = stat.substring(stat.lastIndexOf(')') + 2).trim().split(Regex("\\s+"))
        val uidLine = runCatching {
            File("/proc/${identity.pid}/status").readLines().firstOrNull { it.startsWith("Uid:") }
        }.getOrNull()
        val uid = uidLine?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
        return uid == AndroidProcess.myUid() && fields.getOrNull(START_TIME_INDEX)?.toLongOrNull() == identity.startTicks
    }

    private fun processGroupOf(pid: Int): Int? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        stat.substring(stat.lastIndexOf(')') + 2).trim().split(Regex("\\s+"))[PROCESS_GROUP_INDEX].toInt()
    }.getOrNull()

    private fun groupExists(group: Int): Boolean = try {
        Os.kill(-group, 0)
        true
    } catch (error: ErrnoException) {
        error.errno != OsConstants.ESRCH
    }

    private fun signalGroup(group: Int, signal: Int): Boolean = try {
        Os.kill(-group, signal)
        true
    } catch (_: ErrnoException) {
        false
    }

    private fun rotateLog() {
        val previous = File(logFile.parentFile, "session.1.log")
        if (logFile.isFile) {
            previous.delete()
            logFile.renameTo(previous)
        }
    }

    companion object {
        /**
         * PocketNT's default choice of Windows services (its Services.java): installing programs and packages, themes, WMI and the
         * event log start when a program asks for them (3); nearby devices, error reports, location and fingerprints never (4), so
         * they cost none of the few processes Android lets an app have.
         */
        private const val SERVICES = "msiserver=3,VSS=3,swprv=3,AppXSvc=3,ClipSVC=3,InstallService=3,LicenseManager=3,Themes=3," +
            "Winmgmt=3,EventLog=3,fdPHost=4,SSDPSRV=4,WerSvc=4,lfsvc=4,PhoneSvc=4,WbioSrvc=4"
        private const val LOG_LIMIT_BYTES = 2_000_000
        private const val IDENTITY_WAIT_MILLIS = 5_000L
        private const val GRACE_MILLIS = 3_000L
        private const val POLL_MILLIS = 50L
        private const val PROCESS_GROUP_INDEX = 2
        private const val START_TIME_INDEX = 19
    }
}

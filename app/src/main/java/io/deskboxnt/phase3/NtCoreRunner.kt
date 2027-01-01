package io.deskboxnt.phase3

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NtCoreRunner(private val context: Context) {
    private val processLock = Any()
    private var activeProcess: Process? = null
    private var cancelRequested = false

    fun cancel() = synchronized(processLock) {
        cancelRequested = true
        activeProcess?.destroy()
    }

    fun run(root: File): NtCoreResult {
        requireWindowsRoot(root)
        val engine = File(context.applicationInfo.nativeLibraryDir, "libntcore.so")
        require(engine.isFile && engine.canExecute()) {
            "The packaged NT engine is missing or not executable."
        }
        val guest = installGuestTest()
        Arm64PeValidator.validate(guest)

        val diagnosticDirectory = File(context.filesDir, "diagnostics").apply { mkdirs() }
        val stderrFile = File(diagnosticDirectory, "phase3-host-stderr.log")
        if (stderrFile.exists()) stderrFile.delete()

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
                environment()["TMPDIR"] = context.cacheDir.absolutePath
            }
        val process = synchronized(processLock) {
            check(activeProcess == null) { "Another Phase 3 test is already running." }
            check(!cancelRequested) { "The Phase 3 test was cancelled before launch." }
            processBuilder.start().also { activeProcess = it }
        }

        val stdout = BoundedCapture(MAX_OUTPUT_BYTES)
        val stderr = BoundedCapture(MAX_LOG_BYTES)
        val readers = Executors.newFixedThreadPool(2)
        val stdoutTask = readers.submit { stdout.drain(process.inputStream) }
        val stderrTask = readers.submit { stderr.drain(process.errorStream) }

        try {
            val started = System.nanoTime()
            var timedOut = false
            val exited = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!exited) {
                timedOut = true
                process.destroy()
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            stdoutTask.get(5, TimeUnit.SECONDS)
            stderrTask.get(5, TimeUnit.SECONDS)
            writeSynced(stderrFile, stderr.bytes())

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
            if (process.isAlive) process.destroyForcibly()
            readers.shutdownNow()
            synchronized(processLock) {
                if (activeProcess === process) activeProcess = null
            }
        }
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    private class BoundedCapture(private val maximum: Int) {
        private val output = ByteArrayOutputStream(minOf(maximum, 64 * 1024))

        fun drain(input: InputStream) {
            input.use { stream ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    val room = maximum - output.size()
                    if (room > 0) output.write(buffer, 0, minOf(room, read))
                }
            }
        }

        fun bytes(): ByteArray = output.toByteArray()
        fun text(): String = bytes().toString(Charsets.UTF_8)
    }

    private fun installGuestTest(): File {
        val directory = File(context.noBackupFilesDir, "phase3").apply { mkdirs() }
        val destination = File(directory, "phase3-arm64.exe")
        val temporary = File(directory, "phase3-arm64.exe.new")
        context.assets.open("phase3/phase3-arm64.exe").use { input ->
            FileOutputStream(temporary).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        if (destination.exists() && !destination.delete()) error("Could not replace the guest test")
        if (!temporary.renameTo(destination)) error("Could not install the guest test")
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
        private const val MAX_OUTPUT_BYTES = 128 * 1024
        private const val MAX_LOG_BYTES = 1024 * 1024
        const val PASS_MARKER = "DESKBOXNT_PHASE3_ARM64_OK"
    }
}

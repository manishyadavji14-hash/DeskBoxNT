package io.deskboxnt.phase3

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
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
        val logFile = File(diagnosticDirectory, "phase3-ntcore.log")
        val stderrFile = File(diagnosticDirectory, "phase3-host-stderr.log")
        if (logFile.exists()) logFile.delete()
        if (stderrFile.exists()) stderrFile.delete()

        val command = listOf(
            engine.absolutePath,
            "--root", root.absolutePath,
            "--cwd", "C:\\Windows\\System32",
            "--system",
            "--console",
            "--log", logFile.absolutePath,
            "-v",
            guest.absolutePath,
        )
        val processBuilder = ProcessBuilder(command)
            .redirectError(stderrFile)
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

        val output = StringBuilder()
        val reader = Executors.newSingleThreadExecutor()
        val readerTask = reader.submit {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (output.length < MAX_OUTPUT_CHARS) {
                        val room = MAX_OUTPUT_CHARS - output.length
                        output.append(line.take(room)).append('\n')
                    }
                }
            }
        }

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
            readerTask.get(5, TimeUnit.SECONDS)

            val duration = (System.nanoTime() - started) / 1_000_000L
            val exitCode = if (process.isAlive) -1 else process.exitValue()
            val text = output.toString()
            val passed = !timedOut && exitCode == 0 && text.contains(PASS_MARKER)
            return NtCoreResult(
                passed = passed,
                timedOut = timedOut,
                exitCode = exitCode,
                output = text.takeLast(MAX_OUTPUT_CHARS),
                durationMillis = duration,
                logFile = logFile.absolutePath,
                hostStderrFile = stderrFile.absolutePath,
            )
        } finally {
            if (process.isAlive) process.destroyForcibly()
            reader.shutdownNow()
            trimFile(logFile, MAX_LOG_BYTES)
            trimFile(stderrFile, MAX_LOG_BYTES)
            synchronized(processLock) {
                if (activeProcess === process) activeProcess = null
            }
        }
    }

    private fun trimFile(file: File, maximum: Long) {
        if (!file.isFile || file.length() <= maximum) return
        RandomAccessFile(file, "rw").use { random ->
            val kept = ByteArray(maximum.toInt())
            random.seek(random.length() - maximum)
            random.readFully(kept)
            random.setLength(0)
            random.seek(0)
            random.write(kept)
            random.fd.sync()
        }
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
        private const val MAX_OUTPUT_CHARS = 128 * 1024
        private const val MAX_LOG_BYTES = 1024L * 1024L
        const val PASS_MARKER = "DESKBOXNT_PHASE3_ARM64_OK"
    }
}

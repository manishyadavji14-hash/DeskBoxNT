package io.deskboxnt.desktop

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Whether the phone's GPU can draw for Windows, as PocketNT's Gpu.java finds out: pntgpu --probe makes the device, shares memory
 * with another process, renders and reads the picture back, in a process of its own, since a driver may crash or hang. A yes is
 * kept until the app or Android changes; a no is asked again at the next start. Without the GPU Windows' own software renderer
 * (WARP) draws what needs Direct3D, and everything else is as before.
 */
object GpuProbe {
    data class Answer(val text: String) {
        val fits: Boolean get() = text == "ok" || text.endsWith("\nok")

        /** Only the older ways to draw of Vulkan give the right picture on this phone. */
        val old: Boolean get() = text.contains("[gpu] draws the older way")

        /** The GPU's name as its driver says it, or null. */
        val name: String? get() = text.lineSequence().firstOrNull { it.startsWith("gpu ") }?.removePrefix("gpu ")?.trim()

        /** Why it cannot draw, in the probe's words. */
        val problem: String? get() = if (fits) null else text.lineSequence().lastOrNull { it.isNotBlank() }?.trim()
    }

    private var answer: Answer? = null
    private var waiting: MutableList<(Answer) -> Unit>? = null
    private val main = Handler(Looper.getMainLooper())

    /** The answer once known, without asking. Main thread. */
    fun known(): Answer? = answer

    /** Runs [then] on the main thread with the answer, at once if it is known already. Main thread. */
    fun ask(context: Context, then: (Answer) -> Unit) {
        answer?.let {
            then(it)
            return
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = versionOf(context)
        if (prefs.getString(KEY_ASKED, null) == version) {
            val cached = Answer(prefs.getString(KEY_TEXT, "").orEmpty())
            answer = cached
            then(cached)
            return
        }
        waiting?.let {
            it += then
            return
        }
        waiting = mutableListOf(then)
        val app = context.applicationContext
        Thread({
            val said = Answer(probe(app))
            Log.i(TAG, "gpu: ${said.text.replace('\n', ' ')}")
            main.post {
                answer = said
                if (said.fits) prefs.edit().putString(KEY_ASKED, version).putString(KEY_TEXT, said.text).apply()
                val all = waiting.orEmpty()
                waiting = null
                all.forEach { it(said) }
            }
        }, "deskboxnt-gpu-probe").start()
    }

    /** Whether the user wants Windows to draw with the GPU: one can fit and its driver still draw something wrong. */
    fun wanted(context: Context): Boolean =
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_OFF, false)

    fun want(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_OFF, !on).apply()
    }

    /** Forgets the answer, so that the next start asks the driver again. */
    fun reset(context: Context) {
        answer = null
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ASKED).remove(KEY_TEXT).apply()
    }

    private fun versionOf(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return "${info.longVersionCode} ${info.lastUpdateTime} ${Build.FINGERPRINT}"
    }

    private fun probe(context: Context): String {
        val program = File(context.applicationInfo.nativeLibraryDir, "libpntgpu.so")
        if (!program.canExecute()) return "no libpntgpu.so in this build"
        val process = try {
            ProcessBuilder(program.absolutePath, "--probe").redirectErrorStream(true).start()
        } catch (error: Exception) {
            return "no ${error.message}"
        }
        val said = StringBuilder()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> synchronized(said) { if (said.length < MAX_TEXT) said.append(line).append('\n') } }
                }
            }
        }, "deskboxnt-gpu-says")
        reader.start()
        var end: String? = null
        if (!process.waitFor(SECONDS, TimeUnit.SECONDS)) {
            end = "no answer after $SECONDS seconds"
            process.destroyForcibly()
        }
        reader.join(1000)
        synchronized(said) {
            if (end == null && process.exitValue() > 128) end = "no: it crashed with signal ${process.exitValue() - 128}"
            if (end != null) said.append(end)
            return said.toString().trim()
        }
    }

    private const val TAG = "DeskBoxNT"
    private const val PREFS = "desktop"
    private const val KEY_ASKED = "gpu asked"
    private const val KEY_TEXT = "gpu"
    private const val KEY_OFF = "gpu off"
    private const val SECONDS = 10L
    private const val MAX_TEXT = 4000
}

package io.deskboxnt.desktop

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Brings a file that the user chose on the phone into D:\Downloads, DeskBoxNT's own drive, and says how Windows opens it: the
 * shell starts a program in its own folder, gives an MSI package to its installer and anything else to "open", which finds
 * the program for it (Explorer for a ZIP).
 */
object ProgramFiles {
    private val FORBIDDEN = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")
    private const val MAX_NAME = 120
    private const val BUFFER_BYTES = 1 shl 16

    /** A name that Windows accepts and that cannot leave the folder. */
    fun safeName(name: String): String {
        var clean = name.replace(FORBIDDEN, "_").trim().trimEnd('.', ' ')
        if (clean.isEmpty() || clean == "." || clean == "..") clean = "program.exe"
        if (clean.length > MAX_NAME) {
            val dot = clean.lastIndexOf('.')
            val extension = if (dot > 0 && clean.length - dot <= 10) clean.substring(dot) else ""
            clean = clean.take(MAX_NAME - extension.length) + extension
        }
        return clean
    }

    /** A name not taken yet in [folder]: "setup.exe", then "setup (2).exe" and so on. */
    fun freeName(folder: File, name: String): String {
        if (!File(folder, name).exists()) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val extension = name.substring(dot)
        for (i in 2..999) {
            val candidate = "$stem ($i)$extension"
            if (!File(folder, candidate).exists()) return candidate
        }
        throw IOException("Too many files named $name")
    }

    /** Copies the chosen file whole or not at all; [progress] gets the bytes done and the size, 0 if unknown. */
    fun copy(resolver: ContentResolver, from: Uri, folder: File, name: String, progress: (Long, Long) -> Unit): File {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot make $folder")
        val target = File(folder, freeName(folder, safeName(name)))
        val part = File(folder, ".${target.name}.copying")
        val size = resolver.openAssetFileDescriptor(from, "r")?.use { it.length }?.takeIf { it > 0 } ?: 0L
        try {
            val input = resolver.openInputStream(from) ?: throw IOException("The file cannot be read")
            input.use { source ->
                FileOutputStream(part).use { out ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var done = 0L
                    var told = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        if (done - told >= 4 * BUFFER_BYTES) {
                            told = done
                            progress(done, size)
                        }
                    }
                    out.fd.sync()
                }
            }
            if (!part.renameTo(target)) throw IOException("Cannot name the copy ${target.name}")
        } finally {
            part.delete()
        }
        return target
    }

    /** The line after "r<TAB>" that opens [windowsPath] in Windows. */
    fun command(windowsPath: String): String {
        val lower = windowsPath.lowercase()
        return when {
            lower.endsWith(".exe") || lower.endsWith(".com") -> "pntshell.exe\trun\t$windowsPath"
            lower.endsWith(".msi") -> "pntshell.exe\tmsi\t$windowsPath"
            else -> "pntshell.exe\topen\t$windowsPath"
        }
    }
}

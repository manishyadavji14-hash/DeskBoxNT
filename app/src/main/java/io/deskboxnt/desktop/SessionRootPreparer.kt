package io.deskboxnt.desktop

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Turns an extracted Windows generation into a root the desktop session can boot, the way PocketNT's pntsetup lays one out:
 * a user profile seeded from the default one, version 6 of the common controls in System32, the folders Windows expects,
 * and the shell. It also removes the host symbolic links wimlib made for the image's junctions, whose targets are paths on
 * Android rather than inside the root.
 *
 * Every step is idempotent, so the generation a phone already has is migrated in place without extracting it again.
 */
class SessionRootPreparer(private val context: Context) {
    data class Report(
        val removedHostLinks: Int,
        val profileSeeded: Boolean,
        val commonControls: String?,
        val installedGuests: List<String>,
    )

    class Cancelled : Exception("The desktop start was cancelled.")

    fun prepare(root: File, cancelled: () -> Boolean = { false }): Report {
        require(File(root, "Windows/System32").isDirectory) { "The Windows generation has no System32." }
        val marker = File(root, ".deskbox/session-root.json")
        val previous = readMarker(marker)

        val removed = if (previous?.optInt("linksSchema") == LINKS_SCHEMA) 0 else removeHostLinks(root, cancelled)
        if (cancelled()) throw Cancelled()
        val profile = seedProfile(root)
        for (directory in EMPTY_DIRECTORIES) File(root, directory).mkdirs()
        val controls = installCommonControls(root)
        val guests = installGuests(root)

        writeMarker(
            marker,
            JSONObject().apply {
                put("schema", MARKER_SCHEMA)
                put("linksSchema", LINKS_SCHEMA)
                put("commonControls", controls ?: JSONObject.NULL)
                put("guests", guests.joinToString(","))
            },
        )
        return Report(removed, profile, controls, guests)
    }

    /** The image's junctions point at Android paths once extracted: the NT core would follow them out of the root. */
    private fun removeHostLinks(root: File, cancelled: () -> Boolean): Int {
        var removed = 0
        val base = root.toPath().toAbsolutePath().normalize()
        Files.walkFileTree(
            root.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult = when {
                    cancelled() -> FileVisitResult.TERMINATE
                    attrs.isSymbolicLink -> FileVisitResult.SKIP_SUBTREE
                    else -> FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isSymbolicLink && !keepLink(file, base)) {
                        Files.deleteIfExists(file)
                        removed++
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return removed
    }

    /**
     * Links the NT core made itself stay: its reparse points start with "//", "///" or "./" (fs.cpp), and the relative links it
     * makes for Edge WebView stay inside the root. An absolute Android path, or a relative one that leaves the root, goes.
     */
    private fun keepLink(file: Path, base: Path): Boolean = runCatching {
        val target = Files.readSymbolicLink(file).toString()
        when {
            target.startsWith("//") || target.startsWith("./") -> true
            target.startsWith("/") -> false
            else -> file.parent.resolve(target).normalize().startsWith(base)
        }
    }.getOrDefault(false)

    private fun seedProfile(root: File): Boolean {
        val users = caseFind(root, "Users") ?: File(root, "Users").apply { mkdirs() }
        val defaultProfile = caseFind(users, "Default") ?: return false
        val user = caseFind(users, "user") ?: File(users, "user").apply { mkdirs() }
        var seeded = false
        val hive = caseFind(defaultProfile, "NTUSER.DAT")
        val userHive = File(user, "NTUSER.DAT")
        if (hive != null && hive.isFile && !userHive.exists()) {
            copyAtomically(hive.inputStream(), userHive)
            seeded = true
        }
        val roaming = caseFindPath(defaultProfile, "AppData/Roaming/Microsoft")
        val userRoaming = File(user, "AppData/Roaming/Microsoft")
        if (roaming != null && !userRoaming.exists()) {
            // Whole or not at all: a copy cut short is redone next time instead of being taken for finished.
            val making = File(userRoaming.parentFile, ".Microsoft.deskbox-new")
            if (making.exists()) making.deleteRecursively()
            copyTree(roaming, making)
            Files.move(making.toPath(), userRoaming.toPath(), StandardCopyOption.ATOMIC_MOVE)
            seeded = true
        }
        return seeded
    }

    /** Every program gets version 6 of the common controls, as PocketNT gives it; version 5 stays beside it, saved. */
    private fun installCommonControls(root: File): String? {
        val winsxs = caseFindPath(root, "Windows/WinSxS") ?: return null
        val system32 = caseFindPath(root, "Windows/System32") ?: return null
        val candidates: List<File> = winsxs.listFiles()?.toList().orEmpty()
        val best = newest(candidates, "arm64_microsoft.windows.common-controls_6595b64144ccf1df_6.0.", null, "comctl32.dll")
            ?: return null
        val target = caseFind(system32, "comctl32.dll") ?: File(system32, "comctl32.dll")
        val saved = File(root, ".deskbox/original/System32/comctl32.dll")
        if (target.isFile && !saved.exists()) copyAtomically(target.inputStream(), saved)
        if (!sameBytes(best.second, target)) copyAtomically(best.second.inputStream(), target)

        for (language in listOf("en-US")) {
            val mui = newest(
                candidates,
                "arm64_microsoft.windows.c..-controls.resources_6595b64144ccf1df_6.0.",
                "_${language.lowercase()}_",
                "comctl32.dll.mui",
            ) ?: continue
            val languageDirectory = caseFind(system32, language) ?: File(system32, language).apply { mkdirs() }
            val muiTarget = caseFind(languageDirectory, "comctl32.dll.mui") ?: File(languageDirectory, "comctl32.dll.mui")
            val savedMui = File(root, ".deskbox/original/System32/$language/comctl32.dll.mui")
            if (muiTarget.isFile && !savedMui.exists()) copyAtomically(muiTarget.inputStream(), savedMui)
            if (!sameBytes(mui.second, muiTarget)) copyAtomically(mui.second.inputStream(), muiTarget)
        }
        return best.first
    }

    private fun newest(
        directories: List<File>,
        prefix: String,
        middle: String?,
        fileName: String,
    ): Pair<String, File>? {
        var best: Pair<String, File>? = null
        var bestVersion: List<Long> = emptyList()
        for (directory in directories) {
            val name = directory.name.lowercase()
            if (!directory.isDirectory || !name.startsWith(prefix)) continue
            if (middle != null && name.indexOf(middle, prefix.length) < 0) continue
            val file = caseFind(directory, fileName) ?: continue
            val version = versionOf(name)
            if (best == null || compareVersions(version, bestVersion) > 0) {
                best = directory.name to file
                bestVersion = version
            }
        }
        return best
    }

    private fun installGuests(root: File): List<String> {
        val system32 = caseFindPath(root, "Windows/System32") ?: return emptyList()
        val installed = mutableListOf<String>()
        for (name in GUESTS) {
            val bytes = context.assets.open("session/$name").use(InputStream::readBytes)
            val target = caseFind(system32, name) ?: File(system32, name)
            if (target.isFile && target.length() == bytes.size.toLong() && sha256(target) == sha256(bytes)) continue
            copyAtomically(bytes.inputStream(), target)
            installed += name
        }
        return installed
    }

    private fun copyTree(from: File, to: File) {
        val source = from.toPath()
        Files.walkFileTree(
            source,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isSymbolicLink) return FileVisitResult.SKIP_SUBTREE
                    Files.createDirectories(to.toPath().resolve(source.relativize(dir).toString()))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) {
                        Files.copy(
                            file,
                            to.toPath().resolve(source.relativize(file).toString()),
                            StandardCopyOption.REPLACE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS,
                        )
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun copyAtomically(input: InputStream, target: File) {
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, ".${target.name}.deskbox-new")
        input.use { source ->
            FileOutputStream(temporary).use { output ->
                source.copyTo(output, BUFFER_BYTES)
                output.fd.sync()
            }
        }
        Files.move(
            temporary.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private fun sameBytes(a: File, b: File): Boolean =
        b.isFile && a.length() == b.length() && sha256(a) == sha256(b)

    private fun sha256(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun readMarker(marker: File): JSONObject? = runCatching {
        JSONObject(AtomicFile(marker).readFully().toString(Charsets.UTF_8))
    }.getOrNull()

    private fun writeMarker(marker: File, json: JSONObject) {
        marker.parentFile?.mkdirs()
        val atomic = AtomicFile(marker)
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString(2).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }

    companion object {
        private const val MARKER_SCHEMA = 1
        private const val LINKS_SCHEMA = 1
        private const val BUFFER_BYTES = 1 shl 16
        val GUESTS = listOf("pntshell.exe", "pntui.dll")

        // pntsetup's list of folders a new root has (setup/main.cpp).
        private val EMPTY_DIRECTORIES = listOf(
            "Users/user/AppData/Local/Temp", "Users/user/AppData/Roaming", "Users/user/Desktop",
            "Users/user/Documents", "Users/user/Downloads", "Users/Public/Desktop",
            "ProgramData/Microsoft/Windows/AppRepository", "ProgramData/Microsoft/Windows/Start Menu/Programs",
            "Program Files", "Windows/Temp", "Windows/INF", "Windows/Installer", "Windows/SystemTemp",
            "Windows/System32/LogFiles", "Windows/System32/winevt/Logs",
        )

        internal fun versionOf(name: String): List<Long> {
            val start = name.indexOf("_6.0.")
            if (start < 0) return emptyList()
            return name.substring(start + 1)
                .takeWhile { it.isDigit() || it == '.' }
                .split('.')
                .mapNotNull(String::toLongOrNull)
        }

        internal fun compareVersions(a: List<Long>, b: List<Long>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val difference = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
                if (difference != 0) return difference
            }
            return 0
        }

        internal fun caseFind(parent: File, name: String): File? =
            parent.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) }

        internal fun caseFindPath(parent: File, path: String): File? =
            path.split('/').fold(parent as File?) { at, part -> at?.let { caseFind(it, part) } }
    }
}

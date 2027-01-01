package io.deskboxnt.provisioning.transfer

import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

class OperationControl {
    enum class Request { NONE, PAUSE, CANCEL, TIMEOUT }

    private val request = AtomicReference(Request.NONE)

    fun pause() = request.set(Request.PAUSE)
    fun cancel() = request.set(Request.CANCEL)
    fun timeout() = request.set(Request.TIMEOUT)
    fun reset() = request.set(Request.NONE)
    fun current(): Request = request.get()

    fun throwIfStopped() {
        val current = request.get()
        if (current != Request.NONE) throw OperationStopped(current)
    }
}

class OperationStopped(val request: OperationControl.Request) : Exception() {
    val paused: Boolean get() = request == OperationControl.Request.PAUSE
}

data class DownloadValidators(
    val strongEtag: String?,
    val lastModified: String?,
)

class RangeDownloader(
    private val allowedHosts: Set<String> = setOf("dl.delivery.mp.microsoft.com"),
) {
    data class ResumeState(
        val durableBytes: Long,
        val strongEtag: String?,
        val lastModified: String?,
    )

    fun download(
        spec: ArtifactSpec,
        destination: File,
        resume: ResumeState,
        control: OperationControl,
        onValidators: (DownloadValidators) -> Unit,
        onCheckpoint: (Long) -> Unit,
        onProgress: (Long, Long) -> Unit,
        isNetworkAllowed: () -> Boolean = { true },
    ) {
        destination.parentFile?.mkdirs()
        RandomAccessFile(destination, "rw").use { output ->
            reconcileLocalFile(output, resume.durableBytes)
            var offset = resume.durableBytes
            if (offset == spec.exactBytes) {
                onProgress(offset, spec.exactBytes)
                return
            }

            val connection = openFollowingRedirects(spec.url, offset, resume)
            try {
                val status = connection.responseCode
                val contentEncoding = connection.contentEncoding
                if (!contentEncoding.isNullOrBlank() && !contentEncoding.equals("identity", true)) {
                    throw ProvisioningException(
                        FailureCode.UNEXPECTED_ENCODING,
                        "The server encoded the ranged response as $contentEncoding.",
                    )
                }

                when (status) {
                    HttpURLConnection.HTTP_OK -> {
                        if (offset != 0L) {
                            throw ProvisioningException(
                                FailureCode.REMOTE_CHANGED,
                                "The server ignored the saved range. Restart is required.",
                            )
                        }
                        requireExactLength(connection.contentLengthLong, spec.exactBytes)
                    }
                    HttpURLConnection.HTTP_PARTIAL -> validatePartialResponse(connection, offset, spec.exactBytes)
                    416 -> {
                        val total = parseUnsatisfiedTotal(connection.getHeaderField("Content-Range"))
                        if (offset == spec.exactBytes && total == spec.exactBytes) return
                        throw ProvisioningException(
                            FailureCode.REMOTE_SIZE_MISMATCH,
                            "The server rejected the saved range.",
                        )
                    }
                    else -> throw ProvisioningException(
                        FailureCode.REMOTE_UNAVAILABLE,
                        "Microsoft's server returned HTTP $status.",
                    )
                }

                val etag = connection.getHeaderField("ETag")?.takeIf { !it.startsWith("W/") }
                val lastModified = connection.getHeaderField("Last-Modified")
                if (resume.strongEtag != null && etag != null && resume.strongEtag != etag) {
                    throw ProvisioningException(FailureCode.REMOTE_CHANGED, "The remote ETag changed.")
                }
                if (resume.strongEtag == null && resume.lastModified != null &&
                    lastModified != null && resume.lastModified != lastModified
                ) {
                    throw ProvisioningException(FailureCode.REMOTE_CHANGED, "The remote image changed.")
                }
                onValidators(DownloadValidators(etag, lastModified))

                output.seek(offset)
                var checkpointBytes = offset
                var checkpointTime = System.nanoTime()
                val buffer = ByteArray(256 * 1024)
                connection.inputStream.buffered(buffer.size).use { input ->
                    while (offset < spec.exactBytes) {
                        control.throwIfStopped()
                        if (!isNetworkAllowed()) {
                            throw ProvisioningException(
                                FailureCode.METERED_NETWORK,
                                "The network became metered. Resume on Wi-Fi or allow metered data.",
                            )
                        }
                        val maximum = minOf(buffer.size.toLong(), spec.exactBytes - offset).toInt()
                        val read = input.read(buffer, 0, maximum)
                        if (read < 0) {
                            throw ProvisioningException(
                                FailureCode.REMOTE_TRUNCATED,
                                "The download ended at $offset of ${spec.exactBytes} bytes.",
                            )
                        }
                        output.write(buffer, 0, read)
                        offset += read
                        onProgress(offset, spec.exactBytes)

                        val now = System.nanoTime()
                        if (offset - checkpointBytes >= CHECKPOINT_BYTES ||
                            now - checkpointTime >= CHECKPOINT_NANOS
                        ) {
                            output.fd.sync()
                            onCheckpoint(offset)
                            checkpointBytes = offset
                            checkpointTime = now
                        }
                    }
                    if (input.read() != -1) {
                        throw ProvisioningException(
                            FailureCode.REMOTE_OVERRUN,
                            "The server sent more than ${spec.exactBytes} bytes.",
                        )
                    }
                }
                output.fd.sync()
                onCheckpoint(offset)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun reconcileLocalFile(output: RandomAccessFile, durableBytes: Long) {
        val length = output.length()
        if (length < durableBytes) {
            throw ProvisioningException(
                FailureCode.INTERNAL,
                "The partial image is shorter than its durable checkpoint.",
            )
        }
        if (length > durableBytes) output.setLength(durableBytes)
    }

    private fun openFollowingRedirects(
        initialUrl: String,
        offset: Long,
        resume: ResumeState,
    ): HttpURLConnection {
        var url = URL(initialUrl)
        repeat(6) { redirectCount ->
            validateUrl(url)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "DeskBoxNT/0.2 Android")
                setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) {
                    setRequestProperty("Range", "bytes=$offset-")
                    val validator = resume.strongEtag ?: resume.lastModified
                    if (validator != null) setRequestProperty("If-Range", validator)
                }
            }
            val status = connection.responseCode
            if (status !in 300..399) return connection
            if (redirectCount == 5) {
                connection.disconnect()
                throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Too many redirects")
            }
            val location = connection.getHeaderField("Location")
                ?: throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Redirect without Location")
            val next = URI(url.toString()).resolve(location).toURL()
            connection.disconnect()
            url = next
        }
        throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Could not open the image URL")
    }

    private fun validateUrl(url: URL) {
        if (url.host.lowercase() !in allowedHosts) {
            throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Redirected to an unapproved host")
        }
        if (url.protocol != "https" && url.protocol != "http") {
            throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Unsupported URL protocol")
        }
    }

    private fun requireExactLength(actual: Long, expected: Long) {
        if (actual != expected) {
            throw ProvisioningException(
                FailureCode.REMOTE_SIZE_MISMATCH,
                "Expected $expected bytes but the server announced $actual.",
            )
        }
    }

    private fun validatePartialResponse(connection: HttpURLConnection, offset: Long, expected: Long) {
        val value = connection.getHeaderField("Content-Range")
            ?: throw ProvisioningException(FailureCode.INVALID_RANGE, "Missing Content-Range")
        val match = CONTENT_RANGE.matchEntire(value.trim())
            ?: throw ProvisioningException(FailureCode.INVALID_RANGE, "Malformed Content-Range")
        val start = match.groupValues[1].toLong()
        val end = match.groupValues[2].toLong()
        val total = match.groupValues[3].toLong()
        if (start != offset || end < start || total != expected || end >= total) {
            throw ProvisioningException(FailureCode.INVALID_RANGE, "Unexpected Content-Range: $value")
        }
        requireExactLength(connection.contentLengthLong, end - start + 1)
    }

    private fun parseUnsatisfiedTotal(value: String?): Long? {
        val match = value?.trim()?.let { UNSATISFIED_RANGE.matchEntire(it) } ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    companion object {
        private const val CHECKPOINT_BYTES = 16L * 1024L * 1024L
        private const val CHECKPOINT_NANOS = 5_000_000_000L
        private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
        private val UNSATISFIED_RANGE = Regex("bytes \\*/(\\d+)")
    }
}

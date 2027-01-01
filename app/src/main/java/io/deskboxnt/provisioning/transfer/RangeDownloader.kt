package io.deskboxnt.provisioning.transfer

import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

class OperationControl {
    enum class Request { NONE, PAUSE, CANCEL, TIMEOUT }

    private val request = AtomicReference(Request.NONE)

    fun pause() = request.set(Request.PAUSE)
    fun pauseIfNone() = request.compareAndSet(Request.NONE, Request.PAUSE)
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
                var lastDataTime = checkpointTime
                val buffer = ByteArray(256 * 1024)
                connection.inputStream.use { input ->
                    while (offset < spec.exactBytes) {
                        control.throwIfStopped()
                        if (!isNetworkAllowed()) {
                            throw ProvisioningException(
                                FailureCode.METERED_NETWORK,
                                "The network became metered. Resume on Wi-Fi or allow metered data.",
                            )
                        }
                        val maximum = minOf(buffer.size.toLong(), spec.exactBytes - offset).toInt()
                        val read: Int
                        try {
                            read = input.read(buffer, 0, maximum)
                        } catch (_: SocketTimeoutException) {
                            control.throwIfStopped()
                            if (System.nanoTime() - lastDataTime >= NO_DATA_TIMEOUT_NANOS) {
                                throw ProvisioningException(
                                    FailureCode.REMOTE_UNAVAILABLE,
                                    "No image data arrived for 30 minutes.",
                                )
                            }
                            continue
                        }
                        if (read < 0) {
                            throw ProvisioningException(
                                FailureCode.REMOTE_TRUNCATED,
                                "The download ended at $offset of ${spec.exactBytes} bytes.",
                            )
                        }
                        if (read == 0) {
                            if (System.nanoTime() - lastDataTime >= NO_DATA_TIMEOUT_NANOS) {
                                throw ProvisioningException(
                                    FailureCode.REMOTE_UNAVAILABLE,
                                    "No image data arrived for 30 minutes.",
                                )
                            }
                            continue
                        }
                        lastDataTime = System.nanoTime()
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
                    val extra = try {
                        input.read()
                    } catch (_: SocketTimeoutException) {
                        control.throwIfStopped()
                        -1
                    }
                    if (extra != -1) {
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
                readTimeout = 5_000
                setRequestProperty("User-Agent", "DeskBoxNT/0.3 Android")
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
            val next = try {
                val location = connection.getHeaderField("Location")
                    ?: throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Redirect without Location")
                URI(url.toString()).resolve(location).toURL()
            } finally {
                connection.disconnect()
            }
            if (url.protocol.equals("https", ignoreCase = true) &&
                !next.protocol.equals("https", ignoreCase = true)
            ) {
                throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "HTTPS redirect downgraded to cleartext HTTP")
            }
            url = next
        }
        throw ProvisioningException(FailureCode.REMOTE_UNAVAILABLE, "Could not open the image URL")
    }

    private fun validateUrl(url: URL) {
        if (url.host.lowercase(Locale.ROOT) !in allowedHosts) {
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
        val start = match.groupValues[1].toLongOrNull()
        val end = match.groupValues[2].toLongOrNull()
        val total = match.groupValues[3].toLongOrNull()
        if (start == null || end == null || total == null) {
            throw ProvisioningException(FailureCode.INVALID_RANGE, "Content-Range integer overflow")
        }
        if (start != offset || end < start || total != expected || end >= total) {
            throw ProvisioningException(FailureCode.INVALID_RANGE, "Unexpected Content-Range: $value")
        }
        requireExactLength(connection.contentLengthLong, end - start + 1)
    }

    companion object {
        private const val CHECKPOINT_BYTES = 16L * 1024L * 1024L
        private const val CHECKPOINT_NANOS = 5_000_000_000L
        private const val NO_DATA_TIMEOUT_NANOS = 30L * 60L * 1_000_000_000L
        private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
    }
}

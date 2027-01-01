package io.deskboxnt.provisioning.transfer

import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

class RangeDownloaderTest {
    private val data = ByteArray(4096) { (it % 251).toByte() }

    @Test
    fun downloadsExactInitialResponse() = withServer({ _ ->
        response(
            status = "200 OK",
            headers = mapOf("ETag" to "\"test-v1\""),
            body = data,
        )
    }) { server ->
        val file = temporaryFile()
        try {
            var durable = 0L
            downloader().download(
                spec = spec(server),
                destination = file,
                resume = RangeDownloader.ResumeState(0, null, null),
                control = OperationControl(),
                onValidators = {},
                onCheckpoint = { durable = it },
                onProgress = { _, _ -> },
            )
            assertEquals(data.size.toLong(), durable)
            assertArrayEquals(data, Files.readAllBytes(file.toPath()))
        } finally {
            file.delete()
        }
    }

    @Test
    fun resumesOnlyFromMatchingContentRange() {
        val offset = 701
        withServer({ request ->
            assertEquals("bytes=$offset-", request.headers["range"])
            assertEquals("\"test-v1\"", request.headers["if-range"])
            val remaining = data.copyOfRange(offset, data.size)
            response(
                status = "206 Partial Content",
                headers = mapOf(
                    "ETag" to "\"test-v1\"",
                    "Content-Range" to "bytes $offset-${data.lastIndex}/${data.size}",
                ),
                body = remaining,
            )
        }) { server ->
            val file = temporaryFile().apply { writeBytes(data.copyOfRange(0, offset)) }
            try {
                downloader().download(
                    spec = spec(server),
                    destination = file,
                    resume = RangeDownloader.ResumeState(offset.toLong(), "\"test-v1\"", null),
                    control = OperationControl(),
                    onValidators = {},
                    onCheckpoint = {},
                    onProgress = { _, _ -> },
                )
                assertArrayEquals(data, file.readBytes())
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun rejectsWrongContentRangeStart() {
        val offset = 512
        withServer({ _ ->
            response(
                status = "206 Partial Content",
                headers = mapOf("Content-Range" to "bytes 0-${data.lastIndex}/${data.size}"),
                body = data,
            )
        }) { server ->
            val file = temporaryFile().apply { writeBytes(data.copyOfRange(0, offset)) }
            try {
                val error = assertThrows(ProvisioningException::class.java) {
                    downloader().download(
                        spec(server), file,
                        RangeDownloader.ResumeState(offset.toLong(), null, null),
                        OperationControl(), {}, {}, { _, _ -> },
                    )
                }
                assertEquals(FailureCode.INVALID_RANGE, error.code)
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun rejectsContentRangeIntegerOverflow() {
        val offset = 1
        withServer({ _ ->
            response(
                status = "206 Partial Content",
                headers = mapOf(
                    "Content-Range" to "bytes 999999999999999999999-${data.lastIndex}/${data.size}",
                ),
                body = data.copyOfRange(offset, data.size),
            )
        }) { server ->
            val file = temporaryFile().apply { writeBytes(data.copyOfRange(0, offset)) }
            try {
                val error = assertThrows(ProvisioningException::class.java) {
                    downloader().download(
                        spec(server), file,
                        RangeDownloader.ResumeState(offset.toLong(), null, null),
                        OperationControl(), {}, {}, { _, _ -> },
                    )
                }
                assertEquals(FailureCode.INVALID_RANGE, error.code)
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun rejectsEncodedRangeBytes() = withServer({ _ ->
        response(
            status = "200 OK",
            headers = mapOf("Content-Encoding" to "gzip"),
            body = data,
        )
    }) { server ->
        val file = temporaryFile()
        try {
            val error = assertThrows(ProvisioningException::class.java) {
                downloader().download(
                    spec(server), file,
                    RangeDownloader.ResumeState(0, null, null),
                    OperationControl(), {}, {}, { _, _ -> },
                )
            }
            assertEquals(FailureCode.UNEXPECTED_ENCODING, error.code)
        } finally {
            file.delete()
        }
    }

    @Test
    fun refusesServerThatIgnoresResumeRange() {
        val offset = 512
        withServer({ _ -> response("200 OK", emptyMap(), data) }) { server ->
            val file = temporaryFile().apply { writeBytes(data.copyOfRange(0, offset)) }
            try {
                val error = assertThrows(ProvisioningException::class.java) {
                    downloader().download(
                        spec = spec(server),
                        destination = file,
                        resume = RangeDownloader.ResumeState(offset.toLong(), null, null),
                        control = OperationControl(),
                        onValidators = {},
                        onCheckpoint = {},
                        onProgress = { _, _ -> },
                    )
                }
                assertEquals(FailureCode.REMOTE_CHANGED, error.code)
            } finally {
                file.delete()
            }
        }
    }

    private fun <T> withServer(
        responder: (Request) -> ByteArray,
        block: (TestServer) -> T,
    ): T {
        TestServer(responder).use { server -> return block(server) }
    }

    private fun response(status: String, headers: Map<String, String>, body: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        output.write("HTTP/1.1 $status\r\n".toByteArray())
        output.write("Content-Length: ${body.size}\r\n".toByteArray())
        headers.forEach { (name, value) -> output.write("$name: $value\r\n".toByteArray()) }
        output.write("Connection: close\r\n\r\n".toByteArray())
        output.write(body)
        return output.toByteArray()
    }

    private fun downloader() = RangeDownloader(setOf("127.0.0.1"))

    private fun spec(server: TestServer) = ArtifactSpec(
        id = "test",
        displayName = "Test",
        version = "test",
        build = "test",
        architecture = "arm64",
        language = "en-US",
        edition = "Professional",
        url = "http://127.0.0.1:${server.port}/image",
        exactBytes = data.size.toLong(),
        expectedExtractedBytes = data.size.toLong() * 2,
        sha256 = "00".repeat(32),
        cleartextTransportProtectedByPinnedHash = true,
    )

    private fun temporaryFile(): File = File.createTempFile("deskboxnt-range", ".part")

    private data class Request(val requestLine: String, val headers: Map<String, String>)

    private class TestServer(responder: (Request) -> ByteArray) : AutoCloseable {
        private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        private val thread = Thread {
            socket.accept().use { client ->
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val requestLine = reader.readLine()
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) {
                        headers[line.substring(0, separator).lowercase()] = line.substring(separator + 1).trim()
                    }
                }
                client.getOutputStream().use { it.write(responder(Request(requestLine, headers))) }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            socket.close()
            thread.join(2_000)
        }
    }
}

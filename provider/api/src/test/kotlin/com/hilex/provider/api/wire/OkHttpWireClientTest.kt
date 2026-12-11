package com.hilex.provider.api.wire

import com.hilex.provider.api.BodyWriteReceipt
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Real-socket tests of the OkHttp transport against a localhost
 * [HttpServer] (JDK facility — no test-network dependency). No external
 * network is touched.
 */
class OkHttpWireClientTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private var requestMethod: String? = null
    private var requestContentType: String? = null
    private var diagnosticHeaders: Map<String, String?> = emptyMap()
    private var handler: suspend (path: String, body: ByteArray) -> Pair<Int, String> = { path, _ ->
        200 to "hello $path"
    }

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(
            "/",
        ) { exchange ->
            requestMethod = exchange.requestMethod
            requestContentType = exchange.requestHeaders.getFirst("Content-Type")
            diagnosticHeaders =
                listOf("X-Client-Version", "X-Device-ID", "X-Client-Request-ID", "User-Agent")
                    .associateWith { exchange.requestHeaders.getFirst(it) }
            val body = exchange.requestBody.readBytes()
            val (status, payload) =
                runBlocking { handler(exchange.requestURI.path, body) }
            val bytes = payload.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.responseHeaders.add("X-Test", "1")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    @Test fun patchSendsJsonBodyWithoutChangingMethod() =
        runBlocking {
            val payload = "{\"display_name\":\"Example\"}".toByteArray()
            handler = { _, body ->
                assertArrayEquals(payload, body)
                200 to "{}"
            }
            val request =
                WireRequest("PATCH", "$base/account/profile", mapOf("Content-Type" to "application/json"), payload)
            val receipt = BodyWriteReceipt(request)
            val response = kotlinx.coroutines.withContext(receipt) { OkHttpWireClient().open(request) }
            assertTrue(receipt.written)
            response.body.close()
            assertEquals("PATCH", requestMethod)
            assertEquals("application/json", requestContentType)
        }

    @Test fun sendsDiagnosticsOnTheActualWire() =
        runBlocking {
            val response = OkHttpWireClient().open(WireRequest("GET", "$base/diagnostics", emptyMap(), null))
            response.body.close()
            assertTrue(diagnosticHeaders.values.all { !it.isNullOrBlank() })
            assertEquals(diagnosticHeaders["X-Client-Version"], diagnosticHeaders["User-Agent"])
        }

    @Test fun serverDirectedReadRecoveryDoesNotResubmitAnActionBody() =
        runBlocking {
            val reads =
                java.util.concurrent.atomic
                    .AtomicInteger()
            server.createContext("/read-retry") { exchange ->
                assertEquals("GET", exchange.requestMethod)
                val first = reads.incrementAndGet() == 1
                if (first) exchange.responseHeaders.add("Retry-After", "0")
                exchange.sendResponseHeaders(if (first) 503 else 200, -1)
                exchange.close()
            }
            val response = OkHttpWireClient().open(WireRequest("GET", "$base/read-retry", emptyMap(), null))
            response.body.close()
            assertEquals(200, response.status)
            assertEquals(2, reads.get())
        }

    @Test fun lostPostResponseIsNotReplayed() =
        runBlocking {
            val accepted =
                java.util.concurrent.atomic
                    .AtomicInteger()
            server.createContext("/lost") { exchange ->
                exchange.requestBody.readBytes()
                accepted.incrementAndGet()
                exchange.close()
            }
            val request = WireRequest("POST", "$base/lost", emptyMap(), "action".toByteArray())
            val receipt = BodyWriteReceipt(request)
            assertThrows(IOException::class.java) {
                runBlocking(receipt) { OkHttpWireClient().open(request) }
            }
            assertTrue(receipt.written)
            assertEquals(1, accepted.get())
        }

    @Test fun post503RetryAfterZeroIsReturnedWithoutImplicitFollowup() =
        runBlocking {
            val accepted =
                java.util.concurrent.atomic
                    .AtomicInteger()
            server.createContext("/busy") { exchange ->
                exchange.requestBody.readBytes()
                accepted.incrementAndGet()
                exchange.responseHeaders.add("Retry-After", "0")
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
            }
            val request = WireRequest("POST", "$base/busy", emptyMap(), "action".toByteArray())
            val response = OkHttpWireClient().open(request)
            response.body.close()
            assertEquals(503, response.status)
            assertEquals(1, accepted.get())
        }

    @Test fun postRedirectDoesNotResendOrChangeTheRequestMethod() =
        runBlocking {
            val reached =
                java.util.concurrent.atomic
                    .AtomicInteger()
            server.createContext("/redirect") { exchange ->
                exchange.requestBody.readBytes()
                exchange.responseHeaders.add("Location", "$base/target")
                exchange.sendResponseHeaders(307, -1)
                exchange.close()
            }
            server.createContext("/target") { exchange ->
                reached.incrementAndGet()
                exchange.close()
            }
            val request = WireRequest("POST", "$base/redirect", emptyMap(), "action".toByteArray())
            val response = OkHttpWireClient().open(request)
            response.body.close()
            assertEquals(307, response.status)
            assertEquals(0, reached.get())
        }

    @Test fun explicitMultipartContentTypeIsPreservedOnTheWire() =
        runBlocking {
            val response =
                OkHttpWireClient().open(
                    WireRequest(
                        "POST",
                        "$base/upload",
                        mapOf("Content-Type" to "multipart/form-data; boundary=test"),
                        "--test--\r\n".toByteArray(),
                    ),
                )
            response.body.close()
            assertEquals("multipart/form-data; boundary=test", requestContentType)
        }

    @Test
    fun getReturnsStatusHeadersAndBody() =
        runBlocking {
            val client = OkHttpWireClient()
            val response = client.open(WireRequest("GET", "$base/ping", emptyMap(), null))
            assertEquals(200, response.status)
            val testName =
                response.headers.keys.firstOrNull { it.equals("x-test", ignoreCase = true) }
            assertEquals("x-test", testName?.lowercase())
            assertEquals(listOf("1"), response.headers[testName])
            assertArrayEquals("hello /ping".toByteArray(), response.body.bytes())
            response.body.close()
        }

    @Test
    fun postForwardsBodyAndEchoes() =
        runBlocking {
            handler = { _, body -> 200 to String(body) }
            val client = OkHttpWireClient()
            val response =
                client.open(
                    WireRequest(
                        "POST",
                        "$base/echo",
                        mapOf("X-Req" to "y"),
                        "payload".toByteArray(),
                    ),
                )
            assertEquals(200, response.status)
            assertArrayEquals("payload".toByteArray(), response.body.bytes())
            response.body.close()
        }

    @Test
    fun explicitHttpTransmitsConfiguredCredentialAndBody() =
        runBlocking {
            var seen = ""
            server.createContext("/credential") { exchange ->
                val incomingBody = String(exchange.requestBody.readBytes())
                seen = exchange.requestHeaders.getFirst("Authorization") + ":" + incomingBody
                val bytes = "accepted".toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            val response =
                OkHttpWireClient().open(
                    WireRequest(
                        "POST",
                        "$base/credential",
                        mapOf("Authorization" to "Bearer test-only"),
                        "body".toByteArray(),
                    ),
                )
            try {
                assertEquals("accepted", String(response.body.bytes()))
            } finally {
                response.body.close()
            }
            assertEquals("Bearer test-only:body", seen)
        }

    @Test
    fun httpsHandshakeFailureNeverBecomesAPlaintextRetry() =
        runBlocking {
            val requests =
                java.util.concurrent.atomic
                    .AtomicInteger()
            handler = { _, _ ->
                requests.incrementAndGet()
                200 to "not TLS"
            }
            val client = OkHttpWireClient(connectTimeoutMillis = 1_000L, readTimeoutMillis = 1_000L)
            assertThrows(IOException::class.java) {
                runBlocking {
                    client.open(WireRequest("GET", base.replace("http:", "https:") + "/tls", emptyMap(), null))
                }
            }
            assertEquals(0, requests.get())
        }

    @Test
    fun streamingChunkingDeliversAllBytes() =
        runBlocking {
            handler = { _, _ -> 200 to "a".repeat(100_000) }
            val client = OkHttpWireClient()
            val response = client.open(WireRequest("GET", "$base/big", emptyMap(), null))
            val seen = ArrayList<ByteArray>()
            var total = 0
            response.body.forEachChunk { chunk ->
                seen += chunk
                total += chunk.size
                true
            }
            assertEquals(100_000, total)
            assertTrue(seen.size > 1)
            val all = ByteArray(total)
            var offset = 0
            seen.forEach { chunk ->
                chunk.copyInto(all, offset)
                offset += chunk.size
            }
            assertArrayEquals("a".repeat(100_000).toByteArray(), all)
            response.body.close()
        }

    @Test
    fun non2xxStatusIsPassedThrough() =
        runBlocking {
            handler = { _, _ -> 404 to "nope" }
            val client = OkHttpWireClient()
            val response = client.open(WireRequest("GET", "$base/missing", emptyMap(), null))
            assertEquals(404, response.status)
            response.body.close()
        }

    @Test
    fun oversizedBodyFailsTheCap() =
        runBlocking {
            handler = { _, _ -> 200 to "x".repeat(1_024) }
            val client = OkHttpWireClient(maxBodyBytes = 64)
            val response = client.open(WireRequest("GET", "$base/huge", emptyMap(), null))
            assertThrows(IOException::class.java) {
                runBlocking { response.body.bytes() }
            }
            response.body.close()
        }

    @Test
    fun saturatedLoopbackListenerTimesOutBeforePostBodyIsWritten() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            val endpoint = InetSocketAddress(listener.inetAddress, listener.localPort)
            val fillers = mutableListOf<Socket>()
            try {
                assertTrue("loopback listener queue did not fill", fillListenerQueue(endpoint, fillers))
                val request = WireRequest("POST", "http://127.0.0.1:${listener.localPort}/", emptyMap(), byteArrayOf(1))
                val receipt = BodyWriteReceipt(request)
                val client = OkHttpWireClient(connectTimeoutMillis = 300, readTimeoutMillis = 5_000)
                val start = System.nanoTime()
                assertThrows(SocketTimeoutException::class.java) {
                    runBlocking(receipt) { client.open(request).body.close() }
                }
                val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                assertTrue("elapsed=$elapsed ms", elapsed in 250..4_999)
                assertFalse(receipt.written)
            } finally {
                fillers.forEach { it.close() }
            }
        }
    }

    private fun fillListenerQueue(
        endpoint: InetSocketAddress,
        fillers: MutableList<Socket>,
    ): Boolean {
        // The effective backlog varies by kernel. Keep only this listener's queue full.
        repeat(8) {
            val socket = Socket()
            fillers.add(socket)
            try {
                socket.connect(endpoint, 250)
            } catch (_: SocketTimeoutException) {
                return true
            }
        }
        return false
    }

    @Test
    fun connectionRefusedThrowsIo() {
        runBlocking {
            val client = OkHttpWireClient(connectTimeoutMillis = 2_000L)
            assertThrows(IOException::class.java) {
                runBlocking {
                    client.open(WireRequest("GET", "http://127.0.0.1:1", emptyMap(), null))
                }
            }
        }
    }
}

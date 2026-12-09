package com.hilex.app.update

import com.hilex.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AppUpdateServiceTest {
    @Test fun semanticVersionPrecedenceDoesNotUseVersionCodeOrLexicographicOrder() {
        val versions = listOf("0.0.9", "0.0.10-alpha.2", "0.0.10-alpha.10", "0.0.10-beta", "0.0.10", "0.0.11")
        versions.zipWithNext().forEach { (left, right) -> assertTrue(AppVersion.parse(left) < AppVersion.parse(right)) }
        assertEquals(0, AppVersion.parse("0.0.11+one").compareTo(AppVersion.parse("0.0.11+two")))
        listOf("v0.0.11", "0.11", "0.0.01", "0.0.11-01", "0.0.11-a..b", "0.0.11+").forEach {
            assertThrows(IllegalArgumentException::class.java) { AppVersion.parse(it) }
        }
    }

    @Test fun offersNewerNameWithSameCodeAndMatchesChannelAndAbi() =
        runBlocking {
            val calls = mutableListOf<URI>()
            val response =
                Reply(
                    body = manifest(row("0.1.1", "com.hilex.agent"), row("0.1.2"), row("0.1.3", abi = "x86_64")),
                )
            val result =
                service {
                    calls += it
                    response
                }.check() as UpdateCheck.Available
            assertEquals("0.1.2", result.release.versionName)
            assertEquals(
                "https://github.com/${BuildConfig.PUBLIC_GITHUB_REPOSITORY}/releases/tag/v0.1.2",
                result.release.releaseNotesUrl,
            )
            assertEquals(1, calls.size)
            assertEquals("$MODELSCOPE_PROJECT/resolve/master/releases/update-manifest.json", calls.single().toString())
            assertTrue(response.closed)
        }

    @Test fun equalOlderAndUnmatchedReleasesAreNotUpdates() =
        runBlocking {
            val same = service { Reply(body = manifest(row("0.1.0"))) }
            assertEquals(UpdateCheck.Current, same.check())
            assertEquals("0.1.0", same.latestCompatible()?.versionName)
            assertEquals(UpdateCheck.Current, service { Reply(body = manifest(row("0.1.0-alpha"))) }.check())
            assertEquals(
                UpdateCheck.NoCompatibleRelease,
                service { Reply(body = manifest(row("0.1.1", abi = "x86_64"))) }.check(),
            )
        }

    @Test fun rejectsUntrustedDownloadDestinationsAndAmbiguousArtifacts() {
        val prefix = "$MODELSCOPE_PROJECT/resolve/master/releases/v0.1.1/"
        val invalid =
            listOf(
                "https://github.com/dollarser/helix-agent/releases/download/v0.1.1/a.apk",
                "https://github.com/dollarser/hilex-agent/releases/download/v0.1.1/a.apk",
                "http://modelscope.cn/datasets/dollars/Helix/resolve/master/a.apk",
                "https://modelscope.cn.evil.test/a.apk",
                "https://evil.test@modelscope.cn/datasets/dollars/Helix/resolve/master/a.apk",
                "$prefix../a.apk",
                "$prefix%2e%2e/a.apk",
                "${prefix}a.apk?redirect=evil",
                "${prefix}a.apk#anything",
                "${prefix}a.html",
                "https://modelscope.cn/datasets/other/Helix/resolve/master/a.apk",
            )
        invalid.forEach { assertFalse(it, UpdateManifest.isDownloadUrl(it, "0.1.1")) }
        assertTrue(UpdateManifest.isDownloadUrl("${prefix}helix-advanced-arm64.apk", "0.1.1"))
        assertTrue(UpdateManifest.isDownloadUrl("${prefix}hilex-pro-arm64.apk", "0.1.1"))
        assertThrows(IllegalArgumentException::class.java) { UpdateManifest.parse(manifest(row(), row())) }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifest.parse(manifest(row()).replace("\"schemaVersion\":1", "\"schemaVersion\":2"))
        }
    }

    @Test fun bothOfficialIdentitiesSelectTheirOwnArtifactAndLabel() {
        val releases =
            UpdateManifest.parse(
                manifest(row(pkg = "com.hilex.agent"), row(pkg = "com.hilex.agent.pro")),
            )
        for ((pkg, label) in listOf("com.hilex.agent" to "Standard", "com.hilex.agent.pro" to "Pro")) {
            val selected = UpdateManifest.newestCompatible(releases, pkg, releases.first().abis)
            assertEquals(pkg, selected?.packageName)
            assertEquals(label, selected?.channel?.label)
        }
    }

    @Test fun rejectsPreviewAndUnknownIdentitiesEvenAlongsideOfficialRows() =
        runBlocking {
            for (pkg in listOf(
                "com.helix.agent",
                "com.helix.agent.developer",
                "com.hilex.agent.developer",
                "com.hilex.agent.extra",
            )) {
                failure(
                    UpdateFailure.INVALID_MANIFEST,
                ) { service { Reply(body = manifest(row(), row(pkg = pkg))) }.latestCompatible() }
            }
        }

    @Test fun redirectsRemainHttpsModelScopeAndAreBounded() =
        runBlocking {
            val calls = mutableListOf<URI>()
            val result =
                service { url ->
                    calls += url
                    if (calls.size == 1) {
                        Reply(302, location = "https://cdn.modelscope.cn/manifest")
                    } else {
                        Reply(body = manifest(row()))
                    }
                }.check()
            assertEquals(UpdateCheck.Current, result)
            assertEquals(2, calls.size)
            val untrusted =
                listOf(
                    "http://modelscope.cn/file",
                    "https://evil.test/file",
                    "https://modelscope.cn.evil.test/file",
                )
            untrusted.forEach { target ->
                var count = 0
                failure(UpdateFailure.INVALID_MANIFEST) {
                    service {
                        count++
                        Reply(302, location = target)
                    }.check()
                }
                assertEquals(1, count)
            }
            var count = 0
            failure(UpdateFailure.INVALID_MANIFEST) {
                service {
                    count++
                    Reply(302, location = UPDATE_MANIFEST_URL)
                }.check()
            }
            assertEquals(5, count)
        }

    @Test fun failuresRemainVisibleAndNoDownloadIsTriggered() =
        runBlocking {
            failure(UpdateFailure.NOT_PUBLISHED) { service { Reply(404) }.check() }
            failure(UpdateFailure.NETWORK) { service { throw IOException("offline") }.check() }
            failure(UpdateFailure.NETWORK) { service { Reply(503) }.check() }
            val invalidBodies =
                listOf(
                    "<html>Login</html>",
                    "{}",
                    "{\"schemaVersion\":1,\"releases\":[]}",
                    "x".repeat(65537),
                    manifest(row()).replace("v0.1.0/helix.apk", "v0.0.15/helix.apk"),
                    manifest(row()).replace("v0.1.0/helix.apk", "v0.1.0/../helix.apk"),
                    manifest(row()).replace("\"versionCode\":1", "\"versionCode\":\"1\""),
                )
            invalidBodies.forEach { body ->
                failure(UpdateFailure.INVALID_MANIFEST) { service { Reply(body = body) }.check() }
            }
            failure(UpdateFailure.UNSUPPORTED_VERSION) {
                val invalid =
                    AppUpdateService(
                        "unknown",
                        "com.hilex.agent",
                        listOf("arm64-v8a"),
                        Call.Factory {
                            error("must not request")
                        },
                    )
                invalid.check()
            }
        }

    @Test fun cancellationIsNotReportedAsNetworkFailure() {
        assertThrows(CancellationException::class.java) {
            runBlocking { service { throw CancellationException("dismissed") }.check() }
        }
    }

    @Test fun cancellingBlockedBodyCancelsTransportAndClosesResponse() =
        runBlocking {
            val blocked = BlockingBody()
            val check = async(Dispatchers.Default) { service { Reply(input = blocked) }.check() }
            try {
                assertTrue(blocked.readStarted.await(5, TimeUnit.SECONDS))
                check.cancelAndJoin()
                assertTrue(check.isCancelled)
                assertTrue(blocked.cancelled)
                assertTrue(blocked.closed.await(5, TimeUnit.SECONDS))
            } finally {
                blocked.release.countDown()
            }
        }

    @Test fun timeoutCancelsBlockedBodyAndReportsNetworkFailure() =
        runBlocking {
            val blocked = BlockingBody()
            failure(UpdateFailure.NETWORK) { service(timeoutMillis = 500) { Reply(input = blocked) }.check() }
            assertTrue(blocked.cancelled)
            assertTrue(blocked.closed.await(5, TimeUnit.SECONDS))
        }

    @Test fun redirectAndFinalBodySpendOneTimeoutBudget() =
        runBlocking {
            val body = BlockingBody(waitMillis = 800)
            var calls = 0
            failure(UpdateFailure.NETWORK) {
                service(timeoutMillis = 1200) {
                    calls++
                    if (calls == 1) {
                        Reply(302, location = "/redirect", headerDelayMillis = 800)
                    } else {
                        Reply(input = body)
                    }
                }.check()
            }
            assertEquals(2, calls)
            assertTrue(body.cancelled)
            assertTrue(body.closed.await(5, TimeUnit.SECONDS))
        }

    private fun service(
        timeoutMillis: Long = 20_000,
        reply: (URI) -> Reply,
    ): AppUpdateService {
        val factory =
            Call.Factory { request ->
                val response = reply(request.url.toUri())
                client
                    .newBuilder()
                    .addInterceptor { response.build(request) }
                    .eventListener(
                        object : EventListener() {
                            override fun canceled(call: Call) {
                                (response.input as? BlockingBody)?.cancelRead()
                            }
                        },
                    ).build()
                    .newCall(request)
            }
        return AppUpdateService("0.1.0", "com.hilex.agent.pro", listOf("arm64-v8a"), factory, timeoutMillis)
    }

    private suspend fun failure(
        reason: UpdateFailure,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            error("Expected $reason")
        } catch (failure: UpdateCheckException) {
            assertEquals(reason, failure.reason)
        }
    }

    private class Reply(
        private val code: Int = 200,
        body: String = "",
        private val location: String? = null,
        private val headerDelayMillis: Long = 0,
        val input: InputStream = ByteArrayInputStream(body.toByteArray()),
    ) {
        var closed = false

        fun build(request: Request): Response {
            if (headerDelayMillis > 0) Thread.sleep(headerDelayMillis)
            val stream =
                object : java.io.FilterInputStream(input) {
                    override fun close() {
                        closed = true
                        super.close()
                    }
                }
            return Response
                .Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("test")
                .apply { location?.let { header("Location", it) } }
                .body(stream.source().buffer().asResponseBody())
                .build()
        }
    }

    private class BlockingBody(
        private val waitMillis: Long = 5000,
    ) : InputStream() {
        val readStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        var cancelled = false
        val closed = CountDownLatch(1)

        override fun read(): Int {
            readStarted.countDown()
            if (!release.await(waitMillis, TimeUnit.MILLISECONDS)) return -1
            throw IOException("cancelled read")
        }

        fun cancelRead() {
            cancelled = true
            release.countDown()
        }

        override fun close() {
            closed.countDown()
        }
    }

    private val client = OkHttpClient()

    private fun manifest(vararg rows: String) = """{"schemaVersion":1,"releases":[${rows.joinToString(",")}]}"""

    private fun row(
        version: String = "0.1.0",
        pkg: String = "com.hilex.agent.pro",
        abi: String = "arm64-v8a",
    ) = """
        {"versionName":"$version","versionCode":1,"packageName":"$pkg","abis":["$abi"],
        "apkUrl":"$MODELSCOPE_PROJECT/resolve/master/releases/v$version/helix.apk",
        "sha256":"${"a".repeat(64)}","sizeBytes":100}
        """.trimIndent()
}

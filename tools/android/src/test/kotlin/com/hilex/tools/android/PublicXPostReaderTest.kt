package com.hilex.tools.android

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.NoCancellation
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PublicXPostReaderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val source = "https://x.com/Interior/status/123"
    private val reader = PublicXPostReader(source, "123")
    private val original = "https://pbs.twimg.com/media/example?format=jpg&name=orig"
    private val cdn = "https://pbs.twimg.com/media"
    private val photo = """{"type":"photo","expanded_url":"$source/photo/1","media_url_https":"$cdn/example.jpg"}"""
    private val jpeg = byteArrayOf(-1, -40, 1, 2, -1, -39)
    private val plain = """"details":{"full_text":"Hi"},"legacy":{}"""
    private val noteBody = """{"__typename":"NoteTweet","text":"Long\npost"}"""
    private val note = """"note_tweet":{"note_tweet_results":{"result":$noteBody}}"""

    private fun html(
        fields: String = plain,
        media: String = photo,
        identity: String = "123",
    ): String {
        val tweet = """{"__typename":"Tweet","rest_id":"$identity",$fields,"media_entities2":[$media]}"""
        val value = JsonPrimitive("""{"data":{"tweet_result_by_rest_id":{"rest_id":"123","result":$tweet}}}""")
        val body = JsonPrimitive(if (note in fields) "Long\npost" else "Hi")
        val head = """<link rel="canonical" href="$source"><script data-tsr-stream-part>"""
        val metadata = """,bodyText:$body,canonicalPath:"/Interior/status/123""""
        return """$head$metadata,result:${'$'}R[32]={kind:"Result.Ok",value:$value}</script>"""
    }

    private fun read(
        html: String,
        page: (WebFetchPage) -> WebFetchPage = { it },
        image: (WebFetchPage) -> WebFetchPage = { it },
    ) = reader.read(
        NoCancellation,
        temporary.root,
        processVideo = { null },
        processPhoto = { it },
        pages =
            WebFetchTransport {
                url,
                _,
                _,
                ->
                page(WebFetchPage(url, 200, "text/html", null, html.toByteArray(), false, 0))
            },
        images =
            WebFetchTransport { url, _, _ ->
                assertEquals(original, url)
                image(WebFetchPage(url, 200, "image/jpeg", null, jpeg, false, 0))
            },
    )

    @Test fun onlyFocalNoteAndItsOriginalPhotoAreReturned() {
        val avatar = "https://pbs.twimg.com/profile_images/a.jpg"
        val extras = """"quoted_status_result":{"details":{"full_text":"quoted"}},"reply":{},"avatar":"$avatar""""
        val video = """{"type":"video","media_url_https":"https://pbs.twimg.com/media/thumbnail.jpg"}"""
        val result = requireNotNull(read(html("$plain,$note,$extras", "$video,$photo")))
        assertEquals("Long\npost", result.text)
        assertEquals(original, result.media.single().source)
        assertArrayEquals(jpeg, result.media.single().bytes)
        assertEquals("Hi", read(html(media = ""))?.text)
    }

    @Test fun rejectsWrongIdentityIncompleteOrMissingRecordsAndLoginPages() {
        listOf(
            html().replace("bodyText:\"Hi\"", "bodyText:\"Hi, much longer\""),
            html(identity = "456"),
            html().replace("href=\"$source", "href=\"${source}4"),
            html("$plain,\"note_tweet\":{}"),
            html("$plain,\"retweeted_status_result\":{}"),
            html(plain.replace("Hi", "Hi…")),
            html("$plain,\"truncated\":true"),
            html().replace("tweet_result_by_rest_id", "quoted_status_result"),
            html() + html(),
            "<title>Log in to X</title>",
        ).forEach { assertNull(read(it)) }
        assertNull(read(html(), page = { it.copy(status = 403) }))
        assertNull(read(html(), page = { it.copy(truncated = true) }))
        assertNull(read(html(), page = { it.copy(url = "https://x.com/i/flow/login") }))
    }

    @Test fun doesNotUseThumbnailsAvatarsForeignPhotosOrPartialDownloads() {
        listOf(
            photo.replace("/media/", "/profile_images/"),
            photo.replace("example.jpg", "example.jpg:small"),
            photo.replace("pbs.twimg.com", "127.0.0.1"),
            photo.replace("/123/", "/999/"),
            List(5) { photo }.joinToString(","),
        ).forEach { assertTrue(requireNotNull(read(html(media = it))).mediaIncomplete) }
        listOf<(WebFetchPage) -> WebFetchPage>(
            { it.copy(bytes = "html".toByteArray()) },
            { it.copy(truncated = true) },
            { it.copy(status = 206) },
            { it.copy(mediaType = "image/png") },
            { it.copy(url = "$original&small=1") },
        ).forEach {
            val result = requireNotNull(read(html(), image = it))
            assertEquals("Hi", result.text)
            assertTrue(result.mediaIncomplete && result.media.isEmpty())
        }
    }

    @Test fun acceptsCompleteLargeOriginalAndRejectsOneByteOverTheImageLimit() {
        val limit = 16 * 1024 * 1024
        for (size in listOf(limit, limit + 1)) {
            val bytes = jpeg.copyOf(size)
            jpeg.copyInto(bytes, size - 2, jpeg.size - 2)
            val result = requireNotNull(read(html(), image = { it.copy(bytes = bytes) }))
            assertEquals(size > limit, result.mediaIncomplete)
            assertEquals(if (size <= limit) listOf(size) else emptyList(), result.media.map { it.bytes.size })
        }
    }

    @Test fun photoFailurePreservesVerifiedTextAndOtherBytes() {
        val bad = photo.replace("example.jpg", "thumb.jpg:small")
        val content = requireNotNull(read(html(media = "$bad,$photo")))
        assertTrue(content.mediaIncomplete)
        assertEquals("Hi", content.text)
        assertArrayEquals(jpeg, content.media.single().bytes)
        val post = requireNotNull(PublicXPost.parse(source))
        assertEquals(
            "\\!\\[a\\](https://example.org/a)\n\n[X]($source)",
            post.quotedMarkdown("![a](https://example.org/a)"),
        )
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun imageCancellationIsNotAnIncompleteSuccess() {
        var cancelled = false
        reader.read(
            object : CancelSignal {
                override fun isCancelled() = cancelled
            },
            temporary.root,
            processVideo = { null },
            pages =
                WebFetchTransport {
                    url,
                    _,
                    _,
                    ->
                    WebFetchPage(url, 200, "text/html", null, html().toByteArray(), false, 0)
                },
            images =
                WebFetchTransport { _, _, _ ->
                    cancelled = true
                    throw java.io.IOException("cancelled")
                },
            processPhoto = { it },
        )
    }

    private val videoBase = "https://video.twimg.com/ext_tw_video/77/pu/vid/avc1"

    private fun variant(
        name: String,
        bitrate: Int,
        base: String = videoBase,
    ) = """{"content_type":"video/mp4","url":"$base/$name.mp4?tag=1","bitrate":$bitrate}"""

    private fun video(
        variants: String,
        owner: String = source,
    ) = """{"type":"video","expanded_url":"$owner/video/1","video_info":{"variants":[$variants]}}"""

    private fun mixed(
        entry: String,
        download: VideoDownload,
        cancel: CancelSignal = NoCancellation,
        hasVideoTrack: (java.io.File) -> Boolean = { true },
        save: (PublicXPost.Video) -> String? = { "${it.index}:${it.file.length()}" },
    ) = requireNotNull(
        PublicXPostReader(source, "123", hasVideoTrack).read(
            cancel,
            temporary.root,
            save,
            { "${it.index}:photo" },
            pages =
                WebFetchTransport { url, _, _ ->
                    WebFetchPage(url, 200, "text/html", null, html(media = "$entry,$photo").toByteArray(), false, 0)
                },
            images = WebFetchTransport { url, _, _ -> WebFetchPage(url, 200, "image/jpeg", null, jpeg, false, 0) },
            download = download,
        ),
    )

    @Test fun highestFittingOwnedMp4IsDeliveredOnceThenRemoved() {
        val variants =
            listOf(
                variant("low", 10),
                variant("best", 30),
                variant("fit", 20),
                variant("foreign", 99, "https://example.com"),
            )
        val calls = mutableListOf<String>()
        val content =
            mixed(
                video(variants.joinToString(",")),
                VideoDownload { url, file, _, _ ->
                    calls += url
                    if (url.endsWith("best.mp4")) throw WebFetchFailure("video-too-large")
                    file.writeBytes(byteArrayOf(1, 2, 3))
                },
            )
        assertEquals(listOf("$videoBase/best.mp4", "$videoBase/fit.mp4"), calls)
        assertEquals(listOf("0:3", "1:photo"), content.media)
        assertTrue(content.issues.isEmpty())
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun unreadablePreferredVariantFallsBackWithinSameDeadline() {
        val deadlines = mutableListOf<Long>()
        val urls = mutableListOf<String>()
        val content =
            mixed(
                video(listOf(variant("low", 1), variant("best", 3), variant("middle", 2)).joinToString(",")),
                VideoDownload { url, file, deadline, _ ->
                    urls += url
                    deadlines += deadline
                    file.writeText(url)
                },
                hasVideoTrack = { it.readText().endsWith("middle.mp4") },
                save = { it.source },
            )
        assertEquals(listOf("$videoBase/best.mp4", "$videoBase/middle.mp4"), urls)
        assertEquals(1, deadlines.distinct().size)
        assertEquals(listOf("$videoBase/middle.mp4", "1:photo"), content.media)
        assertTrue(content.issues.isEmpty())
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun storageFailureStopsAfterReadableVariant() {
        val urls = mutableListOf<String>()
        val content =
            mixed(
                video("${variant("best", 2)},${variant("low", 1)}"),
                VideoDownload { url, _, _, _ -> urls += url },
                save = { throw java.io.IOException("storage full") },
            )
        assertEquals(listOf("$videoBase/best.mp4"), urls)
        assertEquals(setOf(PublicXPost.MediaIssue.VIDEO_UNAVAILABLE), content.issues)
        assertEquals(listOf("1:photo"), content.media)
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun cancellationDuringTrackProbeStopsBeforeSavingOrRetrying() {
        var cancelled = false
        val signal =
            object : CancelSignal {
                override fun isCancelled() = cancelled
            }
        val urls = mutableListOf<String>()
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            mixed(
                video("${variant("best", 2)},${variant("low", 1)}"),
                VideoDownload { url, _, _, _ -> urls += url },
                signal,
                hasVideoTrack = {
                    cancelled = true
                    false
                },
                save = { error("cancelled") },
            )
        }
        assertEquals(listOf("$videoBase/best.mp4"), urls)
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Suppress("ThrowsCount") // Each fixture represents a distinct failure path.
    @Test
    fun missingForeignOversizedAndFailedVideosPreserveOtherMedia() {
        val mp4 = variant("best", 100)
        val neverFetch = VideoDownload { _, _, _, _ -> error("foreign URL") }
        val unavailable = PublicXPost.MediaIssue.VIDEO_UNAVAILABLE
        val cases =
            listOf(
                mixed(video(mp4, source + "0"), neverFetch) to unavailable,
                mixed(video(mp4.replace("video/mp4", "application/x-mpegURL")), neverFetch) to unavailable,
                mixed(video(mp4), VideoDownload { _, _, _, _ -> throw WebFetchFailure("video-too-large") }) to
                    PublicXPost.MediaIssue.VIDEO_TOO_LARGE,
                mixed(video(mp4), VideoDownload { _, _, _, _ -> throw java.io.IOException() }) to unavailable,
                mixed(video(mp4), VideoDownload { _, _, _, _ -> }, save = { throw java.io.IOException() }) to
                    unavailable,
            )
        for ((content, issue) in cases) {
            assertEquals("Hi", content.text)
            assertEquals(setOf(issue), content.issues)
            assertEquals(listOf("1:photo"), content.media)
        }
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun cancelledVideoNeverReachesCallbackOrLeavesPartialFile() {
        var cancelled = false
        val signal =
            object : CancelSignal {
                override fun isCancelled() = cancelled
            }
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            mixed(
                video(variant("best", 1)),
                VideoDownload { _, file, _, _ ->
                    file.writeBytes(byteArrayOf(1))
                    cancelled = true
                    throw java.io.IOException()
                },
                signal,
                save = { error("cancelled") },
            )
        }
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun exactChunkedLimitSucceedsAndOverrunWrongLengthOrWrongSignatureFails() {
        val bytes = byteArrayOf(0, 0, 0, 16) + "ftypisom".toByteArray() + ByteArray(4)
        val file = temporary.newFile()

        fun copy(
            payload: ByteArray,
            declared: Long,
        ) = copyPublicVideo(payload.inputStream(), declared, file, Long.MAX_VALUE, NoCancellation, 16)
        copy(bytes, -1)
        assertArrayEquals(bytes, file.readBytes())
        for ((payload, length, expected) in listOf(
            Triple(bytes, 17L, "video-too-large"),
            Triple(bytes + 0.toByte(), -1L, "video-too-large"),
            Triple(bytes, 15L, "incomplete-video"),
            Triple(ByteArray(16), 16L, "invalid-video"),
        )) {
            assertEquals(
                expected,
                org.junit.Assert
                    .assertThrows(WebFetchFailure::class.java) { copy(payload, length) }
                    .code,
            )
        }
    }

    @Test fun productionCapStopsUnknownLengthVideoWithoutBufferingTheWholeStream() {
        val cap = 128L * 1024 * 1024
        val destination = temporary.newFile()
        val prefix = byteArrayOf(0, 0, 0, 16) + "ftypisom".toByteArray()
        for (size in listOf(cap, cap + 1)) {
            val input =
                object : java.io.InputStream() {
                    var sent = 0L

                    override fun read(): Int = error("expected a bounded block read")

                    override fun read(
                        bytes: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        assertTrue(bytes.size <= 8192)
                        if (sent == size) return -1
                        val count = minOf(size - sent, length.toLong()).toInt()
                        if (sent == 0L) prefix.copyInto(bytes, offset)
                        sent += count
                        return count
                    }
                }
            if (size == cap) {
                copyPublicVideo(input, -1, destination, Long.MAX_VALUE, NoCancellation)
            } else {
                val failure =
                    org.junit.Assert.assertThrows(WebFetchFailure::class.java) {
                        copyPublicVideo(input, -1, destination, Long.MAX_VALUE, NoCancellation)
                    }
                assertEquals("video-too-large", failure.code)
            }
            assertEquals(cap, destination.length())
        }
    }

    @Test fun officialAnonymousPageAndPhotoWhenRequested() {
        assumeTrue(System.getenv("VERIFY_PUBLIC_X_EXAMPLES") == "1")

        fun fetch(path: String) =
            requireNotNull(PublicXPost.parse("https://x.com/$path")).read(NoCancellation, temporary.root, {
                null
            }) { it }
        val interior = requireNotNull(fetch("Interior/status/507185938620219395"))
        assertTrue(interior.text.startsWith("Happy 50th anniversary to the Wilderness Act!"))
        assertTrue(
            interior.media
                .single()
                .bytes.size > 10_000,
        )
        val long = requireNotNull(fetch("Subscriptions/status/1623411400545632256"))
        assertTrue(long.text.length > 280 && long.text.endsWith("clicking the link in our bio."))
        assertTrue(long.media.isEmpty())
        assertNull(fetch("XDevelopers/status/1"))
    }
}

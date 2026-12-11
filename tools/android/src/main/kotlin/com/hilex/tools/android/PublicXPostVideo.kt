package com.hilex.tools.android

import android.media.MediaMetadataRetriever
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.input.MAX_KNOWLEDGE_VIDEO_BYTES
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream

private val videoCdn =
    Regex("""https://video\.twimg\.com/(?:ext_tw_video|amplify_video|tweet_video)/[A-Za-z0-9_/-]+\.mp4""")
private val videoPath = Regex("""https://x\.com/\w+/status/\d+/video/[1-4]""")

/** The page supplies the CDN path. Neither the share URL nor CDN query/fragment is forwarded. */
internal fun publicVideoUrl(raw: String): String? =
    raw.substringBefore('#').substringBefore('?').takeIf(videoCdn::matches)

internal fun interface VideoDownload {
    fun fetch(
        url: String,
        file: File,
        deadline: Long,
        cancel: CancelSignal,
    )
}

@Suppress("TooGenericExceptionCaught") // MediaMetadataRetriever reports native parser failures as RuntimeException.
internal fun hasAndroidVideoTrack(file: File): Boolean {
    val metadata = MediaMetadataRetriever()
    return try {
        metadata.setDataSource(file.absolutePath)
        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
    } catch (cancel: java.util.concurrent.CancellationException) {
        throw cancel
    } catch (_: RuntimeException) {
        // Android can reject the container in setDataSource before reporting its tracks.
        false
    } finally {
        metadata.release()
    }
}

internal class PublicXPostVideo(
    private val parser: PublicXPostPage,
    private val directory: File,
    private val download: VideoDownload,
    private val hasVideoTrack: (File) -> Boolean,
) {
    private fun variants(item: JsonObject): List<String> {
        val expanded = item.string("expanded_url").orEmpty()
        val post = expanded.substringBeforeLast("/video/")
        val owned = videoPath.matches(expanded) && parser.isPost(post)
        val owner = item["source_status_id_str"] ?: item["source_status_id"]
        val foreign = owner != null && (owner as? JsonPrimitive)?.content != post.substringAfterLast('/')
        if (!owned || foreign) return emptyList()
        val variants = (item["video_info"] as? JsonObject)?.get("variants") as? JsonArray
        return variants
            .orEmpty()
            .mapNotNull { entry ->
                val variant = entry as? JsonObject ?: return@mapNotNull null
                val url = publicVideoUrl(variant.string("url").orEmpty()) ?: return@mapNotNull null
                if (variant.string("content_type") != "video/mp4") return@mapNotNull null
                val bitrate = (variant["bitrate"] as? JsonPrimitive)?.longOrNull ?: 0L
                url to bitrate
            }.sortedByDescending { it.second }
            .map { it.first }
            .distinct()
    }

    fun <T : Any> read(
        item: JsonObject,
        index: Int,
        deadline: Long,
        cancel: CancelSignal,
        issues: MutableSet<PublicXPost.MediaIssue>,
        process: (PublicXPost.Video) -> T?,
    ): T? {
        val urls = variants(item)
        var oversized = 0
        for (url in urls) {
            checkXPostActive(cancel)
            var file: File? = null
            try {
                checkWebFetchActive(deadline, cancel)
                file = File.createTempFile("x-post-", ".mp4", directory)
                download.fetch(url, file, deadline, cancel)
                checkWebFetchActive(deadline, cancel)
                if (hasVideoTrack(file)) {
                    checkWebFetchActive(deadline, cancel)
                    return saveMedia(cancel) { process(PublicXPost.Video(url, "video/mp4", file, index)) }.also {
                        if (it == null) issues += PublicXPost.MediaIssue.VIDEO_UNAVAILABLE
                    }
                }
            } catch (failure: WebFetchFailure) {
                checkXPostActive(cancel)
                if (failure.code == "timed-out" && System.currentTimeMillis() >= deadline) break
                if (failure.code == "video-too-large") oversized++
            } catch (_: IOException) {
                checkXPostActive(cancel)
            } finally {
                file?.delete()
            }
        }
        issues +=
            if (urls.isNotEmpty() &&
                oversized == urls.size
            ) {
                PublicXPost.MediaIssue.VIDEO_TOO_LARGE
            } else {
                PublicXPost.MediaIssue.VIDEO_UNAVAILABLE
            }
        return null
    }
}

/** Buffer only one chunk, including when Content-Length is absent or wrong. */
internal fun copyPublicVideo(
    input: InputStream,
    length: Long,
    file: File,
    deadline: Long,
    cancel: CancelSignal,
    limit: Long = MAX_KNOWLEDGE_VIDEO_BYTES.toLong(),
) {
    if (length > limit) throw WebFetchFailure("video-too-large")
    var total = 0L
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    file.outputStream().buffered().use { output ->
        while (true) {
            checkWebFetchActive(deadline, cancel)
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), limit + 1 - total).toInt())
            if (n < 0) break
            total += n
            if (total > limit) throw WebFetchFailure("video-too-large")
            output.write(buffer, 0, n)
        }
    }
    verifyVideoFile(file, length, total)
}

private fun verifyVideoFile(
    file: File,
    length: Long,
    total: Long,
) {
    if (total < 16 || (length >= 0 && total != length)) throw WebFetchFailure("incomplete-video")
    java.io.RandomAccessFile(file, "r").use {
        val box = it.readInt().toLong() and 0xffffffffL
        if (box !in 16L..total || it.readInt() != 0x66747970) throw WebFetchFailure("invalid-video") // ftyp
    }
}

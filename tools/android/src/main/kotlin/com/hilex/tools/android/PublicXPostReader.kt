package com.hilex.tools.android

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.input.MAX_KNOWLEDGE_ORIGINAL_BYTES
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

internal class PublicXPostReader(
    private val source: String,
    id: String,
    private val hasVideoTrack: (File) -> Boolean = ::hasAndroidVideoTrack,
) {
    private val parser = PublicXPostPage(id)
    private val policy =
        object : EgressPolicyProvider {
            override fun current() = EgressPolicy(SafetyProfile.STANDARD, emptySet())
        }

    fun <T : Any> read(
        cancel: CancelSignal,
        videoDirectory: File,
        processVideo: (PublicXPost.Video) -> T?,
        processPhoto: (PublicXPost.Photo) -> T?,
        pages: WebFetchTransport = PinnedWebFetchTransport(policy, admitUrl = { parser.isPost(it.toString()) }),
        images: WebFetchTransport =
            PinnedWebFetchTransport(policy, admitUrl = { originalPhoto.matches(it.toString()) }, photo = true),
        download: VideoDownload = VideoDownload(PinnedWebFetchTransport(policy)::downloadVideo),
    ): PublicXPost.Content<T>? {
        val deadline = System.currentTimeMillis() + 20_000
        return try {
            checkXPostActive(cancel)
            pages
                .fetch(source, deadline, cancel)
                .takeIf { it.complete("text/html") && parser.isPost(it.url) }
                ?.let { parser.parse(it.bytes.toString(Charsets.UTF_8)) }
                ?.let {
                    readMedia(
                        it,
                        images,
                        PublicXPostVideo(parser, videoDirectory, download, hasVideoTrack),
                        cancel,
                        processPhoto,
                        processVideo,
                    )
                }
        } catch (_: IOException) {
            checkXPostActive(cancel)
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun <T : Any> readMedia(
        post: PublicXPostPage.Verified,
        images: WebFetchTransport,
        videos: PublicXPostVideo,
        cancel: CancelSignal,
        processPhoto: (PublicXPost.Photo) -> T?,
        processVideo: (PublicXPost.Video) -> T?,
    ): PublicXPost.Content<T> {
        val media = post.tweet["media_entities2"] as? JsonArray
        val saved = mutableListOf<T>()
        val seen = mutableSetOf<String>()
        val issues = mutableSetOf<PublicXPost.MediaIssue>()
        if (media == null || media.size > 4) issues += PublicXPost.MediaIssue.MEDIA_INCOMPLETE
        for ((index, entry) in media.orEmpty().take(4).withIndex()) {
            checkXPostActive(cancel)
            val item = entry as? JsonObject
            val result =
                when (item?.string("type")) {
                    "video", "animated_gif" -> {
                        videos.read(item, index, System.currentTimeMillis() + 180_000, cancel, issues, processVideo)
                    }

                    "photo" -> {
                        val url = photoUrl(item)?.takeIf(seen::add)
                        url
                            ?.let {
                                fetchPhoto(it, index, images, System.currentTimeMillis() + 20_000, cancel)
                            }?.let { saveMedia(cancel) { processPhoto(it) } }
                            .also {
                                if (it == null) issues += PublicXPost.MediaIssue.PHOTO_UNAVAILABLE
                            }
                    }

                    else -> {
                        null.also { issues += PublicXPost.MediaIssue.MEDIA_INCOMPLETE }
                    }
                }
            if (result != null) saved += result
        }
        checkXPostActive(cancel)
        return PublicXPost.Content(post.text, saved, issues)
    }

    private fun photoUrl(item: JsonObject): String? {
        val expanded = item.string("expanded_url").orEmpty()
        val owned = photoPath.matches(expanded) && parser.isPost(expanded.substringBeforeLast("/photo/"))
        if (!owned || item.string("type") != "photo") return null
        return photoSource.matchEntire(item.string("media_url_https").orEmpty())?.destructured?.let { (key, format) ->
            "https://pbs.twimg.com/media/$key?format=$format&name=orig"
        }
    }

    private fun fetchPhoto(
        url: String,
        index: Int,
        images: WebFetchTransport,
        deadline: Long,
        cancel: CancelSignal,
    ): PublicXPost.Photo? =
        try {
            checkWebFetchActive(deadline, cancel)
            val image = images.fetch(url, deadline, cancel)
            checkWebFetchActive(deadline, cancel)
            image
                .takeIf { it.url == url && it.complete(imageType(url), MAX_KNOWLEDGE_ORIGINAL_BYTES) }
                ?.takeIf { it.hasImageSignature() }
                ?.let { PublicXPost.Photo(url, it.mediaType, it.bytes, index) }
        } catch (_: IOException) {
            checkXPostActive(cancel)
            null
        }

    private fun imageType(url: String) =
        when (url.toHttpUrlOrNull()?.queryParameter("format")) {
            "jpg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "image/webp"
        }

    private fun WebFetchPage.hasImageSignature(): Boolean =
        when (mediaType) {
            "image/jpeg" -> {
                bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
                    bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
            }

            "image/png" -> {
                bytes.size >= 8 &&
                    bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            }

            "image/webp" -> {
                bytes.size >= 12 && bytes.decodeToString(0, 4) == "RIFF" &&
                    bytes.decodeToString(8, 12) == "WEBP"
            }

            else -> {
                false
            }
        }

    private fun WebFetchPage.complete(
        type: String,
        limit: Int = WEB_BODY_LIMIT,
    ) = status == 200 && mediaType == type && !truncated && bytes.size in 1..limit

    private companion object {
        val photoPath = Regex("""https://x\.com/\w+/status/\d+/photo/[1-4]""")
        val photoSource = Regex("""https://pbs\.twimg\.com/media/([\w-]+)\.(jpg|png|webp)""")
        val originalPhoto = Regex("""https://pbs\.twimg\.com/media/[\w-]+\?format=(jpg|png|webp)&name=orig""")
    }
}

internal fun checkXPostActive(cancel: CancelSignal) {
    if (cancel.isCancelled() || Thread.currentThread().isInterrupted) throw CancellationException("cancelled")
}

internal inline fun <T> saveMedia(
    cancel: CancelSignal,
    save: () -> T?,
): T? =
    try {
        save()
    } catch (_: IOException) {
        checkXPostActive(cancel)
        null
    }

package com.hilex.tools.android

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.SafetyProfile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

/** The public embed endpoint receives only the numeric post identity, never the share text or tracking parameters. */
class PublicXPost private constructor(
    val source: String,
    private val id: String,
) {
    // X launched longer posts on 2023-02-08. oEmbed has no note_tweet.full_text or completeness flag.
    // Use the start of the UTC day, not the announcement post's precise time, as the conservative boundary.
    val embedMayBePartial: Boolean
        get() = id.toLongOrNull()?.let { ((it ushr 22) + 1_288_834_974_657L) >= 1_675_814_400_000L } ?: true

    data class Preview(
        val markdown: String,
        val mayBePartial: Boolean,
    )

    data class Content<T>(
        val text: String,
        val media: List<T>,
        val issues: Set<MediaIssue>,
    ) {
        val mediaIncomplete: Boolean get() = issues.isNotEmpty()
    }

    enum class MediaIssue { VIDEO_TOO_LARGE, VIDEO_UNAVAILABLE, PHOTO_UNAVAILABLE, MEDIA_INCOMPLETE }

    /** The verified temporary file is available only during the synchronous callback. */
    class Video(
        val source: String,
        val mediaType: String,
        val file: File,
        val index: Int,
    )

    class Photo(
        val source: String,
        val mediaType: String,
        val bytes: ByteArray,
        val index: Int,
    )

    fun quotedMarkdown(text: String): String = "${markdownLiteral(text)}\n\n[X]($source)"

    /** Media are processed in source order. A failed attachment does not discard the rest of the post. */
    fun <T : Any> read(
        cancel: CancelSignal,
        videoDirectory: File,
        processVideo: (Video) -> T?,
        processPhoto: (Photo) -> T?,
    ): Content<T>? = PublicXPostReader(source, id).read(cancel, videoDirectory, processVideo, processPhoto)

    fun preview(cancel: CancelSignal): Preview? = preview(transport, cancel)

    internal fun preview(
        transport: WebFetchTransport,
        cancel: CancelSignal,
    ): Preview? {
        val endpoint =
            OEMBED
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("url", "https://x.com/i/status/$id")
                .addQueryParameter("omit_script", "true")
                .addQueryParameter("hide_thread", "true")
                .build()
                .toString()
        return try {
            val page = transport.fetch(endpoint, System.currentTimeMillis() + 20_000, cancel)
            page
                .takeIf { it.url == endpoint && it.status == 200 }
                ?.takeIf { !it.truncated && it.mediaType == "application/json" }
                ?.let { Json.parseToJsonElement(it.bytes.toString(Charsets.UTF_8)) as? JsonObject }
                ?.let(::readEmbed)
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun readEmbed(response: JsonObject): Preview? {
        fun field(key: String) = (response[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val validProvider = field("type") == "rich" && field("provider_name") in setOf("Twitter", "X")
        val canonical = parse(field("url"))?.takeIf { validProvider && it.id == id } ?: return null
        val quote = Jsoup.parseBodyFragment(field("html")).select("blockquote.twitter-tweet").singleOrNull()
        return quote?.let(::quotedBody)?.let { previewBody(it, canonical.source) }
    }

    private fun previewBody(
        body: Element,
        source: String,
    ): Preview? {
        val text =
            body
                .clone()
                .apply { select("a").remove() }
                .text()
                .trim()
        if (text.replace(looksClipped, "").isBlank()) return null
        val partial =
            embedMayBePartial || looksClipped.containsMatchIn(text) || looksClipped.containsMatchIn(body.text())
        return render(body)?.let { Preview("$it\n\n[X]($source)", partial) }
    }

    private fun quotedBody(quote: Element): Element? {
        val citation = quote.children().lastOrNull()?.takeIf { it.normalName() == "a" }
        if (citation == null || parse(citation.attr("href"))?.id != id) return null
        return quote.children().filter { it.normalName() == "p" }.singleOrNull()
    }

    companion object {
        private const val OEMBED = "https://publish.x.com/oembed"
        private val transport =
            PinnedWebFetchTransport(
                object : EgressPolicyProvider {
                    override fun current() = EgressPolicy(SafetyProfile.STANDARD, emptySet())
                },
                jsonEndpoint = OEMBED,
            )
        private val postPath = Regex("/([A-Za-z0-9_]{1,15}|i/web)/status/([1-9][0-9]{0,19})/?")
        private val hosts =
            setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")
        private val urls = Regex("""https?://[^\s<>\"“”，。！？、]+""", RegexOption.IGNORE_CASE)
        private val looksClipped = Regex("""(?:…|\.{3}|show more|read more)\s*$""", RegexOption.IGNORE_CASE)

        fun parse(url: String): PublicXPost? {
            val uri =
                try {
                    URI(url)
                } catch (_: URISyntaxException) {
                    null
                }
            return uri
                ?.takeIf { it.host?.lowercase() in hosts && it.scheme?.lowercase() in setOf("http", "https") }
                ?.takeIf { it.rawUserInfo == null && it.port == -1 }
                ?.let { postPath.matchEntire(it.rawPath) }
                ?.destructured
                ?.let { (account, id) -> PublicXPost("https://x.com/$account/status/$id", id) }
        }

        fun sharedUrl(text: String): String {
            val links = urls.findAll(text).map { it.value.trimEnd('.', ',', '!', '?', ')', ']', '}', '\'', '）', '】') }
            return links.firstOrNull { parse(it) != null }
                ?: Regex("https?://[^\\s<>]+", RegexOption.IGNORE_CASE).find(text)?.value.orEmpty()
        }
    }

    private fun render(body: Element): String? =
        buildString {
            for (node in body.childNodes()) {
                when {
                    node is TextNode -> {
                        append(markdownLiteral(node.wholeText))
                    }

                    node is Element && node.normalName() == "br" -> {
                        append('\n')
                    }

                    node is Element && node.normalName() == "a" -> {
                        append(renderLink(node) ?: return null)
                    }

                    else -> {
                        return null
                    }
                }
            }
        }.trim().takeIf { it.isNotEmpty() }

    private fun renderLink(node: Element): String? {
        val href = node.attr("href").toHttpUrlOrNull() ?: return null
        val anonymous = href.username.isEmpty() && href.password.isEmpty()
        return href
            .takeIf { anonymous && node.children().isEmpty() && parse(it.toString())?.id != id }
            ?.let { link ->
                val destination = link.toString().replace("(", "%28").replace(")", "%29")
                "[${markdownLiteral(node.text())}]($destination)"
            }
    }

    private fun markdownLiteral(value: String) =
        buildString {
            for (char in value) {
                if (char in "\\`*_[]<>#!|~") append('\\')
                append(char)
            }
        }
}

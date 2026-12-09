package com.hilex.tools.android

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.Jsoup

/** Two independent projections of the same focal post must agree. The surrounding JavaScript is never evaluated. */
internal class PublicXPostPage(
    private val id: String,
) {
    data class Verified(
        val tweet: JsonObject,
        val text: String,
    )

    fun isPost(url: String): Boolean =
        url.startsWith("https://x.com/") && PublicXPost.parse(url)?.source == url && url.endsWith("/status/$id")

    fun parse(html: String): Verified? {
        val document = Jsoup.parse(html)
        val canonical =
            document
                .select("link[rel=canonical]")
                .singleOrNull()
                ?.attr("href")
                ?.takeIf(::isPost) ?: return null
        val scripts = document.select("script[data-tsr-stream-part]").map { it.data() }
        val headText = scripts.asSequence().flatMap { canonicalBodies(it, canonical) }.singleOrNull()
        val wrapper =
            scripts
                .asSequence()
                .flatMap(::wrappers)
                .filter { it.string("rest_id") == id }
                .singleOrNull()
        val tweet = wrapper?.obj("result")?.takeIf { it.string("__typename") == "Tweet" && it.string("rest_id") == id }
        return tweet?.let { original ->
            originalText(original)?.takeIf { it == headText }?.let { Verified(original, it) }
        }
    }

    private fun canonicalBodies(
        script: String,
        canonical: String,
    ): Sequence<String> {
        val suffix = ",canonicalPath:\"${canonical.removePrefix("https://x.com")}\""
        return bodyText.findAll(script).mapNotNull { marker ->
            val start = marker.range.last + 1
            jsonStringAt(script, start)?.takeIf { script.startsWith(suffix, start + it.length) }?.let(::decodeString)
        }
    }

    private fun wrappers(script: String): Sequence<JsonObject> =
        resultValue.findAll(script).mapNotNull { marker ->
            val literal =
                jsonStringAt(script, marker.range.last + 1) ?: throw SerializationException("Incomplete result")
            val root = Json.parseToJsonElement(decodeString(literal)) as? JsonObject
            root?.obj("data")?.obj("tweet_result_by_rest_id")
        }

    private fun decodeString(literal: String) = (Json.parseToJsonElement(literal) as JsonPrimitive).content

    private fun originalText(tweet: JsonObject): String? {
        val legacy = tweet.obj("legacy")
        val details = tweet.obj("details")
        return when {
            legacy == null || details == null -> null
            nonOriginal.any { it in tweet || it in legacy } -> null
            "note_tweet" in tweet -> noteText(tweet)
            listOf(tweet, details, legacy).any { "truncated" in it && it["truncated"] != JsonPrimitive(false) } -> null
            else -> details.string("full_text")?.takeIf { it.isNotBlank() && !clipped.containsMatchIn(it) }
        }
    }

    private fun noteText(tweet: JsonObject): String? {
        val note = tweet.obj("note_tweet")?.obj("note_tweet_results")?.obj("result")
        return note?.takeIf { it.string("__typename") == "NoteTweet" }?.string("text")?.takeIf(String::isNotBlank)
    }

    private companion object {
        val bodyText = Regex(""",bodyText:(?=")""")
        val resultValue = Regex("""result:\${'$'}R\[\d+]\s*=\{kind:"Result\.Ok",value:(?="\{)""")
        val clipped = Regex("""(?:…|\.{3}|show more|read more)\s*$""", RegexOption.IGNORE_CASE)
        val nonOriginal = setOf("retweeted_status_result", "article", "article_results")

        fun jsonStringAt(
            source: String,
            start: Int,
        ): String? {
            var index = start + 1
            while (index < source.length) {
                when (source[index]) {
                    '"' -> return source.substring(start, index + 1)
                    '\\' -> index++
                }
                index++
            }
            return null
        }
    }
}

private fun JsonObject.obj(key: String) = this[key] as? JsonObject

internal fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

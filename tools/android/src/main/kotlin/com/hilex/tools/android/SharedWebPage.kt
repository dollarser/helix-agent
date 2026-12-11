package com.hilex.tools.android

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.SafetyProfile
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.CancellationException

data class SharedWebPage(
    val url: String,
    val status: Int,
    val html: String?,
    val truncated: Boolean = false,
) {
    fun unavailableReason(): String? {
        val target = url.toHttpUrl()
        return when {
            status == 401 || status == 403 -> "page-access-denied"
            status == 404 || status == 410 -> "page-not-found"
            target.host == "mp.weixin.qq.com" && target.encodedPath == "/mp/wappoc_appmsgcaptcha" -> "page-verification"
            target.host == "www.xiaohongshu.com" && target.encodedPath == "/404" -> "page-not-found"
            status !in 200..299 || html == null -> "link-unavailable"
            else -> null
        }
    }
}

fun interface SharedWebPageReader {
    fun read(
        url: String,
        cancel: CancelSignal,
    ): SharedWebPage?
}

/** Anonymous shared links use the same pinned, bounded public transport as web_fetch. */
object PublicSharedWebPages : SharedWebPageReader {
    private val transport =
        PinnedWebFetchTransport(
            object : EgressPolicyProvider {
                override fun current() = EgressPolicy(SafetyProfile.STANDARD, emptySet())
            },
        )

    override fun read(
        url: String,
        cancel: CancelSignal,
    ): SharedWebPage? =
        try {
            val page = transport.fetch(url, System.currentTimeMillis() + 20_000, cancel)
            val html =
                if (page.mediaType in setOf("text/html", "application/xhtml+xml")) {
                    page.bytes.toString(page.charset?.let(Charset::forName) ?: Charsets.UTF_8)
                } else {
                    null
                }
            SharedWebPage(page.url, page.status, html, page.truncated)
        } catch (failure: IOException) {
            if (cancel.isCancelled()) throw CancellationException("Shared page cancelled").apply { initCause(failure) }
            null
        } catch (_: IllegalArgumentException) {
            null // Unsupported declared charset.
        }
}

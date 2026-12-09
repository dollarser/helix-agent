package com.hilex.app.knowledge

import android.content.Context
import android.util.LruCache
import com.hilex.app.R
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.tools.android.PublicXPost
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.text.BreakIterator
import java.util.Locale

private val shareUrl = Regex("""https?://[^\s<>"“”，。！？、]+""", RegexOption.IGNORE_CASE)
private val markdownLink = Regex("""\[([^\[\]\n]*)\]\(https?://[^\s)]+\)""")
private val markdownEscape = Regex("""\\([\\`*_\[\]<>#!|~])""")
private const val TITLE_EDGES = " \t\r\n|—–-:：,，。()（）[]【】<>《》\"“”"

internal fun sharedTitleLine(text: String): String? =
    text
        .lineSequence()
        .map { line ->
            val clean =
                if (shareUrl.containsMatchIn(line)) {
                    val caption = shareUrl.replace(line.replace(markdownLink, "$1"), " ")
                    caption.trim { it.isWhitespace() || it in TITLE_EDGES }
                } else {
                    line.trim()
                }
            knowledgeTextPrefix(clean, 160).trimEnd()
        }.firstOrNull { it.isNotBlank() }

internal fun postTitle(markdown: String): String? {
    val body = markdown.substringBefore("\n\n[X](").replace(markdownLink, "$1").replace(markdownEscape, "$1")
    val line = sharedTitleLine(body) ?: return null
    val sentences = BreakIterator.getSentenceInstance(Locale.ROOT)
    sentences.setText(line)
    return line.substring(0, sentences.next()).trimEnd()
}

internal fun sharedPageTitle(html: String): String? {
    val head = Jsoup.parse(html).head()
    return listOf(head.selectFirst("title")?.text(), head.selectFirst("meta[property=og:title]")?.attr("content"))
        .filterNotNull()
        .firstNotNullOfOrNull(::sharedTitleLine)
}

internal fun sharedLinkFallback(
    context: Context,
    url: String,
): String {
    if (PublicXPost.parse(url) != null) return context.getString(R.string.knowledge_shared_x_post)
    val host =
        try {
            URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
        } catch (_: URISyntaxException) {
            null
        }
    return if (host.isNullOrBlank()) {
        context.getString(R.string.knowledge_shared_web_page)
    } else {
        context.getString(R.string.knowledge_shared_site_page, knowledgeTextPrefix(host, 80))
    }
}

/** Project URL-derived names on read. Opening the library never rewrites a shared document. */
internal fun knowledgeSourceStore(
    context: Context,
    name: String = "library",
): KnowledgeStore {
    val titles = LruCache<String, Pair<String, Boolean>>(128)
    return KnowledgeStore(context, name) { source, documents ->
        if (source.edit != null || source.sourceUrl.isBlank() || !shareUrl.containsMatchIn(source.title)) {
            source
        } else {
            val (title, automatic) =
                titles.get(source.documentHash) ?: run {
                    val caption = sharedTitleLine(source.title) ?: sharedTitleLine(source.rawText)
                    val derived =
                        when {
                            caption != null -> caption
                            PublicXPost.parse(source.sourceUrl) != null -> postTitle(source.extracted)
                            else -> savedPageTitle(source.id, documents)
                        }
                    ((derived ?: sharedLinkFallback(context, source.sourceUrl)) to (caption == null)).also {
                        titles.put(source.documentHash, it)
                    }
                }
            source.copy(title = title, automaticLinkTitle = automatic)
        }
    }
}

private fun savedPageTitle(
    id: String,
    documents: DocumentStorage,
): String? {
    if (!id.matches(Regex("[A-Za-z0-9_-]{1,100}"))) return null
    return try {
        documents.entries("originals/$id").singleOrNull { it.name == "public-page.html" }?.let { original ->
            sharedPageTitle(documents.read(original.reference, 1024 * 1024).bytes.decodeToString())
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
    } catch (_: IllegalStateException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

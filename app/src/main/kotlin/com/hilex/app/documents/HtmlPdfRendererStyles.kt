package com.hilex.app.documents

import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import androidx.core.graphics.toColorInt
import org.jsoup.nodes.Element
import kotlin.math.roundToInt

internal data class ReportStyle(
    val size: Int = 12,
    val face: Int = Typeface.NORMAL,
    val color: Int = Color.BLACK,
    val background: Int? = null,
    val alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    val mono: Boolean = false,
    val pre: Boolean = false,
    val underline: Boolean = false,
    val before: Boolean = false,
    val after: Boolean = false,
    val hidden: Boolean = false,
) {
    fun mark(
        text: SpannableStringBuilder,
        start: Int,
    ) {
        fun span(value: Any) = text.setSpan(value, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (size != 12) span(AbsoluteSizeSpan(size))
        if (face != Typeface.NORMAL) span(StyleSpan(face))
        if (mono) span(TypefaceSpan("monospace"))
        if (underline) span(UnderlineSpan())
        if (color != Color.BLACK) span(ForegroundColorSpan(color))
        if (background != null) span(BackgroundColorSpan(background))
    }
}

private val selectorPattern = Regex("([a-zA-Z][a-zA-Z0-9-]*|\\*)?([.#][a-zA-Z_][a-zA-Z0-9_-]*)?")
private val cssComment = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
private val headings = listOf("h1", "h2", "h3", "h4", "h5", "h6")
private val headingSizes = listOf(24, 20, 17, 15, 14, 13)

private data class ReportRule(
    val tag: String,
    val qualifier: String,
    val css: Map<String, String>,
) {
    val specificity =
        (if (tag.isEmpty() || tag == "*") 0 else 1) +
            when (qualifier.firstOrNull()) {
                '#' -> 100
                '.' -> 10
                else -> 0
            }

    fun matches(node: Element): Boolean =
        (tag.isEmpty() || tag == "*" || node.normalName() == tag) &&
            when (qualifier.firstOrNull()) {
                '#' -> node.id() == qualifier.drop(1)
                '.' -> node.hasClass(qualifier.drop(1))
                else -> true
            }
}

internal class ReportStyles(
    elements: List<Element>,
) {
    private val rules = mutableListOf<ReportRule>()

    init {
        var length = 0
        for (element in elements) {
            if (element.attr("media").lowercase() !in setOf("", "print", "all")) continue
            val css = element.data()
            length += css.length
            require(length <= 64_000) { "Report stylesheet exceeds size limit" }
            parseRules(cssComment.replace(css, ""), 0)
        }
        rules.sortBy { it.specificity }
    }

    private fun parseRules(
        css: String,
        depth: Int,
    ) {
        require(depth <= 4) { "Report stylesheet nesting exceeds limit" }
        var offset = 0
        while (offset < css.length) {
            val open = css.indexOf('{', offset)
            if (open < 0) {
                require(css.substring(offset).isBlank()) { "Unsupported or incomplete report stylesheet" }
                break
            }
            val selector = css.substring(offset, open).trim()
            var end = open + 1
            var braces = 1
            while (end < css.length && braces > 0) {
                when (css[end++]) {
                    '{' -> braces++
                    '}' -> braces--
                }
            }
            require(braces == 0) { "Malformed report stylesheet" }
            val body = css.substring(open + 1, end - 1)
            when (selector.lowercase()) {
                "@media print", "@media all" -> {
                    parseRules(body, depth + 1)
                }

                "@media screen" -> {
                    Unit
                }

                // Screen-only styles do not apply to this print document.
                else -> {
                    require(!selector.startsWith('@')) { "Unsupported report print CSS rule" }
                    addRules(selector, body)
                }
            }
            offset = end
        }
    }

    private fun addRules(
        selector: String,
        body: String,
    ) {
        val css = declarations(body)
        for (item in selector.split(',')) {
            require(
                "content" !in css || css["content"] in setOf("none", "normal"),
            ) { "Generated CSS content is not supported" }
            val match = requireNotNull(selectorPattern.matchEntire(item.trim())) { "Unsupported report CSS selector" }
            val (_, tag, qualifier) = match.groupValues
            rules += ReportRule(tag.lowercase(), qualifier, css)
            require(rules.size <= 256) { "Too many report style rules" }
        }
    }

    fun resolve(
        node: Element,
        parent: ReportStyle,
    ): ReportStyle {
        val tag = node.normalName()
        var base = parent.copy(before = false, after = false)
        val heading = headings.indexOf(tag)
        base =
            when {
                heading >= 0 -> base.copy(size = headingSizes[heading], face = base.face or Typeface.BOLD)
                tag in setOf("strong", "b", "th") -> base.copy(face = base.face or Typeface.BOLD)
                tag in setOf("em", "i") -> base.copy(face = base.face or Typeface.ITALIC)
                tag == "u" -> base.copy(underline = true)
                tag == "code" || tag == "pre" -> base.copy(mono = true, pre = base.pre || tag == "pre")
                else -> base
            }
        val css = mutableMapOf<String, String>()
        rules.forEach { if (it.matches(node)) css.putAll(it.css) }
        css.putAll(declarations(node.attr("style")))
        return if (css.isEmpty()) base else base.withCss(css)
    }
}

private fun declarations(raw: String): Map<String, String> {
    require(raw.length <= 16_384) { "Report CSS declaration exceeds limit" }
    if (raw.isBlank()) return emptyMap()
    return raw.split(';').filter { ':' in it }.associate {
        it.substringBefore(':').trim().lowercase() to
            it
                .substringAfter(':')
                .substringBefore("!important")
                .trim()
                .lowercase()
    }
}

private fun validateLayout(css: Map<String, String>) {
    require(
        css["display"] !in setOf("grid", "inline-grid", "flex", "inline-flex") &&
            css["position"] !in setOf("fixed", "absolute") &&
            css.keys.none { it in setOf("transform", "columns", "column-count") } &&
            css.values.none { "url(" in it || "gradient(" in it },
    ) { "Unsupported report CSS layout or external resource" }
}

private fun ReportStyle.fontFace(css: Map<String, String>): Int {
    val bold =
        when (css["font-weight"]) {
            "bold", "bolder", "600", "700", "800", "900" -> Typeface.BOLD
            "normal", "400" -> 0
            else -> face and Typeface.BOLD
        }
    val italic =
        when (css["font-style"]) {
            "italic", "oblique" -> Typeface.ITALIC
            "normal" -> 0
            else -> face and Typeface.ITALIC
        }
    return bold or italic
}

private fun ReportStyle.withCss(css: Map<String, String>): ReportStyle {
    validateLayout(css)
    return typography(css).copy(
        alignment =
            when (css["text-align"]) {
                "center" -> Layout.Alignment.ALIGN_CENTER
                "right", "end" -> Layout.Alignment.ALIGN_OPPOSITE
                "left", "start" -> Layout.Alignment.ALIGN_NORMAL
                else -> alignment
            },
        underline = underline || css["text-decoration"] == "underline",
        pre = pre || css["white-space"] in setOf("pre", "pre-wrap"),
        mono = mono || css["font-family"]?.contains("monospace") == true,
        before = (css["break-before"] ?: css["page-break-before"]) in setOf("page", "always"),
        after = (css["break-after"] ?: css["page-break-after"]) in setOf("page", "always"),
        hidden = css["display"] == "none" || css["visibility"] == "hidden",
    )
}

private fun ReportStyle.typography(css: Map<String, String>): ReportStyle =
    copy(
        size = css["font-size"]?.let { reportSize(it, size) } ?: size,
        face = fontFace(css),
        color = css["color"]?.let(::reportColor) ?: color,
        background = (css["background-color"] ?: css["background"])?.let(::reportColor) ?: background,
    )

private fun reportSize(
    raw: String,
    inherited: Int,
): Int {
    val (unit, scale) =
        when {
            raw.endsWith("pt") -> "pt" to 1f
            raw.endsWith("px") -> "px" to 0.75f
            raw.endsWith("em") -> "em" to inherited.toFloat()
            raw.endsWith('%') -> "%" to inherited / 100f
            else -> return inherited
        }
    return raw.removeSuffix(unit).toFloatOrNull()?.let { number ->
        val value = number * scale
        require(value in 1f..96f) { "Report font size exceeds supported range" }
        value.roundToInt()
    } ?: inherited
}

private fun reportColor(raw: String): Int? =
    when {
        raw == "transparent" -> {
            Color.TRANSPARENT
        }

        raw.startsWith('#') -> {
            cssHexColor(raw.drop(1))
        }

        else -> {
            try {
                raw.toColorInt()
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

private fun cssHexColor(digits: String): Int? {
    val expanded =
        when (digits.length) {
            3, 4 -> digits.map { "$it$it" }.joinToString("")
            6, 8 -> digits
            else -> return null
        }
    return expanded.takeIf { it.all { digit -> digit in '0'..'9' || digit in 'a'..'f' } }?.let {
        val rgb = it.take(6).toInt(16)
        val alpha = it.drop(6).ifEmpty { "ff" }.toInt(16)
        (alpha shl 24) or rgb
    }
}

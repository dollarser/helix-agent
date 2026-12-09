package com.hilex.app.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KnowledgeShareTitleTest {
    @Test fun titleLineSkipsLinksAndKeepsCaption() {
        val url = "https://example.org/entry?ref=shares#part"
        assertNull(sharedTitleLine("<$url>"))
        assertEquals("随手记录", sharedTitleLine("$url\n\n随手记录"))
        assertEquals("观察记录", sharedTitleLine("观察记录 — $url"))
    }

    @Test fun postSentenceOmitsAttributionAndPreservesPunctuation() {
        val url = "https://x.com/example/status/123"
        assertEquals("第一句。", postTitle("第一句。第二句。\n\n[X]($url)"))
        assertNull(postTitle("$url\n\n[X]($url)"))
    }

    @Test fun htmlUsesReadableHeadingWhenTitleOnlyContainsUrl() {
        val head = "<title>https://example.org</title><meta property='og:title' content='A &amp; B'>"
        assertEquals("A & B", sharedPageTitle("<html><head>$head</head></html>"))
    }
}

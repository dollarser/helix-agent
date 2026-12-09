package com.hilex.tools.android

import com.hilex.core.model.NoCancellation
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PublicXPostTest {
    private val url = "https://x.com/example/status/123"
    private val post = requireNotNull(PublicXPost.parse(url))
    private val body = "first &amp; second<br><br>中文 <a href='https://example.org/story_(post)?tag=(X)'>link</a>"

    @Test fun shareSelectsPostWithoutForwardingTrackingOrAdjacentText() {
        assertEquals(
            "HTTPS://mobile.twitter.com/example/status/123?s=20",
            PublicXPost.sharedUrl("参考 https://example.org 提到（HTTPS://mobile.twitter.com/example/status/123?s=20），看这里"),
        )
        assertEquals("https://x.com/i/web/status/20#ref", PublicXPost.sharedUrl("https://x.com/i/web/status/20#ref"))
        assertEquals("https://example.org/news", PublicXPost.sharedUrl("参考 https://example.org/news"))
        listOf(
            "https://x.com.example.org/example/status/123",
            "https://name@x.com/example/status/123",
            "$url/more",
            "${url}abc",
            "https://x.com:8888/example/status/123",
        ).forEach {
            assertNull(PublicXPost.parse(it))
        }
    }

    @Test fun returnsOnlyDecodedBodyAndVerifiedCanonicalCitation() {
        val markdown = fetch()
        assertEquals(
            "first & second\n\n中文 [link](https://example.org/story_%28post%29?tag=%28X%29)\n\n[X]($url)",
            markdown?.markdown,
        )
    }

    @Test fun rejectsLoginHttpAndIdentityFailuresAndUnreadableBodies() {
        listOf(
            "<title>Login</title>",
            "{}",
            json(body, citation = "${url}4"),
            json(body, canonical = "${url}4"),
            json(""),
            json("… <a href='https://t.co/id'>link</a>"),
            json("Show more"),
            json("<a href='https://example.org'>preview only</a>"),
            json("title <a href='$url'>read</a>"),
        ).forEach {
            assertNull(fetch(payload = it))
        }
        assertNull(fetch(truncated = true))
        assertNull(fetch(status = 404))
        assertNull(fetch(mediaType = "text/html"))
        assertNull(fetch(redirect = true))
        assertNull(
            post.preview(
                WebFetchTransport {
                    _,
                    _,
                    _,
                    ->
                    throw WebFetchFailure("egress-refused")
                },
                NoCancellation,
            ),
        )
    }

    @Test fun readableClippedPreviewRetainsTextLinkAndPartialStatusEvenForOldPosts() {
        val preview = requireNotNull(fetch(json("opening… <a href='https://t.co/id'>image</a>")))
        assertEquals("opening… [image](https://t.co/id)\n\n[X]($url)", preview.markdown)
        assertTrue(preview.mayBePartial)
        assertEquals(false, fetch()?.mayBePartial)
    }

    @Test fun noEllipsisDoesNotVerifyModernOrUnknownPostLength() {
        fun mayBePartial(id: String) = requireNotNull(PublicXPost.parse("https://x.com/i/status/$id")).embedMayBePartial
        assertEquals(false, mayBePartial("1623109351633846271"))
        assertTrue(mayBePartial("1623109351633846272"))
        assertTrue(mayBePartial("99999999999999999999"))
    }

    @Test fun officialAnonymousExamplesWhenRequested() {
        assumeTrue(System.getenv("VERIFY_PUBLIC_X_EXAMPLES") == "1")

        fun read(path: String) = requireNotNull(PublicXPost.parse("https://x.com/$path")).preview(NoCancellation)
        val lines = read("XDevelopers/status/1228393702244134912")?.markdown
        assertNotNull(lines)
        assertTrue(lines!!.contains("What did the developer write in their Valentine’s card?"))
        assertTrue(lines.contains("\n") && lines.contains("I = Love(You);") && lines.contains("\n}"))
        assertTrue(lines.endsWith("[X](https://x.com/XDevelopers/status/1228393702244134912)"))
        val links = read("Interior/status/507185938620219395")?.markdown
        assertNotNull(links)
        assertTrue(links!!.contains("[@YosemiteNPS](https://x.com/YosemiteNPS"))
        assertTrue(links.contains("HMhbyTg18X"))
        assertEquals(true, read("Subscriptions/status/1623411400545632256")?.mayBePartial)
        assertNull(read("XDevelopers/status/1"))
    }

    private fun json(
        body: String,
        citation: String = url,
        canonical: String = url,
    ) = buildJsonObject {
        put("url", canonical)
        put("provider_name", "X")
        put("type", "rich")
        put("html", "<blockquote class='twitter-tweet'><p>$body</p>—Example <a href='$citation'>date</a></blockquote>")
    }.toString()

    private fun fetch(
        payload: String = json(body),
        truncated: Boolean = false,
        status: Int = 200,
        mediaType: String = "application/json",
        redirect: Boolean = false,
    ) = post.preview(
        WebFetchTransport { endpoint, _, _ ->
            assertEquals(
                "https://publish.x.com/oembed?url=https%3A%2F%2Fx.com%2Fi%2Fstatus%2F123" +
                    "&omit_script=true&hide_thread=true",
                endpoint,
            )
            WebFetchPage(
                if (redirect) "https://example.org" else endpoint,
                status,
                mediaType,
                null,
                payload.toByteArray(),
                truncated,
                0,
            )
        },
        NoCancellation,
    )
}

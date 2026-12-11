package com.hilex.tools.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedWebPageTest {
    @Test
    fun classifiesPublicResponsesByStatusAndFinalDestination() {
        fun reason(
            url: String,
            status: Int = 200,
        ) = SharedWebPage(url, status, "<article>正文</article>").unavailableReason()
        assertEquals("page-access-denied", reason("https://www.zhihu.com/question/1", 403))
        assertEquals("page-verification", reason("https://mp.weixin.qq.com/mp/wappoc_appmsgcaptcha?redirect=article"))
        assertEquals("page-not-found", reason("https://www.xiaohongshu.com/404"))
        assertEquals("page-not-found", reason("https://example.org/article", 410))
        assertNull(reason("https://example.org/mp/wappoc_appmsgcaptcha"))
        assertNull(reason("https://mp.weixin.qq.com/s?article=1#part"))
    }
}

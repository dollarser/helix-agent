package com.hilex.feature.browser

import com.hilex.feature.browser.snapshot.SnapshotNode
import com.hilex.feature.browser.snapshot.UntrustedWebContent
import com.hilex.tools.browser.ActionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserClickReceiptTest {
    private val page = BrowserTab("tab", navigationGeneration = 4)
    private val loading = page.copy(url = "https://example.org/", isLoading = true)
    private val link = SnapshotNode(2, "a", "link", UntrustedWebContent("Go"), null, null, null, false, "token")
    private val receipt =
        """{"v":1,"nodeIndex":2,"tag":"a","role":"link","status":"performed","reason":"",""" +
            """"type":"","autocomplete":"","nameId":"","placeholder":""}"""

    @Test
    fun loadingAllowsOnlyAnOriginalClickReceipt() {
        val result = BrowserToolResultMapper.fixedResult(receipt, page, loading, link)
        assertEquals(receipt, result.raw)
        assertEquals(ActionStatus.PERFORMED, BrowserToolResultMapper.mapAction(result.raw, link.index).status)
        assertNull(BrowserToolResultMapper.fixedResult(receipt, page, loading, null).raw)
        assertEquals(receipt, BrowserToolResultMapper.fixedResult(receipt, page, page, null).raw)
    }

    @Test
    fun retiredOrReplacedPagesCannotConfirmEvenAValidClick() {
        val changed =
            listOf(
                null,
                loading.copy(id = "other"),
                loading.copy(stopped = true),
                page.copy(navigationGeneration = 5),
            )
        for (live in changed) {
            assertNull(BrowserToolResultMapper.fixedResult(receipt, page, live, link).raw)
        }
    }

    @Test
    fun missingMalformedMismatchedOrSensitiveReceiptsRemainUnknown() {
        val invalid =
            listOf(
                null,
                "null",
                "{",
                "{}",
                receipt.replace("performed", "error"),
                receipt.replace("link", "button"),
                receipt.replace(":2", ":3"),
                receipt.replace(":1", ":2"),
                receipt.replace("\"type\":\"\"", "\"type\":\"password\""),
                receipt.replace("\"type\":\"\"", "\"type\":{}"),
            )
        for (raw in invalid) {
            val result = BrowserToolResultMapper.fixedResult(raw, page, loading, link)
            assertEquals(ActionStatus.UNKNOWN, BrowserToolResultMapper.mapAction(result.raw, link.index).status)
        }
    }
}

package com.hilex.app.provider

import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireRequestRejectedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BuiltInGatewayContractTest {
    private fun request(
        body: String,
        url: String = BuiltInModel.GENERATION_URL,
    ) = WireRequest("POST", url, emptyMap(), body.toByteArray())

    @Test fun allowedImagesAndLongHistoriesReachTheWireUnmodified() {
        for (responses in listOf(false, true)) {
            val endpoint = if (responses) BuiltInModel.RESPONSES_URL else BuiltInModel.GENERATION_URL
            for (mime in listOf("png", "jpeg", "webp")) {
                val url = "data:image/$mime;base64,YQ=="
                val part =
                    if (responses) {
                        """{"type":"input_image","image_url":"$url"}"""
                    } else {
                        """{"type":"image_url","image_url":{"url":"$url"}}"""
                    }
                val key = if (responses) "input" else "messages"
                val images = List(9) { part }.joinToString(",")
                val body = """{"model":"gpt-6-luna","$key":[{"role":"user","content":[$images]}]}"""
                val wire = request(body, endpoint)
                BuiltInGatewayContract.validate(wire)
                assertEquals(body, requireNotNull(wire.body).toString(Charsets.UTF_8))
            }
        }
    }

    @Test fun unsupportedMediaReferencesAndMalformedImagesRemainRejected() {
        val parts =
            listOf(
                """{"type":"input_audio"}""",
                """{"type":"file"}""",
                """{"type":"image_url"}""",
                """{"type":"image_url","image_url":{"url":"https://example.com/a.png"}}""",
                """{"type":"image_url","image_url":{"url":"data:image/svg+xml;base64,YQ=="}}""",
                """{"type":"image_url","image_url":{"url":"data:image/png;base64,"}}""",
                """{"type":"input_image","image_url":"data:image/png;base64,YQ=="}""",
            )
        for (part in parts) {
            val error =
                assertThrows(WireRequestRejectedException::class.java) {
                    BuiltInGatewayContract.validate(
                        request("""{"model":"gpt-6-luna","messages":[{"content":[$part]}] }"""),
                    )
                }
            assertEquals(WireRequestRejectedException.Reason.UNSUPPORTED_MEDIA, error.reason)
        }
        assertThrows(WireRequestRejectedException::class.java) {
            BuiltInGatewayContract.validate(
                request(
                    """{"model":"gpt-6-luna","input":[{"content":[{"type":"input_file","file_id":"file-x"}]}]}""",
                    BuiltInModel.RESPONSES_URL,
                ),
            )
        }
    }
}

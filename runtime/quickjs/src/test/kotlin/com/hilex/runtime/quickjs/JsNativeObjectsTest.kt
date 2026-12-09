package com.hilex.runtime.quickjs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JsNativeObjectsTest {
    private fun JsNativeObjects.invoke(request: String) = invoke(Json.parseToJsonElement(request).jsonObject)

    @Test fun publicMethodsUseExactTypesAndOpaqueHandles() {
        val host = JsNativeObjects("context")
        val handle =
            host.invoke(
                """{"op":"create","type":"java.lang.StringBuilder"}""",
            )
        host.invoke(
            Json
                .parseToJsonElement(
                    """{"op":"call","target":$handle,"method":"append",
                        "types":["java.lang.String"],"args":["hello"]}""",
                ).jsonObject,
        )
        assertEquals(
            "\"hello\"",
            host
                .invoke(
                    """{"op":"call","target":$handle,"method":"toString"}""",
                ).toString(),
        )
        host.invoke("""{"op":"release","target":$handle}""")
        val released =
            assertThrows(IllegalStateException::class.java) {
                host.invoke("""{"op":"call","target":$handle,"method":"toString"}""")
            }
        assertEquals("Unknown native object", released.message)
    }

    @Test fun classNameReceiverExplainsInstanceAndStaticCalls() {
        val host = JsNativeObjects("context")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                host.invoke(
                    """{"op":"call","target":"java.util.Base64","method":"getEncoder"}""",
                )
            }
        assertTrue(error.message.orEmpty().contains("handle"))
        assertTrue(error.message.orEmpty().contains("staticCall"))
        val encoder =
            host.invoke(
                """{"op":"staticCall","type":"java.util.Base64","method":"getEncoder"}""",
            )
        assertTrue("\$ref" in encoder.jsonObject)
        assertEquals(
            "\"QQ==\"",
            host
                .invoke(
                    """{"op":"call","target":$encoder,"method":"encodeToString",
                        "types":["byte[]"],"args":[[65]]}""",
                ).toString(),
        )
    }

    @Test fun argumentMismatchPrecedesReceiverDiagnostic() {
        val host = JsNativeObjects("context")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                host.invoke(
                    """{"op":"call","target":"java.lang.Math","method":"abs","types":["int"]}""",
                )
            }
        assertEquals("Parameter types and arguments must match", error.message)
    }

    @Test fun numericArgumentsDoNotSelectAnUnrelatedOverload() {
        val host = JsNativeObjects("context")
        assertEquals(
            "7",
            host
                .invoke(
                    Json
                        .parseToJsonElement(
                            """{"op":"staticCall","type":"java.lang.Math","method":"max",
                                "types":["int","int"],"args":[2,7]}""",
                        ).jsonObject,
                ).toString(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            host.invoke(
                Json
                    .parseToJsonElement(
                        """{"op":"staticCall","type":"java.lang.Math","method":"max","types":["int"],"args":[]}""",
                    ).jsonObject,
            )
        }
    }
}

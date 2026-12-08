package com.hilex.app.search

import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.builtInConfig
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.SecretAlias
import com.hilex.core.model.ToolName
import com.hilex.provider.api.ProviderConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeWebSearchAdmissionTest {
    private val search = ModelToolSchema(ToolName("web_search"), "Search", """{"type":"object"}""")
    private val fetch = ModelToolSchema(ToolName("web_fetch"), "Fetch", """{"type":"object"}""")
    private val request =
        TurnContextRequest(
            "owner-model",
            listOf(ModelMessage(ModelRole.USER, "research")),
            listOf(search, fetch),
            2000,
            ReasoningEffort.OFF,
        )

    private fun config(
        endpoint: String = "https://api.openai.com/v1",
        protocol: ProviderProtocol = ProviderProtocol.OPENAI_RESPONSES,
    ) = ProviderConfig(
        "fixture",
        "Fixture",
        protocol,
        NormalizedEndpoint.parse(endpoint),
        "owner-model",
        emptyMap(),
        SecretAlias("fixture"),
        "{}",
    )

    private suspend fun apply(
        request: TurnContextRequest,
        config: ProviderConfig,
        enabled: Boolean,
        declares: suspend (String) -> Boolean = { false },
    ): TurnContextRequest {
        val direct = NativeWebSearchAdmission.directNames(request.model, config, enabled, declares)
        return NativeWebSearchAdmission.apply(request, direct)
    }

    @Test fun firstRequestSelectsDeclaredLunaSearchWithoutDiscovery() =
        runBlocking {
            val names = NativeWebSearchAdmission.directNames(BuiltInModel.MODEL_ID, builtInConfig(), true) { true }
            val defaults =
                com.hilex.app.chat.ModelToolExposureOrder
                    .defaultNames(emptySet()) + names
            val discovery =
                com.hilex.app.mcp
                    .McpToolDiscovery(
                        com.hilex.tools.framework
                            .ToolRegistry(),
                    )
            val descriptor =
                com.hilex.tools.android.WebSearchTool
                    .descriptor()
            val visible = discovery.visible("new-session", listOf(descriptor), defaults).map { it.name }
            val first = request.copy(tools = request.tools.filter { it.name in visible })
            assertTrue(NativeWebSearchAdmission.apply(first, names).nativeWebSearch)
            assertTrue(NativeWebSearchAdmission.apply(first, names).tools.isEmpty())
        }

    @Test fun explicitOptInKeepsModelAndRemovesDuplicateLocalSearch() =
        runBlocking {
            val result = apply(request, config(), true)
            assertTrue(result.nativeWebSearch)
            assertTrue(result.modelRequest().nativeWebSearch)
            assertEquals("owner-model", result.model)
            assertEquals(listOf(fetch), result.tools)
            assertFalse(apply(request, config(), false).nativeWebSearch)
        }

    @Test fun sessionDisabledOrModeFilteredSearchIsNotReintroduced() =
        runBlocking {
            val filtered = request.copy(tools = listOf(fetch))
            assertFalse(apply(filtered, config(), true).nativeWebSearch)
            assertEquals(filtered.tools, apply(filtered, config(), true).tools)
        }

    @Test fun compatibleEndpointAndChatProtocolDoNotInheritCapability() =
        runBlocking {
            for (endpoint in listOf(
                "https://proxy.example/v1",
                "http://api.openai.com/v1",
                "https://api.openai.com:8443/v1",
                "https://api.openai.com/other",
            )) {
                val result = apply(request, config(endpoint), true)
                assertFalse(endpoint, result.nativeWebSearch)
                assertEquals(request.tools, result.tools)
            }
            assertFalse(
                apply(
                    request,
                    config(protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS),
                    true,
                ).nativeWebSearch,
            )
        }

    @Test fun onlyDeclaredBundledLunaMaySearchWithPolicyAndOptIn() =
        runBlocking {
            val luna = request.copy(model = BuiltInModel.MODEL_ID)
            val bundled = builtInConfig()
            assertTrue(apply(luna, bundled, true) { true }.nativeWebSearch)
            assertFalse(apply(luna, bundled, true) { false }.nativeWebSearch)
            val unexpected: suspend (String) -> Boolean = { error("unnecessary catalog lookup") }
            assertFalse(apply(luna, bundled, false, unexpected).nativeWebSearch)
            val filtered = luna.copy(tools = emptyList())
            assertFalse(apply(filtered, bundled, true) { true }.nativeWebSearch)
            assertFalse(apply(request, bundled, true, unexpected).nativeWebSearch)
            val custom = config(BuiltInModel.API_ROOT)
            assertFalse(apply(luna, custom, true, unexpected).nativeWebSearch)
        }
}

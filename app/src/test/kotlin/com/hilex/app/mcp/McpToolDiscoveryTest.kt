package com.hilex.app.mcp

import com.hilex.app.application.tools.FileToolArguments
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.plugin.InstalledPlugin
import com.hilex.app.plugin.PluginEndpointBindings
import com.hilex.app.plugin.mcpEndpointAliases
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ModelToolBindings
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.extensions.plugin.PluginEndpoint
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import com.hilex.extensions.skills.SkillTools
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.RemoteToolNames
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class McpToolDiscoveryTest {
    @Test fun localOperationsMatchTheirFullNamesAndRemoteNamesStayQualified() {
        val files = search.copy(name = ToolName("files_archive"), description = "Create ZIP")
        val session = search.copy(name = ToolName("session_archive"), description = "Archive conversation")
        val remote =
            search.copy(
                name = RemoteToolNames.mcp("catalog", "files_archive"),
                description = "Remote archive",
                origin = ToolOrigin.McpOrigin("catalog", "2025-03-26", "a".repeat(64)),
                operationClass = ToolOperationClass.NETWORK,
            )
        listOf(files, session, remote).forEach(::registerFixture)
        assertEquals(listOf(files), discovery.search("s", "压缩", 8))
        assertEquals(listOf(session), discovery.search("s", "归档会话", 8))
        assertEquals(listOf(remote), discovery.search("s", remote.name.value, 1, source = "mcp:catalog"))
        assertTrue(discovery.search("s", "压缩", 8, source = "mcp:catalog").isEmpty())
    }

    @Test fun skillSearchUsesPublicSelectorsAndLogHintsUseReturnedNames() {
        val reader = SkillTools.descriptors().single { it.name.value == "skills_read" }
        val fields = ToolDiscoveryMetadata.of(reader).fieldNames
        assertTrue(fields.containsAll(listOf("skill", "path")))
        assertTrue(fields.intersect(setOf("ownerid", "source", "name")).isEmpty())
        val schema = ToolModelSchemaProjection.project(search).inputSchemaJson
        assertTrue("logReadTool" in schema)
        assertFalse("use read_log" in schema)
    }

    @Test fun groupedSettingsAndDeviceToolsRemainDiscoverableInChinese() {
        registerFixture(
            com.hilex.app.settings.HelixSettingsTool
                .descriptor(),
        )
        registerFixture(
            com.hilex.tools.android.ClipboardReadTool
                .descriptor(),
        )
        assertTrue(discovery.search("s", "设置 配置", 8).any { it.name.value == "settings_inspect" })
        assertTrue(discovery.search("s", "剪贴板", 8).any { it.name.value == "device_clipboard_read" })
    }

    @Test fun providerSetupAndPermissionRequestsCanBeFoundByIntent() {
        val provider =
            com.hilex.app.provider.ProviderSetupTool
                .descriptor()
        val permission =
            com.hilex.app.tool.DevicePermissionTool
                .descriptor()
        val status =
            com.hilex.app.tool.DevicePermissionStatusTool
                .descriptor()
        listOf(
            provider,
            permission,
            status,
            com.hilex.app.tool.DevicePageTool
                .descriptor(),
        ).forEach(::registerFixture)
        assertEquals(listOf(status), discovery.search("s", "权限状态", 1))
        for (query in listOf("供应商", "API Key", "订阅登录")) {
            assertEquals(listOf(provider), discovery.search("s", query, 1))
        }
        for (query in listOf("麦克风权限", "录音权限", "Shizuku权限")) {
            assertEquals(setOf(permission, status), discovery.search("s", query, 8).toSet())
            assertEquals(listOf(status), discovery.search("s", "查询$query", 1))
            assertEquals(listOf(permission), discovery.search("s", "申请$query", 1))
        }
        for (query in listOf("申请无障碍", "申请发送通知权限", "申请读取通知权限")) {
            assertEquals(listOf(permission), discovery.search("s", query, 1))
        }
        for (query in listOf("查询发送通知权限", "查询读取通知权限")) {
            assertEquals(listOf(status), discovery.search("s", query, 1))
        }
    }

    @Test fun providerDiscoveryIndexesSubscriptionsOfferedByTheBuild() {
        val provider =
            com.hilex.app.provider.ProviderSetupTool
                .descriptor(listOf("subscription-codex"))
        registerFixture(provider)
        assertEquals(listOf(provider), discovery.search("s", "Codex", 1))
        assertTrue(discovery.search("s", "Copilot", 1).isEmpty())
    }

    @Test fun standaloneQuestionToolKeepsItsShortNameAndDiscoveryCategory() {
        registerFixture(
            com.hilex.app.chat.UserQuestionTool
                .descriptor(),
        )
        assertTrue(discovery.search("s", "询问 用户", 8).any { it.name.value == "ask_user" })
        assertEquals(
            "user",
            ToolDiscoveryMetadata
                .of(
                    com.hilex.app.chat.UserQuestionTool
                        .descriptor(),
                ).category,
        )
    }

    @Test fun sessionHistoryCanBeDiscoveredInChineseWithoutDefaultOrCrossSessionExposure() {
        com.hilex.app.chat.SessionToolDescriptors.names.forEach {
            registerFixture(
                com.hilex.app.chat.SessionToolDescriptors
                    .descriptor(it),
            )
        }
        val defaults =
            com.hilex.app.chat.ModelToolExposureOrder
                .defaultNames(emptySet())
        assertFalse(discovery.visible("s", registry.all(), defaults).any { it.name.value.startsWith("session_") })
        val matches = discovery.search("s", "会话 历史", 8)
        assertTrue(matches.any { it.name.value == "session_history" })
        assertTrue(discovery.visible("s", registry.all(), defaults).any { it.name.value == "session_history" })
        assertFalse(discovery.visible("other", registry.all(), defaults).any { it.name.value.startsWith("session_") })
    }

    @Test fun growingSkillNameEnumRecostsTheRecentWorksetWithoutDroppingTheNewMatch() {
        val reader =
            SkillTools
                .descriptors()
                .single { it.name.value == "skills_read" }
        val list =
            SkillTools
                .descriptors()
                .single { it.name.value == "skills_list" }
        listOf(reader, list).forEach(::registerFixture)
        val key =
            SkillKey(
                SkillSource.BUILT_IN,
                "guide",
            )
        val small = mapOf(key.name to key)
        val large =
            (1..1600).associate { i ->
                val name = "guide-${"a".repeat(40)}-$i"
                name to key.copy(name = name)
            }
        discovery.visible("s", registry.all(), skillSelectors = small)
        discovery.search("s", "skills_read", 1)
        discovery.search("s", "skills_list", 1)
        assertTrue(reader in discovery.visible("s", registry.all(), skillSelectors = small))
        assertEquals(listOf(search, list), discovery.visible("s", registry.all(), skillSelectors = large))
        discovery.search("s", "skills_read", 1)
        assertEquals(listOf(search, reader), discovery.visible("s", registry.all(), skillSelectors = large))
        discovery.search("s", "skills_list", 1)
        assertEquals(listOf(search, list), discovery.visible("s", registry.all(), skillSelectors = large))
    }

    @Test fun skillReadersAndManagementCanBeDiscoveredWithoutEagerSchemas() {
        SkillTools
            .descriptors()
            .forEach(::registerFixture)
        val all = registry.all()
        val key =
            SkillKey(
                SkillSource.BUILT_IN,
                "guide",
            )
        val selectors = mapOf(key.name to key)
        assertEquals(listOf(search), discovery.visible("s", all, skillSelectors = selectors))
        for (name in listOf("skills_list", "skills_enable", "skills_read")) {
            assertEquals(listOf(name), discovery.search("s", name, 1).map { it.name.value })
            assertTrue(discovery.visible("s", all, skillSelectors = selectors).any { it.name.value == name })
        }
        assertEquals(listOf(search), discovery.visible("other", all))
        assertTrue(discovery.search("other", "skills_read", 1).isEmpty())
        val revised = discovery.visible("s", all, all.map { it.name.value }.toSet()).map { it.name.value }
        assertTrue("skills_list" in revised && "skills_enable" in revised)
        for (name in listOf("skills_read", "skills_scripts")) {
            assertFalse(name in revised)
            assertTrue(discovery.search("s", name, 1).isEmpty())
        }
    }

    @Test fun discoveringGoalMutationLoadsOnlyItsAdmittedReadPrerequisiteInThatSession() {
        com.hilex.app.goal.GoalLifecycleTools
            .register(registry) { error("Discovery must not execute a tool") }
        val all = registry.all()
        for (name in listOf("goal_create", "goal_update")) {
            val session = "test-$name"
            assertEquals(listOf(search), discovery.visible(session, all))
            assertEquals(listOf(name), discovery.search(session, name, 4).map { it.name.value })
            val exposed = discovery.visible(session, all).map { it.name.value }.toSet()
            assertEquals(setOf("tools_search", name, "goal_get"), exposed)
        }
        discovery.visible("progress", all)
        assertEquals(
            "goal_update",
            discovery
                .search("progress", "汇报进度", 1)
                .single()
                .name.value,
        )
        val admitted = all.filterNot { it.name.value == "goal_get" }
        discovery.visible("restricted", admitted)
        discovery.search("restricted", "goal_update", 4)
        assertFalse(discovery.visible("restricted", admitted).any { it.name.value == "goal_get" })
        assertEquals(listOf(search), discovery.visible("other", all))
    }

    @Test fun sharedConversationLookupDiscoversTargetDirectoryWithoutDefaultExposure() {
        com.hilex.app.chat.SessionToolDescriptors.names.forEach {
            registerFixture(
                com.hilex.app.chat.SessionToolDescriptors
                    .descriptor(it),
            )
        }
        val matches = discovery.search("s", "another shared conversation", 4)
        assertTrue(matches.any { it.name.value == "session_list" })
        assertFalse(discovery.visible("other", registry.all(), emptySet()).any { it.name.value == "session_list" })
    }

    @Test fun fileSearchToolsKeepFileCategoryAndRespectAvailability() {
        val glob =
            com.hilex.tools.files.GlobTool
                .descriptor()
        val grep =
            com.hilex.tools.files.GrepTool
                .descriptor()
        listOf(glob, grep).forEach(::registerFixture)
        discovery.visible("s", registry.all())
        for (tool in listOf(glob, grep)) {
            assertEquals("files", ToolDiscoveryMetadata.of(tool).category)
            assertEquals(listOf(tool), discovery.search("s", tool.name.value, 8, category = "files"))
        }
        assertTrue(discovery.search("s", "内容 搜索", 8, category = "files").contains(grep))
        assertTrue(discovery.search("s", "文件名 通配", 8, category = "files").contains(glob))
        val filtered = McpToolDiscovery(registry) { _, tool -> tool != grep }
        assertTrue(filtered.search("s", "grep", 8, category = "files").isEmpty())
        assertTrue(discovery.search("s", "glob", 8, category = "browser").isEmpty())
    }

    private val registry = ToolRegistry()

    private val discovery = McpToolDiscovery(registry).also { it.register(registry) }
    private val search = requireNotNull(registry.resolveLatest(ToolName("tools_search")))

    private val fixtureExecutor =
        object : com.hilex.tools.framework.ToolExecutor {
            override fun execute(call: ExecutableToolCall) =
                ToolExecutorResult.Completed(kotlinx.serialization.json.buildJsonObject {})
        }

    private fun registerFixture(descriptor: ToolDescriptor) = registry.register(descriptor, fixtureExecutor)

    private fun replaceCatalog(
        server: String,
        descriptors: List<ToolDescriptor>,
    ) = registry.replaceMcpServer(
        server,
        descriptors.map {
            com.hilex.tools.framework
                .ToolBinding(it, fixtureExecutor)
        },
    )

    private fun remote(index: Int): ToolDescriptor =
        search.copy(
            name = ToolName("mcp_catalog_tool_$index"),
            description = "catalog operation $index",
            modelInputOverride = null,
            operationClass = ToolOperationClass.NETWORK,
            origin = ToolOrigin.McpOrigin("catalog", "2025-03-26", "a".repeat(64)),
        )

    private fun catalog(count: Int = 500) = replaceCatalog("catalog", (0 until count).map(::remote))

    @Test fun discoveredMaximumLengthDescriptionRemainsValidAcrossRequests() {
        val tool = search.copy(name = ToolName("bash"), description = "x".repeat(1024))
        registerFixture(tool)
        val defaults =
            com.hilex.app.chat.ModelToolExposureOrder
                .defaultNames(emptySet())
        assertFalse(tool in discovery.visible("session", registry.all(), defaults))
        assertEquals(listOf(tool), discovery.search("session", "bash", 1))
        repeat(3) {
            val loaded = discovery.visible("session", registry.all(), defaults)
            assertTrue(tool in loaded)
            loaded.forEach { descriptor ->
                com.hilex.app.application.tools.FileToolArguments
                    .modelSchema(descriptor)
            }
            assertEquals(
                tool.description,
                com.hilex.app.application.tools.FileToolArguments
                    .modelSchema(tool)
                    .description,
            )
        }
        assertFalse(tool in discovery.visible("other-session", registry.all(), defaults))
    }

    @Test fun bashDiscoveryAndRequestResolveTheSameBuiltInBinding() {
        val shell =
            search.copy(
                name = ToolName("bash"),
                operationClass = ToolOperationClass.CODE_EXECUTION,
                executionTarget = ExecutionTargetType.LOCAL_PROOT,
            )
        registerFixture(shell)
        val ref = requireNotNull(registry.resolveLatestBinding("bash")).ref
        val model = ToolModelSchemaProjection.project(shell).copy(bindingRef = ref)
        val request = ModelToolBindings(listOf(model))
        assertEquals(ref, request.resolve("bash"))
        assertNull(request.resolve("code_linux_run"))
        assertNull(registry.resolveLatestBinding("code_linux_run"))
        val result = executeSearch(registry, """{"query":"bash","limit":1}""")
        val match =
            result
                .getValue("tools")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("bash", match.getValue("name").jsonPrimitive.content)
        assertTrue(shell in discovery.visible("session", registry.all()))
        assertFalse(shell in discovery.visible("other", registry.all()))
    }

    @Test fun conflictingBashRegistrationPreservesTheBindingAndReplacementCannotRetargetAFrozenRequest() {
        val tools = ToolRegistry()
        val shell = search.copy(name = ToolName("bash"), executionTarget = ExecutionTargetType.LOCAL_PROOT)
        tools.register(shell, fixtureExecutor)
        val original = requireNotNull(tools.resolveLatestBinding("bash"))
        val schema = ToolModelSchemaProjection.project(shell).copy(bindingRef = original.ref)
        val request = ModelToolBindings(listOf(schema))
        val changed = shell.copy(description = "Replacement command")
        assertThrows(IllegalArgumentException::class.java) { tools.register(changed, fixtureExecutor) }
        assertEquals(original, tools.resolveLatestBinding("bash"))

        val replacement =
            tools.replaceOwner(original.ref.owner, listOf(original.binding.copy(descriptor = changed))).single()
        assertEquals(replacement, tools.resolveLatestBinding("bash"))
        assertEquals(original.ref, request.resolve("bash"))
        assertNull(tools.resolveBinding(original.ref))
    }

    @Test fun optionalBuiltInNeedsDiscoveryAndNeverLeaksAcrossSessions() {
        val time = search.copy(name = ToolName("time_now"), description = "Current time")
        registerFixture(time)
        val defaults =
            com.hilex.app.chat.ModelToolExposureOrder
                .defaultNames(emptySet())
        assertFalse(time in discovery.visible("session", registry.all(), defaults))
        assertEquals(listOf(time), discovery.search("session", "time_now", 1))
        assertTrue(time in discovery.visible("session", registry.all(), defaults))
        assertFalse(time in discovery.visible("another-session", registry.all(), defaults))
    }

    @Test fun searchChecksAvailabilityOnlyForMatchingCandidatesUntilWindowIsFull() {
        catalog()
        val checked = mutableListOf<String>()
        val filtered =
            McpToolDiscovery(registry) { _, descriptor ->
                checked += descriptor.name.value
                descriptor.name.value != "mcp_catalog_tool_0"
            }
        assertEquals(listOf(remote(499)), filtered.search("session", "tool_499", 1))
        assertEquals(listOf("mcp_catalog_tool_499"), checked)
        checked.clear()
        assertEquals(listOf(remote(1)), filtered.search("session", "catalog", 1))
        assertEquals(listOf("mcp_catalog_tool_0", "mcp_catalog_tool_1", "mcp_catalog_tool_499"), checked)
    }

    @Test fun exactNameAndNameMatchesRankAheadOfDescriptionMentions() {
        val exact = search.copy(name = ToolName("files_archive"), description = "Create an archive")
        val mention = search.copy(name = ToolName("aaa_helper"), description = "Use files_archive to archive files")
        registerFixture(exact)
        registerFixture(mention)
        assertEquals(listOf(exact), discovery.search("session", "files_archive", 1))
        assertEquals(listOf(exact), discovery.search("session", "files_archive", 16))
        assertEquals(exact, discovery.search("session", "archive", 2).first())
    }

    @Test fun copiedSourceSelectsOnlyThatCatalogOwner() {
        val upper = registerIssueTool("Notes")
        val lower = registerIssueTool("notes")
        discovery.visible("session", listOf(upper, lower))
        val sources = requireNotNull(discovery.catalog("session")).entries.map { it.source }.toSet()
        assertEquals(setOf("mcp:Notes", "mcp:notes"), sources)
        for (query in listOf("create_issue", "mcp__notes__create_issue")) {
            assertEquals(listOf(lower), discovery.search("session", query, 1, source = "mcp:notes"))
            assertEquals(listOf(upper), discovery.search("session", query, 16, source = "mcp:Notes"))
        }
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor != lower }
        assertTrue(filtered.search("session", "create_issue", 1, source = "mcp:notes").isEmpty())
    }

    @Test fun exactDisabledToolDoesNotDiscoverAnUnrelatedSubstitute() {
        val mkdir = search.copy(name = ToolName("files_mkdir"), description = "Create a directory")
        val other = search.copy(name = ToolName("code_helper"), description = "Alternative to files_mkdir")
        registerFixture(mkdir)
        registerFixture(other)
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor != mkdir }
        assertTrue(filtered.search("session", "files_mkdir", 16).isEmpty())
    }

    @Test fun workspaceDirectoryCreationIsDefaultButStillSubjectToAdmission() {
        val mkdir = search.copy(name = ToolName("files_mkdir"), description = "Create a directory")
        registerFixture(mkdir)
        val defaults =
            com.hilex.app.chat.ModelToolExposureOrder
                .defaultNames(emptySet())
        assertTrue(mkdir in discovery.visible("session", registry.all(), defaults))
        assertFalse(mkdir in discovery.visible("session", listOf(search), defaults))
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor != mkdir }
        assertFalse(mkdir in filtered.visible("session", registry.all(), defaults))
    }

    @Test fun compositeQueryFallsBackToRankedPartialMatches() {
        val click = search.copy(name = ToolName("android_mobile_click"), description = "Click Android UI controls")
        val capture = search.copy(name = ToolName("android_screen_capture"), description = "Capture the Android screen")
        val weak = search.copy(name = ToolName("misc_screen_helper"), description = "Screen helper")
        registerFixture(click)
        registerFixture(capture)
        registerFixture(weak)

        val found = discovery.search("session", "android ui click screen", 3)

        assertEquals(listOf(click, capture, weak), found)
    }

    @Test fun completeTermMatchesRankFirstWithoutHidingComplementaryPartialMatches() {
        val complete =
            search.copy(
                name = ToolName("android_mobile_click"),
                description = "Click a button on Android UI",
            )
        val partial = search.copy(name = ToolName("android_screen"), description = "Inspect Android UI")
        registerFixture(complete)
        registerFixture(partial)

        val found = discovery.search("session", "android ui click", 2)

        assertEquals(listOf(complete, partial), found)
        assertTrue(partial in discovery.visible("session", registry.all()))
    }

    @Test fun unavailableCompleteMatchesStillAllowAvailablePartialDiscovery() {
        val complete =
            search.copy(
                name = ToolName("android_mobile_click"),
                description = "Click a button on Android UI",
            )
        val partial = search.copy(name = ToolName("android_screen"), description = "Inspect Android UI")
        listOf(complete, partial).forEach(::registerFixture)
        val filtered = McpToolDiscovery(registry) { _, tool -> tool != complete }
        assertEquals(listOf(partial), filtered.search("session", "android ui click", 8))
        assertEquals(listOf(search, partial), filtered.visible("session", registry.all()))
    }

    @Test fun englishWholeWordsRankBeforeButDoNotHideSubstringMatches() {
        val execute = search.copy(name = ToolName("sample_execute"), description = "Execute a command")
        val download = search.copy(name = ToolName("browser_download"), description = "Download executable files")
        val done = search.copy(name = ToolName("plan_submit"), description = "Record previously executed steps")
        listOf(execute, download, done).forEach(::registerFixture)
        assertEquals(listOf(execute, done), discovery.search("session", "execute", 8))
        assertEquals(listOf(download), discovery.search("session", "executable", 8))
    }

    @Test fun underscoreNameComponentsRankBeforeLongerNumbersAndExactNamesRemainPrecise() {
        // These are synthetic operation tools, not copies of tools_search's parameter descriptions.
        val fixture = search.copy(inputSchema = Json.parseToJsonElement("{}").jsonObject)
        val issue = fixture.copy(name = ToolName("sample_create_issue"), description = "Create a record")
        val log = fixture.copy(name = ToolName("sample_read_log"), description = "Inspect saved output")
        val exact = fixture.copy(name = ToolName("sample_tool_49"), description = "Inspect a record")
        val longer = fixture.copy(name = ToolName("sample_tool_499"), description = "Inspect a record")
        listOf(issue, log, exact, longer).forEach(::registerFixture)
        assertEquals(listOf(issue), discovery.search("s", "issue", 8))
        assertEquals(listOf(log), discovery.search("s", "read log", 8))
        assertEquals(listOf(exact, longer), discovery.search("s", "tool_49", 8))
        assertEquals(listOf(exact), discovery.search("s", "sample_tool_49", 8))
    }

    @Test fun camelCaseSchemaFieldFragmentsRemainDiscoverableWithoutDescriptionMatches() {
        val tool =
            search.copy(
                name = ToolName("sample_inspect"),
                description = "Inspect a record",
                inputSchema =
                    Json
                        .parseToJsonElement(
                            """{"type":"object","properties":{"maxOutputTokens":{"type":"integer"}}}""",
                        ).jsonObject,
            )
        registerFixture(tool)
        assertEquals(listOf(tool), discovery.search("s", "output", 8))
        assertEquals(listOf(tool), discovery.search("s", "output tokens", 8))
        assertEquals(listOf(tool), discovery.search("s", "maxOutputTokens", 8))
    }

    @Test fun missCannotRetainReplacedOrDisabledBindings() {
        catalog()
        var enabled = true
        val filtered = McpToolDiscovery(registry) { _, _ -> enabled }
        filtered.search("session", "tool_499", 1)
        enabled = false
        assertTrue(filtered.search("session", "absent", 1).isEmpty())
        enabled = true
        assertEquals(listOf(search), filtered.visible("session", registry.all()))
        filtered.search("session", "tool_499", 1)
        replaceCatalog("catalog", listOf(remote(499).copy(description = "replacement")))
        filtered.search("session", "absent", 1)
        // Add a large directory to avoid the independent small-catalog automatic exposure.
        replaceCatalog("catalog", (0 until 500).map { remote(it).copy(description = "replacement") })
        assertEquals(listOf(search), filtered.visible("session", registry.all()))
    }

    @Test
    fun lateCatalogToolIsDiscoverableWithoutExposingAllSchemas() {
        catalog()
        assertEquals(listOf(search), discovery.visible("session", registry.all()))
        val found = discovery.search("session", "tool_499", 8)
        assertEquals(listOf("mcp_catalog_tool_499"), found.map { it.name.value })
        assertEquals(listOf(search) + found, discovery.visible("session", registry.all()))
        assertEquals(listOf(search), discovery.visible("other", registry.all()))
    }

    @Test
    fun requestedLimitCapsResultsWithoutRejectingLargerIntegers() {
        catalog(24)

        fun tools(limit: String = ""): JsonArray {
            val args = """{"query":"catalog"$limit}"""
            val validation = ToolSchemaValidator.validate(search.inputSchema, Json.parseToJsonElement(args))
            assertEquals(ToolSchemaValidation.Valid, validation)
            return executeSearch(registry, args).getValue("tools").jsonArray
        }

        val full = tools(",\"limit\":16")
        assertEquals(16, full.size)
        assertEquals(full.take(8), tools().toList())
        assertEquals(full.take(5), tools(",\"limit\":5").toList())
        for (number in listOf("20", "1e100")) {
            assertEquals(full, tools(",\"limit\":$number"))
        }
        for (invalid in listOf("0", "-1", "1.5", "\"20\"")) {
            val args = Json.parseToJsonElement("""{"query":"catalog","limit":$invalid}""")
            assertFalse(ToolSchemaValidator.validate(search.inputSchema, args) == ToolSchemaValidation.Valid)
        }
    }

    @Test
    fun discoveryAndLoadedWindowSurviveTheModelToolLimit() {
        catalog()
        val other = (0 until 160).map { search.copy(name = ToolName("local_tool_$it")) }
        val admitted = other + registry.all()
        assertTrue(search in discovery.visible("session", admitted))
        val found = discovery.search("session", "catalog", McpToolDiscovery.WINDOW)
        val exposed = discovery.visible("session", admitted)
        assertTrue(search in exposed)
        assertTrue(exposed.containsAll(found))
        assertEquals(exposed.size, exposed.distinctBy { it.name }.size)
    }

    @Test
    fun searchedSmallCatalogToolAlsoSurvivesTheModelToolLimit() {
        catalog(3)
        val other = (0 until 160).map { search.copy(name = ToolName("local_tool_$it")) }
        val found = discovery.search("session", "tool_2", 1).single()
        assertTrue(found in discovery.visible("session", other + registry.all()))
        assertFalse(found in discovery.visible("session", other + listOf(search)))
    }

    @Test
    fun separateSearchesRetainRelatedValidCapabilitiesWithoutSharingAcrossSessions() {
        val start = search.copy(name = ToolName("code_job_start"), description = "Start a background job")
        val await = search.copy(name = ToolName("jobs_await"), description = "Await a background job")
        registerFixture(start)
        registerFixture(await)
        assertEquals(listOf(start), discovery.search("session", "code_job_start", 8))
        assertEquals(listOf(await), discovery.search("session", "jobs_await", 8))
        assertEquals(setOf(search, start, await), discovery.visible("session", registry.all()).toSet())
        assertEquals(setOf(start, await), discovery.search("session", "job start await", 8).toSet())
        assertEquals(setOf(search, start, await), discovery.visible("session", registry.all()).toSet())
        assertEquals(listOf(search), discovery.visible("other-session", registry.all()))
    }

    @Test fun chineseActionAndSchemaFieldsAreDiscoverableWithSourceFilters() {
        val screenshot =
            search.copy(
                name = ToolName("mobile_capture_series"),
                description = "Capture a screenshot series",
            )
        val click = search.copy(name = ToolName("mobile_click"), description = "Press a node")
        val archive =
            search.copy(
                name = ToolName("files_archive"),
                description = "Create ZIP",
                discovery =
                    com.hilex.tools.framework
                        .ToolDiscoveryHints(category = "files"),
            )
        listOf(screenshot, click, archive).forEach(::registerFixture)
        assertEquals(listOf(screenshot), discovery.search("session", "截图", 8))
        assertEquals(listOf(archive), discovery.search("session", "压缩", 8, source = "helix", category = "files"))
        assertTrue(discovery.search("session", "压缩", 8, source = "mcp:other").isEmpty())
        assertTrue(discovery.search("session", "query", 8).isNotEmpty())
    }

    @Test fun capabilityCatalogUsesCurrentAdmissionAndDoesNotRetainDisabledSources() {
        catalog(3)
        val allowed = mutableSetOf(remote(1).name)
        val filtered =
            McpToolDiscovery(registry) { _, descriptor -> descriptor == search || descriptor.name in allowed }
        filtered.visible("session", registry.all())
        assertTrue(requireNotNull(filtered.catalog("session")).entries.any { it.source == "mcp:catalog" })
        assertNull(filtered.catalog("other-session"))
        allowed.clear()
        assertFalse(requireNotNull(filtered.catalog("session")).entries.any { it.source == "mcp:catalog" })
        filtered.visible("session", emptyList())
        assertNull(filtered.catalog("session"))
    }

    @Test fun sourceAndCategoryFiltersCannotBypassAvailability() {
        catalog(3)
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor.name != remote(1).name }
        assertTrue(filtered.search("session", remote(1).name.value, 8, source = "mcp:catalog").isEmpty())
        assertTrue(filtered.search("session", "catalog", 8, category = "files").isEmpty())
    }

    @Test fun recentWindowUsesSchemaCostRatherThanARequestToolCount() {
        val tools = (1..24).map { search.copy(name = ToolName("files_fixture_$it"), description = "small contract") }
        tools.forEach(::registerFixture)
        tools.forEach { discovery.search("session", it.name.value, 1) }
        assertTrue(discovery.visible("session", registry.all()).containsAll(tools))
        val large =
            (1..80).map {
                search.copy(
                    name = ToolName("files_large_$it"),
                    description = "x".repeat(ToolDescriptor.MAX_DESCRIPTION_LENGTH),
                )
            }
        large.forEach(::registerFixture)
        discovery.visible("session", registry.all())
        large.forEach { discovery.search("session", it.name.value, 1) }
        val visible = discovery.visible("session", registry.all())
        assertTrue(large.last() in visible)
        assertFalse(large.first() in visible)
        val beforeMiss = visible.toSet()
        discovery.search("session", "no_matching_contract", 1)
        assertEquals(beforeMiss, discovery.visible("session", registry.all()).toSet())
    }

    @Test fun gestureDiscoveryIncludesOnlyAvailableSameOriginObservationContracts() {
        val origin = ToolOrigin.PluginOrigin("mobile-use", "1", "mobile-use")
        val gesture =
            search.copy(
                name = ToolName("mobile_gesture"),
                origin = origin,
                discoveryCompanions = setOf(ToolName("mobile_wait"), ToolName("mobile_screen")),
            )
        val wait = search.copy(name = ToolName("mobile_wait"), origin = origin)
        val device = search.copy(name = ToolName("mobile_screen"), origin = origin)
        listOf(gesture, wait, device).forEach(::registerFixture)
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor != device }
        assertEquals(listOf(gesture), filtered.search("session", "mobile_gesture", 1))
        val visible = filtered.visible("session", registry.all())
        assertTrue(wait in visible)
        assertFalse(device in visible)
        assertFalse(wait in filtered.visible("other", registry.all()))
    }

    @Test fun cheapMcpSourcesDoNotHaveASixteenToolCliff() {
        val tools =
            (1..20).map {
                remote(it).copy(description = "tiny", inputSchema = Json.parseToJsonElement("{}").jsonObject)
            }
        replaceCatalog("catalog", tools)
        assertTrue(discovery.visible("session", registry.all()).containsAll(tools))
        replaceCatalog(
            "catalog",
            tools.map { it.copy(description = "x".repeat(ToolDescriptor.MAX_DESCRIPTION_LENGTH)) },
        )
        assertEquals(listOf(search), discovery.visible("session", registry.all()))
        assertTrue(discovery.search("session", tools.last().name.value, 1).isNotEmpty())
    }

    @Test fun remoteToolsWithinWireBudgetRemainEagerWithoutCommandPresentationOverhead() {
        val tools =
            (1..20).map {
                remote(it).copy(description = "x".repeat(600), inputSchema = Json.parseToJsonElement("{}").jsonObject)
            }
        assertTrue(tools.sumOf(ToolDiscoveryWorkset::bytes) < 16 * 1024L)
        replaceCatalog("catalog", tools)
        assertTrue(discovery.visible("session", registry.all()).containsAll(tools))
    }

    @Test fun oversizedUnselectedSourceDoesNotRequireItsSchemasToBeProjectable() {
        val tools =
            (1..32).map {
                remote(it).copy(
                    description = "x".repeat(1023) + "\n",
                    inputSchema =
                        Json
                            .parseToJsonElement(
                                """{"type":"object","properties":{"__helix_intent":{"type":"string"}}}""",
                            ).jsonObject,
                )
            }
        replaceCatalog("catalog", tools)
        assertEquals(listOf(search), discovery.visible("session", registry.all()))
    }

    @Test fun maximumPortableNamesDoNotDoubleChargeModelInputFraming() {
        val tools =
            (1..16).map {
                remote(it).copy(
                    name = ToolName("mcp_catalog_t$it".padEnd(64, 'b')),
                    description = "x".repeat(800),
                    inputSchema =
                        Json
                            .parseToJsonElement(
                                """{"type":"object","properties":{"__helix_intent":{"type":"string"}}}""",
                            ).jsonObject,
                )
            }
        val estimate =
            tools.sumOf {
                com.hilex.core.agent.ModelInputEstimate
                    .toolBytes(it.description, it.inputSchema.toString())
            }
        assertEquals(15920L, estimate)
        assertEquals(estimate, tools.sumOf(ToolDiscoveryWorkset::bytes))
        replaceCatalog("catalog", tools)
        assertTrue(discovery.visible("session", registry.all()).containsAll(tools))
    }

    @Test
    fun newSearchRetainsValidHistoryAndMissDoesNotDiscardTheWorkset() {
        catalog()
        val found = discovery.search("session", "catalog", 16)
        assertEquals(16, found.size)
        val selected = discovery.search("session", "tool_499", 1)
        assertTrue(discovery.visible("session", registry.all()).containsAll(found + selected))
        val current = discovery.visible("session", registry.all())
        assertTrue(discovery.search("session", "nonexistent-capability-zz", 8).isEmpty())
        assertEquals(current, discovery.visible("session", registry.all()))
    }

    @Test
    @Suppress("MaxLineLength") // Exact schema fixture.
    fun schemaReplacementInvalidatesExposureAndContractsWithoutExpandingAuthority() {
        val old = catalog()
        val selected = discovery.search("session", "tool_499", 1).single()
        val changed =
            selected.copy(
                inputSchema =
                    Json
                        .parseToJsonElement(
                            """{"type":"object","properties":{"changed":{"type":"boolean"}},"additionalProperties":false}""",
                        ).jsonObject,
            )
        replaceCatalog("catalog", old.map { if (it == selected) changed else it })
        assertFalse(selected.contractHash == changed.contractHash)
        assertEquals(listOf(search), discovery.visible("session", registry.all()))
        assertEquals(listOf(changed), discovery.search("session", "tool_499", 1))
        replaceCatalog("catalog", emptyList())
        assertEquals(listOf(search), discovery.visible("session", registry.all()))
        assertTrue(discovery.search("session", "catalog", 8).isEmpty())
    }

    @Test
    fun modeAdmissionStillRemovesPreviouslyDiscoveredRemoteTool() {
        catalog()
        discovery.search("session", "tool_499", 1)
        assertEquals(listOf(search), discovery.visible("session", listOf(search)))
    }

    @Test
    fun smallCatalogRemainsAvailableAndRestartDropsLargeCatalogWindow() {
        catalog(3)
        assertEquals(4, discovery.visible("session", registry.all()).size)
        catalog()
        discovery.search("session", "tool_499", 1)
        assertEquals(listOf(search), McpToolDiscovery(registry).visible("session", registry.all()))
    }

    @Test
    fun cancelledSearchCannotLoadSchemas() {
        catalog()
        val call =
            ExecutableToolCall(
                "call",
                "tools_search",
                search.version.value.toString(),
                Json.parseToJsonElement("""{"query":"tool_499"}""").jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                object : CancelSignal {
                    override fun isCancelled() = true
                },
                "session",
            )
        assertEquals(ToolExecutorResult.Cancelled, registry.executor(search.name, search.version).execute(call))
        assertEquals(listOf(search), discovery.visible("session", registry.all()))
    }

    @Test
    fun successfulDiscoveryReportsNextRequestAndDoesNotMutateTheCurrentToolTable() {
        catalog()
        val currentRequest = discovery.visible("session", registry.all())
        val call =
            ExecutableToolCall(
                "search",
                search.name.value,
                search.version.value.toString(),
                Json.parseToJsonElement("""{"query":"tool_499"}""").jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                object : CancelSignal {
                    override fun isCancelled() = false
                },
                "session",
            )
        val result = registry.executor(search.name, search.version).execute(call) as ToolExecutorResult.Completed
        assertEquals(
            kotlinx.serialization.json.JsonPrimitive("next_request"),
            result.output.jsonObject["schemaAvailability"],
        )
        val matches =
            result.output.jsonObject
                .getValue("tools")
                .jsonArray
        assertTrue(matches.isNotEmpty())
        matches.forEach { assertEquals(setOf("name", "description", "source", "category"), it.jsonObject.keys) }
        assertFalse(currentRequest.contains(remote(499)))
        assertTrue(discovery.visible("session", registry.all()).contains(remote(499)))
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(search.outputSchema, result.output),
        )
    }

    private fun registerIssueTool(server: String): ToolDescriptor =
        search
            .copy(
                name = RemoteToolNames.mcp(server, "create_issue"),
                description = "Create an issue",
                operationClass = ToolOperationClass.NETWORK,
                origin = ToolOrigin.McpOrigin(server, "2025-03-26", "a".repeat(64)),
                discovery = ToolDiscoveryHints(category = "mcp", keywords = setOf("create_issue")),
            ).also(::registerFixture)

    @Test
    fun qualifiedMcpSearchResolvesBothSourcesBeforeLimitAndIntersectsExplicitFilters() {
        val github = registerIssueTool("github")
        val gitlab = registerIssueTool("gitlab")
        val query = "mcp__gitlab__create_issue"
        assertEquals(listOf(github), discovery.search("s", "mcp__github__create_issue", 1))
        assertEquals(listOf(gitlab), discovery.search("s", query, 1))
        assertEquals(listOf(gitlab), discovery.search("s", query, 1, source = "mcp:gitlab"))
        assertTrue(discovery.search("s", query, 1, source = "mcp:github").isEmpty())
        assertTrue(discovery.search("s", "mcp__unknown__create_issue", 1).isEmpty())
        assertEquals(listOf(github, gitlab), discovery.search("s", "create_issue", 8))
        assertEquals(listOf(gitlab), discovery.search("s", "create_issue", 1, source = "mcp:gitlab"))
        assertNull(registry.resolveLatest(ToolName(query)))
    }

    @Test
    fun installedEndpointNameResolvesVisibleToolsByGeneratedId() {
        val endpoint = PluginEndpoint("github", "https://example.com/mcp", false)
        val installed =
            InstalledPlugin(
                "conn-first",
                "first",
                "CLAUDE",
                "a".repeat(64),
                PluginEndpointBindings.reconcile(emptyList(), listOf(endpoint)) { "conn-123" },
                emptyList(),
                emptyList(),
                "local:first",
                1,
                true,
            )
        val plugins = mutableListOf(installed)
        val filtered = McpToolDiscovery(registry, { _ -> { true } }, plugins::mcpEndpointAliases)
        val action = registerIssueTool("conn-123")
        val query = "mcp__github__create_issue"
        assertEquals(listOf(action), filtered.search("s", query, 1))
        plugins +=
            installed.copy(
                id = "conn-second",
                name = "second",
                endpoints = PluginEndpointBindings.reconcile(emptyList(), listOf(endpoint)) { "conn-456" },
            )
        assertEquals(listOf(action), filtered.search("s", query, 1))
        val second = registerIssueTool("conn-456")
        assertEquals(setOf(action, second), filtered.search("s", query, 8).toSet())
        assertEquals(listOf(second), filtered.search("s", query, 1, source = "mcp:conn-456"))
        assertEquals(listOf(action), filtered.search("s", "mcp__plugin_first_github__create_issue", 1))
    }

    @Test
    fun sharedAliasLoadsVisibleMatchesAndHonorsAdmissionAndRevocation() {
        val first = registerIssueTool("conn-a")
        val second = registerIssueTool("conn-b")
        val hidden = registerIssueTool("conn-hidden")
        val aliases = listOf("a", "b", "hidden").associate { "conn-$it" to setOf("gitlab", "plugin_${it}_gitlab") }
        // Make the two visible catalogs too large for eager exposure so discovery is observable.
        for (owner in listOf(first, second)) {
            val id = (owner.origin as ToolOrigin.McpOrigin).serverId
            for (index in 1..32) {
                registerFixture(
                    owner.copy(name = RemoteToolNames.mcp(id, "extra_$index"), discovery = ToolDiscoveryHints()),
                )
            }
        }
        var disabled = setOf(hidden)
        val filtered = McpToolDiscovery(registry, { _ -> { it !in disabled } }, { aliases })
        val executors = ToolRegistry().also { filtered.register(it) }
        val admitted = registry.all()
        val before = filtered.visible("session", admitted)
        assertFalse(first in before || second in before)
        val query = "mcp__gitlab__create_issue"
        val args = """{"query":"$query"}"""
        val result = executeSearch(executors, args)
        assertEquals("matched", result.getValue("status").jsonPrimitive.content)
        val tools = result.getValue("tools").jsonArray.map { it.jsonObject }
        val sources = tools.map { it.getValue("source").jsonPrimitive.content }.toSet()
        assertEquals(setOf("mcp:conn-a", "mcp:conn-b"), sources)
        assertFalse(result.toString().contains("hidden"))
        assertTrue(filtered.visible("session", admitted).containsAll(listOf(first, second)))
        val one = executeSearch(executors, """{"query":"$query","limit":1}""")
        assertEquals(tools.first(), one.getValue("tools").jsonArray.single())
        filtered.visible("session", listOf(search, first, hidden))
        assertEquals(listOf(first), filtered.search("session", query, 1))
        disabled = setOf(first, hidden)
        val none = executeSearch(executors, args)
        assertEquals("no_matches", none.getValue("status").jsonPrimitive.content)
        assertTrue(none.getValue("tools").jsonArray.isEmpty())
        val hint = none.getValue("retryHint").jsonPrimitive.content
        assertTrue(hint.contains("Keep the requested service"))
    }

    @Test
    fun toolsSharingAnEndpointShortNameRemainIndependentlyAddressable() {
        val aliases = listOf("conn-a", "conn-b").associateWith { setOf("gitlab", "plugin_${it}_gitlab") }
        aliases.keys.forEach(::registerIssueTool)
        val filtered = McpToolDiscovery(registry, { _ -> { true } }, { aliases })
        val executors = ToolRegistry().also { filtered.register(it) }
        val query = "mcp__gitlab__create_issue"
        val result = executeSearch(executors, """{"query":"$query"}""")
        val tools = result.getValue("tools").jsonArray.map { it.jsonObject }
        assertEquals(2, tools.size)
        for (tool in tools) {
            val name = tool.getValue("name").jsonPrimitive.content
            val source = tool.getValue("source").jsonPrimitive.content
            for (args in listOf("""{"query":"$name"}""", """{"query":"$query","source":"$source"}""")) {
                assertEquals(tool, executeSearch(executors, args).getValue("tools").jsonArray.single())
            }
        }
        val excluded = executeSearch(executors, """{"query":"$query","category":"files"}""")
        assertEquals("no_matches", excluded.getValue("status").jsonPrimitive.content)
    }

    private fun executeSearch(
        executors: ToolRegistry,
        args: String,
    ): kotlinx.serialization.json.JsonObject {
        val call =
            ExecutableToolCall(
                "search",
                search.name.value,
                search.version.value.toString(),
                Json.parseToJsonElement(args).jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                object : CancelSignal {
                    override fun isCancelled() = false
                },
                "session",
            )
        val output =
            (
                executors
                    .executor(
                        search.name,
                        search.version,
                    ).execute(call) as ToolExecutorResult.Completed
            ).output
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(search.outputSchema, output),
        )
        return output.jsonObject
    }

    @Test
    fun qualifiedMcpSearchHonorsSessionAdmissionAndLiveDisableWithoutSubstitutingAnotherServer() {
        val github = registerIssueTool("github")
        val gitlab = registerIssueTool("gitlab")
        val query = "mcp__gitlab__create_issue"
        var enabled = true
        val filtered = McpToolDiscovery(registry) { _, tool -> enabled || tool != gitlab }
        filtered.visible("s", listOf(search, github))
        assertTrue(filtered.search("s", query, 1).isEmpty())
        filtered.visible("s", registry.all())
        assertEquals(listOf(gitlab), filtered.search("s", query, 1))
        enabled = false
        assertTrue(filtered.search("s", query, 1).isEmpty())
        assertFalse(gitlab in filtered.visible("s", registry.all()))
        assertEquals(listOf(github), filtered.search("s", "create_issue", 1))
    }

    @Test fun optionalBuiltInIsSearchableAndOnlyLoadedForItsSession() {
        val local = search.copy(name = ToolName("files_archive"), description = "Create a file archive")
        registerFixture(local)
        assertFalse(local in discovery.visible("session", registry.all()))
        assertEquals(listOf(local), discovery.search("session", "archive", 8))
        assertTrue(local in discovery.visible("session", registry.all()))
        assertFalse(local in discovery.visible("other", registry.all()))
        assertFalse(local in discovery.visible("session", listOf(search)))
        assertFalse(local in McpToolDiscovery(registry).visible("session", registry.all()))
    }

    @Test fun builtInDisableAppliesToSearchAndLoadedSchemas() {
        val local = search.copy(name = ToolName("files_archive"), description = "Create a file archive")
        registerFixture(local)
        var enabled = true
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor != local || enabled }
        assertEquals(listOf(local), filtered.search("session", "archive", 8))
        enabled = false
        assertTrue(filtered.search("session", "archive", 8).isEmpty())
        assertFalse(local in filtered.visible("session", registry.all(), setOf(local.name.value)))
    }

    @Test fun defaultsAndDiscoveryShareOneBoundedSurface() {
        val locals = (0 until 100).map { search.copy(name = ToolName("local_tool_$it")) }
        locals.forEach(::registerFixture)
        val defaults = setOf("local_tool_0", "local_tool_1")
        assertEquals(3, discovery.visible("session", registry.all(), defaults).size)
        discovery.search("session", "local_tool_99", 1)
        assertEquals(4, discovery.visible("session", registry.all(), defaults).size)
        assertEquals(3, discovery.visible("other", registry.all(), defaults).size)
    }

    @Test fun currentModeAdmissionAlsoBoundsSearchResults() {
        val local = search.copy(name = ToolName("files_archive"), description = "Create a file archive")
        registerFixture(local)
        discovery.visible("session", listOf(search))
        assertTrue(discovery.search("session", "archive", 8).isEmpty())
        discovery.visible("session", listOf(search, local))
        assertEquals(listOf(local), discovery.search("session", "archive", 8))
        discovery.visible("session", listOf(search))
        assertFalse(local in discovery.visible("session", listOf(search)))
    }

    // HXA-209 B3: the shared availability predicate (the same lambda the execution entry uses)
    // also gates discovery — a disabled remote tool is neither searchable nor visible, and a
    // disable that lands after a search removes it from the loaded window.
    @Test
    fun aDisabledToolLeavesSearchAndTheVisibleWindow() {
        catalog(3)
        val disabled = mutableSetOf("mcp_catalog_tool_1")
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor.name.value !in disabled }
        assertEquals(
            listOf("mcp_catalog_tool_0", "mcp_catalog_tool_2"),
            filtered.search("session", "catalog", 8).map { it.name.value },
        )
        val visible = filtered.visible("session", registry.all()).map { it.name.value }
        assertFalse(visible.contains("mcp_catalog_tool_1"))
        assertTrue(visible.contains("tools_search"))
        assertTrue(visible.containsAll(listOf("mcp_catalog_tool_0", "mcp_catalog_tool_2")))
    }

    @Test
    fun aDisableLandedAfterSearchRemovesItFromTheWindow() {
        catalog(3)
        val disabled = mutableSetOf<String>()
        val filtered = McpToolDiscovery(registry) { _, descriptor -> descriptor.name.value !in disabled }
        assertEquals(listOf("mcp_catalog_tool_1"), filtered.search("session", "tool_1", 1).map { it.name.value })
        disabled += "mcp_catalog_tool_1"
        val visible = filtered.visible("session", registry.all()).map { it.name.value }
        assertFalse(
            "a disable landing after the search removes the loaded window",
            visible.contains("mcp_catalog_tool_1"),
        )
        assertTrue(visible.contains("tools_search"))
        assertTrue(filtered.search("session", "tool_1", 1).isEmpty())
    }
}

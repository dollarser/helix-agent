package com.hilex.app.application.context

import com.hilex.app.infrastructure.prompt.packagedPromptTemplates
import com.hilex.core.agent.PromptRegistry
import com.hilex.core.agent.PromptScope
import com.hilex.core.agent.PromptSource
import com.hilex.core.model.AgentMode
import com.hilex.core.workspace.FileScopePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The environment-section selection rules (mainline ChatEnvironmentContext, registry form):
 * base always, files only when the file tools are exposed, plan only in Plan mode — and the
 * working directory is substituted from session facts, never from model-visible text.
 */
class PromptEnvironmentSectionsTest {
    @Test
    fun creationScopeDoesNotInferDeletionFromMatchingTitles() {
        val base = packagedPromptTemplates.text("base")
        assertTrue(base.contains("Creating or adding an item does not imply deleting"))
        assertTrue(base.contains("does not establish entity identity or equal content"))
        assertTrue(base.contains("Verify the item actually created or changed"))
        assertTrue(base.contains("User-requested deletion or deduplication remains available"))
    }

    @Test
    fun compactionDistinguishesOmittedSourcesAndUnverifiedAcceptance() {
        val summarize = packagedPromptTemplates.text("compaction")
        val resume = packagedPromptTemplates.text("compaction-continuity")
        val base = packagedPromptTemplates.text("base")
        assertTrue(summarize.contains("not attachment pixels"))
        assertTrue(summarize.contains("attachmentContent=not_included_in_summary_request"))
        assertTrue(summarize.contains("message id and sequence"))
        assertTrue(summarize.contains("exact available source values (including units)"))
        assertTrue(summarize.contains("original user message id"))
        assertTrue(summarize.contains("silence do not establish user acceptance"))
        assertTrue(resume.contains("retrieve the original message, result or attachment"))
        assertTrue(resume.contains("insufficient by itself"))
        assertTrue(resume.contains("Reuse available original authorization"))
        assertTrue(base.contains("preserve its content unless the user requested adaptation"))
    }

    @Test
    fun omittedEnvironmentReasonsDoNotLoadUnavailableTemplates() {
        val loaded = mutableListOf<String>()
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(
            registry,
            directory,
            AgentMode.ACT,
            false,
            PromptTemplateSource {
                loaded += it
                "BASE"
            },
        )
        val snapshot = registry.resolveAndAssemble()
        assertEquals(listOf("base"), loaded)
        assertEquals("BASE", snapshot.content)
        assertEquals(
            mapOf(
                "env.files" to "FILE_TOOLS_UNAVAILABLE",
                "env.directory" to "FILE_TOOLS_UNAVAILABLE",
                "env.plan" to "NOT_PLAN_MODE",
            ),
            snapshot.omittedSections.associate { it.name to it.omissionReason!!.name },
        )
    }

    @Test
    fun mobileGuidanceIsConditionalAndDoesNotOverridePlanMode() {
        for (mode in listOf(AgentMode.CHAT, AgentMode.PLAN)) {
            val registry = PromptRegistry()
            PromptEnvironmentSections.register(
                registry,
                directory,
                mode,
                false,
                packagedPromptTemplates,
            )
            val owner =
                com.hilex.extensions.plugin.NativePluginState(
                    "mobile",
                    "mobile-runtime",
                    "1",
                    "a".repeat(64),
                    true,
                    1,
                )
            PromptContentContributions
                .sections(
                    listOf(
                        com.hilex.extensions.plugin.PluginContentContribution.RequiredInstructions(
                            owner,
                            "Plugin guidance: mobile_wait; ACTION_OUTCOME_UNKNOWN; does not grant permission",
                            "b".repeat(64),
                        ),
                    ),
                    null,
                    null,
                    emptySet(),
                ).forEach(registry::register)
            val mobile = registry.resolve().single { it.name.startsWith("plugin.required.") }
            assertEquals(PromptSource.EXTERNAL_CONTENT, mobile.source)
            assertEquals(PromptScope.SKILL, mobile.scope)
            assertTrue(mobile.content.contains("does not grant permission"))
            assertTrue(mobile.content.contains("mobile_wait"))
            assertTrue(mobile.content.contains("ACTION_OUTCOME_UNKNOWN"))
            assertEquals(
                mode == AgentMode.PLAN,
                registry.resolve().any { it.name == PromptEnvironmentSections.PLAN_NAME },
            )
        }
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(registry, directory, AgentMode.CHAT, false, packagedPromptTemplates)
        assertTrue(registry.resolve().none { it.name.startsWith("plugin.required.") })
        assertTrue(!registry.assemble().contains("mobile_capture_series"))
    }

    private val templates =
        PromptTemplateSource { name ->
            when (name) {
                "base" -> "BASE"
                "files" -> "FILES"
                "directory" -> "DIRECTORY at {{working_directory}}"
                "plan" -> "PLAN-ONLY"
                else -> error("unknown template: $name")
            }
        }

    private val directory = FileScopePath("app", "work/demo")

    @Test
    fun chatModeWithoutFileToolsRegistersOnlyBase() {
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(registry, directory, AgentMode.CHAT, false, templates)
        val resolved = registry.resolve()
        assertEquals(listOf("env.base"), resolved.map { it.name })
        // No file tools means no working-directory disclosure.
        assertEquals("BASE", registry.assemble())
    }

    @Test
    fun fileToolsAddTheFilesSection() {
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(registry, directory, AgentMode.CHAT, true, templates)
        val resolved = registry.resolve()
        assertEquals(listOf("env.base", "env.files", "env.directory"), resolved.map { it.name })
        assertTrue("DIRECTORY at scope:app:work/demo" in registry.assemble())
    }

    @Test
    fun planModeAddsThePlanSectionRegardlessOfFileTools() {
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(registry, directory, AgentMode.PLAN, false, templates)
        assertEquals(
            listOf("env.base", "env.plan"),
            registry.resolve().map { it.name },
        )
    }

    @Test
    fun environmentSectionsPrecedeTheGoalSectionsAndStaySystemTrusted() {
        val registry =
            PromptRegistry().register(
                com.hilex.core.agent.PromptSection(
                    "goal.identity",
                    -1000,
                    PromptScope.IDENTITY,
                    PromptSource.BUILTIN_TEMPLATE,
                ) { "goal" },
            )
        PromptEnvironmentSections.register(registry, directory, AgentMode.GOAL, true, templates)
        val resolved = registry.resolve()
        assertEquals(
            listOf("env.base", "env.files", "env.directory", "goal.identity"),
            resolved.map { it.name },
        )
        assertTrue(resolved.all { it.trust == com.hilex.core.agent.TrustLevel.SYSTEM })
    }

    @Test
    fun packagedPromptExplainsParallelBatchesAndDependencyOrderInEveryMode() {
        for (mode in AgentMode.values()) {
            val registry = PromptRegistry()
            PromptEnvironmentSections.register(registry, directory, mode, true, packagedPromptTemplates)
            val base = registry.resolve().single { it.name == PromptEnvironmentSections.BASE_NAME }
            assertEquals(PromptSource.BUILTIN_TEMPLATE, base.source)
            val prompt = registry.assemble()
            assertTrue(prompt.contains("Tool calls in the same response may execute concurrently"))
            assertTrue(prompt.contains("Batch only independent operations"))
            assertTrue(prompt.contains("wait for its successful result"))
            assertTrue(prompt.contains("dependent call in a later response"))
            assertTrue(prompt.contains("Do not bypass a denied action"))
        }
    }

    @Test
    fun packagedDiscoveryGuidanceIsGenericAndPreservesAuthorityInEveryMode() {
        for (mode in AgentMode.values()) {
            val registry = PromptRegistry()
            PromptEnvironmentSections.register(registry, directory, mode, true, packagedPromptTemplates)
            val prompt = registry.assemble()
            assertTrue(prompt.contains("combine concise keywords for related capabilities"))
            assertTrue(prompt.contains("keep any service the user specified"))
            assertTrue(prompt.contains("public Android APIs discover code_javascript_run by exact name"))
            assertTrue(prompt.contains("inside the Linux environment discover bash"))
            assertTrue(prompt.contains("A denial still applies"))
            assertTrue(!prompt.contains("schema byte budget"))
            assertTrue(prompt.contains("Do not issue multiple tools_search calls in the same response"))
            assertTrue(prompt.contains("schemas exposed in the next model request"))
            assertTrue(prompt.contains("does not enable a disabled tool or grant execution permission"))
            assertTrue(prompt.contains("Uncertain side effects require reconciliation"))
            assertTrue(!prompt.contains("linux job time await"))
            assertTrue(!prompt.contains("limit=8"))
        }
    }

    @Test
    fun exactSavedIdentityGuidanceIsPresentWithoutNativeFileToolsInEveryMode() {
        for (mode in AgentMode.values()) {
            val registry = PromptRegistry()
            PromptEnvironmentSections.register(registry, directory, mode, false, packagedPromptTemplates)
            val base = registry.resolve().single { it.name == PromptEnvironmentSections.BASE_NAME }
            assertEquals(PromptSource.BUILTIN_TEMPLATE, base.source)
            assertTrue(base.content.contains("exact filename or path"))
            assertTrue(base.content.contains("Verify saved identity and content separately"))
            assertTrue(base.content.contains("Do not infer an extensionless filename from a document title alone"))
            assertTrue(registry.resolve().none { it.name == "env.files" })
            assertEquals(
                mode == AgentMode.PLAN,
                registry.resolve().any { it.name == PromptEnvironmentSections.PLAN_NAME },
            )
        }
    }

    @Test
    fun explicitAnswerFormatOverridesDefaultPresentationWithoutForcingUnsupportedClaims() {
        for (mode in AgentMode.values()) {
            val registry = PromptRegistry()
            PromptEnvironmentSections.register(registry, directory, mode, false, packagedPromptTemplates)
            val base = registry.resolve().single { it.name == PromptEnvironmentSections.BASE_NAME }
            assertEquals(PromptSource.BUILTIN_TEMPLATE, base.source)
            assertTrue(base.content.contains("return only the requested content in that format"))
            assertTrue(base.content.contains("not truthfulness or permission requirements"))
            assertTrue(base.content.contains("Do not guess an unsupported answer just to fit the format"))
            assertTrue(base.content.contains("Without an explicit format constraint, use normal helpful prose"))
        }
    }

    @Test
    fun explicitFieldValuesKeepUnitsAndRequireEvidenceBeyondTheTitle() {
        for (mode in AgentMode.values()) {
            val registry = PromptRegistry()
            PromptEnvironmentSections.register(registry, directory, mode, false, packagedPromptTemplates)
            val base = registry.resolve().single { it.name == PromptEnvironmentSections.BASE_NAME }
            assertTrue(base.content.contains("Preserve explicitly requested field values, including their units"))
            assertTrue(base.content.contains("do not silently shorten them to bare numbers"))
            assertTrue(base.content.contains("fill both and verify their combined meaning"))
            assertTrue(base.content.contains("a matching title alone does not verify the other fields"))
            assertTrue(base.content.contains("what remains unverified"))
        }
    }

    @Test
    fun aBlankTemplateIsDroppedForThatStep() {
        val blankPlan =
            PromptTemplateSource { name ->
                if (name == "plan") "" else templates.text(name)
            }
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(registry, directory, AgentMode.PLAN, false, blankPlan)
        assertEquals(listOf("env.base"), registry.resolve().map { it.name })
    }

    @Test
    fun aMissingPackagedTemplateFailsClosed() {
        val missing = PromptTemplateSource { name -> error("no such resource: $name") }
        val registry = PromptRegistry()
        PromptEnvironmentSections.register(registry, directory, AgentMode.CHAT, false, missing)
        // The loader's error propagates at resolution — no silent shorter prompt.
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { registry.resolve() }
    }
}

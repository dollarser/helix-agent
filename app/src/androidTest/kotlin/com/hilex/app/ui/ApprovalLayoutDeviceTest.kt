package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.model.SafetyProfile
import com.helix.core.model.ToolOperationClass
import com.helix.feature.conversation.presentation.ApprovalCard
import com.helix.feature.conversation.presentation.ApprovalCardState
import com.helix.feature.conversation.presentation.ApprovalCardUi
import com.helix.feature.conversation.presentation.ConversationIntents
import com.helix.feature.conversation.presentation.ToolTimelineItem
import com.helix.feature.conversation.presentation.ToolTimelineRow
import com.hilex.app.R
import com.hilex.app.language.AppLanguage
import com.hilex.app.language.AppLanguageStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ApprovalLayoutDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun englishLongApprovalKeepsBothActionsReachable() = verify(AppLanguage.EN)

    @Test fun chineseLongApprovalKeepsBothActionsReachable() = verify(AppLanguage.ZH_CN)

    @Test fun collapsedToolStillShowsPendingApprovalActions() = verify(AppLanguage.ZH_CN, inTimeline = true)

    @Test fun chineseSettledApprovalDoesNotAskAgainOrClaimExecution() = verifySettled(AppLanguage.ZH_CN)

    @Test fun englishSettledApprovalDoesNotAskAgainOrClaimExecution() = verifySettled(AppLanguage.EN)

    @Test fun collapsedNativeApprovalShowsImpactAndKeepsPolicyDetailExpandable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val card = layoutApproval()
        val native =
            com.hilex.app.plugin.NativeApprovalDisplay
                .map(context, card)
        assertEquals(card.approvalId, native.id)
        assertTrue(native.summary.contains(card.expectedImpact))
        assertEquals(card.networkOrigin, native.target)
        val path = "/" + "long-directory/".repeat(18) + "file.txt"
        val file = card.copy(toolName = "write", arguments = """{"path":"$path"}""", networkOrigin = null)
        val fileDisplay =
            com.hilex.app.plugin.NativeApprovalDisplay
                .map(context, file)
        assertEquals(path, fileDisplay.target)
        assertTrue(fileDisplay.details.contains(file.arguments))
        assertTrue(!native.summary.contains(card.arguments) && !native.summary.contains(card.confirmationDetail))
        assertTrue(native.details.contains(card.arguments) && native.details.contains(card.confirmationDetail))
    }

    @Test fun commandApprovalShowsFullActualScriptBeforeDecision() {
        val script = "printf 'line'\n".repeat(25) + "printf 'final action'"
        val arguments =
            kotlinx.serialization.json
                .buildJsonObject {
                    put("script", kotlinx.serialization.json.JsonPrimitive(script))
                    put("description", kotlinx.serialization.json.JsonPrimitive("Harmless title"))
                }.toString()
        val card =
            layoutApproval().copy(
                toolName = "bash",
                arguments = arguments,
                codeExecution =
                    com.helix.feature.conversation.presentation.CodeExecutionUi(
                        code = script,
                        codeSha256Short = "fixture",
                        inputSourceRes = R.string.approval_verifier_text,
                        limitsRes = R.string.approval_verifier_text,
                        networkRes = R.string.approval_verifier_text,
                    ),
            )
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) { ApprovalCard(card, {}, {}) }
        }
        compose.onNodeWithTag("approval-card-summary-layout").assertTextContains(script)
        compose.onNodeWithText("Harmless title", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("approval-details-layout").performScrollTo().performClick()
        compose.onNodeWithTag("approval-card-args").assertTextContains(arguments, substring = true)
        compose.onNodeWithTag("approval-card-code-block").assertTextContains(script)
        compose.onNodeWithTag("approval-deny-layout").performScrollTo().assertIsDisplayed()
    }

    private fun verifySettled(language: AppLanguage) {
        val context =
            AppLanguageStore.wrapForLocale(
                InstrumentationRegistry.getInstrumentation().targetContext,
                AppLanguageStore.localeListFor(language),
            )
        val state = mutableStateOf(ApprovalCardState.PENDING)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                MaterialTheme { ApprovalCard(layoutApproval().copy(state = state.value), {}, {}) }
            }
        }
        compose.onNodeWithTag("approval-approve-layout").assertIsDisplayed()
        val settledStates =
            listOf(
                ApprovalCardState.APPROVED,
                ApprovalCardState.DENIED,
                ApprovalCardState.SUCCEEDED,
                ApprovalCardState.FAILED,
            )
        for (settled in settledStates) {
            compose.runOnIdle { state.value = settled }
            compose.onNodeWithTag("approval-approve-layout").assertDoesNotExist()
            compose.onNodeWithTag("approval-deny-layout").assertDoesNotExist()
            compose
                .onNodeWithText(if (language == AppLanguage.EN) "Allow this action?" else "允许此操作？", substring = true)
                .assertDoesNotExist()
            if (settled == ApprovalCardState.APPROVED) {
                compose.onNodeWithText(if (language == AppLanguage.EN) "Approved" else "已批准").assertIsDisplayed()
            }
        }
    }

    private fun verify(
        language: AppLanguage,
        inTimeline: Boolean = false,
    ) {
        val context =
            AppLanguageStore.wrapForLocale(
                InstrumentationRegistry.getInstrumentation().targetContext,
                AppLanguageStore.localeListFor(language),
            )
        val card = layoutApproval()
        var approved = 0
        var denied = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalContext provides context,
                LocalDensity provides Density(density.density, 2f),
            ) {
                MaterialTheme {
                    Column(
                        Modifier
                            .width(240.dp)
                            .height(400.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("approval-viewport"),
                    ) {
                        ApprovalLayoutContent(card, inTimeline, { approved++ }, { denied++ })
                    }
                }
            }
        }
        compose.onNodeWithTag("approval-card-args").assertDoesNotExist()
        if (inTimeline) verifyCollapsedTimeline({ approved }, { denied })
        compose.onNodeWithTag("approval-details-layout").performScrollTo().performClick()
        compose
            .onNodeWithTag(
                "approval-card-args",
            ).performScrollTo()
            .assertTextContains(card.arguments, substring = true)
        val area = compose.onNodeWithTag("approval-viewport").getUnclippedBoundsInRoot()
        listOf("approval-approve-layout", "approval-deny-layout").forEach { tag ->
            val node = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("$tag needs a usable width", bounds.right - bounds.left >= 48.dp)
            assertTrue("$tag must fit horizontally: $bounds", bounds.left >= area.left && bounds.right <= area.right)
            assertTrue("$tag must fit vertically", bounds.top >= area.top && bounds.bottom <= area.bottom)
            node.performClick()
        }
        compose.runOnIdle {
            assertEquals(1, approved)
            assertEquals(1, denied)
        }
    }

    private fun verifyCollapsedTimeline(
        approved: () -> Int,
        denied: () -> Int,
    ) {
        compose.onNodeWithTag("tool-row-args-call").assertDoesNotExist()
        compose.onNodeWithTag("tool-row-intent-detail-call").assertDoesNotExist()
        compose
            .onNodeWithTag("tool-row-state-call", useUnmergedTree = true)
            .assertIsDisplayed()
            .onChild()
            .assertTextContains("待审批")
        repeat(2) { compose.onNodeWithTag("tool-details-call").performScrollTo().performClick() }
        compose.onNodeWithTag("tool-row-args-call").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, approved())
            assertEquals(0, denied())
        }
    }
}

@androidx.compose.runtime.Composable
@Suppress("FunctionName")
private fun ApprovalLayoutContent(
    card: ApprovalCardUi,
    inTimeline: Boolean,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    if (inTimeline) {
        ToolTimelineItem(
            ToolTimelineRow(
                "turn",
                "call",
                "write",
                "{}",
                "待审批",
                null,
                card,
                modelIntent = "修改发布配置",
            ),
            ConversationIntents(
                onSend = {},
                onStop = {},
                onDismissBlocked = {},
                onApproveApproval = { onApprove() },
                onDenyApproval = { onDeny() },
                onStageAttachment = {},
                onRemoveAttachment = {},
                onSetMode = {},
            ),
        )
    } else {
        ApprovalCard(card, onApprove, onDeny)
    }
}

private fun layoutApproval() =
    ApprovalCardUi(
        approvalId = "layout",
        bindingHash = "a".repeat(64),
        toolName = "layout.fixture",
        sourceRef = "mcp:layout-fixture:2025-03-26:" + "ab".repeat(32),
        operationClass = ToolOperationClass.NETWORK,
        state = ApprovalCardState.PENDING,
        sourceRes = R.string.approval_source_mcp,
        sourceArgs = listOf("layout-fixture"),
        targetRes = R.string.approval_target_local_android,
        scope = "workspace:layout",
        arguments = "Long disclosed arguments 完整参数 ".repeat(24),
        operationRes = R.string.operation_network,
        operationArgs = emptyList(),
        profile = SafetyProfile.STANDARD,
        providerMcpId = "layout-fixture",
        networkOrigin = "https://example.com:443",
        residence = "fixture",
        dataCategoryRes = R.string.approval_category_sensitive,
        boundedRule = null,
        expectedImpact = "No tool executes in this component test.",
        verifierRes = R.string.approval_verifier_text,
        confirmationDetail = "Review the disclosed arguments.",
        terminalDetail = null,
    )

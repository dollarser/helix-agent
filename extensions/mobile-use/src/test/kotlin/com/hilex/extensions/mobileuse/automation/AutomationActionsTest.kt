package com.hilex.extensions.mobileuse.automation

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.hilex.core.model.Clock
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.extensions.mobileuse.R
import com.hilex.extensions.mobileuse.tools.toToolOutcome
import com.hilex.tools.framework.ToolExecutorResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class AutomationFinderTest {
    @Test fun editableFilterDoesNotReturnNonEditableLabels() {
        val values = snapshot.copy(nodes = snapshot.nodes.mapIndexed { i, node -> node.copy(editable = i == 0) })
        assertEquals(
            listOf("a"),
            AutomationFinder.find(values, AutomationFindQuery(editable = true)).nodes.map { it.token },
        )
        assertEquals(
            listOf("b"),
            AutomationFinder.find(values, AutomationFindQuery(editable = false)).nodes.map { it.token },
        )
    }

    private val snapshot =
        AutomationSnapshot(
            packageName = PACKAGE,
            windowId = 2,
            generation = 3,
            createdAt = Instant.EPOCH,
            nodes =
                listOf(
                    snapshotNode("a", "Continue", "Primary action", clickable = true),
                    snapshotNode("b", "Cancel", "Secondary action", clickable = true),
                ),
            truncated = false,
        )

    @Test
    fun exactAndContainsFindReturnOnlyBoundedMatchingNodes() {
        val exact = AutomationFinder.find(snapshot, AutomationFindQuery(text = "Continue"))
        assertEquals(AutomationFindStatus.FOUND, exact.status)
        assertEquals(listOf("a"), exact.nodes.map { it.token })

        val contains =
            AutomationFinder.find(
                snapshot,
                AutomationFindQuery(
                    contentDescription = "action",
                    clickable = true,
                    match = AutomationTextMatch.CONTAINS,
                    maxResults = 1,
                ),
            )
        assertEquals(AutomationFindStatus.FOUND, contains.status)
        assertEquals(1, contains.nodes.size)
    }

    @Test
    fun checkableAndCheckedStateCanBeQueriedDirectly() {
        val toggles =
            snapshot.copy(
                nodes =
                    listOf(
                        snapshotNode("on", "Allow", "Source permission", clickable = true)
                            .copy(checkable = true, checked = true),
                        snapshotNode("off", "Other", "Other toggle", clickable = true)
                            .copy(checkable = true, checked = false),
                    ),
            )

        val checked = AutomationFinder.find(toggles, AutomationFindQuery(checkable = true, checked = true))
        assertEquals(AutomationFindStatus.FOUND, checked.status)
        assertEquals(listOf("on"), checked.nodes.map { it.token })

        val unchecked = AutomationFinder.find(toggles, AutomationFindQuery(checked = false))
        assertEquals(AutomationFindStatus.FOUND, unchecked.status)
        assertEquals(listOf("off"), unchecked.nodes.map { it.token })
    }

    @Test
    fun emptyMalformedAndOversizedQueriesFailClosed() {
        assertEquals(
            AutomationFindStatus.INVALID_QUERY,
            AutomationFinder.find(snapshot, AutomationFindQuery()).status,
        )
        assertEquals(
            AutomationFindStatus.INVALID_QUERY,
            AutomationFinder.find(snapshot, AutomationFindQuery(text = " ")).status,
        )
        assertEquals(
            AutomationFindStatus.INVALID_QUERY,
            AutomationFinder.find(snapshot, AutomationFindQuery(text = "Continue", maxResults = 51)).status,
        )
    }

    companion object {
        private const val PACKAGE = "com.example.fixture"
    }
}

class AutomationNodeActionExecutorTest {
    private var tokenSeed = 0
    private val registry =
        NodeTokenRegistry {
            tokenSeed += 1
            ByteArray(16) { tokenSeed.toByte() }
        }
    private val executor = AutomationNodeActionExecutor(registry)
    private val session = actionSession()

    @Test fun invisibleNodesCannotBeClickedAndVisibilityChangesInvalidateTheirOriginalToken() {
        val hidden = ActionFakeNode(clickable = true, visibleToUser = false)
        var token = issue(hidden, emptyList(), 7)
        assertEquals(AutomationActionStatus.ACTION_NOT_SUPPORTED, execute(hidden, token, 7).status)
        assertTrue(hidden.performedActions.isEmpty())
        token = issue(ActionFakeNode(clickable = true), emptyList(), 7)
        assertEquals(AutomationActionStatus.STALE_TOKEN, execute(hidden, token, 7).status)
        assertTrue(hidden.performedActions.isEmpty())
    }

    @Test fun longClickUsesTheAdvertisedCapabilityWithoutCoordinateFallbackOrReplay() {
        val node = ActionFakeNode(longClickable = true)
        val token = issue(node, emptyList(), 7)
        val request = AutomationNodeActionRequest(AutomationNodeAction.LONG_CLICK, token)
        assertEquals(AutomationActionStatus.SUCCEEDED, executor.execute(node, session, 7, request).status)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_LONG_CLICK), node.performedActions)
        assertEquals(AutomationActionStatus.STALE_TOKEN, executor.execute(node, session, 7, request).status)
        assertEquals(1, node.performedActions.size)
    }

    @Test fun longClickRefusesRemovedOrDisabledCapabilityAndPreservesUncertainEffects() {
        val observed = ActionFakeNode(longClickable = true)
        val removed = ActionFakeNode(longClickable = false)
        var token = issue(observed, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            executor
                .execute(
                    removed,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.LONG_CLICK, token),
                ).status,
        )
        assertTrue(removed.performedActions.isEmpty())
        val disabled = ActionFakeNode(longClickable = true, enabled = false)
        token = issue(disabled, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.ACTION_NOT_SUPPORTED,
            executor
                .execute(
                    disabled,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.LONG_CLICK, token),
                ).status,
        )
        assertTrue(disabled.performedActions.isEmpty())
        val lost = ActionFakeNode(longClickable = true, throwAfterAction = true)
        token = issue(lost, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
            executor
                .execute(
                    lost,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.LONG_CLICK, token),
                ).status,
        )
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_LONG_CLICK), lost.performedActions)
        assertEquals(NodeTokenLookupStatus.RETIRED, registry.lookup(token).status)
    }

    @Test
    fun clickRewalksTokenPathRevalidatesFingerprintAndRecyclesNodes() {
        val child = ActionFakeNode(text = "Continue", clickable = true)
        val root = ActionFakeNode(children = listOf(child))
        val token = issue(child, path = listOf(0), generation = 7)

        val result =
            executor.execute(
                root,
                session,
                generation = 7,
                AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
            )

        assertEquals(AutomationActionStatus.SUCCEEDED, result.status)
        assertEquals(AccessibilityNodeInfo.ACTION_CLICK, child.performedAction)
        assertEquals(1, root.recycleCount)
        assertEquals(1, child.recycleCount)
    }

    @Test
    fun unchangedTokenRemainsUsableButMalformedTokensNeverTouchANode() {
        val child = ActionFakeNode(text = "Continue", clickable = true)
        val token = issue(child, path = emptyList(), generation = 1)

        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    child,
                    session,
                    1,
                    AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
                ).status,
        )
        assertEquals(
            AutomationActionStatus.TOKEN_UNKNOWN,
            executor
                .execute(
                    ActionFakeNode(),
                    session,
                    1,
                    AutomationNodeActionRequest(AutomationNodeAction.CLICK, "not-a-token"),
                ).status,
        )
    }

    @Test
    fun packageWindowGenerationAndFingerprintChangesRefuseBeforeAction() {
        val original = ActionFakeNode(text = "Continue", clickable = true)

        var token = issue(original, emptyList(), generation = 4)
        assertEquals(
            AutomationActionStatus.TARGET_CHANGED,
            execute(ActionFakeNode(packageName = "org.example.other", clickable = true), token, 4).status,
        )

        token = issue(original, emptyList(), generation = 4)
        assertEquals(
            AutomationActionStatus.TARGET_CHANGED,
            execute(ActionFakeNode(windowId = 99, clickable = true), token, 4).status,
        )

        token = issue(original, emptyList(), generation = 4)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            execute(ActionFakeNode(clickable = true), token, 5).status,
        )

        token = issue(original, emptyList(), generation = 4)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            execute(ActionFakeNode(text = "Changed", clickable = true), token, 4).status,
        )
    }

    @Test
    fun unsupportedCapabilityAndPlatformFailureAreDistinct() {
        var token = issue(ActionFakeNode(text = "Label"), emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.ACTION_NOT_SUPPORTED,
            execute(ActionFakeNode(text = "Label"), token, 6).status,
        )

        token = issue(ActionFakeNode(clickable = true), emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.ACTION_FAILED,
            execute(ActionFakeNode(clickable = true, performResult = false), token, 6).status,
        )
    }

    @Test
    fun missingAndOversizedSetTextArgumentsFailBeforePlatformAction() {
        val editable = ActionFakeNode(editable = true)
        var token = issue(editable, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.INVALID_ARGUMENT,
            executor
                .execute(
                    ActionFakeNode(editable = true),
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token),
                ).status,
        )

        token = issue(editable, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.INVALID_ARGUMENT,
            executor
                .execute(
                    ActionFakeNode(editable = true),
                    session,
                    6,
                    AutomationNodeActionRequest(
                        AutomationNodeAction.SET_TEXT,
                        token,
                        "x".repeat(AutomationNodeActionExecutor.MAX_SET_TEXT + 1),
                    ),
                ).status,
        )
    }

    @Test
    fun imeEnterAndSetTextSubmitRequireAnEditableImeAction() {
        var node = ActionFakeNode(editable = true, canImeEnter = true)
        var token = issue(node, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    node,
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.IME_ENTER, token),
                ).status,
        )
        assertEquals(1, node.imeEnterCount)

        node = ActionFakeNode(editable = true, canImeEnter = true)
        token = issue(node, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    node,
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "weixin.qq.com", submit = true),
                ).status,
        )
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), node.performedActions)
        assertEquals(1, node.imeEnterCount)

        node = ActionFakeNode(editable = true, canImeEnter = false)
        token = issue(node, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.IME_ENTER_UNAVAILABLE,
            executor
                .execute(node, session, 6, AutomationNodeActionRequest(AutomationNodeAction.IME_ENTER, token))
                .status,
        )
        assertEquals(
            AutomationActionStatus.IME_ENTER_UNAVAILABLE,
            executor
                .execute(
                    node,
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "query", submit = true),
                ).status,
        )
        assertTrue(node.performedActions.isEmpty())
        assertEquals(0, node.imeEnterCount)
    }

    @Test
    fun grantRefusalAtDispatchSkipsPlatformAndPreservesAnyAcknowledgedText() {
        for (allowText in listOf(false, true)) {
            val node = ActionFakeNode(editable = true, canImeEnter = true)
            val token = issue(node, emptyList(), 6)
            val request = AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "query", submit = true)
            val guarded = AutomationNodeActionExecutor(registry) { allowText && node.performedActions.isEmpty() }
            val result = guarded.execute(node, session, 6, request)
            val expected =
                if (allowText) {
                    AutomationActionStatus.TEXT_SET_IME_NOT_DISPATCHED
                } else {
                    AutomationActionStatus.ACTION_NOT_DISPATCHED
                }
            assertEquals(expected, result.status)
            val actions = if (allowText) listOf(AccessibilityNodeInfo.ACTION_SET_TEXT) else emptyList()
            assertEquals(actions, node.performedActions)
            assertEquals(0, node.imeEnterCount)
            assertEquals(!allowText, (result.toToolOutcome() as ToolExecutorResult.Failed).sideEffectFree)
        }
    }

    @Test
    fun failedImeAfterTextDispatchRetiresToken() {
        val node = ActionFakeNode(editable = true, canImeEnter = true, imeResult = false)
        val token = issue(node, emptyList(), generation = 6)
        val request = AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "query", submit = true)
        val result = executor.execute(node, session, 6, request)
        assertEquals(AutomationActionStatus.TEXT_SET_IME_REJECTED, result.status)
        val receipt = result.toToolOutcome() as ToolExecutorResult.Failed
        assertFalse(receipt.sideEffectFree)
        assertFalse(receipt.requiresReview)
        assertTrue(receipt.detail.contains("acknowledged text insertion"))
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), node.performedActions)
        assertEquals(1, node.imeEnterCount)
        assertEquals(NodeTokenLookupStatus.RETIRED, registry.lookup(token).status)
    }

    @Test
    fun rejectedStandaloneImeReturnsAnObservableFailureWithoutInsertingText() {
        val node = ActionFakeNode(editable = true, canImeEnter = true, imeResult = false)
        val token = issue(node, emptyList(), generation = 6)
        val result =
            executor.execute(
                node,
                session,
                6,
                AutomationNodeActionRequest(AutomationNodeAction.IME_ENTER, token),
            )
        val receipt = result.toToolOutcome() as ToolExecutorResult.Failed
        assertEquals(AutomationActionStatus.IME_ENTER_REJECTED, result.status)
        assertFalse(receipt.requiresReview)
        assertFalse(receipt.sideEffectFree)
        assertTrue(receipt.detail.contains("did not insert text"))
        assertTrue(node.performedActions.isEmpty())
        assertEquals(1, node.imeEnterCount)
    }

    @Test
    fun lostImeAcknowledgementPreservesAcknowledgedTextAndParksTheCall() {
        val node = ActionFakeNode(editable = true, canImeEnter = true, throwAfterIme = true)
        val token = issue(node, emptyList(), generation = 6)
        val request = AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "query", submit = true)
        val result = executor.execute(node, session, 6, request)
        assertEquals(AutomationActionStatus.TEXT_SET_IME_UNKNOWN, result.status)
        val receipt = result.toToolOutcome() as ToolExecutorResult.Failed
        assertTrue(receipt.requiresReview)
        assertFalse(receipt.sideEffectFree)
        assertTrue(receipt.detail.contains("acknowledged text insertion"))
        assertEquals(NodeTokenLookupStatus.RETIRED, registry.lookup(token).status)
    }

    @Test
    fun sensitiveSemanticsAndDeniedPackagesRefuseBeforePlatformAction() {
        val ordinary = ActionFakeNode(clickable = true)
        var token = issue(ordinary, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.SENSITIVE_UI,
            execute(ActionFakeNode(clickable = true, password = true), token, 6).status,
        )

        token = issue(ordinary, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.SENSITIVE_UI,
            execute(
                ActionFakeNode(clickable = true, accessibilityDataSensitive = true),
                token,
                6,
            ).status,
        )

        token = issue(ordinary, emptyList(), generation = 6)
        val deniedExecutor =
            AutomationNodeActionExecutor(
                registry,
                sensitiveTargetPolicy = { it == PACKAGE },
            )
        assertEquals(
            AutomationActionStatus.SENSITIVE_UI,
            deniedExecutor
                .execute(
                    ActionFakeNode(clickable = true),
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
                ).status,
        )
    }

    @Test
    fun ordinaryBusinessWordsDoNotOverrideTheExistingToolGrant() {
        var original = ActionFakeNode(text = "Pay now", clickable = true)
        var token = issue(original, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    ActionFakeNode(text = "Pay now", clickable = true),
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
                ).status,
        )

        original = ActionFakeNode(contentDescription = "OTP verification code", editable = true)
        token = issue(original, emptyList(), generation = 6)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    ActionFakeNode(contentDescription = "OTP verification code", editable = true),
                    session,
                    6,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "123456"),
                ).status,
        )
    }

    @Test
    fun settingsActionsRecheckTheLiveGrantAndKeepSemanticRefusals() {
        for (target in setOf("com.android.settings", "com.android.systemui")) {
            for ((granted, label, expected) in listOf(
                Triple(false, "Display", AutomationActionStatus.SENSITIVE_UI),
                Triple(true, "Display", AutomationActionStatus.SUCCEEDED),
                Triple(true, "Grant permission", AutomationActionStatus.SUCCEEDED),
            )) {
                val node = ActionFakeNode(packageName = target, text = label, clickable = true)
                val authorized =
                    session.copy(
                        scope = session.scope.copy(allowedPackages = setOf(target)),
                        allowSystemSettings = granted,
                    )
                val token =
                    registry.issue(
                        NodeTokenBinding(
                            target,
                            WINDOW_ID,
                            7,
                            node.observe().fingerprint(target, WINDOW_ID, emptyList()),
                            emptyList(),
                        ),
                    )
                assertEquals(
                    expected,
                    executor
                        .execute(
                            node,
                            authorized,
                            7,
                            AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
                        ).status,
                )
                assertEquals(expected == AutomationActionStatus.SUCCEEDED, node.performedAction != null)
            }
        }
    }

    @Test fun everyScrollDirectionRequiresItsOwnAdvertisedActionBeforeDispatch() {
        val directions = AutomationScrollDirection.entries
        val actions = AutomationNodeAction.entries.filter { it.scrollDirection != null }
        for (allowed in directions) {
            for (action in actions) {
                val node = ActionFakeNode(scrollable = true, scrollDirections = setOf(allowed))
                val token = issue(node, emptyList(), 7)
                val result = executor.execute(node, session, 7, AutomationNodeActionRequest(action, token))
                val supported = action.scrollDirection == allowed
                assertEquals(
                    "$allowed vs $action",
                    if (supported) AutomationActionStatus.SUCCEEDED else AutomationActionStatus.ACTION_NOT_SUPPORTED,
                    result.status,
                )
                assertEquals(if (supported) listOf(allowed.platformAction) else emptyList(), node.performedActions)
            }
        }
    }

    @Test fun snapshotOnlyAdvertisesScrollDirectionsThatCanBeDispatched() {
        val down = setOf(AutomationScrollDirection.DOWN)
        val nodes =
            listOf(
                ActionFakeNode(text = "List", scrollable = false, scrollDirections = down),
                ActionFakeNode(text = "List", enabled = false, scrollable = true, scrollDirections = down),
                ActionFakeNode(text = "List", scrollable = true, scrollDirections = down),
            )
        for (node in nodes) {
            val snapshot = requireNotNull(AutomationSnapshotEngine(registry).capture(node, session, 7).snapshot)
            val published = snapshot.nodes.single()
            val supported = node.enabled && node.scrollable
            assertEquals(if (supported) down else emptySet(), published.scrollDirections)
            val request = AutomationNodeActionRequest(AutomationNodeAction.SCROLL_DOWN, published.token)
            val result = executor.execute(node, session, 7, request)
            assertEquals(
                if (supported) AutomationActionStatus.SUCCEEDED else AutomationActionStatus.ACTION_NOT_SUPPORTED,
                result.status,
            )
            assertEquals(if (supported) listOf(down.single().platformAction) else emptyList(), node.performedActions)
        }
    }

    @Test fun removedScrollCapabilityIsStaleAndAPlatformFalseDoesNotProveNoEffect() {
        val original = ActionFakeNode(scrollable = true, scrollDirections = setOf(AutomationScrollDirection.FORWARD))
        val token = issue(original, emptyList(), 7)
        val changed = ActionFakeNode(scrollable = true, scrollDirections = setOf(AutomationScrollDirection.BACKWARD))
        val request = AutomationNodeActionRequest(AutomationNodeAction.SCROLL_FORWARD, token)
        assertEquals(AutomationActionStatus.STALE_TOKEN, executor.execute(changed, session, 7, request).status)
        assertTrue(changed.performedActions.isEmpty())
        val rejected =
            ActionFakeNode(
                scrollable = true,
                scrollDirections = setOf(AutomationScrollDirection.FORWARD),
                performResult = false,
            )
        val fresh = issue(rejected, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.ACTION_FAILED,
            executor.execute(rejected, session, 7, request.copy(token = fresh)).status,
        )
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD), rejected.performedActions)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            executor.execute(rejected, session, 7, request.copy(token = fresh)).status,
        )
        assertEquals(1, rejected.performedActions.size)
    }

    @Test fun verticalScrollNeverTurnsIntoAHorizontalPagerAction() {
        val horizontal =
            ActionFakeNode(
                scrollable = true,
                scrollDirections = setOf(AutomationScrollDirection.LEFT, AutomationScrollDirection.RIGHT),
            )
        var token = issue(horizontal, emptyList(), 7)
        val rejected =
            executor.execute(
                horizontal,
                session,
                7,
                AutomationNodeActionRequest(AutomationNodeAction.SCROLL_DOWN, token),
            )
        assertEquals(AutomationActionStatus.ACTION_NOT_SUPPORTED, rejected.status)
        assertTrue(horizontal.performedActions.isEmpty())
        token = issue(horizontal, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    horizontal,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.SCROLL_RIGHT, token),
                ).status,
        )
        assertEquals(android.R.id.accessibilityActionScrollRight, horizontal.performedAction)
        val vertical = ActionFakeNode(scrollable = true, scrollDirections = setOf(AutomationScrollDirection.DOWN))
        token = issue(vertical, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    vertical,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.SCROLL_DOWN, token),
                ).status,
        )
        assertEquals(android.R.id.accessibilityActionScrollDown, vertical.performedAction)
    }

    @Test
    fun progressIsTokenBoundAndRangeCheckedBeforeThePlatformCall() {
        val range = AutomationNodeRange(0f, 100f, 50f)
        for (value in listOf(0.0, 100.0, -1.0, 101.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val node = ActionFakeNode(range = range, canSetProgress = true)
            val token = issue(node, emptyList(), 7)
            val result =
                executor.execute(
                    node,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_PROGRESS, token, progress = value),
                )
            val valid = value.isFinite() && value in 0.0..100.0
            assertEquals(
                if (valid) AutomationActionStatus.SUCCEEDED else AutomationActionStatus.INVALID_ARGUMENT,
                result.status,
            )
            assertEquals(if (valid) android.R.id.accessibilityActionSetProgress else null, node.performedAction)
        }
    }

    @Test
    fun progressCannotBypassUnsupportedSensitiveDisabledOrChangedNodes() {
        val range = AutomationNodeRange(0f, 100f, 50f)
        val cases =
            listOf(
                ActionFakeNode(range = range) to AutomationActionStatus.ACTION_NOT_SUPPORTED,
                ActionFakeNode(canSetProgress = true) to AutomationActionStatus.ACTION_NOT_SUPPORTED,
                ActionFakeNode(range = range, canSetProgress = true, enabled = false) to
                    AutomationActionStatus.ACTION_NOT_SUPPORTED,
                ActionFakeNode(
                    range = range,
                    canSetProgress = true,
                    password = true,
                ) to AutomationActionStatus.SENSITIVE_UI,
            )
        for ((node, expected) in cases) {
            val token = issue(node, emptyList(), 7)
            assertEquals(
                expected,
                executor
                    .execute(
                        node,
                        session,
                        7,
                        AutomationNodeActionRequest(AutomationNodeAction.SET_PROGRESS, token, progress = 25.0),
                    ).status,
            )
            assertEquals(null, node.performedAction)
        }
        val token = issue(ActionFakeNode(range = range, canSetProgress = true), emptyList(), 7)
        val changed = ActionFakeNode(range = range.copy(max = 200f), canSetProgress = true)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            executor
                .execute(
                    changed,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_PROGRESS, token, progress = 25.0),
                ).status,
        )
        assertEquals(null, changed.performedAction)
    }

    @Test fun longTextAndOrdinarySendLabelsUseTheSameNodeActionContract() {
        for (label in listOf("Send", "Publish", "发送", "支付", "Delete")) {
            val node = ActionFakeNode(text = label, clickable = true)
            val token = issue(node, emptyList(), 7)
            assertEquals(AutomationActionStatus.SUCCEEDED, execute(node, token, 7).status)
        }
        val node = ActionFakeNode(editable = true)
        val token = issue(node, emptyList(), 7)
        assertEquals(
            AutomationActionStatus.SUCCEEDED,
            executor
                .execute(
                    node,
                    session,
                    7,
                    AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "x".repeat(10_000)),
                ).status,
        )
    }

    @Test
    fun changedGenerationAtDispatchBoundaryRejectsWithoutAnEffect() {
        val node = ActionFakeNode(text = "Continue", clickable = true)
        val token = issue(node, emptyList(), 7)
        var current = true
        val changing =
            object : SnapshotNode by node {
                override val text: String?
                    get() {
                        current = false
                        return node.text
                    }
            }
        val result =
            executor.execute(
                changing,
                session,
                7,
                AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
                stillCurrent = { current },
            )
        assertEquals(AutomationActionStatus.STALE_TOKEN, result.status)
        assertEquals(null, node.performedAction)
    }

    @Test
    fun retiredDuringTargetReadCannotDispatchEvenWithTheSameFingerprint() {
        val node = ActionFakeNode(text = "Continue", clickable = true)
        val token = issue(node, emptyList(), 7)
        val result =
            executor.execute(
                node,
                session,
                7,
                AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
                stillCurrent = {
                    registry.invalidate()
                    true
                },
            )
        assertEquals(AutomationActionStatus.STALE_TOKEN, result.status)
        assertEquals(null, node.performedAction)
    }

    @Test
    fun replacementObservationNeverDispatchesAnOldToken() {
        val observed = ActionFakeNode(text = "Continue", clickable = true)
        val token = issue(observed, emptyList(), 7)
        registry.beginSnapshot()
        val current = ActionFakeNode(text = "Continue", clickable = true)
        assertEquals(AutomationActionStatus.STALE_TOKEN, execute(current, token, 7).status)
        assertEquals(null, current.performedAction)
        assertEquals(1, current.recycleCount)
        assertEquals(null, registry.lookup(token).binding)
    }

    @Test
    fun aLostPlatformAcknowledgementIsUnknownAndCannotReuseItsToken() {
        val node = ActionFakeNode(text = "Continue", clickable = true, throwAfterAction = true)
        val token = issue(node, emptyList(), 7)
        assertEquals(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN, execute(node, token, 7).status)
        assertEquals(AccessibilityNodeInfo.ACTION_CLICK, node.performedAction)
        assertEquals(1, node.recycleCount)
        assertEquals(NodeTokenLookupStatus.RETIRED, registry.lookup(token).status)
        val another = ActionFakeNode(text = "Continue", clickable = true)
        assertEquals(AutomationActionStatus.STALE_TOKEN, execute(another, token, 7).status)
        assertEquals(null, another.performedAction)
    }

    @Test
    fun anUnsuccessfulPlatformCallAlsoRequiresAFreshObservation() {
        val node = ActionFakeNode(text = "Continue", clickable = true, performResult = false)
        val token = issue(node, emptyList(), 7)
        assertEquals(AutomationActionStatus.ACTION_FAILED, execute(node, token, 7).status)
        assertEquals(AccessibilityNodeInfo.ACTION_CLICK, node.performedAction)
        assertEquals(NodeTokenLookupStatus.RETIRED, registry.lookup(token).status)
    }

    @Test
    fun progressAcknowledgementLossIsNotRelabeledAsUnsupportedUi() {
        val node =
            ActionFakeNode(
                range = AutomationNodeRange(0f, 100f, 50f),
                canSetProgress = true,
                throwAfterAction = true,
            )
        val token = issue(node, emptyList(), 7)
        val result =
            executor.execute(
                node,
                session,
                7,
                AutomationNodeActionRequest(AutomationNodeAction.SET_PROGRESS, token, progress = 25.0),
            )
        assertEquals(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN, result.status)
        assertEquals(android.R.id.accessibilityActionSetProgress, node.performedAction)
        assertEquals(NodeTokenLookupStatus.RETIRED, registry.lookup(token).status)
    }

    private fun execute(
        root: ActionFakeNode,
        token: String,
        generation: Long,
    ) = executor.execute(
        root,
        session,
        generation,
        AutomationNodeActionRequest(AutomationNodeAction.CLICK, token),
    )

    private fun issue(
        node: ActionFakeNode,
        path: List<Int>,
        generation: Long,
    ): String =
        registry.issue(
            NodeTokenBinding(
                packageName = PACKAGE,
                windowId = WINDOW_ID,
                generation = generation,
                fingerprint = node.observe().fingerprint(PACKAGE, WINDOW_ID, path),
                path = path,
            ),
        )
}

class AutomationWaiterTest {
    private val clock = ActionMutableClock(Instant.parse("2026-09-05T04:00:00Z"))
    private val waiter = AutomationWaiter(clock) { clock.instant = clock.now().plus(it) }

    @Test
    fun waitsWithinBudgetUntilMatchingSnapshotAppears() {
        var calls = 0
        val result =
            waiter.waitFor(
                query = AutomationFindQuery(text = "Ready"),
                timeout = Duration.ofSeconds(2),
            ) {
                calls += 1
                AutomationSnapshotResult(
                    AutomationSnapshotStatus.SUCCESS,
                    actionSnapshot(text = if (calls < 3) "Waiting" else "Ready"),
                )
            }

        assertEquals(AutomationWaitStatus.FOUND, result.status)
        assertEquals(3, calls)
        assertEquals("Ready", result.matches.single().text)
    }

    @Test
    fun timeoutInvalidBudgetAndSnapshotRefusalAreStableResults() {
        assertEquals(
            AutomationWaitStatus.TIMED_OUT,
            waiter
                .waitFor(
                    AutomationFindQuery(text = "Never"),
                    Duration.ofMillis(250),
                    Duration.ofMillis(100),
                ) { AutomationSnapshotResult(AutomationSnapshotStatus.SUCCESS, actionSnapshot("Other")) }
                .status,
        )
        assertEquals(
            AutomationWaitStatus.INVALID_ARGUMENT,
            waiter
                .waitFor(AutomationFindQuery(text = "x"), Duration.ofSeconds(61)) {
                    error("provider must not run")
                }.status,
        )
        assertEquals(
            AutomationWaitStatus.SNAPSHOT_REFUSED,
            waiter
                .waitFor(AutomationFindQuery(text = "x"), Duration.ofSeconds(1)) {
                    AutomationSnapshotResult(AutomationSnapshotStatus.SENSITIVE_UI)
                }.status,
        )
    }
}

private fun actionSession() =
    ActiveAutomationSession(
        id = "session",
        startedAt = Instant.EPOCH,
        scope =
            AutomationSessionScope(
                allowedPackages = setOf(PACKAGE),
                deniedPackages = emptySet(),
                maxActions = 30,
                expiresAt = Instant.parse("2100-01-01T00:00:00Z"),
            ),
    )

private fun snapshotNode(
    token: String,
    text: String,
    description: String,
    clickable: Boolean,
) = AutomationSnapshotNode(
    token = token,
    parentToken = null,
    depth = 0,
    className = "android.widget.Button",
    text = text,
    contentDescription = description,
    viewId = "$PACKAGE:id/$token",
    bounds = AutomationNodeBounds(0, 0, 10, 10),
    clickable = clickable,
    longClickable = false,
    editable = false,
    scrollable = false,
    enabled = true,
)

private fun actionSnapshot(text: String) =
    AutomationSnapshot(
        packageName = PACKAGE,
        windowId = WINDOW_ID,
        generation = 1,
        createdAt = Instant.EPOCH,
        nodes = listOf(snapshotNode("token", text, "description", clickable = false)),
        truncated = false,
    )

private class ActionMutableClock(
    var instant: Instant,
) : Clock {
    override fun now(): Instant = instant
}

@Suppress("LongParameterList")
private class ActionFakeNode(
    override val packageName: String? = PACKAGE,
    override val windowId: Int = WINDOW_ID,
    override val className: String? = "android.view.View",
    override val text: String? = null,
    override val contentDescription: String? = null,
    override val viewId: String? = null,
    override val bounds: AutomationNodeBounds = AutomationNodeBounds(0, 0, 10, 10),
    override val clickable: Boolean = false,
    override val longClickable: Boolean = false,
    override val editable: Boolean = false,
    override val scrollable: Boolean = false,
    override val enabled: Boolean = true,
    override val visibleToUser: Boolean = true,
    override val password: Boolean = false,
    override val accessibilityDataSensitive: Boolean = false,
    private val children: List<ActionFakeNode> = emptyList(),
    private val performResult: Boolean = true,
    private val imeResult: Boolean = performResult,
    private val throwAfterIme: Boolean = false,
    private val throwAfterAction: Boolean = false,
    override val range: AutomationNodeRange? = null,
    override val canSetProgress: Boolean = false,
    override val canImeEnter: Boolean = false,
    override val scrollDirections: Set<AutomationScrollDirection> = emptySet(),
) : SnapshotNode {
    var recycleCount = 0
        private set
    val performedActions = mutableListOf<Int>()
    val performedAction: Int?
        get() = performedActions.lastOrNull()
    var imeEnterCount = 0
        private set

    override val childCount: Int
        get() = children.size

    override fun childAt(index: Int): SnapshotNode? = children.getOrNull(index)

    override fun performAction(
        action: Int,
        arguments: Bundle?,
    ): Boolean {
        performedActions += action
        check(!throwAfterAction) { "lost acknowledgement after platform entry" }
        return performResult
    }

    override fun setText(value: String): Boolean {
        performedActions += AccessibilityNodeInfo.ACTION_SET_TEXT
        if (throwAfterAction) error("Platform acknowledgement lost after dispatch")
        return performResult
    }

    override fun imeEnter(): Boolean {
        imeEnterCount += 1
        check(!throwAfterAction && !throwAfterIme) { "lost IME acknowledgement after platform entry" }
        return imeResult
    }

    override fun setProgress(value: Float): Boolean {
        performedActions += android.R.id.accessibilityActionSetProgress
        check(!throwAfterAction) { "lost progress acknowledgement after platform entry" }
        return performResult
    }

    override fun recycle() {
        recycleCount += 1
    }
}

private const val PACKAGE = "com.example.fixture"
private const val WINDOW_ID = 42

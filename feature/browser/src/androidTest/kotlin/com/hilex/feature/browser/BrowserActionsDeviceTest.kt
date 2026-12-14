package com.hilex.feature.browser

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.browser.ActionStatus
import com.hilex.tools.browser.BrowserNodeAction
import com.hilex.tools.browser.BrowserToolBridge
import com.hilex.tools.browser.ScreenshotStatus
import com.hilex.tools.browser.ScrollStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The on-device verification gate for HXA-062 (verification-matrix row
 * `:feature:browser:connectedDebugAndroidTest`). Runs the REAL System WebView through the
 * production [BrowserToolBridgeImpl] and proves the `browser.*` actions behave fail-closed on a
 * live page, per doc 09 §3.3/§3.4:
 *
 * - a password field and a payment field are REFUSED (the JS gate and the host
 *   [com.hilex.tools.browser.SensitiveFieldClassifier] agree; the reason is the category), while
 *   an ordinary field / button PERFORMS;
 * - `browser_type` actually mutates the DOM (a fresh snapshot reads the new value back);
 * - a node token from a pre-navigation snapshot is STALE on the action path after a navigation;
 * - an action addressed to an unknown tab fails closed as NO_TAB;
 * - `browser_scroll` reports SCROLLED on a settled page;
 * - `browser_screenshot` fails closed as NO_PAGE when the tab's WebView is not attached to a
 *   sized window (this harness keeps it detached, as [BrowserSnapshotDeviceTest] does) — the
 *   happy SAVED path is pinned by the JVM mapping test plus core:workspace's writeArtifact tests.
 *
 * Threading: [BrowserController] is main-thread-only, and the bridge encapsulates the main-thread
 * hop internally (its `onMain`/`onMainAsync` post to the main looper and block). So every bridge
 * call is made directly from the (non-main) instrumentation thread, exactly as a real tool
 * executor on Dispatchers.IO would call it.
 */
@RunWith(AndroidJUnit4::class)
class BrowserActionsDeviceTest {
    private lateinit var controller: BrowserController
    private lateinit var fixture: BrowserActivityFixture
    private lateinit var bridge: BrowserToolBridge

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        fixture = BrowserActivityFixture()

        controller = fixture.controller
        // These are action semantics tests. Cold-engine cost has its own startup benchmark;
        // finish the existing asynchronous preparation before exercising 3-second main hops.
        onMain { controller.warmUpEngine() }
        awaitState("browser engine prepared") {
            controller.engineState.value.takeIf {
                it == BrowserEngineState.READY || it == BrowserEngineState.FAILED
            }
        }
        assertEquals(BrowserEngineState.READY, controller.engineState.value)
        // A real store over a temp dir so the bridge is fully constructed. The NO_PAGE screenshot
        // path never writes to it; the SAVED path is exercised by the JVM mapping test instead.
        val screenshotDir = File(context.cacheDir, "hxa062-browser-screenshot").apply { mkdirs() }
        bridge =
            BrowserToolBridgeImpl(
                controller,
                WorkspaceArtifactStore(ScopeRootResolver { screenshotDir.toPath() }),
                "hxa062test",
            )
    }

    @After
    fun tearDown() {
        fixture.close()
        onMain { controller.destroy() }
    }

    // ── the dual sensitive-field refusal (doc 09 §3.3/§3.4) ──────────────────────────────

    @Test
    fun sensitiveFieldsAreRefusedAndOrdinaryFieldsPerform() {
        val page =
            "data:text/html,<h1>Form</h1><button id=\"go\">Go</button>" +
                "<input type=\"text\" id=\"u\" value=\"user\">" +
                "<input type=\"password\" id=\"pw\" value=\"secret\">" +
                "<input type=\"text\" id=\"cc\" autocomplete=\"cc-number\" value=\"ccv\">"
        val tabId = onMain { controller.newTab() }
        navigateToLoadedPage(tabId, page)

        val snap = bridge.snapshot(tabId)
        assertTrue("a settled page must snapshot", snap.ok)

        // A password field's value is never read, so it is the only field with an empty value.
        val button = snap.nodes.single { it.role == "button" }
        val password = snap.nodes.first { it.role == "field" && it.value.isEmpty() }
        val normal = snap.nodes.first { it.role == "field" && it.value == "user" }
        val payment = snap.nodes.first { it.role == "field" && it.value == "ccv" }

        // A password field is refused, category "password" — never PERFORMED.
        val pw = bridge.click(tabId, password.token)
        assertEquals(ActionStatus.REFUSED, pw.status)
        assertEquals("password", pw.reason)

        // A payment field (cc-number) is refused, category "payment" — the card number is not typed.
        val pay = bridge.type(tabId, payment.token, "4111 1111 1111 1111")
        assertEquals(ActionStatus.REFUSED, pay.status)
        assertEquals("payment", pay.reason)

        // An ordinary button performs; an ordinary field performs.
        assertEquals(ActionStatus.PERFORMED, bridge.click(tabId, button.token).status)
        assertEquals(ActionStatus.PERFORMED, bridge.type(tabId, normal.token, "typed").status)
    }

    @Test
    fun aTypedValueReachesTheFieldInTheRealWebView() {
        val page = "data:text/html,<input type=\"text\" id=\"u\" value=\"before\">"
        val tabId = onMain { controller.newTab() }
        navigateToLoadedPage(tabId, page)

        val observed = bridge.snapshot(tabId).nodes.single { it.role == "field" }
        val token =
            bridge
                .find(tabId, "field")
                .matches
                .single()
                .token
        assertEquals(observed.token, token)
        assertEquals(ActionStatus.STALE_TOKEN, bridge.type(tabId, token.dropLast(1), "wrong").status)
        assertEquals("\"before\"", evaluateFixture(tabId, "document.getElementById('u').value"))
        assertEquals(ActionStatus.PERFORMED, bridge.type(tabId, token, "hello").status)

        // The mutation is real: a fresh snapshot reads the new value back from the DOM.
        val after = bridge.snapshot(tabId)
        assertTrue("the typed value must be present in the DOM", after.ok && after.nodes.any { it.value == "hello" })
    }

    // ── token invalidation on the action path ────────────────────────────────────────────

    @Test
    fun blankLinkNavigatesOnceInItsOriginalTab() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(tab, "data:text/html,<a target='_BLANK' href='about:blank'>Continue</a>")
        val before = requireNotNull(controller.tab(tab)).navigationGeneration
        val link = bridge.snapshot(tab).nodes.single { it.role == "link" }
        assertEquals(ActionStatus.PERFORMED, bridge.click(tab, link.token).status)
        awaitState("blank destination committed") {
            controller.tab(tab)?.takeIf {
                it.url == "about:blank" && !it.isLoading && it.error == null && it.navigationGeneration == before + 1
            }
        }
        assertEquals(ActionStatus.STALE_TOKEN, bridge.click(tab, link.token).status)
    }

    @Test
    fun onlyOrdinaryBlankWebLinksAreRoutedAndFocusCannotRetargetTheClick() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(
            tab,
            "data:text/html,<base target='_blank'><a href='https://example.org/' " +
                "onfocus='this.target=String(1)' onclick='window.clicked=true;event.preventDefault()'>Focus</a>" +
                "<a href='https://example.org/' download>Download</a>" +
                "<a href='https://example.org/' target='named'>Frame</a><a href='intent:example'>External</a>" +
                "<a href='javascript:void(0)'>Script</a><a href='http://example.org/'>HTTP</a>",
        )
        val token =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.text == "Focus" }
                .token
        // An unattached WebView need not deliver native focus events. Trigger the handler synchronously.
        evaluateFixture(tab, "document.links[0].focus=function(){this.dispatchEvent(new FocusEvent('focus'))};true")
        val links = onMain { requireNotNull(controller.latestSnapshot(tab)).nodes.filter { it.role == "link" } }
        assertEquals(listOf(true, false, false, false, false, true), links.map { it.routeInTab })
        assertEquals(ActionStatus.STALE_TOKEN, bridge.click(tab, token).status)
        assertEquals("true", evaluateFixture(tab, "document.links[0].target==='1' && !window.clicked"))
    }

    @Test
    fun cancelledBlankClickRestoresTargetAndCannotOpenPopup() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(
            tab,
            "data:text/html,<base target='_blank'><a href='about:blank' " +
                "onclick='event.preventDefault();window.count=(window.count||0)+1;window.open(this.href)'>Go</a>",
        )
        val before = requireNotNull(controller.tab(tab)).navigationGeneration
        val token =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.role == "link" }
                .token
        assertEquals(ActionStatus.PERFORMED, bridge.click(tab, token).status)
        assertEquals("true", evaluateFixture(tab, "window.count===1 && !document.links[0].hasAttribute('target')"))
        assertEquals(before, requireNotNull(controller.tab(tab)).navigationGeneration)
        evaluateFixture(tab, "document.links[0].target='_self'")
        assertEquals(ActionStatus.STALE_TOKEN, bridge.click(tab, token).status)
        assertEquals("1", evaluateFixture(tab, "window.count"))
    }

    @Test
    fun clickDispatchAndDestinationCommitAreVerifiedSeparately() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(tab, "data:text/html,<a href='about:blank'>Continue</a>")
        val before = requireNotNull(controller.tab(tab)).navigationGeneration
        val link = bridge.snapshot(tab).nodes.single { it.role == "link" }
        assertEquals(ActionStatus.PERFORMED, bridge.click(tab, link.token).status)
        awaitState("link destination committed") {
            controller.tab(tab)?.takeIf {
                it.url == "about:blank" && !it.isLoading && it.error == null && it.navigationGeneration > before
            }
        }
        assertEquals(ActionStatus.STALE_TOKEN, bridge.click(tab, link.token).status)
    }

    @Test
    fun anOldTokenIsStaleOnTheActionPathAfterNavigation() {
        val tabId = onMain { controller.newTab() }
        navigateToLoadedPage(tabId, "data:text/html,<button id=\"a\">A</button>")
        val snap = bridge.snapshot(tabId)
        assertTrue(snap.ok)
        val token = snap.nodes.single { it.role == "button" }.token

        // A newer committed navigation bumps the generation: the old token is stale.
        navigateToLoadedPage(tabId, "data:text/html,<button id=\"b\">B</button>")
        val outcome = bridge.click(tabId, token)
        assertEquals(ActionStatus.STALE_TOKEN, outcome.status)
        assertEquals("unknown-token", outcome.reason)
    }

    @Test
    fun anActionOnAnUnknownTabFailsClosedAsNoTab() {
        val tabId = onMain { controller.newTab() }
        navigateToLoadedPage(tabId, "data:text/html,<button id=\"a\">A</button>")
        val token =
            bridge
                .snapshot(tabId)
                .nodes
                .single { it.role == "button" }
                .token

        // A well-formed token from a real tab, but addressed to a tab that does not exist.
        assertEquals(ActionStatus.NO_TAB, bridge.click("no-such-tab", token).status)
    }

    // ── scroll / screenshot ──────────────────────────────────────────────────────────────

    @Test
    fun scrollOnASettledPageReportsScrolled() {
        val tabId = onMain { controller.newTab() }
        navigateToLoadedPage(tabId, "data:text/html,<h1>S</h1>")
        assertEquals(ScrollStatus.SCROLLED, bridge.scroll(tabId, 0, 200).status)
    }

    @Test
    fun screenshotOfAnUnattachedWebViewFailsClosedAsNoPage() {
        // The real Activity fixture normally sizes the view. Explicitly remove its renderable
        // size to test the no-page capture boundary rather than assuming a detached fixture.
        val tabId = onMain { controller.newTab() }
        navigateToLoadedPage(tabId, "data:text/html,<h1>S</h1>")
        onMain {
            val view = requireNotNull(controller.hostView(tabId))
            view.layout(0, 0, 0, 0)
            assertEquals(0, view.width)
            assertEquals(0, view.height)
        }
        assertEquals(ScreenshotStatus.NO_PAGE, bridge.screenshot(tabId).status)
    }

    // ── open loads a real tab ─────────────────────────────────────────────────────────────

    @Test
    fun openLoadsANewTabThatSnapshots() {
        val opened = bridge.open("data:text/html,<h1>Opened</h1>")
        assertEquals("data:opaque", opened.origin)
        assertTrue("open must return a usable tab id", opened.tabId.isNotBlank())
        settleLoaded(opened.tabId)

        val snap = bridge.snapshot(opened.tabId)
        assertTrue("the opened tab must snapshot", snap.ok)
        assertTrue(snap.nodes.any { it.role == "heading" && it.text == "Opened" })
    }

    @Test
    fun explicitActionsVerifyDomEffectsAndRefuseInvalidTargets() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(
            tab,
            "data:text/html,<input value='before'><select>" +
                "<option value='a'>A</option><option value='b'>B</option><option value='x' disabled>X</option>" +
                "</select><button onkeydown=\"this.textContent=event.key\">Key</button>",
        )

        fun token(value: String) =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.value == value }
                .token
        assertEquals(
            ActionStatus.PERFORMED,
            bridge.nodeAction(tab, token("before"), BrowserNodeAction.APPEND, " after").status,
        )
        assertTrue(bridge.snapshot(tab).nodes.any { it.value == "before after" })
        assertEquals(ActionStatus.REFUSED, bridge.nodeAction(tab, token("A"), BrowserNodeAction.SELECT, "x").status)
        assertEquals(ActionStatus.PERFORMED, bridge.nodeAction(tab, token("A"), BrowserNodeAction.SELECT, "B").status)
        assertTrue(bridge.snapshot(tab).nodes.any { it.value == "B" })
        val button =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.role == "button" }
                .token
        assertEquals(ActionStatus.PERFORMED, bridge.nodeAction(tab, button, BrowserNodeAction.PRESS, "Enter").status)
        assertTrue(bridge.snapshot(tab).nodes.any { it.text == "Enter" })
        val fresh =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.role == "button" }
                .token
        assertEquals(ActionStatus.REFUSED, bridge.nodeAction(tab, fresh, BrowserNodeAction.SUBMIT, "").status)
    }

    @Test
    fun submitUsesValidationAndDoesNotEquateDispatchWithBusinessSuccess() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(
            tab,
            "data:text/html,<h1>not submitted</h1>" +
                "<form onsubmit=\"event.preventDefault();document.querySelector('h1').textContent='handled'\">" +
                "<input required><button>Submit</button></form>",
        )

        fun submitToken() =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.role == "button" }
                .token
        assertEquals(ActionStatus.PERFORMED, bridge.nodeAction(tab, submitToken(), BrowserNodeAction.SUBMIT, "").status)
        assertTrue(bridge.snapshot(tab).nodes.any { it.text == "not submitted" })
        val field =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.role == "field" }
                .token
        assertEquals(ActionStatus.PERFORMED, bridge.type(tab, field, "valid").status)
        assertEquals(ActionStatus.PERFORMED, bridge.nodeAction(tab, submitToken(), BrowserNodeAction.SUBMIT, "").status)
        assertTrue(bridge.snapshot(tab).nodes.any { it.text == "handled" })
    }

    @Test
    fun nodeActionsRespectCancellationSensitiveFieldsAndOldPages() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(tab, "data:text/html,<input type=password><input value=before>")
        val snap = bridge.snapshot(tab)
        val normal = snap.nodes.single { it.value == "before" }.token
        val secret = snap.nodes.single { it.role == "field" && it.value.isEmpty() }.token
        assertEquals(ActionStatus.REFUSED, bridge.nodeAction(tab, secret, BrowserNodeAction.APPEND, "bad").status)
        assertEquals(
            ActionStatus.REFUSED,
            bridge.nodeAction(tab, normal, BrowserNodeAction.APPEND, "bad") { false }.status,
        )
        assertTrue(bridge.snapshot(tab).nodes.any { it.value == "before" })
        navigateToLoadedPage(tab, "data:text/html,<input value=new>")
        assertEquals(ActionStatus.STALE_TOKEN, bridge.nodeAction(tab, normal, BrowserNodeAction.APPEND, "bad").status)
        assertTrue(bridge.snapshot(tab).nodes.any { it.value == "new" })
    }

    @Test
    fun dynamicInsertionRefusesOldIndexAndFreshObservationRecoversWithoutReplay() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(
            tab,
            "data:text/html,<p id=note>Before</p>" +
                "<button id=go onclick=\"this.dataset.clicks=Number(this.dataset.clicks||0)+1\">Go</button>",
        )
        val original =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.text == "Go" }
                .token
        evaluateFixture(tab, "document.getElementById('note').textContent='Unrelated update'; 'ok';")
        // Unrelated body text does not force a full snapshot or invalidate the observed target.
        assertEquals(ActionStatus.PERFORMED, bridge.click(tab, original).status)
        evaluateFixture(
            tab,
            "var extra=document.createElement('button'); extra.textContent='Other'; " +
                "extra.onclick=function(){this.dataset.clicked='yes'}; document.body.prepend(extra); 'ok';",
        )
        assertEquals(ActionStatus.STALE_TOKEN, bridge.click(tab, original).status)
        assertEquals("\"1\"", evaluateFixture(tab, "document.getElementById('go').dataset.clicks"))
        assertEquals("\"no\"", evaluateFixture(tab, "document.querySelector('button').dataset.clicked || 'no'"))
        val fresh =
            bridge
                .snapshot(tab)
                .nodes
                .single { it.text == "Go" }
                .token
        assertEquals(ActionStatus.PERFORMED, bridge.click(tab, fresh).status)
        assertEquals("\"2\"", evaluateFixture(tab, "document.getElementById('go').dataset.clicks"))
    }

    @Test
    fun changedInputAndLinkAreRefusedBeforeDispatch() {
        val tab = onMain { controller.newTab() }
        navigateToLoadedPage(tab, "data:text/html,<input id=field value=before><a id=link href='/old'>Link</a>")
        val observed = bridge.snapshot(tab)
        assertTrue("fixture snapshot failed: ${observed.message}", observed.ok)
        assertTrue("fixture must include input and link", observed.nodes.any { it.text == "Link" && it.href == "/old" })
        val field = observed.nodes.single { it.value == "before" }.token
        val link = observed.nodes.single { it.text == "Link" }.token
        evaluateFixture(tab, "document.getElementById('field').name='renamed'; 'ok';")
        assertEquals(ActionStatus.STALE_TOKEN, bridge.type(tab, field, "overwrite").status)
        evaluateFixture(tab, "document.getElementById('field').removeAttribute('name'); 'ok';")
        evaluateFixture(
            tab,
            "document.getElementById('field').value='changed'; " +
                "document.getElementById('link').href='#new'; 'ok';",
        )
        assertEquals(ActionStatus.STALE_TOKEN, bridge.type(tab, field, "overwrite").status)
        assertEquals(ActionStatus.STALE_TOKEN, bridge.nodeAction(tab, field, BrowserNodeAction.APPEND, "append").status)
        assertEquals(ActionStatus.STALE_TOKEN, bridge.click(tab, link).status)
        assertEquals("\"changed\"", evaluateFixture(tab, "document.getElementById('field').value"))
    }

    /** Fixture-only DOM mutation/read; production tools still accept no arbitrary scripts. */
    private fun evaluateFixture(
        tab: String,
        script: String,
    ): String? {
        var raw: String? = null
        val done = CountDownLatch(1)
        onMain {
            controller.evaluateFixed(tab, script) { outcome ->
                raw = (outcome as? EvalFixedOutcome.Result)?.raw
                done.countDown()
            }
        }
        assertTrue("fixture evaluation timed out", done.await(10, TimeUnit.SECONDS))
        return raw
    }

    // ---------------------------------------------------------------- helpers

    /** Navigates [tabId] to [dataUrl] (a `data:` document) and waits for the committed page. */
    private fun navigateToLoadedPage(
        tabId: String,
        dataUrl: String,
    ) {
        onMain { controller.navigate(tabId, dataUrl) }
        settleLoaded(tabId)
    }

    /** Polls the thread-safe StateFlow until [tabId]'s page is committed (or times out). */
    private fun settleLoaded(tabId: String) {
        awaitState("page $tabId finished") {
            controller.state.value.tabs
                .firstOrNull { it.id == tabId }
                ?.takeIf { !it.isLoading && it.error == null && it.navigationGeneration >= 1 }
        }
    }

    /** Runs [controller] work on the app main thread and returns its value. */
    private fun <T> onMain(action: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        val holder = arrayOfNulls<Any>(1)
        val failure = arrayOfNulls<Throwable>(1)
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                holder[0] = action()
            } catch (t: Throwable) {
                failure[0] = t
            } finally {
                latch.countDown()
            }
        }
        assertTrue("main-thread work timed out", latch.await(30, TimeUnit.SECONDS))
        failure[0]?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return holder[0] as T
    }

    /** Polls [condition] (against the thread-safe StateFlow) until non-null or timeout. */
    private fun <T> awaitState(
        description: String,
        condition: () -> T?,
    ): T {
        val deadline = System.currentTimeMillis() + DEFAULT_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            val value = condition()
            if (value != null) return value
            Thread.sleep(100L)
        }
        org.junit.Assert.fail("timed out: $description")
        error("unreachable")
    }

    private companion object {
        const val DEFAULT_WAIT_MS = 15_000L
    }
}

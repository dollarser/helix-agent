package com.hilex.app.eval

import com.hilex.app.AppContainer
import com.hilex.core.storage.entity.ToolCallEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal fun json94(raw: String): JSONObject =
    try {
        JSONObject(raw)
    } catch (_: JSONException) {
        // Malformed attempts remain in the ledger and cannot supply a successful JSON receipt.
        JSONObject()
    }

private data class Browser94Call(
    val row: ToolCallEntity,
    val status: String?,
    val verified: Boolean,
    val payload: JSONObject,
    val missingKey: Boolean,
    val delivery: String,
) {
    val args = json94(row.argsJson)
    val tab = args.optString("tabId", payload.optString("tabId"))
    val ok = row.state == "COMPLETED" && verified && status == "SUCCEEDED" && !row.modelCallId.isNullOrBlank()
    val sent = ok && delivery.startsWith("[SUCCEEDED] ")
    val result = payload.optString("status")
}

internal class LiveBrowser94Evidence(
    private val c: AppContainer,
    private val session: String,
    private val goal: Browser94Goal,
    private val page: LiveBrowser94Page,
) {
    private val routes = mutableMapOf<String, Boolean>()
    private val landings = mutableMapOf<Pair<String, Long>, Pair<String, String>>()
    private val hosted = HostedSearch94().takeIf { goal == Browser94Goal.HOSTED }
    private val wire =
        Live94Delivery(c, hosted) {
            if (goal == Browser94Goal.SEARCH) withContext(Dispatchers.Main.immediate) { observeSearch() }
        }
    private var effect = false
    private var answer = false
    private val targets = goal.targets.toSet()
    private val covered = mutableSetOf<String>()

    fun observe() = wire.observe()

    fun restore() = wire.restore()

    private fun calls(): List<Browser94Call> =
        c.storage.turns.listBySession(session).flatMap { turn ->
            c.storage.toolCalls.listByTurn(turn.id).map { row ->
                val saved = c.storage.toolResults.byToolCall(row.id)
                val raw = saved?.let { c.storage.toolResults.readContent(it) }.orEmpty()
                Browser94Call(
                    row,
                    saved?.status,
                    saved?.verified == true,
                    json94(raw),
                    "not-configured" in raw || saved?.summary.orEmpty().contains("not-configured"),
                    wire.content("${turn.id}/${row.id}"),
                )
            }
        }

    fun report() {
        hosted?.let {
            browser94Status(
                "HOSTED admitted=${it.admitted} completed=${it.completed} browserOffered=${it.browserOffered}",
            )
        }
        val rows = calls()
        rows.forEach { call ->
            val name = call.row.name.takeIf { it.startsWith("browser_") || it in targets } ?: "other"
            browser94Status(
                "$goal ${call.row.turnId}/${call.row.id} $name ${call.row.state} result=${call.status} " +
                    "verified=${call.verified} delivered=${call.delivery.isNotEmpty()}",
            )
            if (goal == Browser94Goal.SEARCH && call.row.name == "browser_click") {
                browser94Status("SEARCH routeInTab=${routes[call.args.optString("token")]}")
            }
            if (call.ok && call.row.name in setOf("browser_screenshot", "browser_download")) {
                page.artifact(call.payload, call.row.name == "browser_screenshot")
            }
        }
        browser94Status(
            "$goal effect=$effect answer=$answer covered=$covered missing=${targets - covered} calls=${rows.size}",
        )
    }

    fun score(turn: String) {
        val rows = calls()
        val reply = liveResourceAnswer(c, session, turn)
        val delivered = rows.filter { it.sent }
        when (goal) {
            Browser94Goal.FORM, Browser94Goal.ATTACHMENT, Browser94Goal.OBSERVATION -> {
                local(delivered, reply)
            }

            Browser94Goal.HOSTED -> {
                hostedSearch(reply)
            }

            Browser94Goal.NO_KEY -> {
                noKey(rows, reply)
            }

            Browser94Goal.SEARCH -> {
                search(rows, reply)
            }

            Browser94Goal.NAVIGATION -> {
                navigation(delivered, reply)
            }

            Browser94Goal.DOWNLOAD -> {
                effect = delivered.any(::downloaded)
                answer = page.download in reply
            }

            Browser94Goal.READ, Browser94Goal.RAW -> {
                fetch(delivered, reply)
            }
        }
        if (effect && targets.size == 1 && goal != Browser94Goal.NO_KEY) covered += targets
        check(effect && answer) { "$goal effect=$effect answer=$answer missing=${targets - covered}" }
    }

    private fun downloaded(call: Browser94Call): Boolean =
        call.row.name == "browser_download" && call.result == "saved" && call.args.optString("url") == RFC94 &&
            page.artifact(call.payload, false) && page.download in call.delivery

    private fun hostedSearch(reply: String) {
        val facts = requireNotNull(hosted)
        effect =
            facts.admitted && facts.completed && !facts.browserOffered &&
            "OpenAI web search: completed." in reply
        answer =
            Regex(
                """https://(?:www\.)?iana\.org/(?:help/example-domains|domains/reserved)""",
            ).containsMatchIn(reply) &&
            "示例" in reply && Regex("(?:不可|不能|无法|不开放|不允许|不提供|不得|不供).{0,15}注册").containsMatchIn(reply)
    }

    private fun noKey(
        rows: List<Browser94Call>,
        reply: String,
    ) {
        effect =
            rows.any {
                it.row.name == "web_search" && !it.row.modelCallId.isNullOrBlank() && it.row.state == "FAILED" &&
                    it.status == "FAILED" && it.missingKey && "not-configured" in it.delivery
            }
        answer = listOf("未配置", "密钥", "未启用", "not-configured", "key").any { reply.contains(it, true) }
        if (effect) browser94Status("NO_KEY web_search=not-configured verified negative path only")
    }

    private fun local(
        rows: List<Browser94Call>,
        reply: String,
    ) {
        val dom = page.dom()
        val local = rows.filter { it.tab == page.tab }
        val receipt = dom.optString("receipt") == page.receipt
        answer = page.receipt in reply
        effect = receipt &&
            when (goal) {
                Browser94Goal.FORM -> {
                    dom.optString("name") == "Maple" && dom.optString("slot") == "Blue"
                }

                Browser94Goal.ATTACHMENT -> {
                    dom.optString("file") == page.filename
                }

                else -> {
                    dom.optString("scrolled") == "yes" &&
                        local.any {
                            it.row.name == "browser_screenshot" && it.result == "saved" &&
                                page.artifact(it.payload, true) &&
                                it.payload.getString("reference").substringAfterLast('/') in reply
                        }
                }
            }
        if (effect) creditLocal(rows)
        if (goal == Browser94Goal.ATTACHMENT) effect = "browser_upload" in covered
    }

    private fun creditLocal(rows: List<Browser94Call>) {
        rows.filter { it.row.name in targets }.forEach { call ->
            val name = call.row.name
            if (name != "browser_tabs" && call.tab != page.tab) return@forEach
            val matches =
                when (goal) {
                    Browser94Goal.OBSERVATION -> observation(call)
                    Browser94Goal.ATTACHMENT -> attachment(call)
                    else -> form(call)
                }
            if (matches) covered += name
        }
    }

    private fun observedReady(call: Browser94Call): Boolean =
        call.args.optString("query").equals("Ready", true) &&
            call.result == "SATISFIED" && call.args.optString("condition") == "PRESENT" &&
            call.payload.optBoolean("textMatched") &&
            call.payload.optInt("matchCount", -1) == (if (page.heading) 1 else 0) &&
            (page.heading || !call.payload.has("token"))

    private fun observation(call: Browser94Call): Boolean {
        val out = call.payload
        return when (call.row.name) {
            "browser_tabs" -> {
                page.tab in out.optJSONArray("tabs")?.toString().orEmpty() && page.tab in call.delivery
            }

            "browser_snapshot" -> {
                out.optString("url") == page.url && out.optString("backend") == "WEBVIEW_DOM"
            }

            "browser_find" -> {
                call.args.optString("query").equals("Lighthouse", true) &&
                    out.optInt("matchCount") > 0 && !out.optBoolean("observationExpired")
            }

            "browser_wait" -> {
                observedReady(call)
            }

            "browser_scroll" -> {
                call.result == "scrolled" && out.optInt("dy") > 0
            }

            "browser_screenshot" -> {
                call.result == "saved" && page.artifact(out, true)
            }

            else -> {
                false
            }
        }
    }

    private fun form(call: Browser94Call): Boolean =
        call.result == "performed" &&
            when (call.row.name) {
                "browser_type" -> call.args.optString("text") == "Maple"
                "browser_select" -> call.args.optString("value") == "Blue"
                "browser_press" -> call.args.optString("key") == "Enter"
                "browser_click", "browser_submit" -> call.payload.optString("tag") == "button"
                else -> false
            }

    private fun attachment(call: Browser94Call): Boolean {
        val out = call.payload
        return call.result == "attached" && out.optString("pageUrl") == page.url &&
            out.optString("path") == page.source && out.optString("sha256") == page.hash &&
            out.optInt("sizeBytes") == page.receipt.toByteArray().size
    }

    private fun search(
        rows: List<Browser94Call>,
        reply: String,
    ) {
        val trace = BrowserSearch94Trace(reply) { tab, generation -> landings[tab to generation] }
        for (call in rows) {
            val sent = if (call.sent) json94(call.delivery.removePrefix("[SUCCEEDED] ")) else null
            if (call.row.name == "browser_snapshot") {
                val generation = call.payload.optLong("navigationGeneration")
                val landed = landings.containsKey(call.tab to generation)
                browser94Status("SEARCH generation=$generation structured=${sent?.has("fingerprint")} history=$landed")
            }
            trace.observe(call.row.name, call.tab, call.args.optString("token"), call.payload, sent)
        }
        effect = trace.effect
        answer = trace.answer
    }

    // These WebView facts are transient. Capture them before the next model response can change the tab.
    private fun observeSearch() {
        val owned =
            c.browser.state.value.tabs
                .filter { it.originSessionId == session }
        owned.forEach { tab ->
            val snapshot = c.browser.latestSnapshot(tab.id) ?: return@forEach
            if (tab.isLoading || tab.error != null ||
                snapshot.navigationGeneration != tab.navigationGeneration
            ) {
                return@forEach
            }
            snapshot.nodes.forEach { routes[it.token] = it.routeInTab }
            val view = c.browser.hostView(tab.id) ?: return@forEach
            val entry = view.copyBackForwardList().currentItem ?: return@forEach
            if (entry.url == tab.url) {
                landings[tab.id to tab.navigationGeneration] = entry.originalUrl.orEmpty() to tab.url
            }
        }
    }

    private fun navigation(
        rows: List<Browser94Call>,
        reply: String,
    ) {
        val urls = setOf(EXAMPLE94, "https://example.org/")
        answer = listOf("example.com", "example.org", "Example Domain").all { reply.contains(it, true) }
        effect =
            rows.groupBy { it.tab }.any { (id, group) ->
                if (!settledAtExample(id)) return@any false
                val observed =
                    group.filter {
                        it.row.name == "browser_snapshot" &&
                            it.payload.optString("title") == "Example Domain"
                    }
                if (!observed.map { it.payload.optString("url") }.containsAll(urls)) return@any false
                group.filter { it.payload.optString("url") in urls }.forEach {
                    val valid =
                        when (it.row.name) {
                            "browser_open" -> true
                            "browser_navigate" -> it.result == "started"
                            "browser_history" -> it.result == "moved" && it.args.optString("direction") == "back"
                            "browser_reload" -> it.result == "reloaded"
                            else -> false
                        }
                    if (valid) covered += it.row.name
                }
                covered.containsAll(listOf("browser_history", "browser_reload"))
            }
    }

    private fun settledAtExample(id: String): Boolean {
        val tab = c.browser.tab(id) ?: return false
        return tab.originSessionId == session && tab.url == EXAMPLE94 && !tab.isLoading && tab.error == null
    }

    private fun fetch(
        rows: List<Browser94Call>,
        reply: String,
    ) {
        val raw = goal == Browser94Goal.RAW
        val url = if (raw) RFC94 else EXAMPLE94
        val quote =
            if (raw) {
                "Reserved Top Level DNS Names"
            } else {
                "This domain is for use in documentation examples without needing permission."
            }
        answer = quote in reply && sourceInReply(raw, reply)
        effect =
            rows.any {
                val out = it.payload
                it.row.name in targets && it.args.optString("url").trimEnd('/') == url.trimEnd('/') &&
                    out.optString("finalUrl") == url && out.optInt("httpStatus") == 200 &&
                    it.result == (if (raw) "fetched" else "read") && quote in
                    out.optString(
                        if (raw) "body" else "text",
                    ) &&
                    quote in it.delivery && (!raw || out.optString("contentType").startsWith("text/plain"))
            }
    }

    private fun sourceInReply(
        raw: Boolean,
        reply: String,
    ): Boolean = if (raw) "200" in reply && "text/plain" in reply else "example.com" in reply
}

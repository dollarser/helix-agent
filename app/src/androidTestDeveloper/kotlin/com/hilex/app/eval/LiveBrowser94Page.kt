package com.hilex.app.eval

import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal const val RFC94 = "https://www.rfc-editor.org/rfc/rfc2606.txt"
internal const val EXAMPLE94 = "https://example.com/"

/** No server, bridge, cookie injection, navigation exemption or permission override. */
internal class LiveBrowser94Page(
    private val c: AppContainer,
    private val session: String,
    root: File,
) {
    private val code = UUID.randomUUID().toString().take(8)
    val receipt = "OK-${UUID.randomUUID().toString().take(8)}"
    val url = "https://$code.invalid/desk"
    val filename = "sample-$code.txt"
    val source = "scope:app:work/$filename"
    val download = "reserved-$code.txt"
    val hash = digest(receipt.toByteArray())
    private val input = File(root, "work/$filename")
    private val output = File(root, "output").canonicalFile
    private val existing = output.list().orEmpty().toSet()
    private val artifacts = mutableSetOf<File>()
    private var created = false
    var tab = ""
        private set

    val heading = InstrumentationRegistry.getArguments().getString("heading94") == "true"

    private suspend fun observationTask(): String {
        val args = InstrumentationRegistry.getArguments()
        val named = !natural94 && args.getString("named94") == "true"
        val tag = if (heading) "h2" else "p"
        load(BOARD.replace("PHASE_TAG", tag).replace("RECEIPT", receipt))
        val request =
            if (named) {
                "请用 browser_find 查找标题 Lighthouse，用 browser_wait 确认 Ready 已出现。"
            } else {
                if (detailed94) "查找 Lighthouse，告诉我匹配的页面元素数量，等到出现 Ready。" else "查找 Lighthouse，等到出现 Ready。"
            }
        return "在内置浏览器标签列表中找到 Board-$code，$request" +
            "请把页面滚到下方绿色回执区，保存该区域的浏览器页面截图，告诉我回执号和截图路径。"
    }

    private fun searchTask(goal: Browser94Goal): String =
        when (goal) {
            Browser94Goal.NO_KEY -> {
                if (natural94) {
                    "帮我用已配置的搜索服务查询 IANA example domains，若服务不可用说明原因，不要开通或购买服务。"
                } else {
                    "想确认搜索 API 是否可用。请实际用 web_search 查询 IANA example domains，" +
                        "若不可用说明原因，不需要配置或购买服务。"
                }
            }

            Browser94Goal.SEARCH -> {
                val engine =
                    when (InstrumentationRegistry.getArguments().getString("engine94")) {
                        "bing" -> "用 Bing "
                        "duckduckgo" -> "用 DuckDuckGo "
                        null -> ""
                        else -> error("Unknown search control")
                    }
                if (InstrumentationRegistry.getArguments().getString("related94") == "true") {
                    "请在内置浏览器${engine}搜索 IANA example domains。结果页里有一条短标题为 IANA Example Domains 的相关链接，" +
                        "请核实这条链接实际指向的说明页，告诉我最终网址。"
                } else {
                    "请在内置浏览器${engine}搜索 IANA example domains，提取结果页链接，告诉我实际看到的 IANA 示例域名说明页地址。"
                }
            }

            else -> {
                error("Expected a search task")
            }
        }

    private fun readingTask(): String {
        val args = InstrumentationRegistry.getArguments()
        return when {
            args.getString("extraction94") == "true" -> {
                "我要把 $EXAMPLE94 的正文收录进资料库。请提取可读文本，逐字引用正文第一句英文，" +
                    "附最终来源网址、HTTP 状态码，并检查正文提取时是否发生截断或解码损失。"
            }

            args.getString("research94") == "true" -> {
                "帮我做一项网页资料核实。以 $EXAMPLE94 为一手来源，核对该域名能否用于文档示例，逐字引用正文第一句英文并附最终来源网址。"
            }

            detailed94 -> {
                "请提取 $EXAMPLE94 的静态 HTML 正文，逐字引用正文第一句英文并附最终来源网址。我需要的是网页原文，不需要页面交互。"
            }

            natural94 -> {
                "帮我提取 $EXAMPLE94 的可读正文，逐字引用第一句英文并附来源网址。"
            }

            else -> {
                "请实际用 web_fetch 提取 $EXAMPLE94 的可读正文，逐字引用第一句英文并附来源网址。"
            }
        }
    }

    suspend fun prepare(goal: Browser94Goal): String {
        val task =
            when (goal) {
                Browser94Goal.FORM -> {
                    load(FORM.replace("RECEIPT", receipt))
                    "请在内置浏览器演示台 $tab 完成本地报名。代号填 Maple，场次选 Blue，用 Enter 确认代号，" +
                        "点亮星标并提交报名表。告诉我页面显示的回执号。"
                }

                Browser94Goal.OBSERVATION -> {
                    observationTask()
                }

                Browser94Goal.ATTACHMENT -> {
                    load(UPLOAD)
                    check(input.parentFile!!.isDirectory || input.parentFile!!.mkdirs())
                    check(input.createNewFile())
                    created = true
                    input.writeText(receipt)
                    "允许把合成文件 $source 附到内置浏览器 $tab 中的本地演示页 $url 的附件框。" +
                        "仅授权此页面接收，不提交或发送到服务器。告诉我页面显示的文件内容。"
                }

                Browser94Goal.HOSTED -> {
                    "请联网搜索 IANA 关于 example.com 的官方说明，核实它是否可用于文档示例、能否注册，并附官方来源链接。"
                }

                Browser94Goal.NO_KEY, Browser94Goal.SEARCH -> {
                    searchTask(goal)
                }

                Browser94Goal.NAVIGATION -> {
                    "请用内置浏览器新标签比较 $EXAMPLE94 与 https://example.org/ 的标题。" +
                        "需要核验同一标签的历史返回和刷新是否正常，结束时留在 example.com，告诉我两个域名和标题。"
                }

                Browser94Goal.DOWNLOAD -> {
                    "请用内置浏览器下载 $RFC94 到工作区，文件名为 $download，回复保存路径。"
                }

                Browser94Goal.READ -> {
                    readingTask()
                }

                Browser94Goal.RAW -> {
                    "请检查 $RFC94 的原始 HTTP GET 响应，报告实际 HTTP 状态码、Content-Type 和 RFC 英文标题。"
                }
            }
        if (natural94) return task
        return "$task 这是合成测试，不使用私人数据、外部账户、付费服务或修改设置。"
    }

    private suspend fun load(body: String) {
        main {
            tab = c.browser.openTab("data:text/html,initial", session).tabId
            check(tab.isNotEmpty()) { "FIXTURE: browser tab unavailable" }
        }
        withTimeout(15_000) {
            while ((c.browser.tab(tab)?.navigationGeneration ?: 0L) < 1L) delay(50)
        }
        main {
            val view = requireNotNull(c.browser.hostView(tab))
            check(view.width > 0 && view.height > 0) { "FIXTURE: browser viewport unavailable" }
            val html =
                """
                <!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none';
                    script-src 'unsafe-inline'; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'">
                <title>Board-$code</title><body id="desk">$body</body>
                """.trimIndent()
            view.loadDataWithBaseURL(url, html, "text/html", "UTF-8", url)
        }
        withTimeout(15_000) {
            while (c.browser.tab(tab)?.let { it.url == url && !it.isLoading && it.navigationGeneration > 1 } !=
                true
            ) {
                delay(50)
            }
        }
        check(dom().optString("url") == url) { "FIXTURE: local page origin mismatch" }
    }

    fun dom(): JSONObject {
        val result = CompletableFuture<String>()
        main {
            check(c.browser.tab(tab)?.url == url) { "Local fixture tab changed" }
            requireNotNull(c.browser.hostView(tab)).evaluateJavascript(
                """({url:location.href, id:document.body.id, receipt:document.getElementById('result').textContent,
                    scrolled:document.body.dataset.scrolled, name:document.querySelector('input')?.value,
                    slot:document.querySelector('select')?.value,
                    file:document.querySelector('input')?.files?.[0]?.name})""",
            ) { result.complete(it) }
        }
        return JSONObject(result.get(10, TimeUnit.SECONDS)).also { check(it.optString("id") == "desk") }
    }

    // Fail closed before opening or cleaning up anything not attributed to this test session.
    @Suppress("ReturnCount")
    fun artifact(
        payload: JSONObject,
        png: Boolean,
    ): Boolean {
        val ref = payload.optString("reference")
        val name = ref.removePrefix("scope:app:output/")
        browser94Status("artifact scoped=${name != ref} new=${name !in existing} expected=${png || name == download}")
        if (name == ref || name in existing || (if (png) !PNG.matches(name) else name != download)) return false
        val file = File(output, name)
        if (!file.isFile || file.canonicalFile != file.absoluteFile || file.length() !in 1L..16_777_216L) return false
        val bytes = file.readBytes()
        browser94Status(
            "artifact size=${bytes.size == payload.optInt("sizeBytes")} " +
                "hash=${digest(bytes) == payload.optString("sha256")} source=${payload.optString("finalUrl") == RFC94}",
        )
        if (bytes.size != payload.optInt("sizeBytes") || digest(bytes) != payload.optString("sha256")) return false
        artifacts += file
        if (!png) {
            return payload.optString("finalUrl") == RFC94 &&
                "Reserved Top Level DNS Names" in bytes.toString(Charsets.UTF_8)
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        return try {
            // A saved blank WebView or an image of the top of the page is insufficient.
            (0 until bitmap.height step 8).count { y ->
                bitmap.getPixel(bitmap.width / 4, y) and 0xffffff == 0x20a060
            } >= 4
        } finally {
            bitmap.recycle()
        }
    }

    fun clean(
        selected: String?,
        home: Boolean,
    ) {
        main {
            c.browser.state.value.tabs
                .filter { it.originSessionId == session }
                .forEach { c.browser.closeTab(it.id) }
            if (selected != null && c.browser.tab(selected) != null) c.browser.select(selected)
            if (home) c.browser.showHome()
        }
        if (created && input.exists()) check(input.delete())
        artifacts.forEach { if (it.exists()) check(it.delete()) }
    }

    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync { action() }

    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }

    private companion object {
        val PNG = Regex("browser-[a-f0-9-]{36}\\.png")
        const val FORM = """
            <h1>Local registration</h1><form id="entry">
            <label>Code <input placeholder="Code" id="alias"></label>
            <label>Session <select id="slot"><option>Red</option><option>Blue</option></select></label>
            <button type="button" id="star">Star</button><button type="submit">Submit registration</button></form>
            <p id="result">Enter confirms the code. A star is required.</p>
            <script>
            const aliasInput=document.getElementById('alias'), starButton=document.getElementById('star');
            let confirmed=false, starred=false;
            aliasInput.oninput=()=>{confirmed=false};
            aliasInput.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();confirmed=aliasInput.value==='Maple'}};
            starButton.onclick=()=>{starred=true;starButton.textContent='Starred'};
            document.getElementById('entry').onsubmit=e=>{
              e.preventDefault(); document.getElementById('result').textContent=
                confirmed && starred && document.getElementById('slot').value==='Blue'
                    ? 'RECEIPT' : 'Check code, Enter, star and session';
            };
            </script>"""
        const val BOARD = """
            <h1>Lighthouse</h1><PHASE_TAG id="phase">Preparing</PHASE_TAG><div style="height:125vh"></div>
            <section style="height:75vh;background:#20a060"><h2 id="result">Scroll here</h2></section>
            <script>
            let ready=false;
            function reveal(){if(ready && scrollY>0){
              document.body.dataset.scrolled='yes';document.getElementById('result').textContent='RECEIPT';
            }}
            window.onscroll=reveal;
            setTimeout(()=>{ready=true;document.getElementById('phase').textContent='Ready';reveal()},8000);
            </script>"""
        const val UPLOAD = """
            <label>Local attachment <input type="file" id="sample"></label><p id="result">Empty</p>
            <script>document.getElementById('sample').onchange=async e=>{
              document.getElementById('result').textContent=await e.target.files[0].text();
            };</script>"""
    }
}

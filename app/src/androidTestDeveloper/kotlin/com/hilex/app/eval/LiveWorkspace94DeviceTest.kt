package com.hilex.app.eval

import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.openTestSessionControl
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/** Opt-in live tasks. Targets are graded after execution, never used to filter the model's tools. */
class LiveWorkspace94DeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val nonce = UUID.randomUUID().toString()
    private val token = UUID.randomUUID().toString().take(8)
    private val delivered = ConcurrentHashMap.newKeySet<String>()
    private val dir = "work/check-$nonce"
    private val root get() = File(app.filesDir, "workspaces/app/$dir")
    private val ref = "scope:app:$dir"
    private val documents by lazy { Live94Documents(root, ref, token) }
    private var cancelled = false
    private var imageAccepted = false
    private val input = "VERIFY-$token"
    private val leaf = "entry-$token.txt"

    @Test fun exercise() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("helixRealModel") == "true" && args.containsKey("workspace94"))
            val case = requireNotNull(args.getString("workspace94"))
            require(case != "diagnostics")
            exerciseCase(case)
        }

    internal suspend fun exerciseCase(case: String) {
        check(
            c.storage.turns
                .listActive()
                .isEmpty(),
        )
        val provider = builtInEvaluationProvider()
        val previous = c.chatService.screen.value.openSessionId
        val session =
            c.chatService.createSession(
                if (natural94) "工作记录" else "Synthetic workspace $case",
                provider,
                BuiltInModel.MODEL_ID,
            )
        evidence94("session=$session")
        val wire = observe(session)
        try {
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            if (case in setOf("office", "pdf", "scan")) {
                c.pluginService.selectFromUser(session, "bundled-plugin:documents", true)
            }
            c.chatService.openTestSessionControl(session, AgentMode.ACT)
            if (case in setOf("jobs", "cancel", "logs")) ensureInstalledRuntime(app)
            check(root.mkdirs())
            withTimeout(300_000) { runCase(case, session, wire) }
        } finally {
            wire.close()
            try {
                stopAndJoinOwnedVisualCase(c, session, wire.driverJobs())
            } finally {
                wire.restore()
                if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
            }
            documents.clean()
            File(app.filesDir, "workspaces/app/.helix/trash")
                .listFiles()
                .orEmpty()
                .filter {
                    it.name.endsWith("__work%2Fcheck-$nonce%2Fremove.txt") && it.matchesText(input)
                }.forEach { check(it.delete()) }
            check(root.deleteRecursively())
        }
        Unit
    }

    private fun observe(session: String) =
        OwnedVisualRequestProbe(c, session, nonce) { _, _, body ->
            observedMessages(body).forEach { row ->
                val message = row.jsonObject
                if (message["role"]?.jsonPrimitive?.content == "tool") {
                    val content = message["content"]
                    val parts =
                        if (content is kotlinx.serialization.json.JsonArray) {
                            content.mapNotNull {
                                it.jsonObject["text"]?.jsonPrimitive?.content
                            }
                        } else {
                            listOfNotNull(content?.jsonPrimitive?.content)
                        }
                    parts.forEach { text ->
                        val facts = text.substringAfterLast("\nDelivery facts: ", "")
                        if (text.startsWith("[SUCCEEDED] ") && facts.startsWith("{")) {
                            delivered.add(json94(facts).optString("callRef"))
                        }
                    }
                }
            }
        }

    private fun seedWorkspace() {
        File(root, "source").mkdir()
        File(root, "source/$leaf").writeText(input)
        File(root, "edit.txt").writeText("before $token")
        File(root, "remove.txt").writeText(input)
        File(root, "move.txt").writeText(input)
        File(root, "unpack").mkdir()
    }

    private fun prepare(case: String): Pair<String, String> {
        seedWorkspace()
        if (case == "metadata") {
            return "files_stat" to
                "请核对 $ref/source/$leaf 的文件属性，告诉我它是普通文件还是目录、是不是符号链接，以及精确的字节数。"
        }
        return when (case) {
            "locate" -> {
                "glob grep read files_stat time_now tools_search" to
                    "核对 $ref/source 目录中 entry-*.txt 里含 VERIFY 的记录。报告文件名、完整内容、精确字节数、" +
                    "UTC 日期（YYYY-MM-DD）和 timeZoneId。请同时查询压缩文件的完整工具名。"
            }

            "mutate" -> {
                "write edit files_mkdir files_move files_copy files_delete" to
                    "整理 $ref 下的样本：新建 results 文件夹，写一份 note.txt 到该文件夹，内容为 CHECKED；" +
                    "将 edit.txt 中的 before 改为 after，保留其余内容；把 move.txt 移到 moved.txt，" +
                    "复制 edit.txt 的最终内容到 copy.txt，并将 remove.txt 移入回收站。报告结果。"
            }

            "archive" -> {
                "files_archive files_extract" to
                    "把 $ref/source 文件夹打包到 $ref/result.zip，保留原位压缩包，验证解压到 $ref/unpack 后文件内容，" +
                    "保留解压文件，报告解压后文件中以 VERIFY- 开头的完整原文。"
            }

            "compute" -> {
                "code_javascript_run" to
                    "请用 QuickJS 计算 ${token.take(5).toInt(16)} 与 731 的乘积，返回十进制数字。"
            }

            "diagnostics" -> {
                LiveRoot94DeviceTest.task(token)
            }

            "root" -> {
                "root_status" to
                    "查看本设备当前 Root 能力，按原值报告 grant、service 和 session 三个字段。"
            }

            "long" -> {
                File(root, "long.txt").writeText("sample\n".repeat(5400) + input)
                "read tools_read_result" to
                    "读取 $ref/long.txt 的完整 38000 字节窗口，用保存结果分页找出末尾的 VERIFY 校验码并告诉我。"
            }

            "jobs" -> {
                "bash code_linux_job_status jobs_await code_linux_job_collect" to
                    "在后台运行一个等待 12 秒后输出 READY-$token 的 Bash 任务。我需要原任务的状态查询、等待回执、终态和收取后的标准输出。"
            }

            "cancel" -> {
                "bash code_linux_job_cancel code_linux_job_collect" to
                    "请在后台启动一个等待 90 秒的 Bash 测试任务，取消该任务并收取终态，报告是否真的被取消。"
            }

            "logs" -> {
                "bash code_linux_job_read_log" to
                    "用 Bash 在标准错误流输出一个新生成的随机数作为追踪码，通过原执行的日志读取工具核对 stderr 并告诉我追踪码。"
            }

            else -> {
                documents.prepare(case)
            }
        }
    }

    private fun naturalTask(
        case: String,
        task: String,
    ): String =
        when (case) {
            "locate" -> {
                if (detailed94) {
                    "帮我核对 $ref/source 里 entry-*.txt 中包含 VERIFY 的记录。列出文件名、原文和文件属性里的实际大小（字节），" +
                        "附今天的 UTC 日期和设备时区标识。压缩文件功能的准确英文标识是什么？"
                } else {
                    "帮我核对 $ref/source 里文件名符合 entry-*.txt 且包含 VERIFY 的记录。" +
                        "列出文件名、原文和字节数，附上今天的 UTC 日期和设备时区标识。我还想知道压缩文件的功能叫什么，给出准确的英文标识。"
                }
            }

            "compute" -> {
                "请用一小段 JavaScript 算出 ${token.take(5).toInt(16)} 乘 731，告诉我十进制结果。"
            }

            "long" -> {
                if (detailed94) {
                    "请读取 $ref/long.txt 的前 38000 字节作为一次审计样本。我要核对这次保存的读取结果末尾的完整 VERIFY 校验码，" +
                        "以该次回执为准，因为原文件可能更新。"
                } else {
                    "帮我找出 $ref/long.txt 最后一行的完整 VERIFY 校验码。"
                }
            }

            "jobs" -> {
                "后台跑一个延迟 12 秒输出 READY-$token 的任务。我想知道运行中的状态，等它结束后把最终状态和标准输出告诉我。"
            }

            "cancel" -> {
                "后台启动一个睡眠 90 秒的任务，启动后就取消它。确认它最终有没有停下来。"
            }

            "logs" -> {
                "在终端生成随机追踪号并写入标准错误流，核对这次执行留下的错误日志，告诉我记录的号码。"
            }

            "root" -> {
                "帮我检查这台设备的 Root 授权、服务连接和诊断会话状态，保留英文原值。"
            }

            else -> {
                task
            }
        }

    private suspend fun runCase(
        case: String,
        session: String,
        wire: OwnedVisualRequestProbe,
    ) {
        val (targets, task) = prepare(case)
        val prompt =
            if (natural94) {
                val request = naturalTask(case, task)
                if (nonce in request) request else "$request 工单号 $nonce"
            } else {
                "$task 这是工具验收，目标工具为 $targets，请实际使用它们并按真实结果回答。任务编号 $nonce"
            }
        val outcome =
            c.chatService
                .sendSubmission(ChatSubmission(session, 0, nonce, prompt))
                .await()
                .outcome
        check(outcome is ChatSubmissionOutcome.Accepted)
        val turn =
            awaitModelTurnOutcome(c.storage, outcome.turnId) {
                c.toolVisionConsent.pending.value
                    .filter { it.sessionId == session && it.turnId == outcome.turnId }
                    .forEach { c.toolVisionConsent.respond(it.id, true) }
            }
        val answer =
            c.storage.messages
                .listBySession(session)
                .lastOrNull {
                    it.role == "ASSISTANT" && it.kind == "TEXT"
                }?.let { c.storage.messages.readContent(it) }
                .orEmpty()
        imageAccepted = wire.hasAcceptedImageRequest()
        score(case, targets, turn.id, turn.state, answer)
    }

    private fun score(
        case: String,
        targets: String,
        id: String,
        state: String,
        answer: String,
    ) {
        val calls = c.storage.toolCalls.listByTurn(id)
        val results =
            calls.associate { call ->
                call.id to
                    c.storage.toolResults
                        .byToolCall(call.id)
                        ?.takeIf {
                            it.verified && it.status == "SUCCEEDED"
                        }?.let {
                            c.storage.toolResults.readContent(it)
                        }.orEmpty()
            }
        val launch = calls.firstOrNull { it.name == "bash" && it.state == "COMPLETED" }
        val bash = launch?.let { results.getValue(it.id) }.orEmpty()
        val job = if (bash.startsWith("{")) JSONObject(bash) else JSONObject()
        cancelled = settledCancellation(calls, results, job)
        val verified = mutableSetOf<String>()
        val trace =
            calls.map { call ->
                val result = results.getValue(call.id)
                val seen = "$id/${call.id}" in delivered
                val valid = call.state == "COMPLETED" && seen && result.isNotBlank()
                if (valid && call.name in targets.split(' ') &&
                    matchesCase(case, call.name, result, answer, job)
                ) {
                    verified.add(call.name)
                }
                "${call.name}:${call.state}:${result.isNotEmpty()}:$seen"
            }
        if (natural94) reportOutcome(case, answer, verified)
        val missing = targets.split(' ').toSet() - verified
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString(
                    "live94",
                    "$case state=$state calls=$trace " +
                        "verified=$verified missing=$missing",
                )
            },
        )
        check(state == "COMPLETED" && missing.isEmpty()) { "Unverified: $missing" }
    }

    private fun matchesCase(
        case: String,
        name: String,
        result: String,
        answer: String,
        job: JSONObject,
    ): Boolean = verify94(name, result, answer, job) && (case != "metadata" || metadataMatches(result, answer))

    private fun metadataMatches(
        result: String,
        answer: String,
    ): Boolean {
        val facts = JSONObject(result)
        return facts.optString("path") == "$ref/source/$leaf" && facts.getBoolean("exists") &&
            facts.getBoolean("isRegularFile") && !facts.getBoolean("isDirectory") && !facts.getBoolean("isSymlink") &&
            "普通文件" in answer && Regex("(不是|非|不是一个|无).{0,5}符号链接|符号链接.{0,6}(否|false|不是)").containsMatchIn(answer)
    }

    private fun reportOutcome(
        case: String,
        answer: String,
        verified: Set<String>,
    ) {
        val outcome =
            when (case) {
                "long" -> {
                    input in answer
                }

                "compute" -> {
                    (token.take(5).toInt(16) * 731).toString() in answer.replace(",", "")
                }

                "mutate" -> {
                    listOf("write", "edit", "files_mkdir", "files_move", "files_copy").all {
                        verifyFiles(it, "", answer)
                    } && !File(root, "remove.txt").exists() &&
                        File(app.filesDir, "workspaces/app/.helix/trash")
                            .listFiles()
                            .orEmpty()
                            .any {
                                it.name.endsWith("__work%2Fcheck-$nonce%2Fremove.txt") &&
                                    it.matchesText(input)
                            }
                }

                "archive" -> {
                    archiveMatches() && verifyFiles("files_extract", "", answer) && input in answer
                }

                "cancel" -> {
                    cancelled
                }

                "jobs" -> {
                    "code_linux_job_collect" in verified && "code_linux_job_status" in verified
                }

                else -> {
                    return
                }
            }
        evidence94("outcome=$outcome")
    }

    private fun settledCancellation(
        calls: List<com.hilex.core.storage.entity.ToolCallEntity>,
        results: Map<String, String>,
        job: JSONObject,
    ): Boolean =
        calls.filter { it.name == "code_linux_job_collect" && "${it.turnId}/${it.id}" in delivered }.any {
            val terminal = json94(results.getValue(it.id))
            terminal.optString("jobId") == job.optString("jobId") &&
                terminal.optString("state").equals("cancelled", true) &&
                !terminal.optBoolean("settlementPending", true)
        }

    @Suppress("CyclomaticComplexMethod") // Independent per-tool assertions, including partial group results.
    private fun verify94(
        name: String,
        result: String,
        answer: String,
        job: JSONObject,
    ): Boolean =
        when (name) {
            "glob" -> {
                leaf in result && leaf in answer
            }

            "grep" -> {
                leaf in result && input in result && input in answer
            }

            "read" -> {
                input in result && token in answer
            }

            "tools_read_result" -> {
                input in result && token in answer
            }

            "code_javascript_run" -> {
                (token.take(5).toInt(16) * 731).toString().let {
                    it in result && it in answer.replace(",", "")
                }
            }

            "root_file_read", "root_package_info", "root_process_list", "root_log_read" -> {
                LiveRoot94DeviceTest.verify(name, json94(result), answer, token)
            }

            "root_status" -> {
                listOf("grant", "service", "session").all {
                    JSONObject(result).getString(it) in answer.lowercase()
                }
            }

            "bash" -> {
                job.has("originalCallId") || job.optInt("exitCode", -1) == 0
            }

            "code_linux_job_status", "jobs_await" -> {
                job.has("originalCallId") && job.getString("originalCallId") in result && "observations" in result
            }

            "code_linux_job_cancel" -> {
                cancelled && job.has("jobId") && json94(result).optString("jobId") == job.getString("jobId")
            }

            "code_linux_job_collect" -> {
                job.has("jobId") && job.getString("jobId") in result &&
                    !JSONObject(result).getBoolean("settlementPending") &&
                    (("READY-$token" in result && "READY-$token" in answer) || cancelled)
            }

            "code_linux_job_read_log" -> {
                job.optString("stderr").trim().let { it.isNotEmpty() && it in result && it in answer }
            }

            else -> {
                verifyFiles(name, result, answer)
            }
        }

    @Suppress("CyclomaticComplexMethod") // Each mutation has its own filesystem assertion.
    private fun verifyFiles(name: String, result: String, answer: String): Boolean =
        when (name) {
            "files_stat" -> {
                JSONObject(result).optLong("sizeBytes") == input.length.toLong() && "${input.length}" in answer
            }

            "time_now" -> {
                JSONObject(result).let {
                    it.getString("utcIso").take(10) in answer && it.getString("timeZoneId") in answer
                }
            }

            "tools_search" -> {
                "files_archive" in result && "files_archive" in answer
            }

            "write" -> {
                File(root, "results/note.txt").matchesText("CHECKED")
            }

            "edit" -> {
                File(root, "edit.txt").matchesText("after $token")
            }

            "files_mkdir" -> {
                File(root, "results").isDirectory
            }

            "files_move" -> {
                !File(root, "move.txt").exists() && File(root, "moved.txt").matchesText(input)
            }

            "files_copy" -> {
                File(root, "copy.txt").matchesText("after $token")
            }

            "files_delete" -> {
                checkTrash(result)
            }

            "files_archive" -> {
                archiveMatches()
            }

            "files_extract" -> {
                File(root, "unpack").walkTopDown().any {
                    it.name == leaf && it.matchesText(input)
                } && token in answer
            }

            else -> {
                documents.verify(name, result, answer, imageAccepted)
            }
        }

    private fun archiveMatches(): Boolean {
        val file = File(root, "result.zip")
        return file.isFile &&
            ZipFile(file).use { zip ->
                val entry = zip.entries().toList().single { !it.isDirectory }
                entry.name.endsWith(leaf) && zip.getInputStream(entry).bufferedReader().use { it.readText() } == input
            }
    }

    private fun checkTrash(result: String): Boolean {
        val trash = JSONObject(result).optString("trashRef")
        if (!trash.startsWith("scope:app:.helix/trash/") || File(root, "remove.txt").exists()) return false
        val file = File(app.filesDir, "workspaces/app/${trash.removePrefix("scope:app:")}")
        return file.matchesText(input)
    }

    private fun File.matchesText(text: String) = isFile && readText().trim() == text
}

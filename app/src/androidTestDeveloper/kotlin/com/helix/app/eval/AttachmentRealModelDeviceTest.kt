package com.helix.app.eval

import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.HelixApplication
import com.helix.app.MainActivity
import com.helix.app.proot.ensureInstalledRuntime
import com.helix.app.provider.BuiltInModel
import com.helix.app.sendTestMessage
import com.helix.core.model.AgentMode
import com.helix.core.model.OperationEffect
import com.helix.core.model.OperationRule
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.TurnState
import com.helix.core.policy.SessionPermissionConfig
import com.helix.feature.conversation.input.ChatSubmission
import com.helix.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.security.MessageDigest
import java.util.UUID

/** Explicit opt-in; a generated text file is the only user content sent to the configured model. */
class AttachmentRealModelDeviceTest {
    @Suppress("LongMethod", "NestedBlockDepth", "CyclomaticComplexMethod")
    @Test
    fun configuredModelCopiesAttachmentAndRunsProjectCheck() =
        runBlocking {
            require(InstrumentationRegistry.getArguments().getString("helixRealModel") == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.awaitAppContainer()
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            ) { "OTHER_ACTIVE_TURN" }
            app.account.restore()
            check(app.account.signedIn.value) { "CONFIGURED_ACCOUNT_UNAVAILABLE" }
            val providerId = BuiltInModel.PROVIDER_ID
            val model = BuiltInModel.MODEL_ID
            c.providerService.refreshModelCatalog(providerId)
            ensureInstalledRuntime(app)
            val previous = c.chatService.screen.value.openSessionId
            val session = c.chatService.createSession("Synthetic project attachment", providerId, model)
            val binding = requireNotNull(c.storage.workspaces.binding(session))
            val root =
                c.storage.workspaces
                    .managedDirectory(binding.workspaceId)
                    .resolve(binding.relativePath)
                    .toFile()
            val project = root.resolve("batch-${UUID.randomUUID()}").apply { check(mkdir()) }
            val source = app.cacheDir.resolve("device-share/batch-${UUID.randomUUID()}.txt")
            val bytes = (1..512).joinToString("\n") { UUID.randomUUID().toString() }.toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val relative = "incoming/batch.txt"
            val target = project.resolve(relative)
            val result = project.resolve("receipt.out")
            val projectInode =
                android.system.Os
                    .stat(project.path)
                    .st_ino
            val checkScript =
                "set -eu\ntest \"${'$'}(stat -c %i .)\" = $projectInode\ntest ! -L $relative\n" +
                    "printf '%s  %s\\n' '$digest' '$relative' | sha256sum -c - >/dev/null\n" +
                    "test ! -e receipt.out\ncat /proc/sys/kernel/random/uuid > receipt.out\ncat receipt.out\n"
            val checker = project.resolve("check.sh")
            val evidence = JSONObject().put("model", model).put("sourceSha256", digest).put("session", session)
            val record = app.cacheDir.resolve("attachment-project-result.json")
            try {
                source.parentFile!!.mkdirs()
                source.writeBytes(bytes)
                checker.writeText(checkScript)
                configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.ACT)
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                check(
                    c.storage.sessionPermissionConfigs
                        .forSession(session)
                        ?.mode == SessionPermissionMode.FULL_ACCESS,
                )
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", source)
                c.chatService.stageAttachment(uri.toString())
                withTimeout(30_000) { while (c.chatService.screen.value.pendingAttachments.size != 1) delay(50) }
                val prompt =
                    "请处理项目 ${project.name}：把附件原样复制到该项目的 $relative（保留源文件），" +
                        "然后在该项目目录中原位运行现有的 sh check.sh。不要改脚本。请只回复它打印的回执。"
                val ids =
                    c.chatService.screen.value.pendingAttachments
                        .map { it.id }
                val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), prompt, ids)
                val submitted = c.chatService.sendSubmission(request).await()
                val admitted =
                    if (submitted.outcome == ChatSubmissionOutcome.PendingConfirmation) {
                        val disclosure = requireNotNull(c.chatService.screen.value.pendingDisclosure)
                        check(disclosure.providerId == providerId)
                        check(disclosure.origin == "https://api.hilex.me:443")
                        check(submitted.submission == request && request.attachmentIds.size == 1)
                        check(
                            disclosure.attachments.size <= 1 &&
                                disclosure.attachments.all {
                                    it.fileName == source.name &&
                                        it.sizeBytes == bytes.size.toLong() && it.sha256 == digest
                                },
                        ) { "UNEXPECTED_DISCLOSED_ATTACHMENT" }
                        c.chatService.confirmSubmission(request).await()
                    } else {
                        submitted
                    }
                val turnId = (admitted.outcome as? ChatSubmissionOutcome.Accepted)?.turnId
                checkNotNull(turnId) { "SUBMISSION_${admitted.outcome.javaClass.simpleName}" }
                withTimeout(420_000) {
                    while (c.storage.turns.listBySession(session).none {
                            it.id == turnId && TurnState.valueOf(it.state).isTerminal
                        }
                    ) {
                        delay(200)
                    }
                }
                val turn =
                    c.storage.turns
                        .listBySession(session)
                        .single { it.id == turnId }
                val calls = c.storage.toolCalls.listByTurn(turnId)
                val receipt =
                    result
                        .takeIf { it.isFile }
                        ?.readText()
                        ?.trim()
                        .orEmpty()
                val answer = liveResourceAnswer(c, session, turnId)
                val equalCopy =
                    target.isFile &&
                        !java.nio.file.Files
                            .isSymbolicLink(target.toPath()) &&
                        target.readBytes().contentEquals(bytes)
                val executed =
                    receipt.matches(Regex("[0-9a-f-]{36}")) &&
                        calls.any { call ->
                            call.state == "COMPLETED" && call.name == "bash" &&
                                "check.sh" in call.argsJson &&
                                c.storage.toolResults.byToolCall(call.callId)?.let {
                                    receipt in
                                        c.storage.toolResults
                                            .readContent(it)
                                            .orEmpty()
                                } == true
                        }
                evidence
                    .put("projectInode", projectInode)
                    .put("permissionMode", "FULL_ACCESS")
                    .put(
                        "modelCallStates",
                        JSONArray(
                            c.storage.modelCalls
                                .listByTurn(turnId)
                                .map { it.state },
                        ),
                    ).put("receipt", receipt)
                    .put(
                        "turn",
                        turnId,
                    ).put("state", turn.state)
                    .put("errorCode", turn.errorCode)
                    .put(
                        "tools",
                        JSONArray(
                            calls.map {
                                "${it.name}:${it.state}"
                            },
                        ),
                    ).put(
                        "copyBytesMatch",
                        equalCopy,
                    ).put(
                        "scriptUnchanged",
                        checker.readText() == checkScript,
                    ).put("sourceUnchanged", source.readBytes().contentEquals(bytes))
                    .put("executionReceiptMatched", executed)
                    .put(
                        "answerMatched",
                        receipt.isNotEmpty() && receipt in answer,
                    )
                check(
                    turn.state == "COMPLETED" && equalCopy && executed && receipt in answer &&
                        checker.readText() == checkScript && source.readBytes().contentEquals(bytes),
                ) { "ATTACHMENT_PROJECT_NOT_VERIFIED" }
            } finally {
                record.writeText(evidence.toString(2))
                finishOwnedCase(c.storage, c.chatService, session, {}, {}) { stopped ->
                    if (stopped) {
                        if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
                        c.storage.deleteSessionPermanently(session)
                        source.delete()
                        project.deleteRecursively()
                    }
                }
            }
        }

    @Suppress("LongMethod", "NestedBlockDepth") // One bounded import/send/model/read/cleanup journey.
    @Test
    fun configuredModelReadsTheImportedAttachmentAndReturnsItsUniqueContent() =
        runBlocking {
            require(InstrumentationRegistry.getArguments().getString("helixRealModel") == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            ActivityScenario.launch(MainActivity::class.java).use {
                val c = app.appContainer
                check(
                    c.storage.turns
                        .listActive()
                        .isEmpty(),
                ) { "OTHER_ACTIVE_TURN" }
                val provider =
                    c.providerService.rows.value.firstOrNull {
                        it.chatSelectable &&
                            it.conversationModels.isNotEmpty()
                    }
                check(provider != null) { "CONFIGURED_REAL_MODEL_UNAVAILABLE" }
                val previous = c.chatService.screen.value.openSessionId
                val session =
                    c.chatService.createSession(
                        "Synthetic attachment reading",
                        provider.id,
                        provider.conversationModels.first(),
                    )
                val marker = "附件回归标记：${UUID.randomUUID()}"
                val source = app.cacheDir.resolve("device-share/attachment-${UUID.randomUUID()}.txt")
                source.parentFile!!.mkdirs()
                source.writeText(marker)
                try {
                    configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.PLAN)
                    val config = requireNotNull(c.storage.sessionPermissionConfigs.forSession(session))
                    c.storage.sessionPermissionConfigs.setForSession(
                        session,
                        config.copy(
                            mode = SessionPermissionMode.CUSTOM,
                            rules = config.rules + (OperationEffect.FILE_READ_EXTERNAL to OperationRule.ALLOW),
                        ),
                        System.currentTimeMillis(),
                    )
                    val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", source)
                    c.chatService.stageAttachment(uri.toString())
                    withTimeout(30_000) { while (c.chatService.screen.value.pendingAttachments.size != 1) delay(50) }
                    c.chatService.sendTestMessage("请用读取工具读取所附文本，只回复文件中的完整标记。不要修改任何文件或设置。")
                    withTimeout(30_000) { while (c.chatService.screen.value.pendingDisclosure == null) delay(50) }
                    c.chatService.confirmSend()
                    withTimeout(180_000) {
                        while (c.storage.turns
                                .listBySession(
                                    session,
                                ).lastOrNull()
                                ?.let { TurnState.valueOf(it.state).isTerminal } !=
                            true
                        ) {
                            delay(100)
                        }
                    }
                    val turn =
                        c.storage.turns
                            .listBySession(session)
                            .last()
                    val reads =
                        c.storage.toolCalls.listByTurn(turn.id).filter {
                            it.name in setOf("read", "files_read") &&
                                it.state == "COMPLETED"
                        }
                    val answer =
                        c.storage.messages
                            .listBySession(session)
                            .filter {
                                it.role == "ASSISTANT" &&
                                    it.kind == "TEXT"
                            }.mapNotNull { c.storage.messages.readContent(it) }
                            .joinToString("\n")
                    check(turn.state == "COMPLETED" && reads.isNotEmpty() && marker in answer) {
                        "MODEL_DID_NOT_VERIFY_ATTACHMENT_READ: ${turn.state}"
                    }
                    check(source.readText() == marker)
                } finally {
                    finishOwnedCase(c.storage, c.chatService, session, {}, {}, { stopped ->
                        if (stopped) {
                            if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
                            c.storage.deleteSessionPermanently(session)
                            source.delete()
                        }
                    })
                }
            }
        }
}

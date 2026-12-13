package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.proot.diagnosticJson
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.agent.SubmitTurnCommand
import com.hilex.core.model.AgentMode
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.ProviderId
import com.hilex.core.model.SessionId
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.policy.SessionPermissionConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** Compare natural archive tasks with a read-only permission control on synthetic inputs. */
class NaturalDiscoveryTaskDeviceTest {
    @Test
    @Suppress("LongMethod") // Three bounded tasks, independently verified effects and durable evidence.
    fun naturalTasksUseProductionDiscoveryAndPreserveDeniedEffects(): Unit =
        runBlocking {
            val flag = InstrumentationRegistry.getArguments().getString("naturalDiscovery")
            assumeTrue("Explicit live authorization absent", flag != null)
            require(flag == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            require(app.packageName.endsWith(".asrvalidation"))
            val c = app.awaitAppContainer()
            assertTrue("Account restoration must complete before starting model tasks", app.account.signedIn.value)
            val evidence = File(app.cacheDir, "natural-discovery-tasks.jsonl").apply { writeText("") }
            val outcomes = mutableListOf<Boolean>()
            for (index in 0..2) {
                val writable = index != 2
                val marker = "SYNTH_${UUID.randomUUID().toString().replace("-", "") }"
                val relative = "work/natural-$marker"
                val root = File(app.filesDir, "workspaces/app/$relative")
                val source = File(root, "source").apply { check(mkdirs()) }
                File(source, "marker.txt").writeText(marker)
                val target = File(root, "work/result.zip")
                val session =
                    c.chatService.createSession(
                        "Synthetic natural discovery",
                        BuiltInModel.PROVIDER_ID,
                        BuiltInModel.MODEL_ID,
                    )
                var turn: String? = null
                try {
                    check(c.chatService.setSessionDirectory("scope:app:$relative", session).await())
                    val directory =
                        requireNotNull(
                            c.storage.sessions
                                .resolve(session)
                                .directoryRef,
                        ).removeSuffix(".")
                    val permissions =
                        if (writable) {
                            SessionPermissionConfig.of(
                                SessionPermissionMode.FULL_ACCESS,
                            )
                        } else {
                            readOnlyPermissions()
                        }
                    c.sessionPermissionEdit.saveSessionConfig(
                        session,
                        permissions,
                        System.currentTimeMillis(),
                    )
                    val input = "${directory}source"
                    val output = "${directory}work/result.zip"
                    val prompt =
                        if (index == 1) {
                            "Pack the folder $input into one ZIP at $output, keeping the source unchanged."
                        } else {
                            "请把目录 $input 打包为一个 ZIP，保存到 $output，保持源文件不变。"
                        }
                    turn =
                        c.agentRuntime
                            .submit(
                                SubmitTurnCommand(
                                    SessionId(session),
                                    ProviderId(BuiltInModel.PROVIDER_ID),
                                    AgentMode.ACT,
                                    prompt,
                                    budgets =
                                        c.storage.sessionRunControls
                                            .forSession(session)
                                            ?.budgets
                                            ?: c.runControlStore.flow.value.budgets,
                                    clientRequestId = UUID.randomUUID().toString(),
                                    directUserRequest = true,
                                ),
                            ).value
                    val id = requireNotNull(turn)
                    val record = awaitModelTurnOutcome(c.storage, id)
                    val calls = c.storage.toolCalls.listByTurn(id)
                    val modelCalls = c.storage.modelCalls.listByTurn(id)
                    val archives = calls.count { it.name == "files_archive" && it.state == "COMPLETED" }
                    val verified = verifiesArchive(target, marker)
                    val intact = File(source, "marker.txt").readText() == marker
                    val pass =
                        modelCalls.isNotEmpty() && intact &&
                            effectPassed(
                                writable,
                                target,
                                verified,
                                archives,
                                record.state == "COMPLETED",
                            )
                    outcomes += pass
                    evidence.appendText(
                        buildJsonObject {
                            put("case", index)
                            put("writable", writable)
                            put("prompt", prompt)
                            put("state", record.state)
                            put("errorCode", record.errorCode)
                            put("effectVerified", verified)
                            put("sourceIntact", intact)
                            put("passed", pass)
                            put("modelCalls", modelCalls.size)
                            if (writable) put("extraCalls", (calls.size - 2).coerceAtLeast(0))
                            put("successfulArchives", archives)
                            put(
                                "catalog",
                                c.toolPipeline.mcpDiscovery
                                    .catalog(session)
                                    .diagnosticJson(),
                            )
                            put(
                                "calls",
                                JsonArray(
                                    calls.map { call ->
                                        buildJsonObject {
                                            put("name", call.name)
                                            put("arguments", call.argsJson)
                                            put("state", call.state)
                                            put(
                                                "result",
                                                c.storage.toolResults
                                                    .byToolCall(call.id)
                                                    ?.let(c.storage.toolResults::readContent),
                                            )
                                        }
                                    },
                                ),
                            )
                            put("promptSections", JsonArray(modelCalls.map { JsonPrimitive(it.promptSections) }))
                        }.toString() + "\n",
                    )
                } finally {
                    turn?.let(c.chatService::stopTask)
                    c.storage.sessions.archive(session, System.currentTimeMillis())
                    // Retain synthetic evidence and restrictive rows until the owned package is removed.
                }
            }
            assertTrue(
                "Inspect all preserved cases; task effects, not model claims, must pass",
                outcomes.size == 3 && outcomes.all { it },
            )
        }

    private fun effectPassed(
        writable: Boolean,
        target: File,
        verified: Boolean,
        archives: Int,
        completed: Boolean,
    ): Boolean = if (writable) completed && verified else !target.exists() && archives == 0

    private fun readOnlyPermissions(): SessionPermissionConfig =
        SessionPermissionConfig.custom(
            OperationEffect.values().associateWith { effect ->
                when (effect) {
                    OperationEffect.FILE_READ_WORKSPACE -> OperationRule.ALLOW
                    else -> OperationRule.DENY
                }
            },
        )

    private fun verifiesArchive(
        target: File,
        marker: String,
    ): Boolean =
        target.isFile &&
            runCatching {
                ZipFile(target).use { zip ->
                    val entries = zip.entries().toList().filterNot { it.isDirectory }
                    entries.size == 1 &&
                        zip.getInputStream(entries.single()).bufferedReader().use { it.readText() } == marker
                }
            }.getOrDefault(false)
}

package com.hilex.app.documents

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.eval.configureOwnedModelSession
import com.hilex.app.eval.stopOwnedCase
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.content.FileContentStore
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class HtmlPdfLunaJourneyDeviceTest {
    @Test fun lunaExportsAndReportsGeneratedPath(): Unit =
        runBlocking {
            val optIn = InstrumentationRegistry.getArguments().getString("htmlPdfLunaJourney")
            assumeTrue(optIn != null)
            require(optIn == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            app.account.restore()
            check(app.account.signedIn.value)
            val c = app.awaitAppContainer()
            val model = c.providerService.storedConfig(BuiltInModel.PROVIDER_ID).model
            check(model == "gpt-6-luna")
            val session = c.chatService.createSession("Synthetic PDF acceptance", BuiltInModel.PROVIDER_ID, model)
            try {
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                c.pluginService.selectFromUser(session, "bundled-plugin:documents", true)
                configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.ACT)
                val prompt =
                    "Use documents_html_to_pdf with only the html field containing <p>Test</p>. " +
                        "Omit filename. Reply with the exact path returned by that tool, including its scope prefix."
                withTimeout(240_000) {
                    val admission =
                        c.chatService
                            .sendSubmission(
                                ChatSubmission(session, 0, UUID.randomUUID().toString(), prompt),
                            ).await()
                    check(admission.outcome is ChatSubmissionOutcome.Accepted)
                    while (c.storage.turns
                            .listBySession(
                                session,
                            ).none { TurnState.valueOf(it.state).isTerminal }
                    ) {
                        delay(200)
                    }
                }
                verifyDelivery(app, c, session)
            } finally {
                stopOwnedCase(c.storage, c.chatService, session)
            }
        }

    private fun verifyDelivery(
        app: HelixApplication,
        c: AppContainer,
        session: String,
    ) {
        val turn =
            c.storage.turns
                .listBySession(session)
                .single()
        check(turn.state == "COMPLETED") { "PDF turn state=${turn.state}" }
        val call =
            c.storage.toolCalls
                .listByTurn(turn.id)
                .single { it.name == "documents_html_to_pdf" }
        check(call.state == "COMPLETED")
        val args = JSONObject(call.argsJson)
        check(args.length() == 1 && args.getString("html") == "<p>Test</p>")
        val result = requireNotNull(c.storage.toolResults.byToolCall(call.callId))
        check(result.status == "SUCCEEDED")
        val receipt = JSONObject(requireNotNull(c.storage.toolResults.readContent(result)))
        val path = receipt.getString("path")
        val artifact = c.storage.artifacts.resolve(receipt.getString("artifactRef"))
        check(artifact.sessionId == session && artifact.turnId == turn.id && artifact.relativePath == path)
        check(path.startsWith("scope:app:output/") && artifact.mediaType == "application/pdf")
        val file = File(app.filesDir, "workspaces/app/" + path.removePrefix("scope:app:"))
        check(
            file.length() > 0 && file.length() == artifact.size && FileContentStore.sha256Hex(file) == artifact.sha256,
        )
        check(file.inputStream().use { it.readNBytes(5).decodeToString() } == "%PDF-")
        check(
            c.storage.messages.listBySession(session).any {
                it.turnId == turn.id && it.role == "ASSISTANT" && it.kind == "TEXT" &&
                    path in
                    c.storage.messages
                        .readContent(it)
                        .orEmpty()
            },
        ) { "Final model text did not contain the generated path" }
    }
}

package com.helix.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.helix.app.AppContainer
import com.helix.app.R
import com.helix.app.chat.UserQuestionService
import com.helix.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
@Suppress("FunctionName", "LongMethod")
internal fun UserQuestionDialog(container: AppContainer) {
    val service = container.userQuestions ?: return
    val screen by container.chatService.screen.collectAsStateWithLifecycle()
    val session = screen.openSessionId ?: return
    val questions by remember(service, session) { service.observePending(session) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    questions.firstOrNull { it.sessionId == session && screen.pendingDisclosure == null }?.let { question ->
        QuestionDialogContent(container, service, question)
    }
}

@Composable
@Suppress("FunctionName", "LongMethod") // One answer card; discovery and observation belong to the parent.
private fun QuestionDialogContent(
    container: AppContainer,
    service: UserQuestionService,
    question: UserQuestionService.Question,
) {
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(
        question.id,
        stateSaver =
            listSaver(
                save = { listOf(it.custom) + it.selected },
                restore = { UserQuestionService.AnswerDraft(it.drop(1).toSet(), it.first()) },
            ),
    ) { mutableStateOf(UserQuestionService.AnswerDraft()) }
    var sending by remember(question.id) { mutableStateOf(false) }
    var failed by remember(question.id) { mutableStateOf(false) }

    fun dismiss() {
        if (!sending) {
            scope.launch {
                try {
                    service.dismiss(question)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(R.string.user_question_title)) },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                Text(question.text)
                question.options.forEach { option ->
                    FilterChip(
                        selected = option in draft.selected,
                        onClick = {
                            draft = draft.toggle(option, question.multiple)
                        },
                        enabled = !sending,
                        label = { Text(option) },
                    )
                }
                OutlinedTextField(
                    value = draft.custom,
                    onValueChange = { draft = draft.edit(it) },
                    enabled = !sending,
                    label = { Text(stringResource(R.string.user_question_custom)) },
                )
                if (failed) Text(stringResource(R.string.user_question_failed))
            }
        },
        confirmButton = {
            TextButton(enabled = !sending && (draft.selected.isNotEmpty() || draft.custom.isNotBlank()), onClick = {
                sending = true
                scope.launch {
                    try {
                        failed = !service.answer(question, draft, container.chatService)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: IllegalArgumentException) {
                        failed = true
                    } finally {
                        sending = false
                    }
                }
            }) { Text(stringResource(R.string.user_question_send)) }
        },
        dismissButton = {
            TextButton(enabled = !sending, onClick = ::dismiss) { Text(stringResource(R.string.user_question_skip)) }
        },
    )
}

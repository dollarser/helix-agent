package com.hilex.app.ui

import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.helix.feature.conversation.application.ChatService
import com.helix.ui.shared.indicatedVerticalScroll
import com.hilex.app.R
import com.hilex.app.chat.UserQuestionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.WeakHashMap

/** Main-thread UI memory across a finished floating task and the main host. Never a source of pending rows. */
private class QuestionEditor {
    var draft by mutableStateOf(UserQuestionService.AnswerDraft())
    var deferred by mutableStateOf(false)
}

private val editorsByService = WeakHashMap<UserQuestionService, MutableMap<Pair<String, String>, QuestionEditor>>()

@Composable
@Suppress("FunctionName")
internal fun PendingUserQuestions(
    service: UserQuestionService,
    chat: ChatService,
    session: String,
    allowDialog: Boolean,
) {
    key(session) {
        val editors = remember(service) { editorsByService.getOrPut(service) { mutableMapOf() } }
        val rows by remember(service, session) { service.observePending(session) }
            .collectAsStateWithLifecycle(initialValue = null)
        val questions = rows
        if (questions != null) {
            SideEffect {
                val ids = questions.mapTo(mutableSetOf()) { it.answerRequestId }
                editors.keys.removeAll { (owner, id) -> owner == session && id !in ids }
            }
            if (questions.isNotEmpty()) {
                PendingQuestionEntries(questions, service, chat, allowDialog) { question ->
                    editors.getOrPut(session to question.answerRequestId) { QuestionEditor() }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun PendingQuestionEntries(
    questions: List<UserQuestionService.Question>,
    service: UserQuestionService,
    chat: ChatService,
    allowDialog: Boolean,
    editor: (UserQuestionService.Question) -> QuestionEditor,
) {
    // No second pending queue: these keys control only the presentation of the current Room rows.
    var selected by remember { mutableStateOf<String?>(null) }
    val active =
        questions.firstOrNull { it.id == selected && !editor(it).deferred }
            ?: questions.firstOrNull { !editor(it).deferred }
    Column(Modifier.fillMaxWidth().heightIn(max = 112.dp).indicatedVerticalScroll(rememberScrollState())) {
        questions.forEachIndexed { index, question ->
            key(question.id) {
                TextButton(
                    onClick = {
                        selected = question.id
                        editor(question).deferred = false
                    },
                    modifier = Modifier.testTag("pending-question-${question.id}"),
                ) {
                    Text(
                        stringResource(R.string.user_question_pending, index + 1, questions.size, question.text),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (allowDialog && active == question) {
                    QuestionDialogContent(service, chat, question, editor(question)) {
                        // Back closes this dialog, rather than immediately opening the next queued question.
                        questions.forEach { editor(it).deferred = true }
                    }
                }
            }
        }
    }
}

// Register on the dialog window so one Back defers the question even when the IME owns a Back callback.
@Composable
@Suppress("FunctionName")
private fun QuestionDialogBackHandler(onBack: () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val view = LocalView.current
        val currentBack by rememberUpdatedState(onBack)
        DisposableEffect(view) {
            val dispatcher = view.findOnBackInvokedDispatcher()
            val callback = OnBackInvokedCallback { currentBack() }
            dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
        }
    }
}

@Composable
@Suppress("FunctionName", "LongMethod") // One answer card; discovery and observation belong to the parent.
private fun QuestionDialogContent(
    service: UserQuestionService,
    chat: ChatService,
    question: UserQuestionService.Question,
    editor: QuestionEditor,
    onLater: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val composerFocus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(question.id) {
        composerFocus.clearFocus()
        keyboard?.hide()
    }
    val draft = editor.draft
    var sending by remember(question.id) { mutableStateOf(false) }
    var failed by remember(question.id) { mutableStateOf(false) }

    fun skip() {
        if (!sending) {
            sending = true
            scope.launch {
                try {
                    service.dismiss(question)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    sending = false
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!sending) onLater() },
        title = {
            QuestionDialogBackHandler { if (!sending) onLater() }
            Text(stringResource(R.string.user_question_title))
        },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                Text(question.text)
                question.options.forEach { option ->
                    FilterChip(
                        selected = option in draft.selected,
                        onClick = {
                            editor.draft = draft.toggle(option, question.multiple)
                        },
                        enabled = !sending,
                        label = { Text(option) },
                    )
                }
                OutlinedTextField(
                    value = draft.custom,
                    onValueChange = { editor.draft = draft.edit(it) },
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
                        failed = !service.answer(question, draft, chat)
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
            Row {
                TextButton(enabled = !sending, onClick = ::skip) { Text(stringResource(R.string.user_question_skip)) }
                TextButton(enabled = !sending, onClick = onLater) { Text(stringResource(R.string.user_question_later)) }
            }
        },
    )
}

package com.hilex.app.ui

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.hilex.app.R
import com.hilex.feature.conversation.application.ChatService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun drawerDraftAction(
    chat: ChatService,
    navigation: NavController,
    departure: NavigationDeparture,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val start = globalDraftAction(chat)
    return start@{
        val source = navigation.currentBackStackEntry ?: return@start
        val expected = chat.screen.value.openSessionId
        departure.request({ navigation.currentBackStackEntry === source }) {
            val completion = navigation.completionFor(source)
            scope.launch {
                start(expected, completion) { navigation.openSection(com.hilex.app.ShellDestination.Sessions.route) }
            }
        }
    }
}

/** Keep the source page and its draft intact if the remembered project cannot be opened. */
@Composable
@Suppress("TooGenericExceptionCaught") // A failed lookup or directory bind must not leave the source page.
internal fun globalDraftAction(chat: ChatService): suspend (String?, NavigationCompletion, () -> Unit) -> Unit {
    val context = LocalContext.current
    return { source, completion, opened ->
        try {
            if (chat.newGlobalDraft(source, completion::isActive) != null) completion.complete(opened)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (completion.isActive() && chat.screen.value.openSessionId == source) {
                Toast.makeText(context, R.string.global_draft_failed, Toast.LENGTH_LONG).show()
            }
        } finally {
            completion.invalidate()
        }
    }
}

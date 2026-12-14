package com.hilex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.hilex.app.FloatingSessionTarget
import com.hilex.app.provider.ui.ProviderEditorState
import com.hilex.app.tool.DevicePageTool
import com.hilex.feature.conversation.application.ChatService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Only the interactive host may claim a page request. A recreated host must never replay it. */
@Composable
@Suppress("FunctionName")
internal fun DevicePageNavigation(
    navigation: NavHostController,
    departure: NavigationDeparture,
    chat: ChatService,
) {
    val observed by DevicePageTool.pending.collectAsState()
    val request = observed ?: return
    if (request.providerSetup != null) {
        RequestedPageNavigation(
            request.id,
            request.route,
            navigation,
            departure,
            onConsumed = {
                val entry = navigation.currentBackStackEntry
                if (entry?.arguments?.getString("setupId") == request.id) {
                    ViewModelProvider(requireNotNull(entry))[ProviderEditorState::class.java].requestedSetup =
                        request.providerSetup
                }
                DevicePageTool.pending.compareAndSet(request, null)
            },
            onCancelled = { DevicePageTool.pending.compareAndSet(request, null) },
        )
        return
    }
    LaunchedEffect(request) {
        val source = navigation.currentBackStackEntryFlow.first()
        if (!request.claim()) return@LaunchedEffect
        try {
            request.navigate(navigation, source, departure, chat)
        } finally {
            if (request.active()) {
                request.matches(navigation, chat)
                request.finish()
            }
        }
    }
}

private fun DevicePageTool.Request.matches(
    navigation: NavHostController,
    chat: ChatService,
): Boolean {
    val visible =
        chat.screen.value.openSessionId
            ?.takeIf(chat::isCurrentConversation)
    return observe(navigation.currentDestination?.route, visible)
}

private suspend fun NavBackStackEntry.awaitResumed(): Boolean =
    lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED } ==
        Lifecycle.State.RESUMED

@Suppress("ReturnCount") // Recheck ownership after every suspension, including delayed draft decisions.
private suspend fun DevicePageTool.Request.navigate(
    navigation: NavHostController,
    source: NavBackStackEntry,
    departure: NavigationDeparture,
    chat: ChatService,
) {
    fun current() =
        active() && navigation.currentBackStackEntry === source &&
            source.lifecycle.currentState == Lifecycle.State.RESUMED

    matches(navigation, chat)
    if (!source.awaitResumed() || !current()) return
    if (matches(navigation, chat)) return finish(true)
    val accepted = CompletableDeferred<Boolean>()
    departure.request(::current, cancelled = { accepted.complete(false) }) { accepted.complete(true) }
    if (!accepted.await() || !current()) return
    openAndConfirm(navigation, chat, ::current)
}

@Suppress("ReturnCount") // Session selection and destination activation are separate asynchronous transitions.
private suspend fun DevicePageTool.Request.openAndConfirm(
    navigation: NavHostController,
    chat: ChatService,
    current: () -> Boolean,
) {
    val target = sessionId?.let { FloatingSessionTarget(it, chat.selectSessionForPresentation(it) ?: return) }
    if (target != null && !target.awaitCurrentSession(chat, current)) return
    if (!matches(navigation, chat) && (!current() || !navigation.tryOpenPage(route))) return
    val destination = navigation.currentBackStackEntry ?: return
    if (!matches(navigation, chat) || !destination.awaitResumed()) return
    finish(matches(navigation, chat) && navigation.currentBackStackEntry === destination && target.stillVisible(chat))
}

private suspend fun FloatingSessionTarget.awaitCurrentSession(
    chat: ChatService,
    current: () -> Boolean,
) = awaitScreen(chat.navigationRevision, chat.screen.map { it.openSessionId }) && current() && stillVisible(chat)

private fun FloatingSessionTarget?.stillVisible(chat: ChatService) =
    this == null || matches(chat.navigationRevision.value, chat.screen.value.openSessionId)

private fun NavHostController.tryOpenPage(route: String): Boolean =
    try {
        openSection(route)
        true
    } catch (_: IllegalArgumentException) {
        false // No matching destination in the installed graph.
    } catch (failure: kotlinx.coroutines.CancellationException) {
        throw failure
    } catch (_: IllegalStateException) {
        false // The host no longer accepts navigation.
    }

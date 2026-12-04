package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R
import com.hilex.ui.shared.IndicatedLazyColumn

internal val LocalPauseTimelineFollowing = staticCompositionLocalOf<() -> Unit> { {} }

private fun LazyListState.endAnchorVisible(): Boolean {
    val layout = layoutInfo
    val anchor = layout.visibleItemsInfo.lastOrNull() ?: return false
    return anchor.key == "timeline-end" && anchor.offset >= layout.viewportStartOffset &&
        anchor.offset + anchor.size <= layout.viewportEndOffset
}

private fun LazyListState.endScrollTarget(): Int? {
    val layout = layoutInfo
    val lastIndex = layout.totalItemsCount - 1
    if (lastIndex < 0 || isScrollInProgress || !canScrollForward) return null
    // In a very short viewport even the trailing padding can fill the list. Repeating the same
    // scrollToItem cannot move its last item any further and would trigger another layout forever.
    return lastIndex.takeUnless { firstVisibleItemIndex == it && firstVisibleItemScrollOffset == 0 }
}

/** Following is presentation state: user scrolling never changes the running task. */
@Composable
// Pausing following and replacing a history window have distinct behavior.
@Suppress("FunctionName", "LongParameterList")
fun ConversationTimeline(
    sessionId: String?,
    modifier: Modifier = Modifier,
    followContent: Boolean = true,
    followingResetKey: Any? = Unit,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    // Searching pauses following; only changing the session/history window resets the user's reading choice.
    key(sessionId, followingResetKey) { FollowingTimeline(state, modifier, followContent, content) }
}

@Composable
@Suppress("FunctionName", "LongMethod")
private fun FollowingTimeline(
    state: LazyListState,
    modifier: Modifier,
    followContent: Boolean,
    content: LazyListScope.() -> Unit,
) {
    var following by rememberSaveable { mutableStateOf(true) }
    var automaticScroll by remember { mutableStateOf(false) }
    val connection =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput && available.y > 0) following = false
                    return Offset.Zero
                }
            }
        }
    LaunchedEffect(state) {
        snapshotFlow {
            Triple(state.isScrollInProgress, state.canScrollForward, state.endAnchorVisible())
        }.collect { (scrolling, hasLater, endVisible) ->
            if (scrolling && !automaticScroll) following = false
            // Restoration can temporarily report no later items before layout. Require the real end anchor.
            if (endVisible && !scrolling && !hasLater) following = true
        }
    }
    LaunchedEffect(state, followContent, following) {
        if (!followContent || !following) return@LaunchedEffect
        // Each completed layout can expose more of a growing reply even when the item count stays fixed.
        snapshotFlow { state.layoutInfo }.collect { layout ->
            val lastIndex = layout.totalItemsCount - 1
            if (following && state.endScrollTarget() != null) {
                automaticScroll = true
                try {
                    state.scrollToItem(lastIndex)
                } finally {
                    automaticScroll = false
                }
            }
        }
    }
    Box(modifier) {
        CompositionLocalProvider(LocalPauseTimelineFollowing provides remember { { following = false } }) {
            IndicatedLazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize().nestedScroll(connection).testTag("chat-timeline"),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                content()
                item(key = "timeline-end") {
                    Spacer(Modifier.fillMaxWidth().height(1.dp).testTag("chat-timeline-end"))
                }
            }
        }
        if (followContent && !following && state.canScrollForward) {
            FilledTonalButton(
                onClick = { following = true },
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).testTag("chat-scroll-latest"),
            ) {
                Text(stringResource(R.string.chat_scroll_latest))
            }
        }
    }
}

package com.hilex.app.knowledge

import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import com.hilex.app.R
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.storage.knowledge.storePostVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal fun saveKnowledgePostVideo(
    store: KnowledgeStore,
    sourceId: String,
    file: File,
): String {
    val metadata = MediaMetadataRetriever()
    try {
        metadata.setDataSource(file.absolutePath)
        require(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
    } finally {
        metadata.release()
    }
    return file.inputStream().use { store.documents.storePostVideo(sourceId, it) }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught")
internal fun KnowledgePostVideo(
    service: KnowledgeService,
    source: CollectedSource,
    index: Int,
) {
    var open by remember(source.documentHash, index) { mutableStateOf(false) }
    var unavailable by remember(source.documentHash, index) { mutableStateOf(false) }
    TextButton(
        onClick = {
            unavailable = false
            open = true
        },
        modifier = Modifier.testTag("knowledge-post-video-$index"),
    ) {
        Text(stringResource(R.string.knowledge_post_video_play, source.postMedia[index].index + 1))
    }
    if (unavailable) Text(stringResource(R.string.knowledge_post_video_missing))
    if (!open) return
    val uri by produceState<String?>(null, service, source.documentHash, index) {
        try {
            value = withContext(Dispatchers.IO) { service.postVideoUri(source, index) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            unavailable = true
            open = false
        }
    }
    Dialog(onDismissRequest = { open = false }) {
        Surface {
            Column {
                val local = uri
                if (local == null) {
                    CircularProgressIndicator()
                } else {
                    LocalPostPlayer(local, onDone = { open = false }, onFailure = {
                        unavailable = true
                        open = false
                    })
                }
                TextButton({ open = false }, Modifier.testTag("knowledge-post-video-close")) {
                    Text(stringResource(R.string.knowledge_close))
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun LocalPostPlayer(
    uri: String,
    onDone: () -> Unit,
    onFailure: () -> Unit,
) {
    var rendering by remember(uri) { mutableStateOf(false) }
    val playing = stringResource(R.string.knowledge_post_video_started)
    AndroidView(
        modifier =
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("knowledge-post-player").semantics {
                if (rendering) stateDescription = playing
            },
        factory = { context ->
            VideoView(context).apply {
                setMediaController(MediaController(context).also { it.setAnchorView(this) })
                setOnErrorListener { _, _, _ ->
                    onFailure()
                    true
                }
                setOnCompletionListener { onDone() }
                setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) rendering = true
                    false
                }
                setVideoURI(uri.toUri())
                start()
            }
        },
        onRelease = {
            it.setOnCompletionListener(null)
            it.setOnErrorListener(null)
            it.setOnInfoListener(null)
            it.stopPlayback()
        },
    )
}

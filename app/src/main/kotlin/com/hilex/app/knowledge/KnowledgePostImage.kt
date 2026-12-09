package com.hilex.app.knowledge

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.app.ui.decodeViewerImage
import com.hilex.core.model.input.MAX_KNOWLEDGE_ORIGINAL_BYTES
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.storage.knowledge.storePostImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun saveKnowledgePostImage(
    store: KnowledgeStore,
    sourceId: String,
    bytes: ByteArray,
): String {
    require(bytes.size in 1..MAX_KNOWLEDGE_ORIGINAL_BYTES)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp", "image/gif"))
    require(bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384)
    requireNotNull(decodeViewerImage(bytes, maxEdge = 256)).asAndroidBitmap().recycle()
    return store.documents.storePostImage(sourceId, bytes)
}

@Composable
// Missing, inaccessible or undecodable local bytes use the same recovery message.
@Suppress("FunctionName", "TooGenericExceptionCaught")
internal fun KnowledgePostImage(service: KnowledgeService, source: CollectedSource, index: Int) {
    val result by produceState<Result<ImageBitmap>?>(null, service, source.documentHash, index) {
        value = null
        value =
            try {
                withContext(Dispatchers.IO) {
                    val bytes = service.postImageBytes(source, index)
                    Result.success(requireNotNull(decodeViewerImage(bytes, maxEdge = 1024)))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                Result.failure(failure)
            }
    }
    val image = result?.getOrNull()
    if (image != null) {
        Image(
            image,
            stringResource(R.string.knowledge_post_image, source.postMedia[index].index + 1),
            Modifier.fillMaxWidth(),
        )
    } else if (result?.isFailure == true) {
        Text(stringResource(R.string.knowledge_post_image_missing, source.postMedia[index].index + 1))
    }
}

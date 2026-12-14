package com.hilex.app.tool

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.hilex.app.files.ShareCancelled
import com.hilex.app.files.ShareSnapshotCache
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.io.IOException
import java.time.Instant

/** Copies through the normal scoped store; never grants another app access to a mutable source. */
internal class DeviceFileHandoff(
    private val context: Context,
    private val store: WorkspaceArtifactStore,
) : DeviceFileTools.Handoff {
    @Suppress("TooGenericExceptionCaught") // Unknown binder failures cannot prove absence of effects.
    override fun launch(content: DeviceFileTools.Content, call: ExecutableToolCall): ToolExecutorResult {
        var directory: File? = null
        var dispatched = false
        return try {
            val target =
                when (content) {
                    is DeviceFileTools.Content.Text -> {
                        textIntent(content)
                    }

                    is DeviceFileTools.Content.Files -> {
                        val sources =
                            content.paths.map { path ->
                                ShareSnapshotCache.Source(path.name) { store.openRead(path) }
                            }
                        val snapshot =
                            ShareSnapshotCache(File(context.cacheDir, "device-share")).stage(
                                sources,
                                MAX_BYTES,
                                call.cancel::isCancelled,
                            )
                        directory = snapshot.directory
                        handoffIntent(snapshot.files, content.paths.map { it.name }, content.open)
                    }
                }
            ChooserCallback.open(context).use { callback ->
                val chooser = Intent.createChooser(target, null, callback.sender)
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                beforeDispatch(call)?.let { return it }
                dispatched = true
                context.startActivity(chooser)
                callback.await(call)
            }
        } catch (_: ShareCancelled) {
            ToolExecutorResult.Cancelled
        } catch (_: ActivityNotFoundException) {
            dispatched = false
            ToolExecutorResult.Completed(
                buildJsonObject {
                    put("status", JsonPrimitive("no-handler"))
                    put("dispatch", JsonPrimitive("none"))
                },
            )
        } catch (_: IOException) {
            ToolExecutorResult.Failed("Unable to read or stage the authorized files", sideEffectFree = true)
        } catch (_: Exception) {
            ToolExecutorResult.Failed(
                if (dispatched) "Chooser dispatch uncertain. Check before retrying." else "Unable to prepare chooser",
                sideEffectFree = !dispatched,
                requiresReview = dispatched,
            )
        } finally {
            if (!dispatched) directory?.deleteRecursively()
        }
    }

    private fun beforeDispatch(call: ExecutableToolCall): ToolExecutorResult? =
        when {
            call.cancel.isCancelled() -> {
                ToolExecutorResult.Cancelled
            }

            !Instant.now().isBefore(call.deadline) -> {
                ToolExecutorResult.TimedOutWithEffectTruth(
                    "Chooser not dispatched",
                    true,
                    false,
                )
            }

            else -> {
                call.beginDeadlineEffect?.invoke()
            }
        }

    private fun textIntent(content: DeviceFileTools.Content.Text) =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, content.text)
            content.title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }

    private fun handoffIntent(
        files: List<File>,
        names: List<String>,
        open: Boolean,
    ): Intent {
        val uris =
            files.mapIndexed { index, file ->
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, names[index])
            }
        val mimes = files.map(ShareSnapshotCache::mime)
        val mime = if (mimes.distinct().size == 1) mimes.first() else "*/*"
        val action =
            when {
                open -> Intent.ACTION_VIEW
                uris.size == 1 -> Intent.ACTION_SEND
                else -> Intent.ACTION_SEND_MULTIPLE
            }
        return Intent(action).apply {
            type = mime
            when {
                open -> setDataAndType(uris.single(), mime)
                uris.size == 1 -> putExtra(Intent.EXTRA_STREAM, uris.single())
                else -> putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            clipData =
                ClipData.newUri(context.contentResolver, "Hilex files", uris.first()).also { clip ->
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private companion object {
        const val MAX_BYTES = 20L * 1024 * 1024
    }
}

package com.hilex.app.export

import android.content.Context
import android.net.Uri
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/** No session lookup, logcat capture, persistent grant, export registration or target deletion. */
internal class RuntimeLogExportService(
    context: Context,
) {
    private val app = context.applicationContext

    suspend fun export(
        filter: DiagnosticFilter,
        newDocument: Uri,
    ): RuntimeLogCoverage =
        withContext(Dispatchers.IO) {
            require(newDocument.scheme == "content")
            val coroutine = currentCoroutineContext()
            val path = Files.createTempFile(app.cacheDir.toPath(), "runtime-export-", ".tmp")
            try {
                // Android/Linux unlinks DELETE_ON_CLOSE at open. Retention never owns this file or the user's document.
                FileChannel
                    .open(
                        path,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.DELETE_ON_CLOSE,
                    ).use { stage ->
                        val output = Channels.newOutputStream(stage).buffered()
                        val coverage =
                            writeRuntimeLogExport(filter, output, coroutine::ensureActive, DiagnosticArchives::export)
                        output.flush()
                        stage.position(0)
                        // Never wait for a document provider while holding the archive read lock.
                        SessionExportDelivery.writeCreatedDocument(
                            app.contentResolver,
                            newDocument,
                        ) { destination, checkpoint ->
                            destination.use {
                                val input = Channels.newInputStream(stage)
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                while (true) {
                                    checkpoint()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    it.write(buffer, 0, n)
                                }
                                it.flush()
                            }
                        }
                        coverage
                    }
            } finally {
                Files.deleteIfExists(path)
            }
        }
}

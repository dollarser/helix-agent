package com.helix.app.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.LocalDate

internal class DailyUpdateCheck(
    private val record: File,
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    suspend fun run(check: suspend () -> UpdateCheck): UpdateCheck.Available? =
        withContext(Dispatchers.IO) {
            // JVM locks on overlapping file regions throw instead of queuing within one process.
            processMutex.withLock {
                try {
                    RandomAccessFile(record, "rw").use { file ->
                        runInterruptible { file.channel.lock() }.use {
                            val day = today().toString()
                            if (file.readLine() == day) return@withContext null
                            val result =
                                try {
                                    check() as? UpdateCheck.Available
                                } catch (_: UpdateCheckException) {
                                    null
                                }
                            currentCoroutineContext().ensureActive()
                            file.seek(0)
                            file.writeBytes(day)
                            file.setLength(file.filePointer)
                            result
                        }
                    }
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    null
                }
            }
        }

    private companion object {
        val processMutex = Mutex()
    }
}

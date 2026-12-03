package com.helix.app.backup

internal class BackupDocumentCleanupFailed(
    cause: Exception,
) : java.io.IOException("BACKUP_PARTIAL_DOCUMENT", cause)

/** The caller supplies the identity returned by this operation's successful create. */
@Suppress("TooGenericExceptionCaught")
internal fun <T> writeCreatedBackup(
    create: () -> T,
    delete: (T) -> Boolean,
    write: (T) -> Unit,
) {
    val document = create()
    try {
        write(document)
    } catch (failure: Exception) {
        val cleanupFailure = BackupDocumentCleanupFailed(failure)
        val removed =
            try {
                delete(document)
            } catch (cleanup: Exception) {
                cleanupFailure.addSuppressed(cleanup)
                false
            }
        if (!removed) throw cleanupFailure
        throw failure
    }
}

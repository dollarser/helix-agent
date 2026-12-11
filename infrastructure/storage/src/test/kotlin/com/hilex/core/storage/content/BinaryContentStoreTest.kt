package com.hilex.core.storage.content

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.nio.file.Files

class BinaryContentStoreTest {
    private fun withStore(block: (FileContentStore) -> Unit) {
        val root = Files.createTempDirectory("document-content").toFile()
        try {
            block(FileContentStore(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun binaryBytesAreHashedExactlyAndSurviveAStoreRestart() =
        withStore { store ->
            val bytes = byteArrayOf(0, -1, -128, 12, 45)
            val ref = store.publishTestBinary(bytes.inputStream())
            assertEquals(FileContentStore.sha256Hex(bytes), ref.sha256)
            assertArrayEquals(bytes, FileContentStore(store.root).verifiedBinary(ref, 100) { }.readBytes())
            assertEquals(ref, store.publishTestBinary(bytes.inputStream()))
        }

    @Test fun overflowNeverPublishesAReferenceAndRemovesStaging() =
        withStore { store ->
            assertThrows(BinaryContentStaging.LimitExceeded::class.java) {
                store.stageBinary().use { stage ->
                    stage.copyFrom(ByteArray(8193).inputStream(), 8192) { }
                }
            }
            assertTrue(store.root.walkTopDown().none { it.isFile })
        }

    @Test fun cancellationDuringCopyCleansStagingAndDoesNotReturnAHash() =
        withStore { store ->
            var polls = 0
            assertThrows(IllegalStateException::class.java) {
                store.stageBinary().use { stage ->
                    stage.copyFrom(ByteArray(8193).inputStream(), 10000) { if (++polls > 1) error("cancelled") }
                }
            }
            assertTrue(store.root.walkTopDown().none { it.isFile })
        }

    @Test fun missingTamperedAndOversizedSnapshotsAreRejected() =
        withStore { store ->
            val ref = store.publishTestBinary(byteArrayOf(1, 2).inputStream())
            assertThrows(IllegalArgumentException::class.java) { store.verifiedBinary(ref, 1) { } }
            store.verifiedBinary(ref, 100) { }.writeBytes(byteArrayOf(3, 4))
            assertThrows(IllegalArgumentException::class.java) { store.verifiedBinary(ref, 100) { } }
            store.delete(ref)
            assertThrows(IllegalArgumentException::class.java) { store.verifiedBinary(ref, 100) { } }
        }

    @Test fun gcProtectsReferencedBinaryAndReclaimsUnreferencedContent() =
        withStore { store ->
            val ref = store.publishTestBinary(byteArrayOf(1, 2).inputStream())
            assertEquals(
                0,
                StorageGarbageCollector
                    .collectGarbage(store.root, {
                        it == ref.toStorageString()
                    }, 0)
                    .deletedContentFiles,
            )
            assertEquals(1, StorageGarbageCollector.collectGarbage(store.root, { false }, 0).deletedContentFiles)
        }
}

internal fun FileContentStore.publishTestBinary(source: InputStream): ContentRef =
    stageBinary().use { stage ->
        stage.copyFrom(source, 100) { }
        stage.publish({ }) { it }
    }

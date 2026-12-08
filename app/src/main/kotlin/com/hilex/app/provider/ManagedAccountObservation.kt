package com.hilex.app.provider

import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ProviderConfigEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ManagedAccountObservation(
    private val storage: HelixStorage,
    private val accounts: ManagedAccountStore,
    private val managed: ManagedProviderHooks,
    private val recordAccount: suspend (ProviderConfigEntity, ManagedAccountSnapshot, ManagedAccountSnapshot) -> Unit,
    private val refreshNow: () -> Unit,
) {
    private val accountSync = Mutex()

    private val ManagedAccountSnapshot.conclusive: Boolean
        get() = state != ManagedAccountSnapshot.State.UNAVAILABLE && state != ManagedAccountSnapshot.State.UNKNOWN

    /** Local readiness handshake only; it never sends a generation request. */
    suspend fun refreshAll() =
        withContext(Dispatchers.IO) {
            accountSync.withLock {
                val sources = storage.providerConfigs.list().filter { managed.isManaged(it.id) }
                if (sources.isEmpty()) return@withLock refreshNow()
                val observed =
                    try {
                        managed.accounts()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyMap()
                    }
                sources.forEach { source ->
                    val previous = accounts.read(source.id)
                    val next =
                        observed[source.id]?.takeIf { it.conclusive }
                            ?: ManagedAccountSnapshot(ManagedAccountSnapshot.State.UNAVAILABLE, previous.revision)
                    recordAccount(source, previous, next)
                }
                refreshNow()
            }
        }

    suspend fun read(providerId: String): ManagedAccountSnapshot? {
        if (!managed.isManaged(providerId)) return null
        return withContext(Dispatchers.IO) {
            accountSync.withLock {
                val previous = accounts.read(providerId)
                val observed =
                    try {
                        managed.account(providerId)?.takeIf { it.conclusive }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                val next =
                    observed ?: return@withLock ManagedAccountSnapshot(
                        ManagedAccountSnapshot.State.UNAVAILABLE,
                        previous.revision,
                    )
                if (previous != next) {
                    storage.providerConfigs.find(providerId)?.let { recordAccount(it, previous, next) }
                    refreshNow()
                }
                next
            }
        }
    }
}

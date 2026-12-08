package com.hilex.app.search

import android.content.Context
import com.hilex.app.internal.LineStore
import com.hilex.app.internal.PrefsLineStore
import com.hilex.core.model.SecretAlias
import com.hilex.core.storage.SecretStore
import com.hilex.tools.android.WebSearchConfiguration
import com.hilex.tools.android.WebSearchCredential
import com.hilex.tools.android.WebSearchProvider

/** Only provider selection and opt-in are plaintext. No key is returned to UI state or model context. */
class WebSearchSettings(
    private val lines: LineStore,
    private val secrets: SecretStore,
) : WebSearchCredential {
    val provider: WebSearchProvider get() =
        WebSearchProvider.entries.firstOrNull { it.name == lines.lines("configuration").firstOrNull() }
            ?: WebSearchProvider.TAVILY
    val enabled: Boolean get() {
        val configuration = lines.lines("configuration")
        return configuration.getOrNull(1) == "true" &&
            WebSearchProvider.entries.any { it.name == configuration.firstOrNull() }
    }
    val nativeOpenAiEnabled: Boolean get() = lines.lines("native-openai").singleOrNull() == "true"

    fun saveNativeOpenAi(enabled: Boolean) = lines.setLines("native-openai", listOf(enabled.toString()))

    val hasKey: Boolean get() = hasKey(provider)

    fun hasKey(provider: WebSearchProvider): Boolean = secrets.contains(keyAlias(provider))

    fun save(
        enabled: Boolean,
        newKey: String,
        provider: WebSearchProvider = this.provider,
    ) = synchronized(lock) {
        if (newKey.isNotEmpty()) {
            validateKey(newKey)
            secrets.put(keyAlias(provider), newKey)
        }
        require(!enabled || hasKey(provider))
        lines.setLines("configuration", listOf(provider.name, enabled.toString()))
    }

    fun removeKey(provider: WebSearchProvider = this.provider) =
        synchronized(lock) {
            val selected = provider
            lines.setLines("configuration", listOf(selected.name, "false"))
            secrets.delete(keyAlias(selected))
        }

    override fun configuredSearch(): WebSearchConfiguration? =
        synchronized(lock) {
            val configuration = lines.lines("configuration")
            if (configuration.getOrNull(1) != "true") return@synchronized null
            val selected =
                WebSearchProvider.entries.firstOrNull { it.name == configuration.firstOrNull() }
                    ?: return@synchronized null
            if (!hasKey(selected)) return@synchronized null
            WebSearchConfiguration(selected, secrets.get(keyAlias(selected)))
        }

    internal fun backupKeys(): Map<String, String> =
        synchronized(lock) {
            WebSearchProvider.entries.filter { hasKey(it) }.associate { provider ->
                archiveKey(provider) to secrets.get(keyAlias(provider))
            }
        }

    private fun keyAlias(provider: WebSearchProvider): SecretAlias {
        val binding = lines.lines(RESTORE_NAMESPACE)
        if (binding.isEmpty()) return SecretAlias("web-search.${provider.name.lowercase()}")
        return restoredAlias(provider, binding.single())
    }

    companion object {
        private val lock = Any()

        internal const val RESTORE_NAMESPACE = "credential-namespace"

        // A slash cannot occur in a SecretAlias, keeping record aliases and search slots disjoint.
        internal fun archiveKey(provider: WebSearchProvider) = "web-search/${provider.name}"

        internal fun restoredAlias(
            provider: WebSearchProvider,
            namespace: String,
        ): SecretAlias {
            require(
                java.util.UUID
                    .fromString(namespace)
                    .toString() == namespace,
            )
            return SecretAlias("restored-web-search.${provider.name.lowercase()}.$namespace")
        }

        internal fun validateKey(value: String) {
            require(value.length in 1..4096 && value.all { it in '!'..'~' })
        }

        fun create(
            context: Context,
            secrets: SecretStore,
        ): WebSearchSettings = WebSearchSettings(PrefsLineStore(context, "web-search", synchronous = true), secrets)
    }
}

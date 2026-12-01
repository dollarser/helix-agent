package com.helix.runtime.cli.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CliSubscriptionCredentialVaultTest {
    private val store = MemorySecretStore()
    private val vault = CliSubscriptionCredentialVault(store)

    @Test fun savesLoadsAndOverwritesOneProviderWithoutExposingTokensInState() {
        vault.save(CliSubscriptionProvider.CODEX, session("access-one", "refresh-one", 100))
        vault.save(CliSubscriptionProvider.CODEX, session("access-two", "refresh-two", 200))

        assertEquals(session("access-two", "refresh-two", 200), vault.load(CliSubscriptionProvider.CODEX))
        assertEquals(
            mapOf(
                "codex" to "LOGGED_IN",
                "claude" to "LOGGED_OUT",
                "antigravity" to "LOGGED_OUT",
                "grok" to "LOGGED_OUT",
                "copilot" to "LOGGED_OUT",
            ),
            vault.publicAccounts().mapValues { it.value.state },
        )
        assertFalse(
            vault
                .publicAccounts()
                .mapValues { it.value.state }
                .toString()
                .contains("access-two"),
        )
        assertFalse(
            vault
                .publicAccounts()
                .mapValues { it.value.state }
                .toString()
                .contains("refresh-two"),
        )
    }

    @Test fun logoutIsIdempotentAndProviderScoped() {
        vault.save(CliSubscriptionProvider.CODEX, session("codex-a", "codex-r", 100))
        vault.save(CliSubscriptionProvider.CLAUDE, session("claude-a", "claude-r", 100))

        vault.logout(CliSubscriptionProvider.CODEX)
        vault.logout(CliSubscriptionProvider.CODEX)

        assertFalse(vault.contains(CliSubscriptionProvider.CODEX))
        assertTrue(vault.contains(CliSubscriptionProvider.CLAUDE))
    }

    @Test fun malformedOrUnknownCredentialSchemaFailsClosed() {
        store.put("subscription-codex", "{}")
        assertThrows(Exception::class.java) { vault.load(CliSubscriptionProvider.CODEX) }

        store.put(
            "subscription-codex",
            """{"version":1,"accessToken":"a","refreshToken":"r","expiresAtEpochMillis":1,"extra":true}""",
        )
        assertThrows(IllegalArgumentException::class.java) { vault.load(CliSubscriptionProvider.CODEX) }
    }

    @Test fun blankTokensAndInvalidExpiryAreRejectedBeforeStorage() {
        assertThrows(IllegalArgumentException::class.java) { session("", "refresh", 1) }
        assertThrows(IllegalArgumentException::class.java) { session("access", "", 1) }
        assertThrows(IllegalArgumentException::class.java) { session("access", "refresh", 0) }
        assertTrue(store.aliases().isEmpty())
    }

    @Test fun providerSetIsClosedAndOversizedCredentialIsRejectedBeforeStorage() {
        assertEquals(
            setOf("codex", "claude", "antigravity", "copilot", "grok"),
            CliSubscriptionProvider.entries.map { it.wireId }.toSet(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            vault.save(CliSubscriptionProvider.CODEX, session("a".repeat(17 * 1024), "refresh", 1))
        }
        assertTrue(store.aliases().isEmpty())
    }

    @Test fun refreshKeepsLoginRevisionAndReopenPreservesIt() {
        val provider = CliSubscriptionProvider.CODEX
        vault.save(provider, session("fixture-a", "fixture-r", 100))
        val before = vault.snapshot(provider)
        vault.renew(provider, before, session("fixture-new-a", "fixture-new-r", 200))
        val after = CliSubscriptionCredentialVault(store).snapshot(provider)
        assertEquals(before.revision, after.revision)
        assertEquals("fixture-new-a", after.session.accessToken)
        val public =
            com.helix.runtime.cli.client.CliAccountState
                .encode(vault.publicAccounts())
                .toString()
        assertFalse(public.contains("fixture-new-a"))
        assertFalse(public.contains("fixture-new-r"))
        assertTrue(public.contains(before.revision))
    }

    @Test fun targetedCheckReadsOnlyTheBoundAliasAndDoesNotReportIoFailureAsLogout() {
        val provider = CliSubscriptionProvider.CODEX
        vault.save(provider, session("fixture-a", "fixture-r", 100))
        val revision = vault.snapshot(provider).revision
        var available = true
        val targeted =
            CliSubscriptionCredentialVault(
                object : CliSecretStore by store {
                    override fun contains(name: String): Boolean {
                        assertEquals("subscription-codex", name)
                        return store.contains(name)
                    }

                    override fun get(name: String): String {
                        assertEquals("subscription-codex", name)
                        if (!available) throw java.io.IOException("fixture")
                        return store.get(name)
                    }
                },
            )
        assertEquals(revision, targeted.publicAccount(provider).revision)
        available = false
        assertEquals("UNAVAILABLE", targeted.publicAccount(provider).state)
        available = true
        assertEquals(revision, targeted.publicAccount(provider).revision)
        vault.logout(provider)
        assertEquals("LOGGED_OUT", targeted.publicAccount(provider).state)
    }

    @Test fun boundJobCanReadARotationButCannotUseAReplacementLogin() {
        val store = MemorySecretStore()
        val vault = CliSubscriptionCredentialVault(store)
        val provider = CliSubscriptionProvider.CODEX
        val original = session("first", "refresh", 1)
        vault.save(provider, original)
        val previous = vault.snapshot(provider)
        val bound = CliSubscriptionCredentialVault(store, previous.revision)
        val rotated = session("rotated", "refresh", 2)
        bound.renew(provider, previous, rotated)
        assertEquals(rotated, bound.load(provider))
        vault.save(provider, original)
        assertThrows(SubscriptionAccountChanged::class.java) { bound.load(provider) }
        assertThrows(SubscriptionAccountChanged::class.java) { bound.renew(provider, previous, rotated) }
        assertEquals(original, vault.load(provider))
    }

    @Test fun delayedRefreshCannotResurrectLogoutOrOverwriteNewLogin() {
        val provider = CliSubscriptionProvider.CODEX
        vault.save(provider, session("first", "first-refresh", 100))
        val old = vault.snapshot(provider)
        vault.logout(provider)
        assertThrows(IllegalStateException::class.java) { vault.renew(provider, old, old.session) }
        assertFalse(vault.contains(provider))
        vault.save(provider, session("second", "second-refresh", 200))
        val fresh = vault.snapshot(provider)
        assertFalse(old.revision == fresh.revision)
        assertThrows(IllegalStateException::class.java) { vault.renew(provider, old, old.session) }
        vault.logoutIfCurrent(provider, old)
        assertEquals(fresh, vault.snapshot(provider))
    }

    @Test fun lateRefreshCannotReplaceOrDeleteTheWinningRotation() {
        val provider = CliSubscriptionProvider.CODEX
        vault.save(provider, session("initial", "initial-refresh", 100))
        val original = vault.snapshot(provider)
        val winner = session("winner", "winner-refresh", 200)
        vault.renew(provider, original, winner)
        vault.renew(provider, original, session("late", "late-refresh", 200))
        vault.logoutIfCurrent(provider, original)
        assertEquals(winner, vault.load(provider))
    }

    @Test fun revisionlessCredentialIsNotSilentlyRewrittenAsANewLogin() {
        store.put(
            "subscription-codex",
            """{"accessToken":"a","refreshToken":"r","expiresAtEpochMillis":1}""",
        )
        assertEquals("CREDENTIAL_ERROR", vault.publicAccounts().getValue("codex").state)
        assertFalse(store.get("subscription-codex").contains("version"))
        assertFalse(store.get("subscription-codex").contains("revision"))
    }

    @Test fun providerFailureDoesNotHideOtherAccounts() {
        val vault =
            CliSubscriptionCredentialVault(
                object : CliSecretStore by store {
                    override fun contains(name: String): Boolean {
                        if (name == "subscription-codex") throw java.security.ProviderException("fixture")
                        return false
                    }
                },
            )
        val accounts = vault.publicAccounts()
        assertEquals("UNAVAILABLE", accounts.getValue("codex").state)
        assertEquals("LOGGED_OUT", accounts.getValue("claude").state)
    }

    @Test fun nullOrNumericTokensAreNotLoggedInAccounts() {
        val provider = CliSubscriptionProvider.CODEX
        vault.save(provider, session("fixture-a", "fixture-r", 100))
        val encoded = store.get("subscription-codex")
        for (invalid in listOf("null", "123")) {
            store.put("subscription-codex", encoded.replace("\"fixture-a\"", invalid))
            assertEquals("CREDENTIAL_ERROR", vault.publicAccount(provider).state)
        }
    }

    @Test fun replacedFormatsFailClosedWithoutDeletingOrRewritingCredentials() {
        vault.save(CliSubscriptionProvider.CODEX, session("fixture-a", "fixture-r", 100))
        val current = store.get("subscription-codex")
        assertFalse(current.contains("version"))
        listOf(1, 2, 3).forEach { version ->
            val old = current.dropLast(1) + ",\"version\":$version}"
            store.put("subscription-codex", old)
            assertEquals("CREDENTIAL_ERROR", vault.publicAccounts().getValue("codex").state)
            assertEquals(old, store.get("subscription-codex"))
        }
        store.put("subscription-codex", current)
        assertEquals("LOGGED_IN", CliSubscriptionCredentialVault(store).publicAccounts().getValue("codex").state)
    }

    private fun session(
        access: String,
        refresh: String,
        expiry: Long,
    ) = CliSubscriptionSession(access, refresh, null, expiry)

    private class MemorySecretStore : CliSecretStore {
        private val values = mutableMapOf<String, String>()

        override fun put(
            name: String,
            value: String,
        ) {
            values[name] = value
        }

        override fun get(name: String): String = requireNotNull(values[name])

        override fun delete(name: String) {
            values.remove(name)
        }

        override fun contains(name: String): Boolean = values.containsKey(name)

        fun aliases(): Set<String> = values.keys
    }
}

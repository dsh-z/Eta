package io.github.mangi.eta.data.repository

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecretVaultRepositoryTest {
    private lateinit var context: Context
    private lateinit var repository: SecretVaultRepository
    private val cipher = RecordingCipher()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        prefs().edit().clear().commit()
        repository = SecretVaultRepository.createStoreForTests(context, cipher)
    }

    @Test
    fun putSecretEncryptsValueAndKeepsIndexMetadataOnly() {
        repository.putSecret(context, "  api_token  ", "sk-live-1234567890", note = " 主力线路 ")

        assertEquals("sk-live-1234567890", repository.getSecret(context, "api_token"))
        assertEquals(listOf("sk-live-1234567890"), cipher.encryptedPlaintexts)

        val storedValue = prefs().getString("secret_api_token", null)
        assertNotNull(storedValue)
        assertNotEquals("sk-live-1234567890", storedValue)
        assertFalse(storedValue!!.contains("sk-live"))

        val rawIndex = prefs().getString(SecretVaultRepository.INDEX_KEY, null)
        assertNotNull(rawIndex)
        assertFalse(rawIndex!!.contains("sk-live"))
        val rows = JSONArray(rawIndex)
        assertEquals(1, rows.length())
        val row = rows.getJSONObject(0)
        assertEquals(setOf("alias", "note", "updatedAt"), row.keys().asSequence().toSet())
        assertEquals("api_token", row.getString("alias"))
        assertEquals("主力线路", row.getString("note"))
        assertTrue(row.getLong("updatedAt") > 0L)
    }

    @Test
    fun listEntriesSortsByUpdatedAtDescending() {
        repository.putSecret(context, "alpha", "value-alpha")
        repository.putSecret(context, "beta", "value-beta")
        repository.putSecret(context, "gamma", "value-gamma")
        writeIndex(
            SecretVaultEntry("alpha", "旧", 1_000L),
            SecretVaultEntry("beta", "新", 3_000L),
            SecretVaultEntry("gamma", "中", 2_000L),
        )

        val entries = repository.listEntries(context)
        assertEquals(listOf("beta", "gamma", "alpha"), entries.map { it.alias })
        assertEquals(listOf("新", "中", "旧"), entries.map { it.note })
        assertEquals(listOf(3_000L, 2_000L, 1_000L), entries.map { it.updatedAt })
    }

    @Test
    fun putSecretRejectsBlankValueAndInvalidAlias() {
        assertThrows(IllegalArgumentException::class.java) {
            repository.putSecret(context, "token", "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.putSecret(context, "bad alias", "value-1234")
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.putSecret(context, "a".repeat(49), "value-1234")
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.putSecret(context, "", "value-1234")
        }

        assertTrue(repository.listEntries(context).isEmpty())
        assertNull(repository.getSecret(context, "token"))
        assertNull(prefs().getString("secret_token", null))
    }

    @Test
    fun deleteSecretRemovesCiphertextAndIndexEntry() {
        repository.putSecret(context, "keep", "value-keep")
        repository.putSecret(context, "drop", "value-drop")

        repository.deleteSecret(context, "drop")
        repository.deleteSecret(context, "drop")

        assertNull(repository.getSecret(context, "drop"))
        assertNull(prefs().getString("secret_drop", null))
        assertEquals(listOf("keep"), repository.listEntries(context).map { it.alias })
        assertEquals("value-keep", repository.getSecret(context, "keep"))
    }

    @Test
    fun resolvePlaceholdersReplacesKnownAliasesAndDeduplicatesMissingOnes() {
        repository.putSecret(context, "api_key", "sk-abcdef")
        repository.putSecret(context, "db.pass", "p@ssw0rd")

        val result = repository.resolvePlaceholders(
            context,
            "key={{ secret:api_key }} db={{secret:db.pass}} miss={{ secret:nope }} again={{secret:nope}}",
        )

        assertEquals(
            "key=sk-abcdef db=p@ssw0rd miss={{ secret:nope }} again={{secret:nope}}",
            result.resolvedText,
        )
        assertEquals(listOf("nope"), result.missingAliases)
        assertEquals(listOf("sk-abcdef", "p@ssw0rd"), result.resolvedValues)

        val empty = repository.resolvePlaceholders(context, "")
        assertEquals("", empty.resolvedText)
        assertTrue(empty.missingAliases.isEmpty())
        assertTrue(empty.resolvedValues.isEmpty())
    }

    @Test
    fun redactTextMasksStoredSecretsLongestFirst() {
        repository.putSecret(context, "short", "abcd")
        repository.putSecret(context, "long", "abcd-efgh-1234")

        assertEquals(
            "log: *** / *** / unrelated",
            repository.redactText(context, "log: abcd-efgh-1234 / abcd / unrelated"),
        )
    }

    @Test
    fun redactValuesIgnoresBlankAndTooShortSecrets() {
        assertEquals("abc abc1234", repository.redactValues("abc abc1234", listOf("abc", "  ", "")))
        assertEquals(
            "token=***",
            repository.redactValues("token=abcd1234", listOf("abcd1234", "abcd1234")),
        )
    }

    @Test
    fun defaultCipherStillRoundTripsWithoutAndroidKeyStore() {
        val defaultRepository = SecretVaultRepository()
        defaultRepository.putSecret(context, "fallback", "fallback-secret-value")

        assertEquals("fallback-secret-value", defaultRepository.getSecret(context, "fallback"))
        assertFalse(
            prefs().getString("secret_fallback", null)!!.contains("fallback-secret-value"),
        )
    }

    private fun prefs(): SharedPreferences =
        context.getSharedPreferences(SecretVaultRepository.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun writeIndex(vararg entries: SecretVaultEntry) {
        prefs().edit()
            .putString(SecretVaultRepository.INDEX_KEY, testJson.encodeToString(entries.toList()))
            .commit()
    }

    /** 纯 JVM 可逆实现：模拟密文，同时记录被加密的明文用于断言。 */
    private class RecordingCipher : SecretVaultCipher {
        val encryptedPlaintexts = mutableListOf<String>()

        override fun encrypt(plain: String): String {
            encryptedPlaintexts += plain
            return PREFIX + java.util.Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
        }

        override fun decrypt(encoded: String): String? {
            if (!encoded.startsWith(PREFIX)) return null
            return runCatching {
                String(
                    java.util.Base64.getDecoder().decode(encoded.removePrefix(PREFIX)),
                    Charsets.UTF_8,
                )
            }.getOrNull()
        }

        private companion object {
            const val PREFIX = "v1:"
        }
    }

    private companion object {
        val testJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

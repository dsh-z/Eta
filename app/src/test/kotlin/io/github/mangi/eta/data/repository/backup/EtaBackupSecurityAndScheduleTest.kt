package io.github.mangi.eta.data.repository.backup

import io.github.mangi.eta.data.db.ProviderEntity
import io.github.mangi.eta.data.model.ProviderAuthModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 备份脱敏开关与 WebDAV 自动备份调度的纯 JVM 回归测试。 */
class EtaBackupSecurityAndScheduleTest {

    @Test
    fun sanitizeProviderForBackupStripsApiKeyByDefault() {
        val original = provider(ProviderAuthModes.API_KEY)
        val sanitized = sanitizeProviderForBackup(original, includeApiKeys = false)
        assertEquals("", sanitized.apiKey)
        // 自定义请求头里同样可能携带 Authorization / x-api-key，默认导出必须一并清空。
        assertEquals("", sanitized.customHeadersJson)
        assertEquals(HEADER_JSON, original.customHeadersJson)
        assertEquals(original.id, sanitized.id)
        assertEquals(original.authMode, sanitized.authMode)
        assertEquals(API_KEY_SECRET, original.apiKey)
    }

    @Test
    fun sanitizeProviderForBackupKeepsApiKeyOnlyWhenRequested() {
        val original = provider(ProviderAuthModes.API_KEY)
        val sanitized = sanitizeProviderForBackup(original, includeApiKeys = true)
        assertSame(original, sanitized)
        assertEquals(API_KEY_SECRET, sanitized.apiKey)
        assertEquals(HEADER_JSON, sanitized.customHeadersJson)
    }

    @Test
    fun sanitizeProviderForBackupAlwaysStripsOAuthSecrets() {
        assertTrue(ProviderAuthModes.isOAuth(ProviderAuthModes.OPENAI_CHATGPT))
        val oauth = provider(ProviderAuthModes.OPENAI_CHATGPT)
        val sanitized = sanitizeProviderForBackup(oauth, includeApiKeys = true)
        assertEquals("", sanitized.apiKey)
        assertEquals("", sanitized.customHeadersJson)
        assertEquals(ProviderAuthModes.OPENAI_CHATGPT, sanitized.authMode)
        val redacted = sanitizeProviderForBackup(oauth, includeApiKeys = false)
        assertEquals("", redacted.apiKey)
        assertEquals("", redacted.customHeadersJson)
    }

    @Test
    fun backupHeaderAndSummaryDefaultToRedacted() {
        assertFalse(EtaBackupDocument(exportedAt = 0L).includesApiKeys)
        assertFalse(EtaBackupSummary(1, 1, 1, 1, 0).includesApiKeys)
        assertTrue(EtaBackupDocument(exportedAt = 0L, includesApiKeys = true).includesApiKeys)
        assertTrue(EtaBackupSummary(1, 1, 1, 1, 0, includesApiKeys = true).includesApiKeys)
    }

    @Test
    fun computeNextAutoBackupReturnsNullWhenDisabledOrUnconfigured() {
        assertNull(computeNextAutoBackupEpochMs(WebDavBackupConfig(), 1_000L))
        assertNull(computeNextAutoBackupEpochMs(WebDavBackupConfig(serverUrl = SERVER), 1_000L))
        assertNull(
            computeNextAutoBackupEpochMs(
                WebDavBackupConfig(serverUrl = SERVER, autoBackupIntervalHours = 0, lastBackupEpochMs = 10L),
                1_000L,
            ),
        )
        assertNull(
            computeNextAutoBackupEpochMs(
                WebDavBackupConfig(serverUrl = SERVER, autoBackupIntervalHours = -3),
                1_000L,
            ),
        )
    }

    @Test
    fun computeNextAutoBackupSchedulesFirstBackupAfterOneMinute() {
        val config = WebDavBackupConfig(serverUrl = SERVER, autoBackupIntervalHours = 24, lastBackupEpochMs = 0L)
        assertEquals(1_060_000L, computeNextAutoBackupEpochMs(config, 1_000_000L))
    }

    @Test
    fun computeNextAutoBackupUsesIntervalFromLastBackup() {
        val lastBackup = 5_000_000L
        val daily = WebDavBackupConfig(serverUrl = SERVER, autoBackupIntervalHours = 24, lastBackupEpochMs = lastBackup)
        assertEquals(
            lastBackup + 24L * 3_600_000L,
            computeNextAutoBackupEpochMs(daily, lastBackup + 3_600_000L),
        )
        val weekly = WebDavBackupConfig(serverUrl = SERVER, autoBackupIntervalHours = 168, lastBackupEpochMs = lastBackup)
        assertEquals(
            lastBackup + 168L * 3_600_000L,
            computeNextAutoBackupEpochMs(weekly, lastBackup + 60L * 60L * 1000L),
        )
    }

    @Test
    fun computeNextAutoBackupReschedulesOverdueBackupAfterOneMinute() {
        val now = 90_000_000L
        val due = WebDavBackupConfig(serverUrl = SERVER, autoBackupIntervalHours = 24, lastBackupEpochMs = 1_000L)
        assertEquals(now + 60_000L, computeNextAutoBackupEpochMs(due, now))
        val exactlyDue = WebDavBackupConfig(
            serverUrl = SERVER,
            autoBackupIntervalHours = 24,
            lastBackupEpochMs = now - 24L * 3_600_000L,
        )
        assertEquals(now + 60_000L, computeNextAutoBackupEpochMs(exactlyDue, now))
    }

    private fun provider(authMode: String, apiKey: String = API_KEY_SECRET) = ProviderEntity(
        id = "provider-$authMode",
        type = "openai",
        name = "Provider",
        baseUrl = "https://api.openai.com/v1",
        apiKey = apiKey,
        isEnabled = true,
        isBuiltIn = false,
        sortOrder = 0,
        systemPrompt = null,
        customHeadersJson = HEADER_JSON,
        customBodyJson = "[]",
        createdAt = 0L,
        endpointMode = "chat_completions",
        hostedWebSearchEnabled = false,
        anthropicVersion = "",
        authMode = authMode,
    )

    private companion object {
        const val API_KEY_SECRET = "sk-secret-should-not-leak"
        const val HEADER_JSON = """[{"name":"Authorization","value":"Bearer sk-header-secret"}]"""
        const val SERVER = "https://dav.example.com/dav/"
    }
}

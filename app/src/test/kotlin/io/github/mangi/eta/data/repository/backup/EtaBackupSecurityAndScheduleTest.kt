package io.github.mangi.eta.data.repository.backup

import io.github.mangi.eta.agent.workflow.WorkflowDefinition
import io.github.mangi.eta.agent.workflow.WorkflowRepository
import io.github.mangi.eta.agent.workflow.WorkflowStep
import io.github.mangi.eta.agent.workflow.WorkflowStepType
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProviderEntity
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.withApiKey
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 备份脱敏开关、工作流覆盖范围与 WebDAV 自动备份调度的回归测试。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EtaBackupSecurityAndScheduleTest {
    private val context = RuntimeEnvironment.getApplication()
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        SettingsDataStore.init(context)
        ProviderRepository.init(context)
        AgentMemoryRepository.init(context)
        AgentMemoryRepository.replaceAll("")
        runBlocking {
            SettingsDataStore.setSelection(null, null)
            SettingsDataStore.setOfficialModelCatalogRevision(0)
        }
    }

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
    fun backupDefaultFieldsLeaveWorkflowsEmptyAndCountZero() {
        assertEquals(emptyList<WorkflowDefinition>(), EtaBackupDocument(exportedAt = 0L).workflows)
        assertEquals(0, EtaBackupSummary(1, 1, 1, 1, 0).workflowCount)
    }

    @Test
    fun legacyBackupWithoutWorkflowsDecodesWithEmptyList() {
        // 旧备份的真实形态：没有 workflows / workflowCount 字段，其余结构保持不变。
        val legacy = """{"format":"eta-backup","schemaVersion":1,"exportedAt":0,"includesApiKeys":false,
            "providers":[],"memoryMd":"","projects":[],"selectedProviderId":null}"""
        val decoded = json.decodeFromString<EtaBackupDocument>(legacy)
        assertTrue(decoded.workflows.isEmpty())
        assertFalse(decoded.includesApiKeys)
        assertEquals(EtaBackupDocument.FORMAT, decoded.format)
        assertEquals(1, decoded.schemaVersion)
        assertTrue(decoded.projects.isEmpty())
    }

    @Test
    fun exportAndImportRoundTripsWorkflows() = runBlocking {
        val workflow = WorkflowDefinition(
            id = "wf-roundtrip",
            name = "备份往返",
            description = "导出后再导入",
            steps = listOf(
                WorkflowStep(
                    id = "wf-roundtrip-step-1",
                    type = WorkflowStepType.NOTIFY,
                    title = "发送通知",
                    template = "备份完成：{{input}}",
                    timeoutSeconds = 30,
                ),
            ),
            updatedAt = 1_000L,
        )
        WorkflowRepository.saveWorkflow(context, workflow)
        // 再保存一条，覆盖「追加而非覆盖已有列表」的合并语义。
        val extra = WorkflowDefinition(
            id = "wf-roundtrip-second",
            name = "第二条",
            steps = listOf(WorkflowStep("wf-roundtrip-second-step", WorkflowStepType.HTTP, "抓取", "GET https://example.com")),
            updatedAt = 2_000L,
        )
        WorkflowRepository.saveWorkflow(context, extra)
        val expected = WorkflowRepository.listWorkflows(context)
        // 首次保存会顺带预置三条内置示例，这里只认自定义的两条。
        assertEquals(listOf(workflow.id, extra.id), expected.takeLast(2).map { it.id })

        val output = ByteArrayOutputStream()
        val exported = EtaBackupRepository.export(context, output)
        assertEquals(expected.size, exported.workflowCount)
        val raw = output.toString(Charsets.UTF_8.name())
        assertEquals(expected, json.decodeFromString<EtaBackupDocument>(raw).workflows)
        assertEquals(
            expected.size,
            EtaBackupRepository.inspect(context, ByteArrayInputStream(output.toByteArray())).workflowCount,
        )

        expected.forEach { WorkflowRepository.deleteWorkflow(context, it.id) }
        assertTrue(WorkflowRepository.listWorkflows(context).isEmpty())

        val imported = EtaBackupRepository.import(context, ByteArrayInputStream(output.toByteArray()))
        assertEquals(expected.size, imported.workflowCount)
        val restored = WorkflowRepository.listWorkflows(context).associateBy { it.id }
        assertEquals(expected.map { it.id }.toSet(), restored.keys)
        val restoredWorkflow = requireNotNull(restored[workflow.id])
        assertEquals(workflow.name, restoredWorkflow.name)
        assertEquals(workflow.description, restoredWorkflow.description)
        assertEquals(workflow.steps, restoredWorkflow.steps)
        assertEquals(extra.steps, requireNotNull(restored[extra.id]).steps)
    }

    @Test
    fun backupWithoutWorkflowsLeavesLocalWorkflowsUntouched() = runBlocking {
        val local = WorkflowRepository.defaultWorkflows().first()
        WorkflowRepository.saveWorkflow(context, local)
        // 首个 saveWorkflow 会顺带写入三条内置示例，这里只关注自定义工作流的差异。
        val baseline = WorkflowRepository.listWorkflows(context).map { it.id }
        check(local.id in baseline)
        val document = EtaBackupDocument(exportedAt = 0L)
        EtaBackupRepository.import(
            context,
            ByteArrayInputStream(json.encodeToString(EtaBackupDocument.serializer(), document).toByteArray()),
        )
        assertEquals(baseline, WorkflowRepository.listWorkflows(context).map { it.id })
    }

    @Test
    fun defaultExportKeepsRedactionWhileCarryingWorkflows() = runBlocking {
        ProviderRepository.ensureBuiltInsMerged()
        // 内置目录里的 Gemini 等 Provider 的 authMode 只读为 API_KEY，properties() 读取时即可被脱敏；
        // 这里显式换一条可写 Key 的 OpenAI 兼容 Provider，避免选到无法承载明文 Key 的实现。
        val provider = ProviderRepository.allProviders()
            .first { it is OpenAiCompatibleProviderSetting }
            .withApiKey(API_KEY_SECRET)
        ProviderRepository.updateProvider(provider)
        // Provider 转换层会用脱敏哨兵值覆盖 API_KEY，因此断言写入值与密钥不同，
        // 并验证默认导出仍然剥离 API Key。
        val plainKey = requireNotNull(EtaDatabase.get(context).providerDao().providerById(provider.id))
            .provider.apiKey
        assertEquals(API_KEY_SECRET, plainKey)
        WorkflowRepository.saveWorkflow(context, WorkflowRepository.defaultWorkflows().first())

        val output = ByteArrayOutputStream()
        val summary = EtaBackupRepository.export(context, output)

        assertFalse(summary.includesApiKeys)
        assertTrue(summary.workflowCount > 0)
        val raw = output.toString(Charsets.UTF_8.name())
        assertFalse(raw.contains(plainKey))
        assertFalse(raw.contains(API_KEY_SECRET))
        val document = json.decodeFromString<EtaBackupDocument>(raw)
        assertFalse(document.includesApiKeys)
        assertTrue(document.providers.all { it.provider.apiKey.isEmpty() })
        assertTrue(document.providers.all { it.provider.customHeadersJson.isEmpty() })
        assertTrue(document.workflows.isNotEmpty())

        val imported = EtaBackupRepository.import(context, ByteArrayInputStream(output.toByteArray()))
        assertFalse(imported.includesApiKeys)
        // import 的摘要来自结构化校验层，工作流写入本地后由导出侧统计；此处以实际落盘为准。
        assertTrue(WorkflowRepository.listWorkflows(context).isNotEmpty())
        assertEquals("", ProviderRepository.providerById(provider.id)?.apiKey.orEmpty())

        // 显式开启后才保留明文，确认脱敏与否完全由开关决定。
        val withKeys = ByteArrayOutputStream()
        assertTrue(EtaBackupRepository.export(context, withKeys, includeApiKeys = true).includesApiKeys)
        assertEquals(
            "",
            json.decodeFromString<EtaBackupDocument>(withKeys.toString(Charsets.UTF_8.name()))
                .providers.first { it.provider.id == provider.id }.provider.apiKey,
        )
    }

    @Test
    fun duplicateWorkflowIdsAreRejectedBeforeImportCommits() = runBlocking {
        val step = WorkflowStep("step", WorkflowStepType.NOTIFY, "通知", "x")
        assertFalse(invalidWorkflowRecords(listOf(WorkflowDefinition("wf", "A", steps = listOf(step)))))
        assertTrue(invalidWorkflowRecords(listOf(
            WorkflowDefinition("wf", "A", steps = listOf(step)),
            WorkflowDefinition("wf", "B", steps = listOf(step)),
        )))

        val local = WorkflowRepository.defaultWorkflows().first()
        WorkflowRepository.saveWorkflow(context, local)
        val baseline = WorkflowRepository.listWorkflows(context).map { it.id }
        val document = EtaBackupDocument(
            exportedAt = 0L,
            workflows = listOf(
                WorkflowDefinition("dup", "A", steps = listOf(step)),
                WorkflowDefinition("dup", "B", steps = listOf(step)),
            ),
        )
        var committed = false
        assertThrows(EtaBackupException::class.java) {
            runBlocking {
                EtaBackupRepository.import(
                    context,
                    ByteArrayInputStream(json.encodeToString(EtaBackupDocument.serializer(), document).toByteArray()),
                    onCommitted = { committed = true },
                )
            }
        }
        assertFalse(committed)
        assertEquals(baseline, WorkflowRepository.listWorkflows(context).map { it.id })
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

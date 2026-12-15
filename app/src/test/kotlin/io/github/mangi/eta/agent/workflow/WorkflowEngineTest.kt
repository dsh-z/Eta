package io.github.mangi.eta.agent.workflow

import android.content.Context
import io.github.mangi.eta.agent.scheduler.parseWorkflowTrigger
import io.github.mangi.eta.data.repository.SecretVaultRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkflowEngineTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        secretPrefs().edit().clear().commit()
        WorkflowRepository.clearRunHistory(context)
    }

    @After
    fun tearDown() {
        secretPrefs().edit().clear().commit()
        WorkflowRepository.clearRunHistory(context)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun prevReplacesWithPreviousStepOutput() {
        val rendered = renderWorkflowTemplate(
            template = "摘要：\n{{prev}}",
            prevOutput = "磁盘剩余 12GB",
            stepOutputs = listOf("磁盘剩余 12GB"),
        )

        assertEquals("摘要：\n磁盘剩余 12GB", rendered)
    }

    @Test
    fun prevIsEmptyOnFirstStep() {
        val rendered = renderWorkflowTemplate(
            template = "[{{prev}}]",
            prevOutput = "",
            stepOutputs = emptyList(),
        )

        assertEquals("[]", rendered)
    }

    @Test
    fun stepIndexPlaceholdersResolveFromEarlierOutputs() {
        val rendered = renderWorkflowTemplate(
            template = "第一步：{{step1}}\n第二步：{{step2}}\n上一步：{{prev}}",
            prevOutput = "第二步输出",
            stepOutputs = listOf("第一步输出", "第二步输出"),
        )

        assertEquals("第一步：第一步输出\n第二步：第二步输出\n上一步：第二步输出", rendered)
    }

    @Test
    fun chainedTemplateKeepsPassingAccumulatedOutputs() {
        val step1 = renderWorkflowTemplate("原始：{{prev}}", "", emptyList())
        val step2 = renderWorkflowTemplate("加工：{{prev}} / {{step1}}", step1, listOf(step1))
        val step3 = renderWorkflowTemplate("汇总：{{step2}} + {{prev}}", step2, listOf(step1, step2))

        assertEquals("原始：", step1)
        assertEquals("加工：原始： / 原始：", step2)
        assertEquals("汇总：加工：原始： / 原始： + 加工：原始： / 原始：", step3)
    }

    @Test
    fun samePlaceholderCanBeUsedMultipleTimes() {
        val rendered = renderWorkflowTemplate(
            template = "{{prev}}|{{prev}}|{{step1}}|{{step1}}",
            prevOutput = "A",
            stepOutputs = listOf("A"),
        )

        assertEquals("A|A|A|A", rendered)
    }

    @Test
    fun outOfRangeAndUnknownPlaceholdersStayLiteral() {
        val rendered = renderWorkflowTemplate(
            template = "越界：{{step3}} 零：{{step0}} 未知：{{name}} 空：{{}} 正常：{{step1}}",
            prevOutput = "上一步",
            stepOutputs = listOf("第一步"),
        )

        assertEquals("越界：{{step3}} 零：{{step0}} 未知：{{name}} 空：{{}} 正常：第一步", rendered)
    }

    @Test
    fun placeholderToleratesWhitespaceAndCase() {
        val rendered = renderWorkflowTemplate(
            template = "{{ prev }} {{STEP1}} {{ Step2 }}",
            prevOutput = "P",
            stepOutputs = listOf("一", "二"),
        )

        assertEquals("P 一 二", rendered)
    }

    @Test
    fun inputPlaceholderReplacesWithUserInput() {
        val rendered = renderWorkflowTemplate(
            template = "请分析：{{input}}",
            prevOutput = "",
            stepOutputs = emptyList(),
            userInput = "本机磁盘占用",
        )

        assertEquals("请分析：本机磁盘占用", rendered)
    }

    @Test
    fun inputPlaceholderToleratesWhitespaceAndCase() {
        val rendered = renderWorkflowTemplate(
            template = "{{ INPUT }}|{{input}}",
            prevOutput = "",
            stepOutputs = emptyList(),
            userInput = "X",
        )

        assertEquals("X|X", rendered)
    }

    @Test
    fun inputPlaceholderDefaultsToEmptyWhenNotProvided() {
        val rendered = renderWorkflowTemplate(
            template = "前缀{{input}}后缀/{{prev}}",
            prevOutput = "上一步",
            stepOutputs = listOf("上一步"),
        )

        assertEquals("前缀后缀/上一步", rendered)
    }

    @Test
    fun userInputIsNotReExpandedAsPlaceholders() {
        // 入参文本里带 {{prev}} 也必须原样保留：prev / stepN / input 只走同一次替换。
        val rendered = renderWorkflowTemplate(
            template = "{{input}}|{{prev}}|{{step1}}",
            prevOutput = "P",
            stepOutputs = listOf("一"),
            userInput = "{{prev}}",
        )

        assertEquals("{{prev}}|P|一", rendered)
    }

    @Test
    fun workflowRequiresInputDetectsPlaceholderInAnyStep() {
        val workflow = WorkflowDefinition(
            id = "wf-input",
            name = "带参数流程",
            steps = listOf(
                WorkflowStep(
                    id = "s1",
                    type = WorkflowStepType.SHELL,
                    title = "列目录",
                    template = "ls /sdcard",
                ),
                WorkflowStep(
                    id = "s2",
                    type = WorkflowStepType.MODEL_PROMPT,
                    title = "分析",
                    template = "分析：{{ INPUT }}",
                ),
            ),
        )

        assertTrue(workflowRequiresInput(workflow))
    }

    @Test
    fun workflowRequiresInputIsFalseWithoutPlaceholder() {
        val plain = WorkflowDefinition(
            id = "wf-no-input",
            name = "无需参数",
            steps = listOf(
                WorkflowStep(
                    id = "s1",
                    type = WorkflowStepType.NOTIFY,
                    title = "通知",
                    template = "结果：{{prev}}",
                ),
            ),
        )
        val empty = WorkflowDefinition(id = "wf-empty", name = "空流程", steps = emptyList())

        assertFalse(workflowRequiresInput(plain))
        assertFalse(workflowRequiresInput(empty))
        // 三个内置示例刻意不含 {{input}}，保证首次运行无需入参对话框。
        assertTrue(WorkflowRepository.defaultWorkflows().none { workflowRequiresInput(it) })
    }

    @Test
    fun workflowDefinitionJsonRoundTripKeepsStepsAndDefaults() {
        val original = WorkflowDefinition(
            id = "wf-round-trip",
            name = "往返测试",
            description = "序列化不应丢字段",
            steps = listOf(
                WorkflowStep(
                    id = "s1",
                    type = WorkflowStepType.MODEL_PROMPT,
                    title = "总结",
                    template = "总结：{{prev}}",
                ),
                WorkflowStep(
                    id = "s2",
                    type = WorkflowStepType.NOTIFY,
                    title = "通知",
                    template = "{{step1}}",
                    timeoutSeconds = 15,
                ),
            ),
            updatedAt = 1_700_000_000_000L,
        )

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<WorkflowDefinition>(encoded)

        assertEquals(original, decoded)
        assertEquals(60, decoded.steps.first().timeoutSeconds)
        assertEquals(15, decoded.steps.last().timeoutSeconds)
        assertTrue(encoded.contains("\"MODEL_PROMPT\""))
        assertTrue(encoded.contains("\"NOTIFY\""))
    }

    @Test
    fun workflowDefinitionDecodesWithMissingOptionalFields() {
        val raw = """
            {
              "id": "wf-minimal",
              "name": "最小定义",
              "steps": [
                {
                  "id": "s1",
                  "type": "DELAY",
                  "title": "等一会",
                  "template": "5"
                }
              ]
            }
        """.trimIndent()

        val decoded = json.decodeFromString<WorkflowDefinition>(raw)

        assertEquals("", decoded.description)
        assertEquals(60, decoded.steps.single().timeoutSeconds)
        assertEquals(WorkflowStepType.DELAY, decoded.steps.single().type)
    }

    // ---------- 执行历史持久化 ----------

    @Test
    fun runHistoryRecordSurvivesJsonRoundTrip() {
        val original = WorkflowRunHistoryRecord(
            id = "hist-1",
            workflowId = "wf-daily-brief",
            workflowName = "每日信息简报",
            executedAtMs = 1_700_000_000_000L,
            success = false,
            finalOutput = "最终输出",
            errorMessage = "第 1 步失败：超时",
            stepResults = listOf(
                WorkflowStepRunResult(
                    stepId = "s1",
                    title = "抓取",
                    type = WorkflowStepType.HTTP,
                    success = false,
                    output = "第 1 步失败：超时",
                    elapsedMs = 120L,
                ),
                WorkflowStepRunResult(
                    stepId = "s2",
                    title = "推送",
                    type = WorkflowStepType.NOTIFY,
                    success = true,
                    output = "已通知",
                    elapsedMs = 30L,
                ),
            ),
        )

        val decoded = json.decodeFromString<WorkflowRunHistoryRecord>(
            json.encodeToString(original),
        )

        assertEquals(original, decoded)
        assertEquals(2, decoded.stepResults.size)
        assertEquals(WorkflowStepType.HTTP, decoded.stepResults.first().type)
        assertEquals("第 1 步失败：超时", decoded.errorMessage)
    }

    @Test
    fun appendRunHistoryKeepsNewestFirstAndRespectsLimit() {
        listOf(
            historyRecord(id = "h-old", executedAtMs = 100L, success = true),
            historyRecord(id = "h-new", executedAtMs = 300L, success = false),
            historyRecord(id = "h-mid", executedAtMs = 200L, success = true),
        ).forEach { WorkflowRepository.appendRunHistory(context, it) }

        val all = WorkflowRepository.listRunHistory(context)
        val limited = WorkflowRepository.listRunHistory(context, limit = 2)

        assertEquals(listOf("h-new", "h-mid", "h-old"), all.map { it.id })
        assertEquals(listOf("h-new", "h-mid"), limited.map { it.id })
        assertFalse(all.first().success)
    }

    @Test
    fun appendRunHistoryTrimsOldestBeyondDefaultCapOfThirty() {
        repeat(35) { index ->
            WorkflowRepository.appendRunHistory(
                context,
                historyRecord(id = "h-${index + 1}", executedAtMs = (index + 1).toLong()),
            )
        }

        val stored = WorkflowRepository.listRunHistory(context, limit = 100)

        assertEquals(30, stored.size)
        assertEquals("h-35", stored.first().id)
        assertEquals("h-6", stored.last().id)
        assertFalse(stored.any { it.id == "h-5" })
    }

    @Test
    fun clearRunHistoryRemovesHistoryWithoutTouchingWorkflows() {
        val workflow = WorkflowDefinition(
            id = "wf-keep",
            name = "保留的工作流",
            steps = listOf(
                step(id = "s1", type = WorkflowStepType.NOTIFY, template = "完成"),
            ),
        )
        WorkflowRepository.saveWorkflow(context, workflow)
        WorkflowRepository.appendRunHistory(
            context,
            historyRecord(id = "h-clear", executedAtMs = 10L),
        )
        assertEquals(1, WorkflowRepository.listRunHistory(context).size)

        WorkflowRepository.clearRunHistory(context)

        assertTrue(WorkflowRepository.listRunHistory(context).isEmpty())
        assertEquals(workflow.id, WorkflowRepository.getWorkflow(context, workflow.id)?.id)
        WorkflowRepository.deleteWorkflow(context, workflow.id)
    }

    // ---------- 模板预设 ----------

    @Test
    fun templatePresetsCoverCommonScenariosAndPassValidation() {
        val presets = workflowTemplatePresets()

        // 需求要求的三个常用场景：每日摘要、HTTP 巡检 + 通知、定时命令执行。
        assertEquals(3, presets.size)
        assertTrue(presets.any { it.name.contains("摘要") })
        assertTrue(presets.any { it.name.contains("HTTP") && it.name.contains("通知") })
        assertTrue(presets.any { it.name.contains("命令") })
        presets.forEach { preset ->
            assertTrue("预设名称不能为空：$preset", preset.name.isNotBlank())
            assertTrue("预设至少要有一步：$preset", preset.steps.isNotEmpty())
            // 预设本身必须能直接保存，否则「一键填入」会立刻被校验拦住。
            assertEquals(
                "预设「${preset.name}」不应有校验问题",
                emptyList<String>(),
                validateWorkflow(preset.toWorkflowDefinition("wf-test")),
            )
        }
    }

    @Test
    fun presetInstantiationKeepsNameAndRegeneratesStepIds() {
        val preset = workflowTemplatePresets().first()

        val workflow = preset.toWorkflowDefinition("wf-custom", updatedAt = 42L)

        assertEquals("wf-custom", workflow.id)
        assertEquals(preset.name, workflow.name)
        assertEquals(preset.description, workflow.description)
        assertEquals(42L, workflow.updatedAt)
        assertEquals(preset.steps.size, workflow.steps.size)
        assertEquals(
            (1..preset.steps.size).map { "wf-custom-step-$it" },
            workflow.steps.map { it.id },
        )
        // 步骤内容（类型 / 模板 / 超时）原样保留，只换 id。
        assertEquals(preset.steps.map { it.template }, workflow.steps.map { it.template })
        assertEquals(preset.steps.map { it.type }, workflow.steps.map { it.type })
        assertEquals(
            preset.steps.map { it.timeoutSeconds },
            workflow.steps.map { it.timeoutSeconds },
        )
    }

    // ---------- 表单校验 ----------

    @Test
    fun workflowNameValidationRejectsBlankNames() {
        assertNotNull(workflowNameError(""))
        assertNotNull(workflowNameError("   "))
        assertNull(workflowNameError("每日摘要"))
    }

    @Test
    fun stepTemplateValidationRejectsBlankTemplate() {
        val blank = step(id = "s1", type = WorkflowStepType.SHELL, template = "")
        val whitespace = step(id = "s2", type = WorkflowStepType.HTTP, template = "  \n ")
        val filled = step(id = "s3", type = WorkflowStepType.MODEL_PROMPT, template = "总结 {{prev}}")

        assertNotNull(workflowStepTemplateError(blank))
        assertNotNull(workflowStepTemplateError(whitespace))
        assertNull(workflowStepTemplateError(filled))
    }

    @Test
    fun timeoutValidationAcceptsOnlyPositiveReasonableSeconds() {
        assertNull(workflowTimeoutSecondsError(WORKFLOW_TIMEOUT_MIN_SECONDS))
        assertNull(workflowTimeoutSecondsError(60))
        assertNull(workflowTimeoutSecondsError(WORKFLOW_TIMEOUT_MAX_SECONDS))
        assertNotNull(workflowTimeoutSecondsError(0))
        assertNotNull(workflowTimeoutSecondsError(-1))
        assertNotNull(workflowTimeoutSecondsError(WORKFLOW_TIMEOUT_MAX_SECONDS + 1))
    }

    @Test
    fun timeoutValidationHandlesRawTextInput() {
        assertNull(workflowTimeoutSecondsError(" 30 "))
        assertNotNull(workflowTimeoutSecondsError(""))
        assertNotNull(workflowTimeoutSecondsError("abc"))
        assertNotNull(workflowTimeoutSecondsError("0"))
        assertNotNull(workflowTimeoutSecondsError("601"))
    }

    @Test
    fun validateWorkflowReportsEveryProblemWithStepNumber() {
        val workflow = WorkflowDefinition(
            id = "wf-invalid",
            name = "  ",
            steps = listOf(
                step(id = "s1", type = WorkflowStepType.MODEL_PROMPT, template = ""),
                step(id = "s2", type = WorkflowStepType.SHELL, template = "ls", timeoutSeconds = 0),
            ),
        )

        val issues = validateWorkflow(workflow)

        assertEquals(3, issues.size)
        assertTrue(issues.any { it.contains("工作流名称") })
        assertTrue(issues.any { it.startsWith("第 1 步") && it.contains("模板") })
        assertTrue(issues.any { it.startsWith("第 2 步") && it.contains("超时") })
    }

    @Test
    fun validateWorkflowRejectsEmptyStepList() {
        val issues = validateWorkflow(
            WorkflowDefinition(id = "wf-empty", name = "空流程", steps = emptyList()),
        )

        assertEquals(1, issues.size)
        assertTrue(issues.single().contains("至少添加一个步骤"))
    }

    @Test
    fun validWorkflowProducesNoValidationIssues() {
        val workflow = WorkflowDefinition(
            id = "wf-ok",
            name = "正常流程",
            steps = listOf(
                step(id = "s1", type = WorkflowStepType.MODEL_PROMPT, template = "总结 {{prev}}"),
                step(id = "s2", type = WorkflowStepType.NOTIFY, template = "推送 {{step1}}"),
            ),
        )

        assertEquals(emptyList<String>(), validateWorkflow(workflow))
    }

    // ---------- 错误信息友好化 ----------

    @Test
    fun sanitizeStripsExceptionClassNamesAndStackFrames() {
        // 首行是栈帧、随后才是异常信息：验证栈帧会被跳过，而不是当成错误原因展示。
        val raw = listOf(
            "at io.github.mangi.eta.agent.workflow.WorkflowRunner.runInternal(WorkflowRunner.kt:194)",
            "java.lang.IllegalStateException: 磁盘空间不足",
            "\tat io.github.mangi.eta.ui.screens.workflow.WorkflowsScreen.startRun(WorkflowsScreen.kt:158)",
        ).joinToString("\n")

        val cleaned = sanitizeWorkflowErrorMessage(raw)

        assertEquals("磁盘空间不足", cleaned)
        assertNotNull(cleaned)
        assertFalse(cleaned.orEmpty().contains("java.lang"))
        assertFalse(cleaned.orEmpty().contains("at io.github"))
    }

    @Test
    fun sanitizeStripsSimpleExceptionPrefix() {
        assertEquals("连接被重置", sanitizeWorkflowErrorMessage("IllegalStateException: 连接被重置"))
        assertEquals("超时", sanitizeWorkflowErrorMessage("TimeoutException: 超时"))
    }

    @Test
    fun sanitizeReturnsNullForBlankOrClassOnlyText() {
        assertNull(sanitizeWorkflowErrorMessage(null))
        assertNull(sanitizeWorkflowErrorMessage("   "))
        assertNull(sanitizeWorkflowErrorMessage("java.lang.IllegalStateException"))
    }

    @Test
    fun sanitizeKeepsPlainChineseMessageUntouched() {
        assertEquals("缺少秘钥别名：api_token", sanitizeWorkflowErrorMessage("缺少秘钥别名：api_token"))
    }

    @Test
    fun friendlyMessageMapsNetworkFailuresToActionableChineseHints() {
        val timeout = friendlyWorkflowErrorMessage(SocketTimeoutException("timeout"))
        val unknownHost = friendlyWorkflowErrorMessage(UnknownHostException("api.example.com"))
        val io = friendlyWorkflowErrorMessage(IOException("unexpected end of stream"))

        assertTrue(timeout.contains("超时"))
        assertTrue(timeout.contains("网络"))
        assertTrue(unknownHost.contains("无法解析服务器地址"))
        assertTrue(io.contains("网络读写失败"))
        // 提示里不得出现裸类名。
        listOf(timeout, unknownHost, io).forEach { message ->
            assertFalse(message.contains("Exception"))
            assertFalse(message.contains("java."))
        }
    }

    @Test
    fun friendlyMessageKeepsOriginalReasonAndFallsBackWhenEmpty() {
        val withReason = friendlyWorkflowErrorMessage(IllegalStateException("模型返回了空内容"))
        val withoutReason = friendlyWorkflowErrorMessage(
            failure = RuntimeException(),
            fallback = "工作流启动失败，请检查步骤配置后重试",
        )

        assertTrue(withReason.contains("模型返回了空内容"))
        assertEquals("工作流启动失败，请检查步骤配置后重试", withoutReason)
    }

    // ---------- 持久化容错 ----------

    @Test
    fun repositoryDecodeSkipsBrokenEntriesInsteadOfDroppingEverything() {
        val raw = """
            [
              {
                "id": "wf-good",
                "name": "正常流程",
                "steps": [
                  { "id": "s1", "type": "NOTIFY", "title": "通知", "template": "{{prev}}" }
                ]
              },
              { "name": "缺少 id 的脏数据", "steps": [] },
              { "id": "wf-broken", "name": "类型错误", "steps": "not-an-array" }
            ]
        """.trimIndent()

        val decoded = WorkflowRepository.decode(raw)

        // 单条损坏只丢弃该条：其余条目照常可用，不会因一条脏数据让整份列表消失。
        assertEquals(listOf("wf-good"), decoded.map { it.id })
    }

    @Test
    fun repositoryDecodeHandlesEmptyAndNonArrayPayloads() {
        assertEquals(emptyList<WorkflowDefinition>(), WorkflowRepository.decode(null))
        assertEquals(emptyList<WorkflowDefinition>(), WorkflowRepository.decode(""))
        assertEquals(emptyList<WorkflowDefinition>(), WorkflowRepository.decode("{}"))
        assertEquals(emptyList<WorkflowDefinition>(), WorkflowRepository.decode("not-json"))
        assertEquals(emptyList<WorkflowDefinition>(), WorkflowRepository.decode("[]"))
    }

    // ---------- 单步失败重试 / 失败继续 ----------

    @Test
    fun stepRetriesUntilSuccessWithinConfiguredLimit() = runBlocking {
        var attempts = 0
        val dispatcher = WorkflowStepDispatcher { _, _, _, _, _ ->
            attempts += 1
            if (attempts < 3) {
                WorkflowStepOutcome(success = false, output = "第 $attempts 次失败")
            } else {
                WorkflowStepOutcome(success = true, output = "第 3 次成功")
            }
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step("flaky", WorkflowStepType.SHELL, "echo hi", maxRetries = 2),
            ),
            dispatcher = dispatcher,
        )

        assertEquals(3, attempts)
        assertTrue(result.success)
        assertEquals("第 3 次成功", result.finalOutput)
        assertNull(result.errorMessage)
        assertEquals(listOf(true), result.stepResults.map { it.success })
    }

    @Test
    fun retriesAreCappedAtThreeRegardlessOfConfiguredValue() = runBlocking {
        var attempts = 0
        val dispatcher = WorkflowStepDispatcher { _, _, _, _, _ ->
            attempts += 1
            WorkflowStepOutcome(success = false, output = "始终失败")
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step("never", WorkflowStepType.MODEL_PROMPT, "hi", maxRetries = 99),
            ),
            dispatcher = dispatcher,
        )

        // 首次 + 最多 3 次重试 = 4 次尝试，超出上限的配置被夹紧。
        assertEquals(WORKFLOW_MAX_RETRIES + 1, attempts)
        assertFalse(result.success)
        assertTrue(result.errorMessage.orEmpty().contains("始终失败"))
    }

    @Test
    fun failureWithoutContinueOnFailureStopsFollowingSteps() = runBlocking {
        val dispatched = mutableListOf<String>()
        val dispatcher = WorkflowStepDispatcher { _, _, step, _, _ ->
            dispatched += step.id
            WorkflowStepOutcome(success = false, output = "断开")
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step("boom", WorkflowStepType.HTTP, "GET https://example.test", maxRetries = 1),
                step("after", WorkflowStepType.NOTIFY, "通知"),
            ),
            dispatcher = dispatcher,
        )

        assertEquals(listOf("boom", "boom"), dispatched)
        assertFalse(result.success)
        assertEquals(1, result.stepResults.size)
        assertTrue(result.errorMessage.orEmpty().startsWith("第 1 步"))
    }

    @Test
    fun continueOnFailureRecordsReasonAndKeepsRunningFollowingSteps() = runBlocking {
        var secondRendered = ""
        val dispatched = mutableListOf<String>()
        val dispatcher = WorkflowStepDispatcher { _, _, step, rendered, _ ->
            dispatched += step.id
            when (step.id) {
                "boom" -> WorkflowStepOutcome(success = false, output = "模拟失败原因")
                else -> {
                    secondRendered = rendered
                    WorkflowStepOutcome(success = true, output = rendered)
                }
            }
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step(
                    id = "boom",
                    type = WorkflowStepType.SHELL,
                    template = "false",
                    maxRetries = 1,
                    continueOnFailure = true,
                ),
                step("after", WorkflowStepType.MODEL_PROMPT, "上一步：{{prev}} / 第一步：{{step1}}"),
            ),
            dispatcher = dispatcher,
        )

        // 失败步骤重试 1 次后跳过，后续步骤照常执行。
        assertEquals(listOf("boom", "boom", "after"), dispatched)
        assertEquals(2, result.stepResults.size)
        assertFalse(result.stepResults[0].success)
        assertTrue(result.stepResults[1].success)
        // 失败输出同样进入 stepOutputs，{{prev}} / {{stepN}} 的 1 起索引与 stepResults 保持对齐。
        assertEquals("上一步：模拟失败原因 / 第一步：模拟失败原因", secondRendered)
        assertFalse(result.success)
        assertNotNull(result.errorMessage)
        assertTrue(result.errorMessage.orEmpty().contains("第 1 步"))
        assertTrue(result.errorMessage.orEmpty().contains("模拟失败原因"))
    }

    @Test
    fun continueOnFailureStillReportsSuccessWhenNoStepFails() = runBlocking {
        val dispatcher = WorkflowStepDispatcher { _, _, _, rendered, _ ->
            WorkflowStepOutcome(success = true, output = rendered)
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step("first", WorkflowStepType.MODEL_PROMPT, "第一步", continueOnFailure = true),
                step("second", WorkflowStepType.NOTIFY, "{{prev}}"),
            ),
            dispatcher = dispatcher,
        )

        assertTrue(result.success)
        assertNull(result.errorMessage)
    }

    @Test
    fun retryWaitCanBeCancelled() = runBlocking {
        var attempts = 0
        val dispatcher = WorkflowStepDispatcher { _, _, _, _, _ ->
            attempts += 1
            WorkflowStepOutcome(success = false, output = "失败")
        }

        // 3 次重试至少需要 1.5 秒；100ms 超时必须能打断挂起的重试等待并让整条运行被取消。
        val result = withTimeoutOrNull(100) {
            WorkflowRunner.runWithDispatcher(
                context = context,
                workflow = workflowOf(
                    step("always-fails", WorkflowStepType.MODEL_PROMPT, "hi", maxRetries = 3),
                ),
                dispatcher = dispatcher,
            )
        }

        assertNull(result)
        assertTrue("取消后不应继续尝试，实际 $attempts 次", attempts < WORKFLOW_MAX_RETRIES + 1)
    }

    @Test
    fun legacyStepJsonWithoutRetryFieldsStillDecodes() {
        val raw = """
            {
              "id": "wf-legacy",
              "name": "旧数据",
              "steps": [
                { "id": "s1", "type": "SHELL", "title": "旧步骤", "template": "ls" }
              ]
            }
        """.trimIndent()

        val decoded = json.decodeFromString<WorkflowDefinition>(raw)
        val step = decoded.steps.single()

        assertEquals(0, step.maxRetries)
        assertFalse(step.continueOnFailure)
        assertEquals(60, step.timeoutSeconds)
    }

    @Test
    fun retryFieldsSurviveJsonRoundTrip() {
        val original = WorkflowDefinition(
            id = "wf-retry-round-trip",
            name = "重试配置往返",
            steps = listOf(
                step(
                    id = "s1",
                    type = WorkflowStepType.HTTP,
                    template = "GET https://example.test",
                    maxRetries = 2,
                    continueOnFailure = true,
                ),
            ),
            updatedAt = 1_700_000_000_000L,
        )

        val decoded = json.decodeFromString<WorkflowDefinition>(json.encodeToString(original))

        assertEquals(original, decoded)
        assertEquals(2, decoded.steps.single().maxRetries)
        assertTrue(decoded.steps.single().continueOnFailure)
    }

    // ---------- 密钥注入与全链脱敏 ----------

    @Test
    fun secretIsInjectedForHttpAndShellAndRedactedAcrossWholeChain() = runBlocking {
        SecretVaultRepository.putSecret(context, SECRET_ALIAS, SECRET_VALUE)
        val dispatched = mutableListOf<String>()
        val dispatcher = WorkflowStepDispatcher { _, _, step, rendered, _ ->
            dispatched += "${step.id}:$rendered"
            when (step.id) {
                "http" -> WorkflowStepOutcome(success = true, output = "token=$SECRET_VALUE")
                else -> WorkflowStepOutcome(success = true, output = rendered)
            }
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step("http", WorkflowStepType.HTTP, "GET https://example.test/?t={{secret:$SECRET_ALIAS}}"),
                step("shell", WorkflowStepType.SHELL, "echo {{ secret:$SECRET_ALIAS }}"),
                step("model", WorkflowStepType.MODEL_PROMPT, "上一步：{{prev}}"),
            ),
            dispatcher = dispatcher,
        )

        assertTrue(result.success)
        // 只有 HTTP / SHELL 解密；明文按数据插入，不被二次扫描。
        assertEquals("http:GET https://example.test/?t=$SECRET_VALUE", dispatched[0])
        assertEquals("shell:echo $SECRET_VALUE", dispatched[1])
        assertEquals("model:上一步：echo ***", dispatched[2])
        // 全链脱敏：步骤输出、最终输出、错误信息里都不得残留明文。
        assertEquals(
            listOf("token=***", "echo ***", "上一步：echo ***"),
            result.stepResults.map { it.output },
        )
        assertEquals("上一步：echo ***", result.finalOutput)
        assertFalse(result.toString().contains(SECRET_VALUE))
    }

    @Test
    fun missingSecretAliasFailsStepWithoutRetrying() = runBlocking {
        var dispatchCount = 0
        val dispatcher = WorkflowStepDispatcher { _, _, _, _, _ ->
            dispatchCount += 1
            WorkflowStepOutcome(success = true, output = "不应执行")
        }

        val result = WorkflowRunner.runWithDispatcher(
            context = context,
            workflow = workflowOf(
                step(
                    id = "http",
                    type = WorkflowStepType.HTTP,
                    template = "GET https://example.test/?t={{secret:absent_alias}}",
                    maxRetries = 3,
                ),
            ),
            dispatcher = dispatcher,
        )

        // 密钥缺失是配置问题：重试不会自愈，因此不应触发重试。
        assertEquals(0, dispatchCount)
        assertFalse(result.success)
        assertTrue(result.stepResults.single().output.contains("缺少秘钥别名"))
    }

    // ---------- 定时任务触发码 workflow:<id>?input=... ----------

    @Test
    fun workflowTriggerKeepsBackwardCompatibleIdOnlyFormat() {
        val spec = parseWorkflowTrigger("workflow:wf-daily-brief")

        assertNotNull(spec)
        assertEquals("wf-daily-brief", spec?.workflowId)
        assertEquals("", spec?.input)
    }

    @Test
    fun workflowTriggerDecodesUrlEncodedInput() {
        val spec = parseWorkflowTrigger("workflow:wf-http?input=https%3A%2F%2Fexample.com%2Fa%3Fb%3D1%26c%3D2")

        assertEquals("wf-http", spec?.workflowId)
        assertEquals("https://example.com/a?b=1&c=2", spec?.input)
    }

    @Test
    fun workflowTriggerDecodesChineseAndPlusAsSpace() {
        val spec = parseWorkflowTrigger("workflow:wf-cn?input=%E6%9C%AC%E6%9C%BA+%E7%A3%81%E7%9B%98")

        assertEquals("本机 磁盘", spec?.input)
    }

    @Test
    fun workflowTriggerIgnoresOtherQueryParametersAndExtraWhitespace() {
        val spec = parseWorkflowTrigger("  workflow:wf-mixed?foo=1&input=abc&bar=2  ")

        assertEquals("wf-mixed", spec?.workflowId)
        assertEquals("abc", spec?.input)
    }

    @Test
    fun workflowTriggerToleratesMissingInputValueAndInvalidEscapes() {
        assertEquals("", parseWorkflowTrigger("workflow:wf-x?input=")?.input)
        assertEquals("", parseWorkflowTrigger("workflow:wf-x?other=1")?.input)
        // 非法百分号转义不应让整个任务失败：保留原文。
        assertEquals("100%", parseWorkflowTrigger("workflow:wf-x?input=100%")?.input)
    }

    @Test
    fun workflowTriggerIsNullForOrdinaryPrompts() {
        assertNull(parseWorkflowTrigger("帮我看看今天的新闻"))
        assertNull(parseWorkflowTrigger("workflows:wf-x"))
        assertNull(parseWorkflowTrigger(""))
    }

    @Test
    fun workflowTriggerAcceptsEmptyIdForCallerFacingErrorMessage() {
        val spec = parseWorkflowTrigger("workflow:?input=abc")

        assertNotNull(spec)
        assertEquals("", spec?.workflowId)
        assertEquals("abc", spec?.input)
    }

    private fun step(
        id: String,
        type: WorkflowStepType,
        template: String,
        timeoutSeconds: Int = 60,
        maxRetries: Int = 0,
        continueOnFailure: Boolean = false,
    ): WorkflowStep = WorkflowStep(
        id = id,
        type = type,
        title = id,
        template = template,
        timeoutSeconds = timeoutSeconds,
        maxRetries = maxRetries,
        continueOnFailure = continueOnFailure,
    )

    private fun workflowOf(vararg steps: WorkflowStep): WorkflowDefinition =
        WorkflowDefinition(id = "wf-engine-test", name = "引擎测试", steps = steps.toList())

    private fun historyRecord(
        id: String,
        executedAtMs: Long,
        success: Boolean = true,
    ): WorkflowRunHistoryRecord = WorkflowRunHistoryRecord(
        id = id,
        workflowId = "wf-history",
        workflowName = "历史测试",
        executedAtMs = executedAtMs,
        success = success,
        finalOutput = "输出-$id",
        errorMessage = if (success) null else "失败-$id",
    )

    private fun secretPrefs() =
        context.getSharedPreferences(SecretVaultRepository.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private companion object {
        const val SECRET_ALIAS = "engine_api_token"
        const val SECRET_VALUE = "sk-engine-123456"
    }
}

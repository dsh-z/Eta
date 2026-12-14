package io.github.mangi.eta.agent.workflow

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class WorkflowEngineTest {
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

    private fun step(
        id: String,
        type: WorkflowStepType,
        template: String,
        timeoutSeconds: Int = 60,
    ): WorkflowStep = WorkflowStep(
        id = id,
        type = type,
        title = id,
        template = template,
        timeoutSeconds = timeoutSeconds,
    )
}

package io.github.mangi.eta.agent.workflow

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}

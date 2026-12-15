package io.github.mangi.eta.ui.markdown

import android.content.Context
import io.github.mangi.eta.data.repository.InlineUiStateRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EtaInlineUiParserTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(InlineUiStateRepository.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun parsesValidSpecWithAllFiveBlockTypes() {
        val spec = requireNotNull(parseEtaUiSpec(VALID_SPEC))

        assertEquals("本周概览", spec.title)
        assertEquals("数据截至今天", spec.subtitle)
        assertEquals(5, spec.blocks.size)

        val metrics = spec.blocks.filterIsInstance<EtaUiBlock.Metrics>().single()
        assertEquals(2, metrics.items.size)
        assertEquals("完成任务", metrics.items[0].label)
        assertEquals("12", metrics.items[0].value)
        assertEquals("+3", metrics.items[0].delta)
        assertEquals("positive", metrics.items[0].tone)
        // 数值型 value 也按文本保留，便于模型直接给出带单位的展示值。
        assertEquals("4", metrics.items[1].value)
        assertNull(metrics.items[1].delta)

        val bars = spec.blocks.filterIsInstance<EtaUiBlock.BarChart>().single()
        assertEquals(2, bars.items.size)
        assertEquals("周一", bars.items[0].label)
        assertEquals(8f, bars.items[0].value, 0.0001f)
        assertNull(bars.items[0].displayValue)
        assertEquals(12.5f, bars.items[1].value, 0.0001f)
        assertEquals("12.5 次", bars.items[1].displayValue)

        val progress = spec.blocks.filterIsInstance<EtaUiBlock.Progress>().single()
        assertEquals("本周进度", progress.label)
        assertEquals(0.62f, progress.value, 0.0001f)
        assertEquals("还剩 3 天", progress.detail)

        val actions = spec.blocks.filterIsInstance<EtaUiBlock.Actions>().single()
        assertEquals("下一步", actions.promptPrefix)
        assertEquals(2, actions.buttons.size)
        assertEquals("继续", actions.buttons[0].label)
        assertEquals("继续处理", actions.buttons[0].message)
        assertTrue(actions.buttons[0].primary)
        assertEquals("暂停", actions.buttons[1].label)
        assertFalse(actions.buttons[1].primary)

        val form = spec.blocks.filterIsInstance<EtaUiBlock.Form>().single()
        assertEquals("提交", form.submitLabel)
        assertEquals(2, form.fields.size)
        assertEquals("name", form.fields[0].key)
        assertEquals("名称", form.fields[0].label)
        assertEquals("请输入名称", form.fields[0].placeholder)
        assertTrue(form.fields[0].options.isEmpty())
        assertEquals(listOf("高", "中", "低"), form.fields[1].options)
    }

    @Test
    fun progressValueAcceptsPercentAndClampsOutOfRangeValues() {
        val percent = requireNotNull(
            parseEtaUiSpec("""{"blocks":[{"type":"progress","label":"下载","value":62}]}"""),
        ).blocks.filterIsInstance<EtaUiBlock.Progress>().single()
        assertEquals(0.62f, percent.value, 0.0001f)

        val clamped = requireNotNull(
            parseEtaUiSpec("""{"blocks":[{"type":"progress","label":"下载","value":150}]}"""),
        ).blocks.filterIsInstance<EtaUiBlock.Progress>().single()
        assertEquals(1f, clamped.value, 0.0001f)
    }

    @Test
    fun unknownBlocksAreSkippedButValidOnesSurvive() {
        val spec = requireNotNull(
            parseEtaUiSpec(
                """
                {"blocks":[
                  {"type":"unknown"},
                  {"type":"metrics","items":[{"label":"任务","value":"3"}]}
                ]}
                """,
            ),
        )

        assertEquals(1, spec.blocks.size)
        assertTrue(spec.blocks.single() is EtaUiBlock.Metrics)
    }

    @Test
    fun rejectsIncompleteOrInvalidJson() {
        assertNull(parseEtaUiSpec(""))
        assertNull(parseEtaUiSpec("not json"))
        // 流式输出中常见的截断：尚未闭合的数组/对象。
        assertNull(
            parseEtaUiSpec(
                """{"title":"概览","blocks":[{"type":"metrics","items":[{"label":"任务","value":"1"}""",
            ),
        )
        assertNull(parseEtaUiSpec("""{"blocks":"not-an-array"}"""))
    }

    @Test
    fun rejectsEmptyBlocks() {
        assertNull(parseEtaUiSpec("""{"title":"空卡片","blocks":[]}"""))
        assertNull(parseEtaUiSpec("""{"title":"只有标题"}"""))
        // 有 blocks 数组但没有任何可渲染块，同样回退普通代码块。
        assertNull(parseEtaUiSpec("""{"blocks":[{"type":"unknown"}]}"""))
        assertNull(parseEtaUiSpec("""{"blocks":[{"type":"metrics","items":[]}]}"""))
        // 缺少必填字段的块会被跳过，整份 spec 没有任何合法块时返回 null。
        assertNull(parseEtaUiSpec("""{"blocks":[{"type":"actions","buttons":[{"label":"继续"}]}]}"""))
    }

    @Test
    fun parsesChecklistWithObjectAndStringItems() {
        val checklist = requireNotNull(
            parseEtaUiSpec(
                """
                {"blocks":[{"type":"checklist","title":"上线前检查","submitLabel":"确认完成","items":[
                  {"label":"已备份数据","checked":true},
                  "已更新文档",
                  {"label":"已通知团队"}
                ]}]}
                """,
            ),
        ).blocks.filterIsInstance<EtaUiBlock.Checklist>().single()

        assertEquals("上线前检查", checklist.title)
        assertEquals("确认完成", checklist.submitLabel)
        assertEquals(listOf("已备份数据", "已更新文档", "已通知团队"), checklist.items.map { it.label })
        assertTrue(checklist.items[0].checked)
        assertFalse(checklist.items[1].checked)
        assertFalse(checklist.items[2].checked)
    }

    @Test
    fun checklistAcceptsAliasesAndFallsBackToDefaultSubmitLabel() {
        val checklist = requireNotNull(
            parseEtaUiSpec(
                """{"blocks":[{"type":"todo","label":"待办","items":["写周报",{"text":"发日报","done":true}]}]}""",
            ),
        ).blocks.filterIsInstance<EtaUiBlock.Checklist>().single()

        assertEquals("待办", checklist.title)
        assertEquals("确认选中", checklist.submitLabel)
        assertEquals(listOf("写周报", "发日报"), checklist.items.map { it.label })
        assertFalse(checklist.items[0].checked)
        assertTrue(checklist.items[1].checked)
    }

    @Test
    fun rejectsChecklistWithoutUsableItems() {
        assertNull(parseEtaUiSpec("""{"blocks":[{"type":"checklist","items":[]}]}"""))
        assertNull(parseEtaUiSpec("""{"blocks":[{"type":"checklist","title":"空清单"}]}"""))
        // 只有非法或空文本条目时同样视为空块，回退普通代码块。
        assertNull(parseEtaUiSpec("""{"blocks":[{"type":"checklist","items":[{"checked":true},"   "]}]}"""))
    }

    @Test
    fun formFieldDefaultValueIsParsed() {
        val form = requireNotNull(
            parseEtaUiSpec(
                """
                {"blocks":[{"type":"form","fields":[
                  {"key":"name","label":"名称","defaultValue":"Eta"},
                  {"key":"level","label":"优先级","options":["高","中"],"default":"中"},
                  {"key":"note","label":"备注","default_value":"无"},
                  {"key":"extra","label":"补充"}
                ]}]}
                """,
            ),
        ).blocks.filterIsInstance<EtaUiBlock.Form>().single()

        assertEquals("Eta", form.fields[0].defaultValue)
        assertTrue(form.fields[0].options.isEmpty())
        assertEquals("中", form.fields[1].defaultValue)
        val presetLevel = requireNotNull(form.fields[1].defaultValue)
        assertTrue(presetLevel in form.fields[1].options)
        assertEquals("无", form.fields[2].defaultValue)
        assertNull(form.fields[3].defaultValue)
    }

    @Test
    fun inlineUiStateRepositoryPersistsFormChecklistAndSubmission() {
        var now = 1_000L
        val repository = InlineUiStateRepository(context) { now }
        val key = "conv-1:msg-1:block-hash"

        repository.saveFormValues(key, mapOf("name" to "Eta", "level" to "中"))
        now = 2_000L
        repository.saveChecklistStates(key, mapOf("0" to true, "1" to false))
        now = 3_000L
        repository.markSubmitted(key)

        val state = repository.loadState(key)
        assertEquals(mapOf("name" to "Eta", "level" to "中"), state?.formValues)
        assertEquals(mapOf("0" to true, "1" to false), state?.checklistStates)
        assertEquals(3_000L, state?.submittedAtMs)
        assertEquals(3_000L, state?.updatedAtMs)
        assertNull(repository.loadState("missing:key:hash"))

        // 新建实例（模拟列表回收后重进）应直接从 SharedPreferences 恢复。
        val reloaded = InlineUiStateRepository(context) { now }.loadState(key)
        assertEquals(mapOf("name" to "Eta", "level" to "中"), reloaded?.formValues)
        assertEquals(mapOf("0" to true, "1" to false), reloaded?.checklistStates)
        assertEquals(3_000L, reloaded?.submittedAtMs)

        // 损坏的 JSON 必须容错为 null，不抛出异常。
        context.getSharedPreferences(InlineUiStateRepository.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("corrupt:key:hash", "{not-json")
            .commit()
        assertNull(repository.loadState("corrupt:key:hash"))
    }

    @Test
    fun inlineUiStateRepositoryEvictsLeastRecentlyUsedBeyondLimit() {
        var now = 0L
        val repository = InlineUiStateRepository(context) { now }
        for (index in 0 until InlineUiStateRepository.MAX_ENTRIES) {
            now = (index + 1).toLong()
            repository.saveFormValues("conv:msg$index:hash", mapOf("k" to index.toString()))
        }

        // 刷新最早一条的活跃时间，使其不再是最旧记录。
        now = 300L
        repository.saveFormValues("conv:msg0:hash", mapOf("k" to "refreshed"))
        now = 301L
        repository.saveFormValues("conv:msg-new:hash", mapOf("k" to "new"))

        val prefs = context.getSharedPreferences(InlineUiStateRepository.PREFERENCES_NAME, Context.MODE_PRIVATE)
        assertEquals(InlineUiStateRepository.MAX_ENTRIES, prefs.all.size)
        assertTrue(repository.loadState("conv:msg0:hash") != null)
        // msg1 是刷新后最旧的一条，应被淘汰。
        assertNull(repository.loadState("conv:msg1:hash"))
        assertNull(prefs.getString("conv:msg1:hash", null))
        assertEquals("new", repository.loadState("conv:msg-new:hash")?.formValues?.get("k"))
        assertEquals(
            "199",
            repository.loadState("conv:msg199:hash")?.formValues?.get("k"),
        )
    }

    @Test
    fun inlineUiStateRepositoryClearConversationOnlyRemovesThatConversation() {
        var now = 0L
        val repository = InlineUiStateRepository(context) { ++now }
        repository.saveFormValues("conv-a:m1:h1", mapOf("name" to "A1"))
        repository.saveChecklistStates("conv-a:m2:h2", mapOf("0" to true))
        repository.saveFormValues("conv-b:m1:h1", mapOf("name" to "B1"))

        repository.clearConversation("conv-a")

        assertNull(repository.loadState("conv-a:m1:h1"))
        assertNull(repository.loadState("conv-a:m2:h2"))
        assertEquals("B1", repository.loadState("conv-b:m1:h1")?.formValues?.get("name"))

        // 新实例确认磁盘侧已清理，且其它会话数据仍可恢复。
        val reloaded = InlineUiStateRepository(context) { now }
        assertNull(reloaded.loadState("conv-a:m1:h1"))
        assertEquals("B1", reloaded.loadState("conv-b:m1:h1")?.formValues?.get("name"))
        val prefs = context.getSharedPreferences(InlineUiStateRepository.PREFERENCES_NAME, Context.MODE_PRIVATE)
        assertFalse(prefs.all.keys.any { it.startsWith("conv-a:") })
    }

    private companion object {
        val VALID_SPEC = """
            {
              "title": "本周概览",
              "subtitle": "数据截至今天",
              "blocks": [
                {
                  "type": "metrics",
                  "items": [
                    {"label": "完成任务", "value": "12", "delta": "+3", "tone": "positive"},
                    {"label": "进行中", "value": 4}
                  ]
                },
                {
                  "type": "bars",
                  "items": [
                    {"label": "周一", "value": 8},
                    {"label": "周二", "value": 12.5, "displayValue": "12.5 次"}
                  ]
                },
                {
                  "type": "progress",
                  "label": "本周进度",
                  "value": 0.62,
                  "detail": "还剩 3 天"
                },
                {
                  "type": "actions",
                  "promptPrefix": "下一步",
                  "buttons": [
                    {"label": "继续", "message": "继续处理", "primary": true},
                    {"label": "暂停", "message": "暂停任务"}
                  ]
                },
                {
                  "type": "form",
                  "submitLabel": "提交",
                  "fields": [
                    {"key": "name", "label": "名称", "placeholder": "请输入名称"},
                    {"key": "level", "label": "优先级", "options": ["高", "中", "低"]}
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}

package io.github.mangi.eta.ui.screens.arena

import android.app.Application
import android.content.Intent
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.ui.MainActivity
import io.github.mangi.eta.ui.MainActivityLaunchRequests
import io.github.mangi.eta.ui.widget.EtaGlassWidgetProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class Phase2UiAndWidgetTest {

    @Test
    fun arenaSelectionPolicyMaintainsPreferredAndMaxFourSlots() {
        val provider = CustomProviderSetting(id = "p1", name = "Proxy", baseUrl = "https://example.com/v1")
        val candidates = (1..5).map { idx ->
            ArenaCandidateModel(
                provider = provider,
                model = Model(id = "m$idx", modelId = "model-$idx", displayName = "Model $idx"),
            )
        }
        val defaults = ModelArenaSelectionPolicy.defaultSelectedKeys(candidates, preferredModelId = "m3")
        assertEquals(listOf("m3", "m1"), defaults)

        var selected = defaults
        selected = ModelArenaSelectionPolicy.toggleSelection(selected, "m2")
        selected = ModelArenaSelectionPolicy.toggleSelection(selected, "m4")
        selected = ModelArenaSelectionPolicy.toggleSelection(selected, "m5")
        assertEquals(4, selected.size)
        assertEquals(listOf("m1", "m2", "m4", "m5"), selected)

        // 至少保留 1 个已选模型，不允许全部取消。
        val singleLeft = ModelArenaSelectionPolicy.toggleSelection(listOf("m5"), "m5")
        assertEquals(listOf("m5"), singleLeft)
    }

    @Test
    fun launchRequestsAcceptsWidgetAndTileActions() {
        val quickAsk = MainActivityLaunchRequests().accept(Intent(MainActivity.ACTION_QUICK_ASK))
        assertTrue(quickAsk.quickAsk)

        val usage = MainActivityLaunchRequests().accept(Intent(MainActivity.ACTION_OPEN_USAGE_DASHBOARD))
        assertTrue(usage.usageDashboard)

        val arena = MainActivityLaunchRequests().accept(Intent(MainActivity.ACTION_OPEN_MODEL_ARENA))
        assertTrue(arena.modelArena)
    }

    @Test
    fun buildsGlassWidgetRemoteViewsSuccessfully() {
        val context = RuntimeEnvironment.getApplication()
        val remoteViews = EtaGlassWidgetProvider.buildRemoteViews(context)
        assertNotNull(remoteViews)
        assertEquals(context.packageName, remoteViews.`package`)
    }

    @Test
    fun sanitizeArenaReplyStripsThinkAndDsmlTags() {
        val (reasoning, content) = sanitizeArenaReply(
            reasoning = "",
            content = "</think:6124c78e></think:6124c78e>\n<｜DSML｜calls>\n<｜DSML｜invoke name=\"get_current_context\">\n</｜DSML｜invoke>\n</｜DSML｜calls>\n今天长沙多云。",
        )
        assertEquals("", reasoning)
        assertEquals("今天长沙多云。", content)

        val (extractedReasoning, cleanedBody) = sanitizeArenaReply(
            reasoning = "",
            content = "<think:abc123>先整理天气信息</think:abc123>\n长沙气温 18°C。",
        )
        assertEquals("先整理天气信息", extractedReasoning)
        assertEquals("长沙气温 18°C。", cleanedBody)
    }

    @Test
    fun filterCandidatesPrefersConfiguredCredentials() {
        val configured = CustomProviderSetting(
            id = "p-ready",
            name = "Ready",
            baseUrl = "https://example.com/v1",
            apiKey = "sk-test",
            isEnabled = true,
            models = listOf(Model(id = "m-ready", modelId = "m-ready", displayName = "ReadyModel")),
        )
        val unconfigured = CustomProviderSetting(
            id = "p-empty",
            name = "Empty",
            baseUrl = "https://example.org/v1",
            apiKey = "",
            isEnabled = true,
            models = listOf(Model(id = "m-empty", modelId = "m-empty", displayName = "EmptyModel")),
        )
        val result = ModelArenaSelectionPolicy.filterCandidates(listOf(unconfigured, configured))
        assertEquals(listOf("m-ready"), result.map { it.key })

        val fallback = ModelArenaSelectionPolicy.filterCandidates(listOf(unconfigured))
        assertEquals(listOf("m-empty"), fallback.map { it.key })
    }

    @Test
    fun blindModeUsesStableCandidateLabels() {
        assertEquals("候选模型 A", arenaBlindLabel(0))
        assertEquals("候选模型 B", arenaBlindLabel(1))
        assertEquals("候选模型 C", arenaBlindLabel(2))
    }
}

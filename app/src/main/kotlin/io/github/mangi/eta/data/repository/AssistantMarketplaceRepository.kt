package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.roleplay.CharacterCardCodec
import io.github.mangi.eta.agent.roleplay.CharacterProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * 助手市场内置目录条目。字段与 `assets/assistants/catalog.json` 一一对应，分享 JSON 复用同一结构，
 * 因此导出、导入与内置目录可以互转。
 */
@Serializable
internal data class AssistantCatalogEntry(
    val id: String,
    val name: String,
    val emoji: String,
    val category: String,
    val description: String,
    @SerialName("system_prompt") val systemPrompt: String,
    val greeting: String,
    val tags: List<String> = emptyList(),
)

/**
 * 助手市场：读取随 APK 打包的精简目录，并把条目落成普通本地角色。
 *
 * 安装识别不改动 DB schema，只在角色 tag 里写入 `eta_preset:<id>` 标记；角色被删除后标记随之消失，
 * 再次安装会重新创建。目录 JSON 与分享 JSON 的解析、筛选、编解码均为纯函数，便于 JVM 单测覆盖。
 */
internal object AssistantMarketplaceRepository {
    private const val CATALOG_ASSET = "assistants/catalog.json"
    private const val PRESET_TAG_PREFIX = "eta_preset:"
    private const val MARKET_CREATOR = "Eta Market"
    private const val ALL_CATEGORY = "全部"

    private val catalogJson = Json { ignoreUnknownKeys = true }
    private val shareJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val catalogLock = Mutex()
    private val installLock = Mutex()

    @Volatile
    private var cachedCatalog: List<AssistantCatalogEntry>? = null

    /** 内置目录随 APK 固定不变，进程内只读一次即可；读取失败不缓存，下次仍可重试。 */
    suspend fun loadCatalog(context: Context): List<AssistantCatalogEntry> {
        cachedCatalog?.let { return it }
        return withContext(Dispatchers.IO) {
            catalogLock.withLock {
                cachedCatalog?.let { return@withLock it }
                val appContext = context.applicationContext
                val raw = appContext.assets.open(CATALOG_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseAssistantCatalogJson(raw).also { cachedCatalog = it }
            }
        }
    }

    /** 扫描现有角色标签得到 presetId 到 characterId 的映射；同一 preset 有多个副本时保留最近更新的角色。 */
    suspend fun installedPresetIds(context: Context): Map<String, String> {
        CharacterRepository.initialize(context)
        return withContext(Dispatchers.IO) {
            val installed = LinkedHashMap<String, String>()
            for (profile in CharacterRepository.list()) {
                for (tag in profile.card.tags) {
                    if (!tag.startsWith(PRESET_TAG_PREFIX)) continue
                    val presetId = tag.removePrefix(PRESET_TAG_PREFIX).trim()
                    if (presetId.isNotEmpty()) installed.putIfAbsent(presetId, profile.id)
                }
            }
            installed.toMap()
        }
    }

    /**
     * 安装目录条目：已安装且角色仍存在时直接复用，否则生成一张带 `eta_preset` 标记的普通角色卡。
     * 加锁避免双击「立即对话」时并发创建两份角色。
     */
    suspend fun installAssistant(context: Context, entry: AssistantCatalogEntry): CharacterProfile {
        CharacterRepository.initialize(context)
        return installLock.withLock {
            installedPresetIds(context)[entry.id]?.let { characterId ->
                CharacterRepository.get(characterId)?.let { return@withLock it }
            }
            val card = CharacterCardCodec.create(entry.name).withEdits(
                description = entry.description,
                systemPrompt = entry.systemPrompt,
                firstMessage = entry.greeting,
                tags = (entry.tags + "$PRESET_TAG_PREFIX${entry.id}").distinct(),
                creator = MARKET_CREATOR,
            )
            CharacterRepository.create(card)
        }
    }

    internal fun parseAssistantCatalogJson(rawJson: String): List<AssistantCatalogEntry> {
        val source = rawJson.removePrefix("\uFEFF").trim()
        require(source.isNotEmpty()) { "助手目录为空" }
        val entries = try {
            catalogJson.decodeFromString(ListSerializer(AssistantCatalogEntry.serializer()), source)
        } catch (failure: IllegalArgumentException) {
            throw IllegalArgumentException("助手目录 JSON 格式无效", failure)
        }
        entries.forEachIndexed { index, entry ->
            require(entry.id.isNotBlank()) { "助手目录第 ${index + 1} 项缺少 id" }
            require(entry.name.isNotBlank()) { "助手 ${entry.id} 缺少名称" }
            require(entry.category.isNotBlank()) { "助手 ${entry.id} 缺少分类" }
            require(entry.systemPrompt.isNotBlank()) { "助手 ${entry.id} 缺少 system_prompt" }
        }
        require(entries.map { it.id }.toSet().size == entries.size) { "助手目录存在重复 id" }
        return entries
    }

    internal fun filterAssistantCatalog(
        entries: List<AssistantCatalogEntry>,
        category: String?,
        query: String,
    ): List<AssistantCatalogEntry> {
        val selectedCategory = category?.trim().orEmpty()
        val restrictCategory = selectedCategory.isNotEmpty() && selectedCategory != ALL_CATEGORY
        val term = query.trim()
        return entries.filter { entry ->
            val categoryMatches = !restrictCategory || entry.category.equals(selectedCategory, ignoreCase = true)
            categoryMatches && (term.isEmpty() || entry.matches(term))
        }
    }

    internal fun encodeAssistantShareJson(entry: AssistantCatalogEntry): String =
        shareJson.encodeToString(AssistantCatalogEntry.serializer(), entry)

    /** 容错解析分享文本：非法 JSON、缺字段或空白条目都返回 null，界面只需提示粘贴内容不可用。 */
    internal fun decodeAssistantShareJson(rawJson: String): AssistantCatalogEntry? {
        val source = rawJson.removePrefix("\uFEFF").trim()
        if (source.isEmpty()) return null
        val element = runCatching { shareJson.parseToJsonElement(source) }.getOrNull() ?: return null
        val candidate = when (element) {
            is JsonObject -> element
            is JsonArray -> element.firstOrNull() as? JsonObject
            else -> null
        } ?: return null
        val entry = runCatching {
            shareJson.decodeFromJsonElement(AssistantCatalogEntry.serializer(), candidate)
        }.getOrNull() ?: return null
        return entry.takeIf {
            it.id.isNotBlank() && it.name.isNotBlank() && it.category.isNotBlank() && it.systemPrompt.isNotBlank()
        }
    }

    private fun AssistantCatalogEntry.matches(term: String): Boolean =
        name.contains(term, ignoreCase = true) ||
            description.contains(term, ignoreCase = true) ||
            category.contains(term, ignoreCase = true) ||
            id.contains(term, ignoreCase = true) ||
            systemPrompt.contains(term, ignoreCase = true) ||
            tags.any { it.contains(term, ignoreCase = true) }
}

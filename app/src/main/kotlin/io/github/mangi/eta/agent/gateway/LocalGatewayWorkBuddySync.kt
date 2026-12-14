package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.repository.ProviderRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 原生网关与 Eta Provider / WorkBuddy 会话之间的共享同步逻辑。
 *
 * 设置页控制台与 Web 管理后台 REST API 都需要把 WorkBuddy 会话或已有 Provider
 * 的模型写入本地网关的虚拟模型分组并回写对话模型，故从 [LocalGatewayScreen]
 * 下沉到本文件，保持同一套节点 id / 去重与同步语义。
 */

private const val GATEWAY_STRATEGY_FAILOVER = "failover"
private const val GATEWAY_PROTOCOL_OPENAI = "openai"
private const val GATEWAY_PROTOCOL_ANTHROPIC = "anthropic"
private const val GATEWAY_PROTOCOL_GEMINI = "gemini"
private const val GATEWAY_PROTOCOL_WORKBUDDY = "workbuddy"
private const val WORKBUDDY_AUTO_GROUP = "magpie-auto"
private val WORKBUDDY_FALLBACK_MODELS = listOf(
    "deepseek-v4.1-flash",
    "glm-5.3-flash",
    "kimi-k2.6",
)

/** ProviderSetting 是否使用 OAuth 凭证（Codex / Grok），此时节点 apiKey 字段存 providerId。 */
private fun ProviderSetting.isOAuth(): Boolean = ProviderAuthModes.isOAuth(authMode)

/** Gemini 原生渠道：类型为 [GeminiProviderSetting] 或 BaseUrl 指向 Google Gemini 官方域名。 */
private fun ProviderSetting.isGeminiProvider(): Boolean =
    this is GeminiProviderSetting ||
        baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)

/** 按 Provider 类型/OAuth 状态映射到网关节点协议。 */
internal fun gatewayProtocolForProvider(provider: ProviderSetting): String = when {
    provider.isOAuth() -> GATEWAY_PROTOCOL_OPENAI
    provider is AnthropicProviderSetting -> GATEWAY_PROTOCOL_ANTHROPIC
    provider.isGeminiProvider() -> GATEWAY_PROTOCOL_GEMINI
    else -> GATEWAY_PROTOCOL_OPENAI
}

internal data class WorkBuddyGatewaySyncResult(
    val modelCount: Int,
    val virtualModels: List<String>,
)

internal fun workBuddySessionModels(session: WorkBuddySession): List<String> =
    session.models
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .ifEmpty { WORKBUDDY_FALLBACK_MODELS }

internal fun workBuddyNodeId(scope: String, sessionId: String, modelId: String): String =
    "workbuddy-$scope-${sessionId.replace(':', '_')}-${modelId.replace('/', '_')}"

/**
 * 把 WorkBuddy 会话的可用模型写入原生网关：
 * - 每个模型一个同名虚拟模型分组，便于在对话模型里单独选择；
 * - 同时维护 `magpie-auto` 聚合分组，按 failover 在同一账号的模型间自动切换；
 * - 同账号重复登录或手动同步时按节点 id / 协议 + 会话 + 模型更新而不是重复添加。
 */
internal fun upsertWorkBuddyGatewayNodes(
    context: Context,
    session: WorkBuddySession,
    models: List<String>,
): List<String> {
    val site = WorkBuddySite.fromId(session.siteId) ?: WorkBuddySite.CN
    val accountLabel = session.nickname.trim().ifBlank { session.uid }
    val current = LocalGatewayRepository.currentConfig(context)
    val groups = current.groups.toMutableList()

    models.forEach { modelId ->
        if (modelId == WORKBUDDY_AUTO_GROUP) return@forEach
        upsertWorkBuddyNode(
            groups = groups,
            virtualModel = modelId,
            node = GatewayUpstreamNode(
                id = workBuddyNodeId("model", session.id, modelId),
                name = "${site.displayName} · $accountLabel · $modelId",
                baseUrl = site.endpoint,
                apiKey = session.id,
                modelId = modelId,
                protocol = GATEWAY_PROTOCOL_WORKBUDDY,
                enabled = true,
                priority = 0,
            ),
        )
    }
    models.forEachIndexed { index, modelId ->
        upsertWorkBuddyNode(
            groups = groups,
            virtualModel = WORKBUDDY_AUTO_GROUP,
            node = GatewayUpstreamNode(
                id = workBuddyNodeId("auto", session.id, modelId),
                name = "${site.displayName} · $accountLabel · $modelId",
                baseUrl = site.endpoint,
                apiKey = session.id,
                modelId = modelId,
                protocol = GATEWAY_PROTOCOL_WORKBUDDY,
                enabled = true,
                priority = index,
            ),
        )
    }

    LocalGatewayRepository.saveConfig(context, current.copy(groups = groups))
    return groups
        .map { it.virtualModel.trim() }
        .filter { it.isNotBlank() }
        .distinct()
}

internal fun upsertWorkBuddyNode(
    groups: MutableList<GatewayRouteGroup>,
    virtualModel: String,
    node: GatewayUpstreamNode,
) {
    val groupIndex = groups.indexOfFirst { it.virtualModel == virtualModel }
    if (groupIndex < 0) {
        groups += GatewayRouteGroup(
            virtualModel = virtualModel,
            strategy = GATEWAY_STRATEGY_FAILOVER,
            nodes = listOf(node),
        )
        return
    }
    val group = groups[groupIndex]
    val existingIndex = group.nodes.indexOfFirst { existing ->
        existing.id == node.id ||
            (existing.protocol == GATEWAY_PROTOCOL_WORKBUDDY &&
                existing.apiKey == node.apiKey &&
                existing.modelId == node.modelId)
    }
    val updatedNodes = if (existingIndex >= 0) {
        group.nodes.mapIndexed { index, existing ->
            if (index == existingIndex) node.copy(enabled = existing.enabled) else existing
        }
    } else {
        group.nodes + node
    }
    groups[groupIndex] = group.copy(nodes = updatedNodes)
}

internal suspend fun syncWorkBuddySessionToGateway(
    context: Context,
    session: WorkBuddySession,
): WorkBuddyGatewaySyncResult = withContext(Dispatchers.IO) {
    val models = workBuddySessionModels(session)
    val virtualModels = upsertWorkBuddyGatewayNodes(context, session, models)
    val status = LocalGatewayRepository.statusFlow.value
    val config = LocalGatewayRepository.currentConfig(context)
    val baseUrl = if (status.running) {
        status.baseUrl
    } else {
        "http://127.0.0.1:${config.preferredPort}/v1"
    }
    ProviderRepository.syncLocalGatewayProvider(baseUrl, virtualModels)
    WorkBuddyGatewaySyncResult(
        modelCount = models.size,
        virtualModels = virtualModels,
    )
}

/** 把已有 Provider + 模型拍平成可直接加入分组的节点；同一 Provider 内保留模型顺序。 */
internal fun importableGatewayNodes(providers: List<ProviderSetting>): List<GatewayUpstreamNode> =
    providers.flatMap { provider ->
        provider.models
            .filter { it.isEnabled }
            .map { model -> gatewayNodeFromProvider(provider, model) }
    }.mapIndexed { index, node -> node.copy(priority = index) }

internal fun gatewayNodeFromProvider(
    provider: ProviderSetting,
    model: Model,
): GatewayUpstreamNode {
    val oauth = provider.isOAuth()
    return GatewayUpstreamNode(
        id = ProviderRepository.newId(),
        name = "${provider.name} · ${model.displayName.ifBlank { model.modelId }}",
        baseUrl = provider.baseUrl,
        apiKey = if (oauth) provider.id else provider.apiKey,
        modelId = model.modelId,
        protocol = gatewayProtocolForProvider(provider),
        enabled = true,
        priority = 0,
        authMode = if (oauth) provider.authMode else "",
        weight = 1,
        maxQps = 0,
        maxConcurrent = 0,
    )
}

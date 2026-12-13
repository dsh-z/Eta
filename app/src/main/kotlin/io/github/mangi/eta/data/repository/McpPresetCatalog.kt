package io.github.mangi.eta.data.repository

import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpServerSetting

internal data class McpServerPreset(
    val id: String,
    val name: String,
    val url: String,
    val summary: String,
    val category: String,
    val requiresToken: Boolean = false,
    val tokenHint: String = "",
) {
    fun toDraftSetting(): McpServerSetting = McpServerSetting(
        id = "",
        name = name,
        url = url,
        enabled = true,
        protocolMode = McpProtocolMode.AUTO,
        authorizationType = if (requiresToken) McpAuthorizationType.BEARER else McpAuthorizationType.NONE,
    )
}

/**
 * 精选远程 Streamable HTTP MCP 预设目录（全部为手机端可直连的官方/公共 HTTPS 端点）。
 */
internal object McpPresetCatalog {
    val presets: List<McpServerPreset> = listOf(
        McpServerPreset(
            id = "deepwiki",
            name = "DeepWiki 仓库问答",
            url = "https://mcp.deepwiki.com/mcp",
            summary = "免 Key · 直接解析已索引 GitHub 仓库的架构与源码问答",
            category = "免 Key 即用",
            requiresToken = false,
        ),
        McpServerPreset(
            id = "gitmcp",
            name = "GitMCP 通用仓库文档",
            url = "https://gitmcp.io/docs",
            summary = "免 Key · 实时读取任意 GitHub 项目文档与代码结构",
            category = "免 Key 即用",
            requiresToken = false,
        ),
        McpServerPreset(
            id = "context7",
            name = "Context7 开源库文档",
            url = "https://mcp.context7.com/mcp",
            summary = "免费公共额度 · 拉取最新开源库官方文档与示例，防 API 幻觉",
            category = "免 Key 即用",
            requiresToken = false,
        ),
        McpServerPreset(
            id = "exa",
            name = "Exa 神经搜索",
            url = "https://mcp.exa.ai/mcp",
            summary = "免费基础额度 · 专为编程与实时网页检索优化的神经搜索",
            category = "免 Key 即用",
            requiresToken = false,
        ),
        McpServerPreset(
            id = "sequential-thinking",
            name = "Sequential Thinking",
            url = "https://remote.mcpservers.org/sequentialthinking/mcp",
            summary = "免 Key · 官方多步结构化推演与假设验证草稿板",
            category = "免 Key 即用",
            requiresToken = false,
        ),
        McpServerPreset(
            id = "fetch",
            name = "Fetch 网页转 Markdown",
            url = "https://remote.mcpservers.org/fetch/mcp",
            summary = "免 Key · 将指定网页转为干净 Markdown 供模型阅读",
            category = "免 Key 即用",
            requiresToken = false,
        ),
        McpServerPreset(
            id = "github",
            name = "GitHub 官方 MCP",
            url = "https://api.githubcopilot.com/mcp/",
            summary = "需 GitHub Token · 操作仓库、Issue、PR、Actions 与代码检索",
            category = "自带 Key 模板",
            requiresToken = true,
            tokenHint = "填写 GitHub Personal Access Token",
        ),
        McpServerPreset(
            id = "tavily",
            name = "Tavily 深度搜索",
            url = "https://mcp.tavily.com/mcp/",
            summary = "需 Tavily API Key · 实时全网搜索、网页正文提取与站点爬取",
            category = "自带 Key 模板",
            requiresToken = true,
            tokenHint = "填写 Tavily API Key (tvly-...)",
        ),
    )

    fun normalizeUrl(url: String): String = url.trim().trimEnd('/').lowercase()

    fun isInstalled(preset: McpServerPreset, existing: List<McpServerSetting>): Boolean {
        val target = normalizeUrl(preset.url)
        return existing.any { normalizeUrl(it.url) == target }
    }
}

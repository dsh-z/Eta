package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.repository.SlashCommandRepository
import org.json.JSONArray
import org.json.JSONObject

/** 声明模型可见的工具及其 JSON Schema；不包含任何执行逻辑。 */
internal object AgentToolCatalog {
    fun build(
        terminalTools: Boolean,
        browserTools: Boolean,
        deviceDirectTools: Boolean = true,
        deviceSensitiveReadTools: Boolean = false,
        deviceSensitiveActionTools: Boolean = false,
        skillGitHubDiscovery: Boolean = false,
        skillGitHubInstall: Boolean = false,
        memoryTools: Boolean = false,
        memoryWritable: Boolean = true,
        capabilities: AgentToolCapabilities = AgentToolCapabilities(rootAvailable = true),
        localWebSearch: Boolean = true,
        disabledTools: Set<String> = emptySet(),
    ): JSONArray =
        capabilities.project(JSONArray().also { tools ->
            AgentContextAppToolCatalog.appendTo(tools)
            AgentGestureToolCatalog.appendTo(tools)
            AgentTextSystemToolCatalog.appendTo(tools)
            AgentDeviceToolCatalog.appendTo(
                tools,
                directTools = deviceDirectTools,
                sensitiveReadTools = deviceSensitiveReadTools,
                sensitiveActionTools = deviceSensitiveActionTools,
            )
            if (browserTools) {
                AgentWebToolCatalog.appendTo(tools, includeSearch = localWebSearch)
                AgentBrowserToolCatalog.appendTo(tools)
            }
            AgentSkillToolCatalog.appendTo(
                tools,
                githubDiscovery = skillGitHubDiscovery,
                githubInstall = skillGitHubInstall,
            )
            if (memoryTools) AgentMemoryToolCatalog.appendTo(tools, writable = memoryWritable)
            if (SlashCommandRepository.isAiAutoManageEnabled()) {
                tools.put(
                    AgentToolSchema.function(
                        name = "manage_prompt_presets",
                        description = "Manage the user's slash prompt presets shown when typing '/' in the chat input bar. Supports listing presets, saving or updating a custom preset (action=upsert), and deleting a custom preset (action=delete).",
                        parameters = JSONObject()
                            .put("type", "object")
                            .put(
                                "properties",
                                JSONObject()
                                    .put(
                                        "action",
                                        JSONObject()
                                            .put("type", "string")
                                            .put("enum", JSONArray().put("list").put("upsert").put("delete"))
                                            .put("description", "Operation to perform: list, upsert, or delete."),
                                    )
                                    .put(
                                        "command",
                                        JSONObject()
                                            .put("type", "string")
                                            .put("description", "Slash command trigger such as /weekly or /code-audit (required for upsert/delete)."),
                                    )
                                    .put(
                                        "title",
                                        JSONObject()
                                            .put("type", "string")
                                            .put("description", "Short human-readable preset title (required for upsert)."),
                                    )
                                    .put(
                                        "prompt_body",
                                        JSONObject()
                                            .put("type", "string")
                                            .put("description", "Prompt template body inserted into the composer (required for upsert)."),
                                    ),
                            )
                            .put("required", JSONArray().put("action")),
                    ),
                )
            }
            if (terminalTools) {
                AgentFileVisionToolCatalog.appendTo(tools)
                AgentTerminalToolCatalog.appendTo(tools)
                AgentFileToolCatalog.appendTo(tools)
            }
        }).let { projected ->
            if (disabledTools.isEmpty()) {
                projected
            } else {
                JSONArray().also { filtered ->
                    for (index in 0 until projected.length()) {
                        val tool = projected.getJSONObject(index)
                        val name = tool.getJSONObject("function").getString("name")
                        if (Prefs.isToolEnabledInSet(name, disabledTools)) {
                            filtered.put(tool)
                        }
                    }
                }
            }
        }
}

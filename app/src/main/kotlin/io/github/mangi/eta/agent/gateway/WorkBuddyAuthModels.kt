package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.Serializable

/*
 * WorkBuddy（国内版 copilot.tencent.com / 国际版 workbuddy.ai）浏览器授权登录的数据模型。
 *
 * 与 [LocalGatewayModels] 保持同一设计约束：本文件保持纯 JVM（不引用 Android / OkHttp），
 * 让协议字段与枚举常量都能被普通 JVM 单测直接覆盖。
 */

/**
 * WorkBuddy 站点枚举：携带各站点实测协议所需的固定常量。
 *
 * [endpoint] 是协议根地址（不带尾斜杠），[platform] / [appVersion] / [cliVersion] /
 * [appName] 用于构造请求头与登录跳转链接。
 */
internal enum class WorkBuddySite(
    val id: String,
    val displayName: String,
    val endpoint: String,
    val platform: String,
    val appVersion: String,
    val cliVersion: String,
    val appName: String,
) {
    CN("workbuddy", "WorkBuddy (国内版)", "https://copilot.tencent.com", "workbuddy", "5.12.3", "2.181.0", "WorkBuddy"),
    AI("workbuddy-ai", "WorkBuddy AI (国际版)", "https://www.workbuddy.ai", "workbuddy-ai", "5.12.4", "2.181.0", "workbuddy-ai"),
    ;

    companion object {
        /** 按 [WorkBuddySite.id] 反查站点；未知 id 返回 null。 */
        fun fromId(id: String): WorkBuddySite? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 一个已授权的 WorkBuddy 会话。
 *
 * [id] 的稳定格式为 `siteId:uid`，作为持久化与路由的主键。
 */
@Serializable
internal data class WorkBuddySession(
    val id: String,
    val siteId: String,
    val uid: String,
    val nickname: String = "",
    val accountType: String = "",
    val domain: String = "",
    val enterpriseId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0L,
    val refreshExpiresAtMs: Long = 0L,
    val models: List<String> = emptyList(),
    val updatedAtMs: Long = 0L,
)

/** 一次进行中的浏览器授权流程：等待用户在系统浏览器里完成登录后轮询取回结果。 */
internal data class WorkBuddyPendingAuth(
    val site: WorkBuddySite,
    val state: String,
    val authUrl: String,
    val loginSessionId: String,
)

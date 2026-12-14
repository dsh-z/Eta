package io.github.mangi.eta.agent.gateway

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import io.github.mangi.eta.data.repository.DefaultSecretVaultCipher
import io.github.mangi.eta.data.repository.SecretVaultCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/*
 * WorkBuddy 会话的本地加密存储。
 *
 * 会话列表 JSON（含 accessToken / refreshToken）整体经 [SecretVaultCipher]（AES-GCM，
 * 默认复用 [DefaultSecretVaultCipher]：优先 AndroidKeyStore，Keystore 不可用时兜底）
 * 加密后写入 SharedPreferences `eta_workbuddy_auth_v1`，密钥别名独立于用户秘钥保险箱。
 */

/** 持久化载荷：单键存整表，避免多键部分写坏导致列表撕裂。 */
@Serializable
internal data class WorkBuddyAuthSnapshot(val sessions: List<WorkBuddySession> = emptyList())

/** WorkBuddy 会话加密存储（进程级单例）。 */
internal object WorkBuddyAuthStore {

    /** 可注入的密码器；默认复用秘钥保险箱同款 [DefaultSecretVaultCipher]。 */
    @Volatile
    private var cipher: SecretVaultCipher = DefaultSecretVaultCipher(KEY_ALIAS)

    private val storeJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val sessionsState = MutableStateFlow<List<WorkBuddySession>>(emptyList())

    /** 当前内存中的会话列表（按 `updatedAtMs` 降序，同毫秒按 id 字典序保证稳定）。 */
    val sessionsFlow: StateFlow<List<WorkBuddySession>> = sessionsState.asStateFlow()

    /**
     * 初始化：加载磁盘上的加密快照并填充 [sessionsFlow]。
     * 密文不可解或 JSON 损坏时按空列表处理（视为登录态失效）。
     */
    fun init(context: Context) {
        sessionsState.value = sortSessions(readSnapshot(context).sessions)
    }

    /** 直接读取磁盘快照（不依赖 [init]），并同步内存流。 */
    fun listSessions(context: Context): List<WorkBuddySession> {
        val sessions = sortSessions(readSnapshot(context).sessions)
        sessionsState.value = sessions
        return sessions
    }

    /** 按 id 查找会话；不存在返回 null。 */
    fun getSession(context: Context, sessionId: String): WorkBuddySession? =
        listSessions(context).firstOrNull { it.id == sessionId }

    /** 写入或覆盖会话（按 [WorkBuddySession.id] 去重），并刷新内存流。 */
    fun upsertSession(context: Context, session: WorkBuddySession): WorkBuddySession {
        val merged = sortSessions(
            listSessions(context).filterNot { it.id == session.id } + session,
        )
        writeSnapshot(context, merged)
        sessionsState.value = merged
        return session
    }

    /** 删除会话；id 不存在时为幂等空操作。 */
    fun deleteSession(context: Context, sessionId: String) {
        val merged = listSessions(context).filterNot { it.id == sessionId }
        writeSnapshot(context, merged)
        sessionsState.value = merged
    }

    /** 单测注入轻量密码器，避免依赖真实 AndroidKeyStore。 */
    @VisibleForTesting
    internal fun setCipherForTests(cipher: SecretVaultCipher) {
        this.cipher = cipher
    }

    private fun sortSessions(sessions: List<WorkBuddySession>): List<WorkBuddySession> =
        sessions.sortedWith(
            compareByDescending<WorkBuddySession> { it.updatedAtMs }.thenBy { it.id },
        ).distinctBy { it.id }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun readSnapshot(context: Context): WorkBuddyAuthSnapshot {
        val raw = preferences(context).getString(SNAPSHOT_KEY, null)?.takeIf { it.isNotBlank() }
            ?: return WorkBuddyAuthSnapshot()
        val plain = cipher.decrypt(raw) ?: return WorkBuddyAuthSnapshot()
        return runCatching { storeJson.decodeFromString<WorkBuddyAuthSnapshot>(plain) }
            .getOrDefault(WorkBuddyAuthSnapshot())
    }

    private fun writeSnapshot(context: Context, sessions: List<WorkBuddySession>) {
        val plain = storeJson.encodeToString(WorkBuddyAuthSnapshot(sessions))
        val encrypted = cipher.encrypt(plain)
        check(
            preferences(context).edit().putString(SNAPSHOT_KEY, encrypted).commit(),
        ) { "WorkBuddy 会话保存失败" }
    }

    const val PREFERENCES_NAME = "eta_workbuddy_auth_v1"
    const val SNAPSHOT_KEY = "sessions_json_encrypted"
    private const val KEY_ALIAS = "eta_workbuddy_auth_v1"
}

package io.github.mangi.eta.agent.terminal.linux

import android.content.SharedPreferences
import io.github.mangi.eta.config.Prefs
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** 一条共享文件夹配置：Android 侧目录 [sourcePath] 在 Linux 环境中出现在 /workspace/mounts/[name]。 */
internal data class SharedFolderMount(
    val name: String,
    val sourcePath: String,
)

/**
 * 共享文件夹配置的持久化与校验。
 *
 * 挂载不在 Android 全局执行：每个 Linux 会话在自己的 mount namespace 建立时按当前配置做 bind mount，
 * 因此配置改动对下一条命令/下一个会话生效，不留需要卸载或重启后清理的全局状态。
 * 配置存于 localAgent SharedPreferences（JSON），执行路径同步读取。
 */
internal object SharedFolderMounts {
    const val PREFS_KEY = "linux_shared_mounts"
    const val MAX_MOUNTS = 16
    const val LINUX_MOUNTS_ROOT = "/workspace/mounts"
    const val ANDROID_MOUNTS_ROOT = "/data/local/tmp/eta/mounts"

    private val NAME_PATTERN = Regex("[A-Za-z0-9._-]{1,48}")

    /** 挂载源禁区：系统关键树、workspace 自身（环境里本就完整可见）与 /。 */
    private val FORBIDDEN_ROOTS = listOf(
        "/",
        "/proc",
        "/sys",
        "/dev",
        "/system",
        "/vendor",
        "/apex",
        "/product",
        "/data/local/tmp/eta",
    )

    private val PUBLIC_STORAGE_ROOTS = listOf(
        "/sdcard", "/storage", "/data/media", "/mnt/sdcard", "/mnt/media_rw", "/mnt/runtime", "/mnt/user",
        "/mnt/pass_through", "/mnt/installer", "/mnt/androidwritable", "/mnt/shell/emulated",
    )

    fun isPublicStorage(path: String): Boolean =
        PUBLIC_STORAGE_ROOTS.any { path == it || path.startsWith("$it/") }

    fun runtimeForbiddenSourcePatterns(publicStorageGranted: Boolean): String =
        (FORBIDDEN_ROOTS + if (publicStorageGranted) emptyList() else PUBLIC_STORAGE_ROOTS)
            .joinToString("|") { if (it == "/") it else "$it|$it/*" }

    enum class SourceError {
        INVALID_PATH,
        FORBIDDEN_ROOT,
        DUPLICATE,
    }

    enum class NameError {
        INVALID,
        DUPLICATE,
    }

    fun current(preferences: SharedPreferences? = Prefs.localAgentPreferences()): List<SharedFolderMount> {
        val json = runCatching { preferences?.getString(PREFS_KEY, null) }.getOrNull()
        return decode(json.orEmpty())
    }

    fun save(
        mounts: List<SharedFolderMount>,
        preferences: SharedPreferences? = Prefs.localAgentPreferences(),
    ): Boolean {
        val prefs = preferences ?: return false
        return runCatching { prefs.edit().putString(PREFS_KEY, encode(mounts)).commit() }.getOrDefault(false)
    }

    /** 词法归一化：不解析符号链接，保留用户选择时的路径形态（/sdcard 不被改写）。 */
    fun normalizeSourcePath(raw: String): String? {
        if (raw.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        val trimmed = raw.trim()
        if (!trimmed.startsWith("/")) return null
        val segments = mutableListOf<String>()
        trimmed.split('/').forEach { segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeAt(segments.lastIndex)
                else -> segments += segment
            }
        }
        if (segments.isEmpty()) return null
        return "/" + segments.joinToString("/")
    }

    fun validateSource(
        sourcePath: String,
        existing: List<SharedFolderMount>,
        extraForbiddenRoots: List<String> = emptyList(),
    ): SourceError? {
        val normalized = normalizeSourcePath(sourcePath) ?: return SourceError.INVALID_PATH
        // PRoot 用冒号分隔源与目标，源路径中的冒号会改变参数的含义。
        if (':' in sourcePath) return SourceError.INVALID_PATH
        val forbidden = FORBIDDEN_ROOTS + extraForbiddenRoots.mapNotNull(::normalizeSourcePath)
        if (forbidden.any { normalized == it || normalized.startsWith("$it/") }) {
            return SourceError.FORBIDDEN_ROOT
        }
        if (existing.any { it.sourcePath == normalized }) return SourceError.DUPLICATE
        return null
    }

    fun validateName(name: String, existing: List<SharedFolderMount>): NameError? {
        val trimmed = name.trim()
        if (!NAME_PATTERN.matches(trimmed) || trimmed == "." || trimmed == "..") return NameError.INVALID
        if (existing.any { it.name == trimmed }) return NameError.DUPLICATE
        return null
    }

    /**
     * 运行期二次校验：反序列化、proot 参数拼装与 chroot 挂载脚本共用同一入口。
     *
     * 统一执行词法归一化、源路径禁区、名称合法性与重名去重；源路径已存在时额外校验
     * [File.canonicalPath]，防止 symlink 指向 /、/proc、/system 等敏感目录绕过词法校验。
     * 不存在的路径只做纯字符串校验，保持配置界面与单测的原有语义。
     *
     * 通过返回 null；否则返回错误标签（仅用于区分原因，不参与命令拼接）。
     * 校验通过后把名称写入 [seenNames]，调用方按同一集合逐条去重。
     * [canonicalPathOf] 默认返回已存在路径的真实路径，供单测注入伪造的 symlink 目标。
     */
    fun isSafeRuntimeMount(
        mount: SharedFolderMount,
        seenNames: MutableSet<String>,
        extraForbiddenRoots: List<String> = emptyList(),
        canonicalPathOf: (String) -> String? = ::canonicalPathIfExists,
    ): String? {
        if (validateSource(mount.sourcePath, emptyList(), extraForbiddenRoots) != null) return "invalid-source"
        val normalized = normalizeSourcePath(mount.sourcePath) ?: return "invalid-source"
        val canonical = canonicalPathOf(normalized)
        if (canonical != null && validateSource(canonical, emptyList(), extraForbiddenRoots) != null) {
            return "invalid-source"
        }
        if (validateName(mount.name, emptyList()) != null) return "invalid-name"
        return if (seenNames.add(mount.name.trim())) null else "duplicate-name"
    }

    /** 已存在路径返回真实路径；不存在返回 null（保持纯字符串校验）；解析失败返回空串按非法拒绝。 */
    private fun canonicalPathIfExists(path: String): String? {
        val file = File(path)
        return runCatching { if (file.exists()) file.canonicalPath else null }.getOrDefault("")
    }

    /** 从源目录 basename 推导默认挂载名；非 ASCII 字符剔除后为空时退化为 share。 */
    fun defaultName(sourcePath: String): String {
        val base = sourcePath.trimEnd('/').substringAfterLast('/').trim()
        val candidate = base.filter { char ->
            char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
                char == '.' || char == '_' || char == '-'
        }.take(48)
        return candidate.ifBlank { "share" }
    }

    fun encode(mounts: List<SharedFolderMount>): String {
        val array = JSONArray()
        mounts.forEach { mount ->
            array.put(
                JSONObject()
                    .put("name", mount.name)
                    .put("source", mount.sourcePath)
            )
        }
        return array.toString()
    }

    /** 解码失败或条目不合法时跳过该条目；整体损坏返回空列表。 */
    fun decode(json: String): List<SharedFolderMount> {
        if (json.isBlank()) return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val mounts = mutableListOf<SharedFolderMount>()
        val seenNames = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val item = runCatching { array.getJSONObject(index) }.getOrNull() ?: continue
            val source = item.opt("source") as? String ?: continue
            val name = item.opt("name") as? String ?: continue
            val normalized = normalizeSourcePath(source) ?: continue
            if (mounts.any { it.sourcePath == normalized }) continue
            val mount = SharedFolderMount(name = name, sourcePath = source)
            // 存储可能被外部改写：解码阶段按运行期同一套规则拒绝禁区路径、非法名称与重名。
            if (isSafeRuntimeMount(mount, seenNames) != null) continue
            mounts += mount.copy(name = name.trim(), sourcePath = normalized)
            if (mounts.size == MAX_MOUNTS) break
        }
        return mounts
    }
}

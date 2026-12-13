package io.github.mangi.eta.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/*
 * 用户级加密秘钥保险箱。
 *
 * 索引元数据（alias / note / updatedAt）以 JSON 数组保存在独立 SharedPreferences，
 * 每个秘钥值单独以 `secret_<alias>` 为键、经 SecretVaultCipher 加密后写入同一偏好文件。
 * 该偏好文件与 EtaBackupDocument 完全无关，因此常规 JSON 备份不会带出任何秘钥。
 */

/** 值加解密抽象：真机走 AndroidKeyStore，单测可注入纯 JVM 实现。 */
internal interface SecretVaultCipher {
    fun encrypt(plain: String): String

    fun decrypt(encoded: String): String?
}

/** 索引条目：只包含元数据，绝不含明文或密文。 */
@Serializable
internal data class SecretVaultEntry(
    val alias: String,
    val note: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

internal data class SecretResolveResult(
    val resolvedText: String,
    val missingAliases: List<String>,
    val resolvedValues: List<String>,
)

/** AndroidKeyStore AES-GCM 实现：12B IV + 128-bit Tag + `Base64.NO_WRAP`。 */
internal class AndroidKeyStoreCipher(private val keyAlias: String) : SecretVaultCipher {
    private val key: SecretKey by lazy { loadOrCreateKey() }

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val payload = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    override fun decrypt(encoded: String): String? = runCatching {
        val payload = Base64.decode(encoded, Base64.NO_WRAP)
        require(payload.size > GCM_IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(GCM_TAG_BITS, payload, 0, GCM_IV_BYTES),
        )
        cipher.doFinal(payload, GCM_IV_BYTES, payload.size - GCM_IV_BYTES).toString(Charsets.UTF_8)
    }.getOrNull()

    private fun loadOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val KEY_SIZE_BITS = 256
    }
}

/**
 * 无 AndroidKeyStore 环境（Robolectric / 桌面 JVM）下的轻量兜底实现。
 *
 * 密钥为进程内随机生成，不落盘也不写进产物；进程重启后旧密文不可解，
 * 因此只在 Keystore 不可用时启用，保证单测稳定运行。
 */
internal class JvmSecretVaultCipher : SecretVaultCipher {
    private val key: SecretKey by lazy {
        SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
    }

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val payload = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return java.util.Base64.getEncoder().encodeToString(payload)
    }

    override fun decrypt(encoded: String): String? = runCatching {
        val payload = java.util.Base64.getDecoder().decode(encoded)
        require(payload.size > GCM_IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(GCM_TAG_BITS, payload, 0, GCM_IV_BYTES),
        )
        cipher.doFinal(payload, GCM_IV_BYTES, payload.size - GCM_IV_BYTES).toString(Charsets.UTF_8)
    }.getOrNull()

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}

/**
 * 默认密码器：优先使用 AndroidKeyStore，自检（加解密一次探针）失败时自动切到 [JvmSecretVaultCipher]。
 * 委托只解析一次，避免同一份数据一半用 Keystore、一半用兜底密钥导致无法解密。
 */
internal class DefaultSecretVaultCipher(private val keyAlias: String) : SecretVaultCipher {
    private val delegate: SecretVaultCipher by lazy { resolveDelegate() }

    override fun encrypt(plain: String): String = delegate.encrypt(plain)

    override fun decrypt(encoded: String): String? = delegate.decrypt(encoded)

    private fun resolveDelegate(): SecretVaultCipher {
        val keyStoreCipher = AndroidKeyStoreCipher(keyAlias)
        return runCatching<SecretVaultCipher> {
            check(keyStoreCipher.decrypt(keyStoreCipher.encrypt(PROBE)) == PROBE) {
                "AndroidKeyStore 自检失败"
            }
            keyStoreCipher
        }.getOrElse { JvmSecretVaultCipher() }
    }

    private companion object {
        const val PROBE = "eta-user-secret-vault-probe-v1"
    }
}

internal class SecretVaultRepository(
    private val cipher: SecretVaultCipher = DefaultSecretVaultCipher(DEFAULT_KEY_ALIAS),
) {
    /** 按 `updatedAt` 降序返回全部索引条目（同毫秒时按别名字典序，保证稳定）。 */
    @Synchronized
    fun listEntries(context: Context): List<SecretVaultEntry> =
        readIndex(preferences(context))
            .sortedWith(compareByDescending<SecretVaultEntry> { it.updatedAt }.thenBy { it.alias })

    /** 读取明文；别名不存在或密文不可解时返回 null。 */
    @Synchronized
    fun getSecret(context: Context, alias: String): String? {
        val normalized = requireAlias(alias)
        val encoded = preferences(context).getString(secretKey(normalized), null) ?: return null
        return cipher.decrypt(encoded)?.takeIf { it.isNotBlank() }
    }

    /** 写入或覆盖一个秘钥；值不能为空白。 */
    @Synchronized
    fun putSecret(context: Context, alias: String, value: String, note: String = "") {
        val normalized = requireAlias(alias)
        require(value.isNotBlank()) { "秘钥值不能为空" }
        val prefs = preferences(context)
        val encrypted = cipher.encrypt(value)
        val entry = SecretVaultEntry(
            alias = normalized,
            note = note.trim(),
            updatedAt = System.currentTimeMillis(),
        )
        val index = readIndex(prefs).filterNot { it.alias == normalized } + entry
        check(
            prefs.edit()
                .putString(secretKey(normalized), encrypted)
                .putString(INDEX_KEY, vaultJson.encodeToString(index))
                .commit(),
        ) { "秘钥保存失败" }
    }

    /** 删除秘钥与其索引条目；别名不存在时为幂等空操作。 */
    @Synchronized
    fun deleteSecret(context: Context, alias: String) {
        val normalized = requireAlias(alias)
        val prefs = preferences(context)
        val index = readIndex(prefs).filterNot { it.alias == normalized }
        check(
            prefs.edit()
                .remove(secretKey(normalized))
                .putString(INDEX_KEY, vaultJson.encodeToString(index))
                .commit(),
        ) { "秘钥删除失败" }
    }

    /** 把 `{{secret:alias}}` 替换成明文；未知别名保持原样并去重保序记录。 */
    @Synchronized
    fun resolvePlaceholders(context: Context, template: String): SecretResolveResult {
        if (template.isEmpty()) return SecretResolveResult(template, emptyList(), emptyList())
        val resolvedValues = mutableListOf<String>()
        val missingAliases = LinkedHashSet<String>()
        val resolvedText = PLACEHOLDER_PATTERN.replace(template) { match ->
            val alias = match.groupValues[1]
            val value = runCatching { getSecret(context, alias) }.getOrNull()
            if (value == null) {
                missingAliases += alias
                match.value
            } else {
                resolvedValues += value
                value
            }
        }
        return SecretResolveResult(resolvedText, missingAliases.toList(), resolvedValues)
    }

    /** 把文本中出现的全部已存秘钥明文替换为 `***`。 */
    @Synchronized
    fun redactText(context: Context, text: String): String {
        if (text.isEmpty()) return text
        val prefs = preferences(context)
        val secrets = readIndex(prefs).mapNotNull { entry ->
            prefs.getString(secretKey(entry.alias), null)?.let { cipher.decrypt(it) }
        }
        return redactValues(text, secrets)
    }

    /** 按长度降序脱敏：只处理非空且长度 >= 4 的秘密值，避免误伤短串。 */
    @Synchronized
    fun redactValues(text: String, secretValues: Collection<String>): String {
        if (text.isEmpty()) return text
        val candidates = secretValues
            .filter { it.isNotBlank() && it.length >= MIN_REDACT_LENGTH }
            .distinct()
            .sortedByDescending { it.length }
        if (candidates.isEmpty()) return text
        var result = text
        for (secret in candidates) {
            if (result.contains(secret)) result = result.replace(secret, REDACTION)
        }
        return result
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun readIndex(prefs: SharedPreferences): List<SecretVaultEntry> {
        val raw = prefs.getString(INDEX_KEY, null)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { vaultJson.decodeFromString<List<SecretVaultEntry>>(raw) }
            .getOrDefault(emptyList())
            .filter { ALIAS_PATTERN.matches(it.alias) }
            .distinctBy { it.alias }
    }

    private fun requireAlias(raw: String): String {
        val normalized = raw.trim()
        require(ALIAS_PATTERN.matches(normalized)) {
            "秘钥别名非法：仅允许 1-48 位字母、数字、下划线、点和连字符"
        }
        return normalized
    }

    private fun secretKey(alias: String): String = "secret_$alias"

    companion object {
        const val PREFERENCES_NAME = "eta_user_secret_vault_v1"
        const val INDEX_KEY = "vault_index_json"

        private val defaultStore: SecretVaultRepository by lazy { SecretVaultRepository() }

        fun listEntries(context: Context): List<SecretVaultEntry> = defaultStore.listEntries(context)

        fun getSecret(context: Context, alias: String): String? = defaultStore.getSecret(context, alias)

        fun putSecret(context: Context, alias: String, value: String, note: String = "") =
            defaultStore.putSecret(context, alias, value, note)

        fun deleteSecret(context: Context, alias: String) = defaultStore.deleteSecret(context, alias)

        fun resolvePlaceholders(context: Context, template: String): SecretResolveResult =
            defaultStore.resolvePlaceholders(context, template)

        fun redactText(context: Context, text: String): String = defaultStore.redactText(context, text)

        fun redactValues(text: String, secretValues: Collection<String>): String =
            defaultStore.redactValues(text, secretValues)

        /** 单测注入纯接口实现，避免 Robolectric 下依赖真实 AndroidKeyStore。 */
        @VisibleForTesting
        internal fun createStoreForTests(
            context: Context,
            cipher: SecretVaultCipher,
        ): SecretVaultRepository =
            // 先对给定上下文读一次索引，顺带预热偏好文件（Robolectric 首次访问才会创建目录）。
            SecretVaultRepository(cipher).also { it.listEntries(context) }
    }
}

private const val DEFAULT_KEY_ALIAS = "eta_user_secret_vault_v1"
private const val REDACTION = "***"
private const val MIN_REDACT_LENGTH = 4

private val ALIAS_PATTERN = Regex("[A-Za-z0-9_.-]{1,48}")
private val PLACEHOLDER_PATTERN = Regex("""\{\{\s*secret:([A-Za-z0-9_.-]+)\s*\}\}""")

private val vaultJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

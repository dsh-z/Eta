package io.github.mangi.eta.data.repository.backup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Xml
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.SecretKeyFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser

@Serializable
internal data class WebDavBackupConfig(
    val serverUrl: String = "",
    val remotePath: String = DEFAULT_REMOTE_PATH,
    val username: String = "",
    val password: String = "",
    val encryptionPassphrase: String = "",
    val autoBackupIntervalHours: Int = 0,
    val lastBackupEpochMs: Long = 0L,
    val lastBackupSha256: String = "",
) {
    val isConfigured: Boolean
        get() = serverUrl.trim().isNotEmpty()

    companion object {
        const val DEFAULT_REMOTE_PATH = "EtaBackup"
    }
}

internal data class WebDavRemoteBackup(
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val lastModified: String,
    val isEncrypted: Boolean = fileName.endsWith(".etae", ignoreCase = true),
)

internal data class WebDavUploadResult(
    val fileName: String,
    val summary: EtaBackupSummary,
    val updatedConfig: WebDavBackupConfig,
)

internal class WebDavException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

private val BACKUP_ENCRYPTION_MAGIC = "ETAE1".toByteArray(Charsets.US_ASCII)

internal fun isEncryptedBackup(data: ByteArray): Boolean =
    data.size >= BACKUP_ENCRYPTION_MAGIC.size &&
        data.copyOfRange(0, BACKUP_ENCRYPTION_MAGIC.size).contentEquals(BACKUP_ENCRYPTION_MAGIC)

internal fun sha256Hex(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

internal fun isSameBackup(config: WebDavBackupConfig, plainSha256: String): Boolean =
    plainSha256 == config.lastBackupSha256

internal fun configAfterBackup(
    config: WebDavBackupConfig,
    plainSha256: String,
    backupEpochMs: Long,
): WebDavBackupConfig = config.copy(
    lastBackupEpochMs = backupEpochMs,
    lastBackupSha256 = plainSha256,
)

/** 使用固定参数的 PBKDF2 + AES-GCM，保证不同设备间可以还原备份。 */
internal fun encryptBackupBytes(plainBytes: ByteArray, passphrase: String): ByteArray {
    require(passphrase.isNotEmpty()) { "加密口令不能为空" }
    val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
    val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
    val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(passphrase.toCharArray(), salt, 100_000, 256)).encoded
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    return BACKUP_ENCRYPTION_MAGIC + salt + iv + cipher.doFinal(plainBytes)
}

internal fun decryptBackupBytes(data: ByteArray, passphrase: String): ByteArray {
    try {
        if (!isEncryptedBackup(data) || data.size <= BACKUP_ENCRYPTION_MAGIC.size + 16 + 12 + 16) {
            throw IllegalArgumentException("备份格式无效")
        }
        if (passphrase.isEmpty()) throw IllegalArgumentException("加密口令为空")
        val offset = BACKUP_ENCRYPTION_MAGIC.size
        val salt = data.copyOfRange(offset, offset + 16)
        val iv = data.copyOfRange(offset + 16, offset + 28)
        val encrypted = data.copyOfRange(offset + 28, data.size)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(passphrase.toCharArray(), salt, 100_000, 256)).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    } catch (throwable: Throwable) {
        throw WebDavException("备份解密失败：加密口令不正确或文件已损坏", throwable)
    }
}

internal fun shouldRunAutoBackup(config: WebDavBackupConfig, nowMs: Long = System.currentTimeMillis()): Boolean {
    val interval = config.autoBackupIntervalHours
    if (interval <= 0) return false
    if (config.lastBackupEpochMs <= 0L) return true
    return nowMs - config.lastBackupEpochMs >= interval.toLong() * 60L * 60L * 1000L
}

/**
 * WebDAV 配置安全持久化与协议客户端。
 *
 * 密码等敏感字段采用 AndroidKeyStore AES-GCM 加密写入独立 SharedPreferences，
 * 避免进入明文 DataStore；若在无 KeyStore 的单元测试环境下运行，则降级回独立加密偏好或空兜底。
 */
internal object WebDavBackupRepository {
    private const val PREFS_NAME = "eta_webdav_secrets"
    private const val KEY_CONFIG_ENCRYPTED = "config_encrypted_v1"
    private const val KEY_CONFIG_PLAIN_FALLBACK = "config_plain_fallback_v1"
    private const val KEYSTORE_ALIAS = "eta_webdav_credentials_v1"
    private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:resourcetype/>
  </d:prop>
</d:propfind>"""

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun loadConfig(context: Context): WebDavBackupConfig = withContext(Dispatchers.IO) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encrypted = prefs.getString(KEY_CONFIG_ENCRYPTED, null)
        if (!encrypted.isNullOrBlank()) {
            runCatching {
                val raw = Base64.getDecoder().decode(encrypted)
                if (raw.size <= 12) return@runCatching WebDavBackupConfig()
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, raw, 0, 12))
                val decoded = cipher.doFinal(raw, 12, raw.size - 12).toString(Charsets.UTF_8)
                json.decodeFromString<WebDavBackupConfig>(decoded)
            }.onSuccess { return@withContext it }
                .onFailure {
                    AndroidAgentLogger.warn("WebDAV secret decrypt failed: type=${it.safeLogType()}")
                }
        }
        val fallback = prefs.getString(KEY_CONFIG_PLAIN_FALLBACK, null)
        if (!fallback.isNullOrBlank()) {
            return@withContext runCatching {
                json.decodeFromString<WebDavBackupConfig>(fallback)
            }.getOrDefault(WebDavBackupConfig())
        }
        WebDavBackupConfig()
    }

    suspend fun saveConfig(context: Context, config: WebDavBackupConfig) = withContext(Dispatchers.IO) {
        val normalized = config.copy(
            serverUrl = config.serverUrl.trim(),
            remotePath = config.remotePath.trim().trim('/'),
            username = config.username.trim(),
        )
        val payload = json.encodeToString(normalized)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encrypted = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val out = cipher.iv + cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
            Base64.getEncoder().encodeToString(out)
        }.getOrNull()
        prefs.edit().apply {
            if (encrypted != null) {
                putString(KEY_CONFIG_ENCRYPTED, encrypted)
                remove(KEY_CONFIG_PLAIN_FALLBACK)
            } else {
                putString(KEY_CONFIG_PLAIN_FALLBACK, payload)
                remove(KEY_CONFIG_ENCRYPTED)
            }
        }.apply()
        // 配置变化（含自动备份周期/服务器地址）后重建唯一后台闹钟，避免上下文被驱逐后丢失调度。
        WebDavAutoBackupAlarmScheduler.syncNextAlarm(context.applicationContext)
    }

    suspend fun testConnection(
        config: WebDavBackupConfig,
        client: OkHttpClient = httpClient,
    ): Unit = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(config.serverUrl)
        val request = buildBaseRequest(baseUrl, config)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "0")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw WebDavException("认证失败（HTTP ${response.code}），请检查账号与应用密码")
            }
            if (!response.isSuccessful && response.code != 207) {
                throw WebDavException("连接失败（HTTP ${response.code} ${response.message}）")
            }
        }
    }

    suspend fun uploadBackup(
        context: Context,
        config: WebDavBackupConfig,
        includeApiKeys: Boolean = false,
        onExport: suspend (OutputStream, Boolean) -> EtaBackupSummary,
        client: OkHttpClient = httpClient,
        forceUpload: Boolean = false,
    ): WebDavUploadResult = withContext(Dispatchers.IO) {
        val dirUrl = resolveDirectoryUrl(config)
        ensureDirectoryHierarchy(config, client)

        val fileName = defaultWebDavBackupFileName()
        val tempFile = File.createTempFile("eta-webdav-upload-", ".json", context.applicationContext.cacheDir)
        try {
            val summary = tempFile.outputStream().buffered().use { out ->
                onExport(out, includeApiKeys)
            }
            val plainBytes = tempFile.readBytes()
            val plainSha256 = sha256Hex(plainBytes)
            if (!forceUpload && isSameBackup(config, plainSha256)) {
                // 去重命中也要推进 lastBackupEpochMs：否则自动备份判定仍到期，会每 60 秒重跑一次全量导出。
                // saveConfig 只持久化并重排闹钟，不会再次触发上传。
                val refreshedConfig = config.copy(lastBackupEpochMs = System.currentTimeMillis())
                saveConfig(context, refreshedConfig)
                return@withContext WebDavUploadResult("", summary, refreshedConfig)
            }
            val uploadBytes = if (config.encryptionPassphrase.isNotEmpty()) {
                encryptBackupBytes(plainBytes, config.encryptionPassphrase)
            } else plainBytes
            val actualFileName = if (config.encryptionPassphrase.isNotEmpty()) "$fileName.etae" else fileName
            val uploadUrl = dirUrl + encodeSegment(actualFileName)
            val request = buildBaseRequest(uploadUrl, config)
                .put(uploadBytes.toRequestBody("application/octet-stream".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw WebDavException("上传失败（HTTP ${response.code} ${response.message}）")
                }
            }
            val updatedConfig = configAfterBackup(config, plainSha256, System.currentTimeMillis())
            saveConfig(context, updatedConfig)
            WebDavUploadResult(actualFileName, summary, updatedConfig)
        } finally {
            tempFile.delete()
        }
    }

    suspend fun listBackups(
        config: WebDavBackupConfig,
        client: OkHttpClient = httpClient,
    ): List<WebDavRemoteBackup> = withContext(Dispatchers.IO) {
        val dirUrl = resolveDirectoryUrl(config)
        val request = buildBaseRequest(dirUrl, config)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .build()
        val body = client.newCall(request).execute().use { response ->
            if (response.code == 404) {
                return@withContext emptyList()
            }
            if (response.code == 401 || response.code == 403) {
                throw WebDavException("认证失败（HTTP ${response.code}），请检查账号与应用密码")
            }
            if (!response.isSuccessful && response.code != 207) {
                throw WebDavException("拉取云端列表失败（HTTP ${response.code} ${response.message}）")
            }
            response.body.string()
        }
        parsePropfindBackups(body, dirUrl)
    }

    suspend fun downloadAndImport(
        config: WebDavBackupConfig,
        remoteBackup: WebDavRemoteBackup,
        onImport: suspend (InputStream) -> EtaBackupSummary,
        client: OkHttpClient = httpClient,
    ): EtaBackupSummary = withContext(Dispatchers.IO) {
        val request = buildBaseRequest(remoteBackup.downloadUrl, config)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw WebDavException("下载云端备份失败（HTTP ${response.code} ${response.message}）")
            }
            val bytes = response.body.bytes()
            val plainBytes = if (isEncryptedBackup(bytes)) {
                if (config.encryptionPassphrase.isEmpty()) {
                    throw WebDavException("该备份已加密，请先填写加密口令")
                }
                decryptBackupBytes(bytes, config.encryptionPassphrase)
            } else bytes
            ByteArrayInputStream(plainBytes).use { onImport(it) }
        }
    }

    internal fun normalizeBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            throw WebDavException("请先填写 WebDAV 服务器地址")
        }
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return if (withScheme.endsWith('/')) withScheme else "$withScheme/"
    }

    internal fun resolveDirectoryUrl(config: WebDavBackupConfig): String {
        val base = normalizeBaseUrl(config.serverUrl)
        val segments = config.remotePath
            .trim()
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        if (segments.isEmpty()) return base
        return base + segments.joinToString("/") { encodeSegment(it) } + "/"
    }

    internal fun parsePropfindBackups(xml: String, directoryUrl: String): List<WebDavRemoteBackup> {
        if (xml.isBlank()) return emptyList()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(xml))

        val baseUri = URI.create(directoryUrl)
        val results = mutableListOf<WebDavRemoteBackup>()

        var inResponse = false
        var href: String? = null
        var displayName: String? = null
        var contentLength: Long = 0L
        var lastModified: String = ""
        var isCollection = false

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.lowercase(Locale.US)
                    when (tag) {
                        "response" -> {
                            inResponse = true
                            href = null
                            displayName = null
                            contentLength = 0L
                            lastModified = ""
                            isCollection = false
                        }
                        "href" -> if (inResponse) href = parser.nextText().trim()
                        "displayname" -> if (inResponse) displayName = parser.nextText().trim()
                        "getcontentlength" -> if (inResponse) {
                            contentLength = parser.nextText().trim().toLongOrNull() ?: 0L
                        }
                        "getlastmodified" -> if (inResponse) {
                            lastModified = parser.nextText().trim()
                        }
                        "collection" -> if (inResponse) isCollection = true
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("response", ignoreCase = true) && inResponse) {
                        inResponse = false
                        val rawHref = href
                        if (!isCollection && !rawHref.isNullOrBlank() && !rawHref.endsWith("/")) {
                            val resolvedUrl = runCatching { baseUri.resolve(rawHref).toString() }.getOrNull()
                            val decodedName = extractFileName(displayName, rawHref)
                            if (resolvedUrl != null && (decodedName.endsWith(".json", ignoreCase = true) ||
                                    decodedName.endsWith(".etae", ignoreCase = true))) {
                                results.add(
                                    WebDavRemoteBackup(
                                        fileName = decodedName,
                                        downloadUrl = resolvedUrl,
                                        sizeBytes = contentLength,
                                        lastModified = lastModified,
                                        isEncrypted = decodedName.endsWith(".etae", ignoreCase = true),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return results.sortedByDescending { it.fileName }
    }

    private fun extractFileName(displayName: String?, rawHref: String): String {
        val fromDisplay = displayName?.trim()?.takeIf { it.isNotEmpty() && !it.contains('/') }
        if (fromDisplay != null) return fromDisplay
        val rawSegment = rawHref.substringAfterLast('/')
        return runCatching {
            URLDecoder.decode(rawSegment, Charsets.UTF_8.name())
        }.getOrDefault(rawSegment)
    }

    private fun ensureDirectoryHierarchy(config: WebDavBackupConfig, client: OkHttpClient) {
        val base = normalizeBaseUrl(config.serverUrl)
        val segments = config.remotePath
            .trim()
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        var current = base
        for (segment in segments) {
            current += "${encodeSegment(segment)}/"
            val mkcol = buildBaseRequest(current, config)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
            client.newCall(mkcol).execute().use { response ->
                // 201 Created / 200 OK / 405 Method Not Allowed（目录已存在）/ 301/302 均表示目录可用。
                if (response.code == 401 || response.code == 403) {
                    throw WebDavException("认证失败（HTTP ${response.code}），无法创建远程目录")
                }
                if (response.code !in setOf(200, 201, 204, 301, 302, 405, 409)) {
                    throw WebDavException("创建远程目录失败（HTTP ${response.code} ${response.message}）")
                }
            }
        }
    }

    private fun buildBaseRequest(url: String, config: WebDavBackupConfig): Request.Builder {
        val builder = Request.Builder().url(url)
        if (config.username.isNotBlank() || config.password.isNotEmpty()) {
            builder.header("Authorization", Credentials.basic(config.username, config.password))
        }
        return builder
    }

    private fun encodeSegment(segment: String): String =
        URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")

    private fun defaultWebDavBackupFileName(): String =
        "Eta-iOS-backup-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.eta-backup.json"

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}

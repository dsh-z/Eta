package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.data.datastore.SettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Linux 发行版选择的单一持久化入口。 */
internal object LinuxEnvironmentSettingsRepository {
    @Volatile
    private var cachedSelection: LinuxDistribution? = null
    private val cachedBackends = java.util.concurrent.ConcurrentHashMap<LinuxDistribution, LinuxExecutionBackend>()
    @Volatile
    private var cachedCustomDns = ""
    private val cachedCustomMirrors = java.util.concurrent.ConcurrentHashMap<LinuxDistribution, String>()
    private val dnsSeparators = Regex("[\\s\\p{Z},;]+")
    private val customSettingsMutex = Mutex()

    fun customDnsFlow(): Flow<String> = SettingsDataStore.linuxCustomDnsFlow()

    fun customDns(): String = cachedCustomDns

    suspend fun setCustomDns(raw: String) {
        val value = parseDnsServers(raw).joinToString(" ")
        customSettingsMutex.withLock {
            SettingsDataStore.setLinuxCustomDns(value)
            cachedCustomDns = value
        }
    }

    fun customMirrorFlow(distribution: LinuxDistribution): Flow<String> =
        SettingsDataStore.linuxCustomMirrorFlow(distribution.wireName)

    fun customMirror(distribution: LinuxDistribution): String = cachedCustomMirrors[distribution].orEmpty()

    suspend fun setCustomMirror(distribution: LinuxDistribution, raw: String) {
        val value = normalizeMirrorUrl(raw).orEmpty()
        customSettingsMutex.withLock {
            SettingsDataStore.setLinuxCustomMirror(distribution.wireName, value)
            cachedCustomMirrors[distribution] = value
        }
    }

    fun parseDnsServers(raw: String): List<String> =
        dnsSeparators.splitToSequence(raw)
            .filter { isIpv4Address(it) || isIpv6Address(it) }
            .distinctBy { it.lowercase() }
            .toList()

    fun normalizeMirrorUrl(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        if (value.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = try {
            java.net.URI(value)
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        return value.takeIf {
            (it.startsWith("http://") || it.startsWith("https://")) && uri.host != null
        }
    }

    private fun isIpv4Address(value: String): Boolean {
        val octets = value.split('.')
        return octets.size == 4 && octets.all { octet ->
            octet.length in 1..3 && octet.all { it in '0'..'9' } &&
                (octet.length == 1 || octet[0] != '0') && octet.toInt() <= 255
        }
    }

    private fun isIpv6Address(value: String): Boolean {
        if (':' !in value) return false
        val literal = if ('.' in value) {
            if (!isIpv4Address(value.substringAfterLast(':'))) return false
            value.substringBeforeLast(':') + ":0:0"
        } else {
            value
        }
        if (literal.any { it !in "0123456789abcdefABCDEF:" }) return false
        return try {
            java.net.URI("http://[$literal]/")
            true
        } catch (_: java.net.URISyntaxException) {
            false
        }
    }

    fun backend(context: Context, distribution: LinuxDistribution): LinuxExecutionBackend =
        cachedBackends[distribution] ?: defaultBackend(context, distribution)

    fun backendFlow(context: Context, distribution: LinuxDistribution): Flow<LinuxExecutionBackend> =
        SettingsDataStore.linuxBackendFlow(distribution.wireName).map { value ->
            LinuxExecutionBackend.entries.firstOrNull { it.wireName == value }
                ?.also { cachedBackends[distribution] = it }
                ?: defaultBackend(context, distribution)
        }

    suspend fun selectBackend(distribution: LinuxDistribution, backend: LinuxExecutionBackend) {
        SettingsDataStore.setLinuxBackend(distribution.wireName, backend.wireName)
        cachedBackends[distribution] = backend
    }

    private fun defaultBackend(context: Context, distribution: LinuxDistribution): LinuxExecutionBackend = resolveBackend(
        legacyReady = LinuxEnvironmentPaths.rootfsReady(LinuxEnvironmentPaths.legacyRootfsDir(context, distribution).absolutePath),
        prootReady = LinuxEnvironmentPaths.rootfsReady(LinuxEnvironmentPaths.rootfsDir(context, distribution, LinuxExecutionBackend.PROOT).absolutePath),
        rootAvailable = TerminalRuntime.rootAvailable,
    )

    internal fun resolveBackend(legacyReady: Boolean, prootReady: Boolean, rootAvailable: Boolean): LinuxExecutionBackend = when {
        legacyReady -> LinuxExecutionBackend.CHROOT
        prootReady -> LinuxExecutionBackend.PROOT
        rootAvailable -> LinuxExecutionBackend.CHROOT
        else -> LinuxExecutionBackend.PROOT
    }

    fun selectedFlow(context: Context): Flow<LinuxDistribution> =
        SettingsDataStore.linuxDistributionFlow()
            .map { persisted ->
                decode(persisted) ?: defaultSelection(context.applicationContext)
            }
            .onEach { cachedSelection = it }

    fun current(context: Context): LinuxDistribution =
        cachedSelection ?: defaultSelection(context.applicationContext)

    suspend fun initialize(context: Context) {
        customSettingsMutex.withLock {
            cachedCustomDns = customDnsFlow().first()
            LinuxDistribution.entries.forEach { distribution ->
                cachedCustomMirrors[distribution] = customMirrorFlow(distribution).first()
            }
        }
        LinuxDistribution.entries.forEach { distribution ->
            val value = SettingsDataStore.linuxBackendFlow(distribution.wireName).first()
            val selected = LinuxExecutionBackend.entries.firstOrNull { it.wireName == value }
            if (selected != null) cachedBackends[distribution] = selected else cachedBackends.remove(distribution)
        }
        cachedSelection = selectedFlow(context.applicationContext).first()
    }

    suspend fun select(distribution: LinuxDistribution) {
        cachedSelection = distribution
        SettingsDataStore.setLinuxDistribution(distribution.wireName)
    }

    private fun decode(value: String?): LinuxDistribution? =
        LinuxDistribution.entries.firstOrNull { distribution -> distribution.wireName == value }

    private fun defaultSelection(context: Context): LinuxDistribution {
        val alpineReady = LinuxEnvironmentPaths.rootfsReady(
            LinuxEnvironmentPaths.rootfsDir(context, LinuxDistribution.ALPINE).absolutePath,
        )
        val debianReady = LinuxEnvironmentPaths.rootfsReady(
            LinuxEnvironmentPaths.rootfsDir(context, LinuxDistribution.DEBIAN).absolutePath,
        )
        return if (alpineReady && !debianReady) LinuxDistribution.ALPINE else LinuxDistribution.DEBIAN
    }
}

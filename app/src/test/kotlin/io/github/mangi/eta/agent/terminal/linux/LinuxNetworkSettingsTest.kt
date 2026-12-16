package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinuxNetworkSettingsTest {
    @Test
    fun parseDnsServersFiltersInvalidEntriesAndDeduplicatesInOrder() {
        assertEquals(
            listOf("1.1.1.1", "2001:DB8::1", "8.8.8.8"),
            LinuxEnvironmentSettingsRepository.parseDnsServers(
                " 1.1.1.1, 2001:DB8::1 256.0.0.1;8.8.8.8\n2001:db8::1 1.1.1.1 localhost ",
            ),
        )
        assertEquals(emptyList<String>(), LinuxEnvironmentSettingsRepository.parseDnsServers(" ,  "))
        assertEquals(emptyList<String>(), LinuxEnvironmentSettingsRepository.parseDnsServers("bad ::gg"))
    }

    @Test
    fun normalizeMirrorUrlAcceptsHttpAndHttpsAndTrimsTrailingSlashes() {
        assertEquals(
            "https://mirror.example/alpine",
            LinuxEnvironmentSettingsRepository.normalizeMirrorUrl(" https://mirror.example/alpine/// "),
        )
        assertEquals(
            "http://mirror.example:8080/debian",
            LinuxEnvironmentSettingsRepository.normalizeMirrorUrl("http://mirror.example:8080/debian"),
        )
        listOf("", "ftp://mirror.example", "https:///alpine", "https://mirror.example/a b").forEach {
            assertNull(LinuxEnvironmentSettingsRepository.normalizeMirrorUrl(it))
        }
    }

    @Test
    fun buildResolvConfContentUsesCustomServersOrDefaults() {
        assertEquals(
            "nameserver 9.9.9.9\nnameserver 2606:4700:4700::1111\n",
            RootlessLinuxInstaller.buildResolvConfContent("9.9.9.9, 2606:4700:4700::1111 invalid"),
        )
        val defaults = "nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 1.1.1.1\n"
        assertEquals(defaults, RootlessLinuxInstaller.buildResolvConfContent(""))
        assertEquals(defaults, RootlessLinuxInstaller.buildResolvConfContent("invalid"))
    }

    @Test
    fun effectiveApkMirrorUrlsPrioritizesCustomMirrorAndKeepsFallbacks() {
        val defaults = AlpineEnvironmentInstaller.APK_MIRROR_BASE_URLS
        val custom = "https://mirror.example/alpine"
        assertEquals(listOf(custom) + defaults, RootlessLinuxInstaller.effectiveApkMirrorUrls(" $custom/ "))
        assertEquals(defaults, RootlessLinuxInstaller.effectiveApkMirrorUrls("invalid"))
        assertEquals(defaults, RootlessLinuxInstaller.effectiveApkMirrorUrls(defaults.first() + "/"))
    }

    @Test
    fun effectiveAptMirrorsPrioritizesCustomArchiveAndKeepsSecurityAndFallbacks() {
        val defaults = DebianEnvironmentInstaller.APT_MIRRORS
        val custom = "https://mirror.example/debian"
        val mirrors = RootlessLinuxInstaller.effectiveAptMirrors(" $custom/ ")
        assertEquals(custom, mirrors.first().archiveBaseUrl)
        assertEquals("http://security.debian.org/debian-security", mirrors.first().securityBaseUrl)
        assertEquals(defaults, mirrors.drop(1))
        assertEquals(defaults, RootlessLinuxInstaller.effectiveAptMirrors("invalid"))

        val existingArchive = defaults.last().archiveBaseUrl
        val reordered = RootlessLinuxInstaller.effectiveAptMirrors(existingArchive + "/")
        assertEquals(
            listOf(existingArchive) + defaults.dropLast(1).map { it.archiveBaseUrl },
            reordered.map { it.archiveBaseUrl },
        )
    }
}

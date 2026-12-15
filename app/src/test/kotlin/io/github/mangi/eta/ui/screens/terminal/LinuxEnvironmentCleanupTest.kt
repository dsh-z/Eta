package io.github.mangi.eta.ui.screens.terminal

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxEnvironmentCleanupTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun file(root: File, relative: String, content: String = "x"): File =
        File(root, relative).apply {
            parentFile?.mkdirs()
            writeText(content)
        }

    /** 无权限平台（如未开启开发者模式的 Windows）无法创建符号链接，此时跳过相关断言。 */
    private fun symbolicLinkOrSkip(link: File, target: File) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath())
        } catch (error: Exception) {
            Assume.assumeNoException("当前环境无法创建符号链接，跳过符号链接防护测试", error)
        }
    }

    @Test fun removesStagingDirectoriesAndIncompleteCaches() {
        val filesDir = temporary.newFolder("files")
        val cacheDir = temporary.newFolder("cache")

        // 普通模式（terminal-user/proot）与 Root 模式（terminal）真实暂存目录。
        val prootStaging = File(filesDir, "terminal-user/proot/alpine/rootfs.installing")
        file(prootStaging, "etc/issue", "staging")
        file(prootStaging, "bin/sh", "staging")
        val chrootStaging = File(filesDir, "terminal/debian/rootfs.installing")
        file(chrootStaging, "etc/issue", "staging")

        // profiles/*.installing：环境内历史暂存与 linux-installer 缓存暂存。
        val environmentProfileStaging = File(filesDir, "terminal-user/proot/alpine/profiles/python.installing")
        file(environmentProfileStaging, "current/uv", "staging")
        val cachedProfileStaging = File(cacheDir, "linux-installer/profiles/apk-analysis.installing")
        file(cachedProfileStaging, "current/jadx", "staging")

        // 历史布局仍需兼容清理。
        val legacyRootfsInstalling = File(filesDir, "linux/rootfs.installing")
        file(legacyRootfsInstalling, "etc/issue", "staging")
        val legacyProfileStaging = File(filesDir, "linux/profiles/node.installing")
        file(legacyProfileStaging, "current/node", "staging")

        val artifacts = File(cacheDir, "linux-installer/artifacts")
        val partialArtifact = file(artifacts, "jadx.zip.part")
        val tempArtifact = file(artifacts, "apktool.jar.tmp")
        val completedArtifact = file(artifacts, "smali.jar", "verified")

        val rootDownload = file(cacheDir, "alpine-minirootfs.tar.gz.download")
        val rootPart = file(cacheDir, "debian-rootfs.tar.xz.part")
        val rootTemp = file(cacheDir, "node.tar.xz.tmp")
        val unrelatedCache = file(cacheDir, "keep-me.log", "keep")

        cleanupLinuxInstallArtifacts(filesDir, cacheDir)

        assertFalse("terminal-user/proot/*/rootfs.installing 应被递归删除", prootStaging.exists())
        assertFalse("terminal/*/rootfs.installing 应被递归删除", chrootStaging.exists())
        assertFalse("profiles/*.installing 应被删除", environmentProfileStaging.exists())
        assertFalse("linux-installer/profiles/*.installing 应被删除", cachedProfileStaging.exists())
        assertFalse("历史 linux/rootfs.installing 应被兼容清理", legacyRootfsInstalling.exists())
        assertFalse("历史 linux/profiles/*.installing 应被兼容清理", legacyProfileStaging.exists())
        assertFalse(partialArtifact.exists())
        assertFalse(tempArtifact.exists())
        assertFalse(rootDownload.exists())
        assertFalse(rootPart.exists())
        assertFalse(rootTemp.exists())

        assertTrue("已校验完成的缓存必须保留", completedArtifact.isFile)
        assertEquals("verified", completedArtifact.readText())
        assertTrue("与安装无关的缓存不得删除", unrelatedCache.isFile)
    }

    @Test fun preservesReadyRootfsAndCompletedCaches() {
        val filesDir = temporary.newFolder("files")
        val cacheDir = temporary.newFolder("cache")

        val prootRootfs = File(filesDir, "terminal-user/proot/alpine/rootfs")
        val prootMarker = file(prootRootfs, ".eta-environment-ready", "version=3.24")
        val busybox = file(prootRootfs, "bin/busybox", "binary")
        val nestedReadyFile = file(prootRootfs, "opt/eta/uv", "binary")

        val chrootRootfs = File(filesDir, "terminal/debian/rootfs")
        val chrootMarker = file(chrootRootfs, ".eta-environment-ready", "version=13")
        val chrootBusybox = file(chrootRootfs, "bin/bash", "binary")

        val legacyRootfs = File(filesDir, "linux/rootfs")
        val legacyMarker = file(legacyRootfs, ".eta-environment-ready", "version=3.24")

        // 激活失败后保留的可恢复旧环境不属于清理范围。
        val previous = File(filesDir, "terminal-user/proot/alpine/rootfs.previous")
        val previousMarker = file(previous, ".eta-environment-ready", "version=3.23")

        val completedCache = file(cacheDir, "linux-installer/artifacts/alpine-minirootfs.tar.gz", "complete")

        cleanupLinuxInstallArtifacts(filesDir, cacheDir)

        assertTrue("普通模式 rootfs 必须保留", prootRootfs.isDirectory)
        assertTrue(prootMarker.isFile)
        assertTrue(busybox.isFile)
        assertTrue(nestedReadyFile.isFile)
        assertEquals("version=3.24", prootMarker.readText())

        assertTrue("Root 模式 rootfs 必须保留", chrootRootfs.isDirectory)
        assertTrue(chrootMarker.isFile)
        assertTrue(chrootBusybox.isFile)
        assertEquals("version=13", chrootMarker.readText())

        assertTrue("历史 linux/rootfs 必须保留", legacyRootfs.isDirectory)
        assertTrue(legacyMarker.isFile)

        assertTrue("rootfs.previous 备份不得删除", previous.isDirectory)
        assertTrue(previousMarker.isFile)

        assertTrue("已完成缓存必须保留", completedCache.isFile)
        assertEquals("complete", completedCache.readText())
    }

    @Test fun keepsArtifactDirectoryWhenCompletedCacheRemains() {
        val filesDir = temporary.newFolder("files")
        val cacheDir = temporary.newFolder("cache")
        val artifacts = File(cacheDir, "linux-installer/artifacts")
        val completed = file(artifacts, "baksmali.jar", "complete")
        val partial = file(artifacts, "jadx.zip.part")

        cleanupLinuxInstallArtifacts(filesDir, cacheDir)

        assertFalse(partial.exists())
        assertTrue("仍有完整缓存时不得删除目录", artifacts.isDirectory)
        assertTrue(completed.isFile)
    }

    @Test fun toleratesMissingDirectories() {
        // 从未安装过环境时这些目录都不存在，清理不得抛异常，也不得创建新目录。
        val filesDir = File(temporary.root, "missing-files")
        val cacheDir = File(temporary.root, "missing-cache")

        cleanupLinuxInstallArtifacts(filesDir, cacheDir)

        assertFalse(filesDir.exists())
        assertFalse(cacheDir.exists())
    }

    @Test fun skipsSymbolicLinkDirectoriesInsteadOfFollowingThem() {
        val filesDir = temporary.newFolder("files")
        val cacheDir = temporary.newFolder("cache")
        val outside = temporary.newFolder("outside")

        // 链接目标里放着本应被清理的暂存与未完成缓存，用于验证清理没有跟随链接进入。
        // filesDir/terminal-user 与 cacheDir/linux-installer 都指向 outside，故按各自的相对布局准备。
        val outsideStaging = file(outside, "proot/alpine/rootfs.installing/etc/issue", "staging")
        val outsideProfileStaging = file(outside, "profiles/python.installing/current/uv")
        val outsideArtifact = file(outside, "artifacts/jadx.zip.part")
        val outsideCache = file(outside, "alpine-minirootfs.tar.gz.download")

        // 每一级都可能被换成链接：terminal-user、proot、终端发行版目录、profiles、artifacts。
        symbolicLinkOrSkip(File(filesDir, "terminal-user"), outside)
        symbolicLinkOrSkip(File(cacheDir, "linux-installer"), outside)
        symbolicLinkOrSkip(File(cacheDir, "alpine-minirootfs.tar.gz.download"), outsideCache)
        assertTrue("测试前置条件：链接应指向目录目标", Files.isSymbolicLink(File(filesDir, "terminal-user").toPath()))

        cleanupLinuxInstallArtifacts(filesDir, cacheDir)

        assertTrue("符号链接本身不得被删除", Files.isSymbolicLink(File(filesDir, "terminal-user").toPath()))
        assertTrue("符号链接本身不得被删除", Files.isSymbolicLink(File(cacheDir, "linux-installer").toPath()))
        assertTrue("不得跟随链接删除暂存", outsideStaging.isFile)
        assertTrue("不得跟随链接删除 profiles 暂存", outsideProfileStaging.isFile)
        assertTrue("不得跟随链接删除未完成缓存", outsideArtifact.isFile)
        assertTrue("指向文件的链接不得被当作未完成缓存删除", Files.exists(File(cacheDir, "alpine-minirootfs.tar.gz.download").toPath()))
        assertTrue("链接目标文件必须保留", outsideCache.isFile)
    }
}

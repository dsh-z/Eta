package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotCommandBuilderTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun packagedExecutableReceivesQuotedGuestArgumentsAndPrivateLoader() {
        val native = temporary.newFolder("native")
        File(native, "libproot_exec.so").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$PROOT_LOADER\" \"\$PROOT_TMP_DIR\" \"\$@\"\n")
            setExecutable(true)
        }
        File(native, "libproot_loader.so").apply { writeText("loader"); setExecutable(true) }
        val workspace = File(temporary.root, "workspace 'with quotes")
        val tmp = File(temporary.root, "tmp")
        val rootfs = File(temporary.root, "rootfs 'quote").path
        val command = "printf '%s' '\$(touch /unexpected)'"
        val script = ProotCommandBuilder.payload(rootfs, command, nativeDirectory = native, workspace = workspace.path, tempDirectory = tmp)
        val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
        val args = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor())
        assertEquals(File(native, "libproot_loader.so").path, args[0])
        assertEquals(tmp.path, args[1])
        assertTrue(args.contains(rootfs))
        assertTrue(args.contains("${workspace.path}:/workspace"))
        assertTrue(args.contains("--kill-on-exit"))
        assertEquals(command, args.last())
        assertTrue(workspace.isDirectory)
        assertFalse(script.contains("su -c"))
    }

    @Test fun publicSharesRequireExplicitAndroidStorageGrant() {
        assertFalse(ProotCommandBuilder.permittedSharedSource("/storage/emulated/0/Documents", false))
        assertFalse(ProotCommandBuilder.permittedSharedSource("/sdcard/Documents", false))
        assertTrue(ProotCommandBuilder.permittedSharedSource("/storage/emulated/0/Documents", true))
        assertTrue(ProotCommandBuilder.permittedSharedSource("/data/eta-test-private", false))
    }

    @Test fun storagePolicyChecksBothAliasAndCanonicalTarget() {
        val privatePath = "/data/eta-test-private"
        for (path in listOf("/mnt/runtime", "/mnt/user/0", "/mnt/pass_through/0", "/storage/emulated/0")) {
            assertFalse(ProotCommandBuilder.permittedSharedSource(privatePath, false) { path })
            assertFalse(ProotCommandBuilder.permittedSharedSource(path, false) { privatePath })
            assertTrue(ProotCommandBuilder.permittedSharedSource(privatePath, true) { path })
        }
        assertFalse(ProotCommandBuilder.permittedSharedSource(privatePath, false) { throw java.io.IOException() })
        assertTrue(ProotCommandBuilder.permittedSharedSource("/storage-backup/docs", false) { privatePath })
    }

    @Test fun payloadBindsOnlyValidatedCanonicalDirectoriesAndDeduplicatesNames() {
        assumeTrue(File.separatorChar == '/')
        val allowed = temporary.newFolder("allowed")
        val second = temporary.newFolder("second")
        val colon = temporary.newFolder("with:colon")
        val alias = Files.createSymbolicLink(File(temporary.root, "alias").toPath(), allowed.toPath()).toFile()
        val colonAlias = Files.createSymbolicLink(File(temporary.root, "colon-alias").toPath(), colon.toPath()).toFile()
        val rootAlias = Files.createSymbolicLink(File(temporary.root, "root-alias").toPath(), File("/").toPath()).toFile()
        val mounts = listOf(
            SharedFolderMount("docs", rootAlias.path),
            SharedFolderMount("docs", "/proc/self"),
            SharedFolderMount("docs", colon.path),
            SharedFolderMount("docs", colonAlias.path),
            SharedFolderMount("docs", File(temporary.root, "missing").path),
            SharedFolderMount("docs", temporary.newFile().path),
            SharedFolderMount("bad name", allowed.path),
            SharedFolderMount(" docs ", alias.path + "/."),
            SharedFolderMount("docs", second.path),
        )
        assertEquals(
            listOf(SharedFolderMount("docs", allowed.canonicalPath)),
            ProotCommandBuilder.runtimeSharedMounts(mounts, publicStorageGranted = false),
        )
        val payload = ProotCommandBuilder.payload(
            "/rootfs", null, mounts, nativeDirectory = temporary.root,
            workspace = "/workspace-host", tempDirectory = temporary.root, publicStorageGranted = false,
        )
        assertTrue(payload.contains("'${allowed.canonicalPath}:/workspace/mounts/docs'"))
        assertEquals(1, Regex("/workspace/mounts/").findAll(payload).count())
    }

    @Test fun missingNativeComponentsFailBeforeGuestLaunch() {
        val process = ProcessBuilder("sh", "-c", ProotCommandBuilder.payload("/rootfs", "echo hello", nativeDirectory = null)).start()
        assertEquals(127, process.waitFor())
        assertEquals("ETA_PROOT_UNAVAILABLE", process.errorStream.bufferedReader().readText().trim())
    }
}

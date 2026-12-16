package io.github.mangi.eta.agent.terminal

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount

class ShellProcessSupervisorTest {
    @Test
    fun missingSetsidFailsClosedWhenTreeFallbackIsDisabled() {
        val supervisor = ShellProcessSupervisor(
            allowTreeFallback = false,
            setsidCommand = "eta-test-missing-setsid",
        )

        val process = supervisor.startShellProcess(
            identity = "user",
            command = "echo should-not-run",
            mergeStderr = false,
        )

        assertNull(process)
    }

    @Test
    fun rootAndroidPayloadUsesDiscoveredBusyBoxWithoutChangingUserShell() {
        val supervisor = ShellProcessSupervisor()

        val rootPayload = supervisor.buildAndroidPayload("root", "command -v xz")
        val userPayload = supervisor.buildAndroidPayload("user", "id")

        assertTrue(rootPayload.contains("/data/adb/magisk/busybox"))
        assertTrue(rootPayload.contains("ASH_STANDALONE=1"))
        assertEquals("sh -c 'id'", userPayload)
    }

    @Test
    fun linuxPayloadKeepsShellQuotesAndMountsPrivateExchangeDirectory() {
        val supervisor = ShellProcessSupervisor()

        val payload = supervisor.buildLinuxPayload(
            rootfsPath = "/data/user/0/io.github.mangi.eta/files/terminal/alpine/rootfs",
            command = "printf '%s' \"hello\"",
        )

        assertFalse(payload.contains("\\\""))
        assertTrue(payload.contains("unshare -m --propagation private"))
        assertTrue(payload.contains("mount -t proc"))
        assertTrue(payload.contains("eta_mount_required /data/local/tmp"))
        assertTrue(payload.contains("eta_mount_required /data/local/tmp/eta"))
        assertTrue(payload.contains("eta_rootfs/workspace"))
        assertTrue(payload.contains("chroot"))
        assertTrue(payload.contains(AlpineEnvironmentPaths.READY_MARKER))
        assertTrue(payload.contains("/bin/busybox env -i"))
        // Alpine 的 /bin/sh 是绝对符号链接，Android 侧就绪检查必须放行符号链接。
        assertTrue(payload.contains("[ -h \"\$eta_rootfs/bin/sh\" ]"))

        val debianPayload = supervisor.buildLinuxPayload(
            rootfsPath = "/data/user/0/io.github.mangi.eta/files/terminal/debian/rootfs",
            command = "python3 --version",
        )
        assertTrue(debianPayload.contains("/usr/bin/env -i"))
    }

    @Test
    fun chrootSharedMountsFilterEntriesAndRecheckCanonicalSourceInNamespace() {
        val supervisor = ShellProcessSupervisor()
        val payload = supervisor.buildLinuxPayload(
            rootfsPath = "/data/user/0/app/files/terminal/alpine/rootfs",
            command = "true",
            sharedMounts = listOf(
                SharedFolderMount("docs", "/proc/eta-test-forbidden"),
                SharedFolderMount("docs", "/data/eta-test:colon/../eta-test-invalid"),
                SharedFolderMount("docs", "/sdcard/eta-test-ungranted"),
                SharedFolderMount("bad name", "/data/eta-test-invalid-name"),
                SharedFolderMount(" docs ", "/data//eta-test-valid/."),
                SharedFolderMount("docs", "/data/eta-test-duplicate"),
            ),
            publicStorageGranted = false,
        )
        assertTrue(payload.contains("/data/eta-test-valid"))
        assertEquals(1, Regex("/workspace/mounts/docs").findAll(payload).count())
        for (suffix in listOf("forbidden", "invalid", "ungranted", "invalid-name", "duplicate")) {
            assertFalse(payload.contains("eta-test-$suffix"))
        }
        assertTrue(payload.contains("readlink -fn \"\$1\""))
        assertTrue(payload.contains("/|/proc|/proc/*"))
        assertTrue(payload.contains("/storage|/storage/*"))
        assertTrue(payload.contains("eta_mount_optional \"\$eta_resolved\" \"\$2\" bind"))
    }

    @Test
    fun ptyLauncherUsesNativePtyForEveryIdentity() {
        val executable = File("/data/app/eta/lib/arm64/libeta_pty.so")
        val supervisor = ShellProcessSupervisor(ptyExecutable = { executable })
        listOf("user", "root").forEach { identity ->
            val launcher = supervisor.buildTrackedShellLauncher(
                ownershipFile = File(System.getProperty("java.io.tmpdir"), "eta-pty-test.owner"),
                ownershipToken = "token123",
                command = null,
                identity = identity,
                environment = TerminalEnvironment.ANDROID,
                linuxRootfsPath = null,
                pty = true,
                ptyCols = 120,
                ptyRows = 40,
            )

            assertTrue(launcher.contains("exec '${executable.absolutePath}' 40 120 -- sh -c"))
            assertTrue(launcher.contains("TERM=xterm-256color"))
            assertTrue(launcher.contains(" group"))
            assertFalse(launcher.contains("script -qfc"))
        }
    }

    @Test(expected = IOException::class)
    fun ptyLauncherRejectsMissingNativePty() {
        ShellProcessSupervisor(ptyExecutable = { null }).buildTrackedShellLauncher(
            ownershipFile = File(System.getProperty("java.io.tmpdir"), "eta-pty-test.owner"),
            ownershipToken = "token123",
            command = null,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
            linuxRootfsPath = null,
            pty = true,
        )
    }

    @Test
    fun interactiveRootConsoleAvoidsBusyBoxAshWithSigwinchBug() {
        val supervisor = ShellProcessSupervisor()

        val payload = supervisor.buildAndroidPayload("root", command = null, interactivePty = true)

        assertTrue(payload.contains("*' v1.35.'*|*' v1.36.'*)"))
        assertTrue(payload.contains("--install -s '/data/local/tmp/eta/.busybox'"))
        assertTrue(payload.contains("export PATH=\"${'$'}PATH:\"'/data/local/tmp/eta/.busybox'; sh;;"))
        assertTrue(payload.contains("*) export ASH_STANDALONE=1; \"${'$'}eta_busybox\" ash ;;"))
        val syntax = ProcessBuilder("sh", "-n", "-c", payload).redirectErrorStream(true).start()
        val output = syntax.inputStream.bufferedReader().readText()
        assertEquals(output, 0, syntax.waitFor())
    }

    @Test
    fun nonInteractiveRootCommandsKeepBusyBoxAsh() {
        val payload = ShellProcessSupervisor().buildAndroidPayload("root", "id")

        assertFalse(payload.contains("v1.36."))
        assertTrue(payload.contains("ash -c 'id'"))
    }

    @Test
    fun trackedRootCommandUsesSetsidAndWritesOwnedPid() {
        val pidFile = File(System.getProperty("java.io.tmpdir"), "eta-root-tracked-test.pid")
        val script = "exec /system/bin/sh -c 'id'"

        val tracked = buildTrackedRootCommandScript(script, pidFile, ownershipToken = "token123")

        assertTrue(tracked.contains("command -v setsid"))
        assertTrue(tracked.contains("exec setsid -w sh -c"))
        assertTrue(tracked.contains("export ETA_PROCESS_OWNER='token123'"))
        val expectedScript = "printf '%s\\n' \"\$\$\" > ${shellQuote(pidFile.absolutePath)} 2>/dev/null; $script"
        assertTrue(tracked.contains("exec setsid -w sh -c ${shellQuote(expectedScript)}"))
        assertEquals(script, buildTrackedRootCommandScript(script, null, ownershipToken = "token123"))
    }

    @Test
    fun trackedRootCommandExportsOwnerBeforeExecInSetsidFallback() {
        val pidFile = File(System.getProperty("java.io.tmpdir"), "eta-root-fallback-test.pid")
        val script = "echo 'tracked'"
        val launcher = buildTrackedRootCommandScript(script, pidFile, ownershipToken = "token123")

        val expectedScript = "printf '%s\\n' \"\$\$\" > ${shellQuote(pidFile.absolutePath)} 2>/dev/null; $script"
        assertTrue(launcher.startsWith("export ETA_PROCESS_OWNER='token123'; if command -v setsid "))
        assertTrue(launcher.endsWith("else exec sh -c ${shellQuote(expectedScript)}; fi"))
    }

    @Test
    fun processTreeKillCommandPrefersIndependentPgidAndFallsBackToRecursiveTree() {
        val command = buildProcessTreeKillCommandByPgid(1234L)

        assertTrue(command.contains("/proc/1234/stat"))
        assertTrue(command.contains("\"\$eta_pgid\" = \"1234\""))
        assertTrue(command.contains("kill -9 -1234"))
        assertTrue(command.contains("eta_kill_tree 1234"))
        assertTrue(command.contains("ps -axo pid=,ppid="))

        val groupCommand = buildProcessGroupKillCommand(1234L)
        assertTrue(groupCommand.contains("kill -9 -1234"))
        assertTrue(groupCommand.contains("eta_kill_tree 1234"))

        val guarded = guardProcessOwnershipCommand(1234L, "token123", groupCommand)
        assertTrue(guarded.contains("[ -e /proc/1234 ] || exit 0"))
        assertTrue(guarded.contains("grep -Fqx 'ETA_PROCESS_OWNER=token123'"))
        assertTrue(guarded.endsWith(groupCommand))
    }

    @Test
    fun oneShotRootTerminationRecursivelyKillsTreeAndReapsHandle() {
        assumeTrue("/proc is required for process tree assertions", File("/proc").isDirectory)
        assumePosixShellAvailable()
        val pidFile = tempFile("eta-root-pid-")
        val childPidFile = tempFile("eta-root-child-")
        val process = ProcessBuilder(
            "sh",
            "-c",
            "echo \$\$ > ${shellQuote(pidFile.absolutePath)}; " +
                "sleep 30 & echo \$! > ${shellQuote(childPidFile.absolutePath)}; wait",
        ).start()
        try {
            val pid = awaitPid(pidFile)
            val childPid = awaitPid(childPidFile)
            assertTrue(processState(pid) != null)
            assertTrue(processState(childPid) != null)

            terminateOneShotRootProcess(process, pid, identity = "user")

            assertFalse("强杀后主进程句柄应已退出", process.isAlive)
            // exitValue 可用说明 waitFor 已回收直接子进程，不是僵尸。
            process.exitValue()
            assertNull("主进程句柄回收后 /proc 记录应消失", processState(pid))
            assertTrue("孙进程不应继续存活", awaitProcessStopped(childPid))
        } finally {
            runCatching { process.destroyForcibly() }
            runCatching { process.waitFor(2, TimeUnit.SECONDS) }
            pidFile.delete()
            childPidFile.delete()
        }
    }

    @Test
    fun trackedRootCommandEstablishesIsolatedPgidForGroupKill() {
        assumeTrue("/proc is required for process group assertions", File("/proc").isDirectory)
        assumePosixShellAvailable()
        assumeTrue("当前环境缺少 setsid，跳过独立进程组测试", setsidAvailable())
        val pidFile = tempFile("eta-root-group-pid-")
        val childPidFile = tempFile("eta-root-group-child-")
        val inner = "sleep 30 & echo \$! > ${shellQuote(childPidFile.absolutePath)}; wait"
        val launcher = buildTrackedRootCommandScript(inner, pidFile, ownershipToken = "token123")
        val process = ProcessBuilder("sh", "-c", launcher).start()
        try {
            val pid = awaitPid(pidFile)
            val childPid = awaitPid(childPidFile)
            val stat = runCatching { File("/proc/$pid/stat").readText() }.getOrNull()
            val pgid = stat?.substringAfterLast(") ", "")?.split(" ")?.getOrNull(2)?.toLongOrNull()
            assertEquals("setsid 后 PGID 应等于 Shell PID", pid, pgid ?: -1L)

            terminateOneShotRootProcess(process, pid, ownershipToken = "token123", identity = "user")

            assertFalse("按 PGID 整组强杀后主进程应退出", process.isAlive)
            process.exitValue()
            assertNull(processState(pid))
            assertTrue("进程组内孙进程不应残留", awaitProcessStopped(childPid))
        } finally {
            runCatching { process.destroyForcibly() }
            runCatching { process.waitFor(2, TimeUnit.SECONDS) }
            pidFile.delete()
            childPidFile.delete()
        }
    }

    private fun assumePosixShellAvailable() {
        val usable = runCatching {
            val probe = ProcessBuilder("sh", "-c", "exit 0").redirectErrorStream(true).start()
            probe.waitFor(5, TimeUnit.SECONDS) && probe.exitValue() == 0
        }.getOrDefault(false)
        assumeTrue("当前环境没有可用 sh，跳过进程树终止测试", usable)
    }

    private fun setsidAvailable(): Boolean = runCatching {
        val probe = ProcessBuilder("sh", "-c", "command -v setsid").redirectErrorStream(true).start()
        val output = probe.inputStream.bufferedReader().use { it.readText().trim() }
        probe.waitFor(5, TimeUnit.SECONDS) && probe.exitValue() == 0 && output.isNotEmpty()
    }.getOrDefault(false)

    private fun tempFile(prefix: String): File =
        File.createTempFile(prefix, ".pid").apply {
            delete()
            deleteOnExit()
        }

    private fun awaitPid(file: File, timeoutMs: Long = 3_000L): Long {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            val pid = runCatching { file.readText().trim().toLongOrNull() }.getOrNull()
            if (pid != null && pid > 1) return pid
            Thread.sleep(10)
        }
        error("未能读取子进程 PID: ${file.absolutePath}")
    }

    private fun processState(pid: Long): Char? {
        val stat = runCatching { File("/proc/$pid/stat").readText() }.getOrNull() ?: return null
        return stat.substringAfterLast(") ", "").firstOrNull()
    }

    /** 被强杀后不应继续存活；僵尸态由父进程或 init 回收，不视为存活。 */
    private fun awaitProcessStopped(pid: Long, timeoutMs: Long = 2_000L): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            val state = processState(pid)
            if (state == null || state == 'Z') return true
            Thread.sleep(20)
        }
        val state = processState(pid)
        return state == null || state == 'Z'
    }
}

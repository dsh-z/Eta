package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.shellQuote

/** guest 的 root 只是 UID 映射，宿主进程始终保留 App UID。 */
internal object ProotCommandBuilder {
    fun available(): Boolean = TerminalRuntime.nativeExecutable("libproot_exec.so") != null &&
        TerminalRuntime.nativeExecutable("libproot_loader.so") != null

    fun payload(
        rootfsPath: String,
        command: String?,
        sharedMounts: List<SharedFolderMount> = emptyList(),
        termType: String = "dumb",
        nativeDirectory: File? = TerminalRuntime.nativeLibraryDir,
        workspace: String = TerminalRuntime.userWorkspacePath,
        tempDirectory: File = TerminalRuntime.temporaryDirectory,
        publicStorageGranted: Boolean = TerminalRuntime.publicStorageGranted,
    ): String {
        val native = nativeDirectory ?: return "echo ETA_PROOT_UNAVAILABLE >&2; exit 127"
        val rootfs = File(rootfsPath)
        LinuxDistribution.entries.firstOrNull { it.wireName == rootfs.parentFile?.name }?.let {
            RootlessLinuxInstaller.syncNetworkConfigToRootfs(rootfs, it)
        }
        val proot = File(native, "libproot_exec.so").absolutePath
        val loader = File(native, "libproot_loader.so").absolutePath
        val args = mutableListOf(proot, "--root-id", "--link2symlink", "--kill-on-exit", "--sysvipc", "-r", rootfsPath, "-w", "/workspace")
        fun bind(source: String, destination: String = source) {
            // 共享源通过运行期校验后才会拼入 PRoot 的 source:target 参数。
            args += listOf("-b", "$source:$destination")
        }
        listOf("/dev", "/proc", "/sys").filter { File(it).isDirectory }.forEach { bind(it) }
        bind(workspace, "/workspace")
        bind(tempDirectory.absolutePath, "/dev/shm")
        if (publicStorageGranted && File("/storage/emulated/0").canRead()) bind("/storage/emulated/0")
        runtimeSharedMounts(sharedMounts, publicStorageGranted).forEach {
            bind(it.sourcePath, "${SharedFolderMounts.LINUX_MOUNTS_ROOT}/${it.name}")
        }
        args += listOf("/usr/bin/env", "-i", "HOME=/root", "USER=root", "LOGNAME=root", "SHELL=/bin/sh", "TERM=$termType",
            "LANG=C.UTF-8", "LC_ALL=C.UTF-8", "TMPDIR=/tmp", "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
        if (command != null) args += "NO_COLOR=1"
        args += "/bin/sh"
        if (command != null) args += listOf("-lc", command)
        return "[ -x ${shellQuote(proot)} ] && [ -x ${shellQuote(loader)} ] || { echo ETA_PROOT_UNAVAILABLE >&2; exit 127; }; " +
            "mkdir -p ${shellQuote(workspace)} ${shellQuote(tempDirectory.absolutePath)} || exit 125; " +
            "export PROOT_LOADER=${shellQuote(loader)} PROOT_TMP_DIR=${shellQuote(tempDirectory.absolutePath)}; " +
            "unset LD_PRELOAD; " + args.joinToString(" ", transform = ::shellQuote)
    }
    internal fun permittedSharedSource(
        path: String,
        publicStorageGranted: Boolean,
        canonicalPathOf: (String) -> String = { File(it).canonicalPath },
    ): Boolean {
        if (publicStorageGranted) return true
        val normalized = SharedFolderMounts.normalizeSourcePath(path) ?: return false
        if (SharedFolderMounts.isPublicStorage(normalized)) return false
        val canonical = runCatching { canonicalPathOf(normalized) }.getOrNull() ?: return false
        // 词法与真实路径任一落在公共存储都要求授权：符号链接不能把未授权路径伪装成私有目录。
        return !SharedFolderMounts.isPublicStorage(canonical)
    }

    /**
     * 执行期过滤共享挂载：配置可能在进程存活期间被外部改写，非法名称、禁区路径、
     * 冒号注入与重名都必须在进入 proot argv 前拦下。
     *
     * 源目录必须存在、可读且通过公共存储授权；目录已存在时按 [File.canonicalPath]
     * 再判一次授权与禁区，防止 symlink 把未授权/敏感目录伪装成私有目录。
     */
    internal fun runtimeSharedMounts(
        sharedMounts: List<SharedFolderMount>,
        publicStorageGranted: Boolean,
    ): List<SharedFolderMount> {
        val seenNames = mutableSetOf<String>()
        return sharedMounts.asSequence().mapNotNull { mount ->
            if (SharedFolderMounts.validateSource(mount.sourcePath, emptyList()) != null) return@mapNotNull null
            val normalized = SharedFolderMounts.normalizeSourcePath(mount.sourcePath) ?: return@mapNotNull null
            val source = File(normalized)
            val canonical = runCatching { source.canonicalPath }.getOrNull() ?: return@mapNotNull null
            val target = File(canonical)
            if (!target.isDirectory || !target.canRead()) return@mapNotNull null
            if (!permittedSharedSource(normalized, publicStorageGranted) { canonical }) return@mapNotNull null
            if (SharedFolderMounts.isSafeRuntimeMount(mount, seenNames) { canonical } != null) return@mapNotNull null
            mount.copy(name = mount.name.trim(), sourcePath = canonical)
        }.take(SharedFolderMounts.MAX_MOUNTS).toList()
    }

}

package io.github.mangi.eta.agent.terminal.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxInstallErrorDetailsTest {
    @Test
    fun tailLogReturnsEmptyForBlankOutput() {
        assertEquals("", InstallerCommandResult(exitCode = 0, output = "").tailLog())
        assertEquals("", InstallerCommandResult(exitCode = 1, output = "  \n\t\n  ").tailLog())
    }

    @Test
    fun tailLogKeepsOnlyTheLastLines() {
        val output = (1..12).joinToString("\n") { "line-$it" }

        assertEquals(
            (9..12).joinToString("\n") { "line-$it" },
            InstallerCommandResult(exitCode = 1, output = output).tailLog(maxLines = 4),
        )
    }

    @Test
    fun tailLogSkipsBlankLinesWhenTakingTheTail() {
        val output = "line-1\n\nline-2\n   \nline-3\n"

        assertEquals(
            "line-2\nline-3",
            InstallerCommandResult(exitCode = 1, output = output).tailLog(maxLines = 2),
        )
    }

    @Test
    fun tailLogTruncatesOverlongTailKeepingItsEnd() {
        val output = "a".repeat(100) + "\n" + "b".repeat(50)

        val tail = InstallerCommandResult(exitCode = 1, output = output).tailLog(maxLines = 8, maxChars = 40)

        assertEquals("…" + "b".repeat(40), tail)
        assertEquals(41, tail.length)
        assertTrue(tail.startsWith("…"))
    }

    @Test
    fun tailLogDoesNotTruncateWhenWithinMaxChars() {
        val output = "first\nsecond"

        assertEquals(
            "first\nsecond",
            InstallerCommandResult(exitCode = 0, output = output).tailLog(maxLines = 8, maxChars = 600),
        )
    }

    @Test
    fun tailLogReturnsEmptyForNonPositiveLimits() {
        val result = InstallerCommandResult(exitCode = 1, output = "boom")

        assertEquals("", result.tailLog(maxLines = 0))
        assertEquals("", result.tailLog(maxLines = -1))
        assertEquals("", result.tailLog(maxChars = 0))
        assertEquals("", result.tailLog(maxChars = -10))
    }

    @Test
    fun alpineFailedCarriesExitCodeDetailLogAndMessage() {
        val failed = AlpineInstallResult.Failed(
            stage = AlpineInstallStage.INSTALLING_TOOLS,
            code = "APK_INSTALL_FAILED",
            message = "apk add failed",
            exitCode = 2,
            detailLog = "ERROR: unable to select packages",
        )

        assertEquals(AlpineInstallStage.INSTALLING_TOOLS, failed.stage)
        assertEquals("APK_INSTALL_FAILED", failed.code)
        assertEquals("apk add failed", failed.message)
        assertEquals(2, failed.exitCode)
        assertEquals("ERROR: unable to select packages", failed.detailLog)
    }

    @Test
    fun alpineFailedDefaultsRemainBackwardCompatible() {
        val failed = AlpineInstallResult.Failed(stage = AlpineInstallStage.CHECKING)

        assertEquals(AlpineInstallStage.CHECKING, failed.stage)
        assertNull(failed.code)
        assertNull(failed.message)
        assertNull(failed.exitCode)
        assertNull(failed.detailLog)
    }

    @Test
    fun debianFailedCarriesExitCodeDetailLogAndMessage() {
        val failed = DebianInstallResult.Failed(
            stage = DebianInstallStage.EXTRACTING,
            code = "EXTRACT_FAILED",
            message = "tar failed",
            exitCode = 130,
            detailLog = "tar: unexpected EOF",
        )

        assertEquals(DebianInstallStage.EXTRACTING, failed.stage)
        assertEquals("EXTRACT_FAILED", failed.code)
        assertEquals("tar failed", failed.message)
        assertEquals(130, failed.exitCode)
        assertEquals("tar: unexpected EOF", failed.detailLog)
    }

    @Test
    fun debianFailedDefaultsRemainBackwardCompatible() {
        val failed = DebianInstallResult.Failed(stage = DebianInstallStage.DOWNLOADING)

        assertEquals(DebianInstallStage.DOWNLOADING, failed.stage)
        assertNull(failed.code)
        assertNull(failed.message)
        assertNull(failed.exitCode)
        assertNull(failed.detailLog)
    }

    @Test
    fun packageProfileFailedCarriesExitCodeDetailLogAndMessage() {
        val failed = PackageProfileInstallResult.Failed(
            stage = PackageProfileInstallStage.INSTALLING,
            exitCode = 100,
            detailLog = "E: Unable to locate package",
            message = "profile install failed",
        )

        assertEquals(PackageProfileInstallStage.INSTALLING, failed.stage)
        assertEquals(100, failed.exitCode)
        assertEquals("E: Unable to locate package", failed.detailLog)
        assertEquals("profile install failed", failed.message)
    }

    @Test
    fun packageProfileFailedDefaultsRemainBackwardCompatible() {
        val failed = PackageProfileInstallResult.Failed(stage = PackageProfileInstallStage.CHECKING)

        assertEquals(PackageProfileInstallStage.CHECKING, failed.stage)
        assertNull(failed.exitCode)
        assertNull(failed.detailLog)
        assertNull(failed.message)
    }

    @Test
    fun apkAnalysisFailedCarriesExitCodeDetailLogAndMessage() {
        val failed = ApkAnalysisInstallResult.Failed(
            stage = ApkAnalysisInstallStage.INSTALLING_JAVA,
            exitCode = 1,
            detailLog = "java: not found",
            message = "java install failed",
        )

        assertEquals(ApkAnalysisInstallStage.INSTALLING_JAVA, failed.stage)
        assertEquals(1, failed.exitCode)
        assertEquals("java: not found", failed.detailLog)
        assertEquals("java install failed", failed.message)
    }

    @Test
    fun apkAnalysisFailedDefaultsRemainBackwardCompatible() {
        val failed = ApkAnalysisInstallResult.Failed(stage = ApkAnalysisInstallStage.VERIFYING)

        assertEquals(ApkAnalysisInstallStage.VERIFYING, failed.stage)
        assertNull(failed.exitCode)
        assertNull(failed.detailLog)
        assertNull(failed.message)
    }

    @Test
    fun failedResultCanBeProducedFromCommandTailLog() {
        val result = InstallerCommandResult(exitCode = 7, output = (1..10).joinToString("\n") { "out-$it" })

        val failed = PackageProfileInstallResult.Failed(
            stage = PackageProfileInstallStage.INSTALLING,
            exitCode = result.exitCode,
            detailLog = result.tailLog(maxLines = 2),
        )

        assertEquals(7, failed.exitCode)
        assertEquals("out-9\nout-10", failed.detailLog)
    }
}

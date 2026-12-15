package io.github.mangi.eta.agent.terminal.files

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalFileToolBackendTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun rejectsControlCharactersBeforeResolvingPaths() {
        val backend = LocalFileToolBackend(temporary.root)
        for (path in listOf("\r", "\n", "relative\rname", "~/file\n", "/absolute\nname", "file\u0000name")) {
            val failure = assertThrows(FileToolException::class.java) { backend.resolve(path) }
            assertEquals("INVALID_PATH", failure.code)
        }
    }

    @Test fun resolvesRegularRelativeHomeAndAbsolutePaths() {
        val workspace = temporary.newFolder("workspace")
        val home = temporary.newFolder("home")
        val outside = temporary.newFile("outside.txt")
        val backend = LocalFileToolBackend(workspace, home)
        assertEquals(workspace.canonicalPath, backend.resolve(""))
        assertEquals(File(workspace, "two words.txt").canonicalPath, backend.resolve("./two words.txt"))
        assertEquals(home.canonicalPath, backend.resolve("~"))
        assertEquals(File(home, "docs.txt").canonicalPath, backend.resolve("~/docs.txt"))
        assertEquals(outside.canonicalPath, backend.resolve(outside.absolutePath))
    }
}

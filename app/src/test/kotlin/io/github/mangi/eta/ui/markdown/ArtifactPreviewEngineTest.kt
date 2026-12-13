package io.github.mangi.eta.ui.markdown

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactPreviewEngineTest {
    @Test
    fun detectsHtmlSvgAndMermaidCodeBlocksAccurately() {
        val mermaid = ArtifactPreviewEngine.detect("mermaid", "graph TD; A-->B;")
        assertNotNull(mermaid)
        assertEquals(ArtifactPreviewKind.MERMAID, mermaid!!.kind)

        val svg = ArtifactPreviewEngine.detect("svg", "<svg viewBox=\"0 0 10 10\"></svg>")
        assertNotNull(svg)
        assertEquals(ArtifactPreviewKind.SVG, svg!!.kind)

        val xmlSvg = ArtifactPreviewEngine.detect("xml", "<svg width=\"20\" height=\"20\"></svg>")
        assertNotNull(xmlSvg)
        assertEquals(ArtifactPreviewKind.SVG, xmlSvg!!.kind)

        val html = ArtifactPreviewEngine.detect("html", "<div>Hello Eta</div>")
        assertNotNull(html)
        assertEquals(ArtifactPreviewKind.HTML, html!!.kind)

        val autoHtml = ArtifactPreviewEngine.detect(null, "<!DOCTYPE html><html><body>Hi</body></html>")
        assertNotNull(autoHtml)
        assertEquals(ArtifactPreviewKind.HTML, autoHtml!!.kind)

        assertNull(ArtifactPreviewEngine.detect("kotlin", "fun main() = println(\"hi\")"))
        assertNull(ArtifactPreviewEngine.detect("python", "print('hello')"))
        assertNull(ArtifactPreviewEngine.detect("mermaid", "   "))
    }

    @Test
    fun buildsOfflineMermaidDocumentWithEscapedSourceAndTheme() {
        val spec = ArtifactPreviewSpec(
            kind = ArtifactPreviewKind.MERMAID,
            source = "flowchart LR\nA[\"a < b & c\"] --> B",
        )
        val darkDoc = ArtifactPreviewEngine.buildDocument(spec, isDark = true)
        assertTrue(darkDoc.contains(ArtifactPreviewEngine.MERMAID_SCRIPT_URL))
        assertTrue(darkDoc.contains("theme: 'dark'"))
        assertTrue(darkDoc.contains("securityLevel: 'strict'"))
        assertTrue(darkDoc.contains("a &lt; b &amp; c"))

        val lightDoc = ArtifactPreviewEngine.buildDocument(spec, isDark = false)
        assertTrue(lightDoc.contains("theme: 'default'"))
    }

    @Test
    fun buildsHtmlAndSvgDocumentsCleanly() {
        val htmlFragment = ArtifactPreviewSpec(ArtifactPreviewKind.HTML, "<h1>Title</h1>")
        val wrapped = ArtifactPreviewEngine.buildDocument(htmlFragment, isDark = false)
        assertTrue(wrapped.contains("<!DOCTYPE html>"))
        assertTrue(wrapped.contains("<h1>Title</h1>"))

        val fullHtml = ArtifactPreviewSpec(ArtifactPreviewKind.HTML, "<!DOCTYPE html><html><body>Raw</body></html>")
        assertEquals(fullHtml.source, ArtifactPreviewEngine.buildDocument(fullHtml, isDark = true))

        val svg = ArtifactPreviewSpec(ArtifactPreviewKind.SVG, "<svg></svg>")
        val svgDoc = ArtifactPreviewEngine.buildDocument(svg, isDark = true)
        assertTrue(svgDoc.contains("<svg></svg>"))
        assertTrue(svgDoc.contains("display: flex"))
    }

    @Test
    fun extractsWorkspaceHtmlArtifactsWithinAppFilesSandboxOnly() {
        val tempRoot = Files.createTempDirectory("eta-artifact-test").toFile()
        try {
            val filesDir = File(tempRoot, "files").apply { mkdirs() }
            val workspace = File(filesDir, "terminal-user/workspace").apply { mkdirs() }
            val dashboard = File(workspace, "dashboard.html").apply { writeText("<h1>Dashboard</h1>") }
            val outside = File(tempRoot, "secret.html").apply { writeText("<h1>Outside</h1>") }

            val content = "已保存至 `/workspace/dashboard.html`，外部路径 `${outside.absolutePath}` 与 `/workspace/../../secret.html` 不应透出。"
            val found = ArtifactPreviewEngine.extractWorkspaceArtifacts(content, filesDir)
            assertEquals(1, found.size)
            assertEquals("dashboard.html", found.single().fileName)
            assertEquals(ArtifactPreviewKind.HTML, found.single().kind)
            assertEquals(dashboard.canonicalPath, found.single().file.canonicalPath)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

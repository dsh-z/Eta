package io.github.mangi.eta.data.repository

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 纯 JVM 单测：只覆盖 .docx 文本提取与 RAG 会话作用域过滤，
 * 不触碰 PDFBox / Android API，确保 `testDebugUnitTest` 无额外依赖即可运行。
 */
class LocalRagDocumentParserTest {

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun docxDocumentXml(body: String): ByteArray = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:body>
            $body
          </w:body>
        </w:document>
    """.trimIndent()
        // 多行插值会把 body 续行的缩进降为 0，导致 trimIndent 实际不去缩进；
        // 这里显式抹掉 XML 声明前的空白，否则解析器会把 `<?xml ...?>` 当成非法处理指令。
        .trimStart()
        .toByteArray(Charsets.UTF_8)

    @Test
    fun validDocxKeepsTextTabsBreaksAndParagraphNewlines() {
        val xml = docxDocumentXml(
            """
            <w:p><w:r><w:t>项目说明</w:t></w:r><w:r><w:tab/><w:t>取值</w:t></w:r></w:p>
            <w:p><w:r><w:t>第一行</w:t><w:br/><w:t>第二行</w:t></w:r></w:p>
            """.trimIndent(),
        )
        val zip = zipOf(
            "[Content_Types].xml" to "<Types/>".toByteArray(),
            "word/document.xml" to xml,
            "word/styles.xml" to "<styles/>".toByteArray(),
        )

        val text = extractDocxPlainText(ByteArrayInputStream(zip))

        assertEquals("项目说明\t取值\n第一行\n第二行", text)
    }

    @Test
    fun docxWithoutDocumentXmlFails() {
        val zip = zipOf("word/styles.xml" to "<styles/>".toByteArray())

        try {
            extractDocxPlainText(ByteArrayInputStream(zip))
            fail("缺少 word/document.xml 时应抛异常")
        } catch (err: IllegalArgumentException) {
            assertTrue(err.message.orEmpty().contains("word/document.xml"))
        }
    }

    @Test
    fun docxZipBombIsRejected() {
        // 单 entry 解压后 9MB，超过 8MB 单条上限。
        val huge = ByteArray(9 * 1024 * 1024) { 'a'.code.toByte() }
        val zip = zipOf("word/document.xml" to huge)

        try {
            extractDocxPlainText(ByteArrayInputStream(zip))
            fail("超过单 entry 上限时应抛异常")
        } catch (err: IllegalArgumentException) {
            assertTrue(err.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun docxTooManyEntriesIsRejected() {
        val entries = (0 until RAG_DOCX_MAX_ENTRIES + 1)
            .map { index -> "word/part-$index.xml" to "<x/>".toByteArray() }
            .toTypedArray()

        try {
            extractDocxPlainText(ByteArrayInputStream(zipOf(*entries)))
            fail("entry 数超过上限时应抛异常")
        } catch (err: IllegalArgumentException) {
            assertTrue(err.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun documentAvailabilityFollowsConversationScope() {
        val global = summary(scopedConversationId = null)
        val bound = summary(scopedConversationId = "conv-a")
        val disabled = summary(scopedConversationId = null, enabled = false)
        val disabledBound = summary(scopedConversationId = "conv-a", enabled = false)

        with(LocalRagRepository) {
            assertTrue(global.isAvailableIn("conv-a"))
            assertTrue(global.isAvailableIn(null))
            assertTrue(bound.isAvailableIn("conv-a"))
            assertFalse(bound.isAvailableIn("conv-b"))
            assertFalse(bound.isAvailableIn(null))
            assertFalse(disabled.isAvailableIn("conv-a"))
            assertFalse(disabled.isAvailableIn(null))
            assertFalse(disabledBound.isAvailableIn("conv-a"))
        }
    }

    private fun summary(
        scopedConversationId: String?,
        enabled: Boolean = true,
    ) = RagDocumentSummary(
        id = "doc-${scopedConversationId ?: "global"}-$enabled",
        title = "样例.docx",
        charCount = 10,
        chunkCount = 1,
        createdAt = 0L,
        enabled = enabled,
        scopedConversationId = scopedConversationId,
    )
}

package io.github.mangi.eta.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.w3c.dom.Node

internal data class RagDocumentSummary(
    val id: String,
    val title: String,
    val charCount: Int,
    val chunkCount: Int,
    val createdAt: Long,
    val enabled: Boolean = true,
    val scopedConversationId: String? = null,
)

internal data class RagMatchPreview(
    val docTitle: String,
    val snippet: String,
    val score: Float,
    val matchedTerms: List<String>,
)

internal data class RagHit(
    val docId: String,
    val docTitle: String,
    val chunkIndex: Int,
    val content: String,
    val score: Double,
)

internal const val RAG_DOCX_MIME =
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
internal const val RAG_PDF_MIME = "application/pdf"

/** .docx 解压防护：最多 entry 数。 */
internal const val RAG_DOCX_MAX_ENTRIES = 256

/** .docx 解压防护：单个 entry 解压后上限 8MB。 */
internal const val RAG_DOCX_MAX_ENTRY_BYTES = 8L * 1024L * 1024L

/** .docx 解压防护：所有 entry 解压总量上限 16MB。 */
internal const val RAG_DOCX_MAX_TOTAL_BYTES = 16L * 1024L * 1024L

private const val RAG_DOCX_DOCUMENT_ENTRY = "word/document.xml"

/**
 * 从 .docx（OOXML ZIP）中提取纯文本：`w:t` 取文本、`w:p` 结束换行、`w:tab` 转制表符、`w:br` / `w:cr` 转换行。
 *
 * 只依赖 `java.util.zip.ZipInputStream` 与 `javax.xml.parsers.DocumentBuilderFactory`，
 * 刻意不使用 `android.util.Xml`，以保证在 `testDebugUnitTest` 的 JVM 环境（无 Android 实现）可直接运行。
 *
 * 解压防护：entry 数 ≤ 256、单 entry ≤ 8MB、总解压量 ≤ 16MB，超限抛 [IllegalArgumentException]。
 */
internal fun extractDocxPlainText(input: InputStream): String {
    var documentXml: ByteArray? = null
    var entryCount = 0
    var totalBytes = 0L
    val buffer = ByteArray(16 * 1024)
    ZipInputStream(BufferedInputStream(input)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            entryCount += 1
            require(entryCount <= RAG_DOCX_MAX_ENTRIES) {
                "DOCX 压缩包 entry 数量超过 $RAG_DOCX_MAX_ENTRIES 个上限，已拒绝导入"
            }
            if (entry.isDirectory) {
                zip.closeEntry()
                continue
            }
            val entryName = entry.name?.replace('\\', '/')?.trimStart('/')
            val collecting = entryName.equals(RAG_DOCX_DOCUMENT_ENTRY, ignoreCase = true) && documentXml == null
            val entryOut = if (collecting) ByteArrayOutputStream() else null
            var entryBytes = 0L
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) break
                entryBytes += read
                require(entryBytes <= RAG_DOCX_MAX_ENTRY_BYTES) {
                    "DOCX 内单个文件解压后超过 8MB 上限，已拒绝导入"
                }
                totalBytes += read
                require(totalBytes <= RAG_DOCX_MAX_TOTAL_BYTES) {
                    "DOCX 解压总量超过 16MB 上限，已拒绝导入"
                }
                entryOut?.write(buffer, 0, read)
            }
            if (entryOut != null) documentXml = entryOut.toByteArray()
            zip.closeEntry()
        }
    }
    val xml = documentXml
        ?: throw IllegalArgumentException("不是有效的 Word(.docx) 文件：压缩包内缺少 $RAG_DOCX_DOCUMENT_ENTRY")
    return parseDocxDocumentXml(xml)
}

private fun parseDocxDocumentXml(xml: ByteArray): String {
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    factory.isExpandEntityReferences = false
    // 关闭外部实体与 DOCTYPE，避免 XXE；部分实现不支持这些 feature 时忽略。
    runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
    runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    runCatching { factory.isXIncludeAware = false }
    val document = try {
        factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
    } catch (err: Exception) {
        throw IllegalArgumentException("无法解析 Word(.docx) 正文：${err.message ?: err.javaClass.simpleName}", err)
    }
    val root = document.documentElement
        ?: throw IllegalArgumentException("无法解析 Word(.docx) 正文：XML 根节点缺失")
    val out = StringBuilder()
    appendDocxNodeText(root, out)
    return out.toString().trim()
}

private fun appendDocxNodeText(node: Node, out: StringBuilder) {
    if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
        // 只有 <w:t> 内的文本属于正文，其余文本节点（如 instrText）忽略。
        if (node.parentNode?.let(::docxLocalName) == "t") {
            out.append(node.nodeValue ?: "")
        }
        return
    }
    when (docxLocalName(node)) {
        "tab" -> {
            out.append('\t')
            return
        }
        "br", "cr" -> {
            out.append('\n')
            return
        }
        "noBreakHyphen" -> {
            out.append('-')
            return
        }
    }
    val children = node.childNodes
    for (index in 0 until children.length) {
        appendDocxNodeText(children.item(index), out)
    }
    if (docxLocalName(node) == "p") out.append('\n')
}

private fun docxLocalName(node: Node): String? =
    (node.localName ?: node.nodeName)?.substringAfter(':')

internal object LocalRagChunker {
    fun split(
        text: String,
        maxChunkChars: Int = 450,
        overlapChars: Int = 80,
    ): List<String> {
        val normalized = text.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return emptyList()
        if (normalized.length <= maxChunkChars) return listOf(normalized)

        val chunks = mutableListOf<String>()
        var start = 0
        val stepFloor = (maxChunkChars - overlapChars).coerceAtLeast(120)
        while (start < normalized.length) {
            var end = (start + maxChunkChars).coerceAtMost(normalized.length)
            if (end < normalized.length) {
                val breakAt = normalized.lastIndexOf('\n', end)
                if (breakAt > start + maxChunkChars / 2) {
                    end = breakAt
                } else {
                    val sentenceAt = maxOf(
                        normalized.lastIndexOf('。', end),
                        normalized.lastIndexOf('.', end),
                        normalized.lastIndexOf(' ', end),
                    )
                    if (sentenceAt > start + maxChunkChars / 2) {
                        end = sentenceAt + 1
                    }
                }
            }
            val piece = normalized.substring(start, end).trim()
            if (piece.isNotEmpty()) {
                chunks.add(piece)
            }
            if (end >= normalized.length) break
            val nextStart = (end - overlapChars).coerceAtLeast(start + stepFloor / 2)
            start = if (nextStart <= start) end else nextStart
        }
        return chunks
    }

    fun scoreLexicalOverlap(query: String, chunkText: String): Double {
        val qLower = query.trim().lowercase(Locale.ROOT)
        if (qLower.isEmpty()) return 0.0
        val cLower = chunkText.lowercase(Locale.ROOT)

        var score = 0.0
        val asciiWords = Regex("[a-z0-9_]{2,}").findAll(qLower).map { it.value }.toSet()
        asciiWords.forEach { word ->
            if (cLower.contains(word)) score += 2.5
        }

        val cjkChars = qLower.filter { ch ->
            Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN
        }
        if (cjkChars.length >= 2) {
            val bigrams = (0 until cjkChars.length - 1).map { idx -> cjkChars.substring(idx, idx + 2) }.toSet()
            bigrams.forEach { bg ->
                if (cLower.contains(bg)) score += 2.0
            }
        } else if (cjkChars.length == 1 && cLower.contains(cjkChars)) {
            score += 1.0
        }
        return score
    }
}

private class LocalRagDbHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    "eta_local_rag.db",
    null,
    2,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rag_documents (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                char_count INTEGER NOT NULL,
                chunk_count INTEGER NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                scoped_conversation_id TEXT DEFAULT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rag_chunks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                doc_id TEXT NOT NULL,
                chunk_index INTEGER NOT NULL,
                content TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rag_chunks_doc ON rag_chunks(doc_id)")
        try {
            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS rag_chunks_fts USING fts5(
                    content,
                    doc_id UNINDEXED,
                    tokenize='unicode61'
                )
                """.trimIndent(),
            )
        } catch (_: Throwable) {
            // 设备 SQLite 不支持 FTS5 时由普通分块检索兜底。
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE rag_documents ADD COLUMN scoped_conversation_id TEXT DEFAULT NULL")
            } catch (_: android.database.SQLException) {
                // 兼容已存在目标列的升级场景。
            }
        }
    }
}

internal object LocalRagRepository {
    @Volatile
    private var dbHelper: LocalRagDbHelper? = null

    private val _documents = MutableStateFlow<List<RagDocumentSummary>>(emptyList())
    val documentsFlow: StateFlow<List<RagDocumentSummary>> = _documents.asStateFlow()

    private fun helper(context: Context): LocalRagDbHelper {
        val current = dbHelper
        if (current != null) return current
        return synchronized(this) {
            dbHelper ?: LocalRagDbHelper(context).also { dbHelper = it }
        }
    }

    suspend fun refreshDocuments(context: Context): List<RagDocumentSummary> = withContext(Dispatchers.IO) {
        val list = queryDocumentsSync(helper(context).readableDatabase)
        _documents.value = list
        list
    }

    suspend fun importFromUri(context: Context, uri: Uri): Result<RagDocumentSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val title = queryDisplayName(context, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null }
                ?: "未命名文档.txt"
            val extension = title.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mimeType = runCatching { resolver.getType(uri) }.getOrNull()?.lowercase(Locale.ROOT)
            val isDocx = extension == "docx" || mimeType == RAG_DOCX_MIME
            val isPdf = extension == "pdf" || mimeType == RAG_PDF_MIME
            val extractedText = when {
                isDocx -> {
                    val bytes = openBoundedBytes(
                        context = context,
                        uri = uri,
                        maxBytes = RAG_DOCX_MAX_ENTRY_BYTES,
                        tooLargeMessage = "Word(.docx) 文件超过 8MB，暂不支持导入本地知识库",
                    ) ?: error("无法读取所选文件")
                    extractDocxPlainText(ByteArrayInputStream(bytes))
                }
                isPdf -> {
                    val bytes = openBoundedBytes(
                        context = context,
                        uri = uri,
                        maxBytes = 12L * 1024L * 1024L,
                        tooLargeMessage = "PDF 文件超过 12MB，暂不支持导入本地知识库",
                    ) ?: error("无法读取所选文件")
                    val text = runCatching { RagPdfTextExtractor.extract(context.applicationContext, bytes) }
                        .getOrElse { err -> throw IllegalArgumentException(err.message ?: "PDF 解析失败", err) }
                    if (text.isBlank()) {
                        throw IllegalArgumentException("未能从该 PDF 提取到文字，可能为扫描图片版 PDF")
                    }
                    text
                }
                else -> {
                    val bytes = openBoundedBytes(
                        context = context,
                        uri = uri,
                        maxBytes = 4L * 1024L * 1024L,
                        tooLargeMessage = "文件超过 4MB，暂不支持直接作为文本知识库导入",
                    ) ?: error("无法读取所选文件")
                    bytes.toString(Charsets.UTF_8)
                }
            }
            // 三种来源统一走 importTextDocumentInternal（即 importTextDocument 的同一实现）落库分块。
            importTextDocumentInternal(context, title, extractedText)
        }
    }

    private fun openBoundedBytes(
        context: Context,
        uri: Uri,
        maxBytes: Long,
        tooLargeMessage: String,
    ): ByteArray? = context.contentResolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            require(total <= maxBytes) { tooLargeMessage }
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    }

    /** 仅 Android 运行期可用（PDFBox-Android 需要加载资产字体），JVM 单测不触碰该路径。 */
    private object RagPdfTextExtractor {
        fun extract(appContext: Context, bytes: ByteArray): String {
            PDFBoxResourceLoader.init(appContext)
            val document = PDDocument.load(bytes)
            try {
                val stripper = PDFTextStripper().apply {
                    startPage = 1
                    endPage = minOf(document.numberOfPages, 150)
                }
                return stripper.getText(document)
            } finally {
                runCatching { document.close() }
            }
        }
    }

    suspend fun importTextDocument(
        context: Context,
        title: String,
        rawContent: String,
    ): Result<RagDocumentSummary> = withContext(Dispatchers.IO) {
        runCatching { importTextDocumentInternal(context, title, rawContent) }
    }

    private fun importTextDocumentInternal(
        context: Context,
        title: String,
        rawContent: String,
    ): RagDocumentSummary {
        val cleanTitle = title.trim().ifBlank { "未命名文档" }
        val chunks = LocalRagChunker.split(rawContent)
        require(chunks.isNotEmpty()) { "文档内容为空，无法建立索引" }

        val docId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val db = helper(context).writableDatabase
        val hasFts = hasFtsTable(db)
        db.beginTransaction()
        try {
            val docValues = ContentValues().apply {
                put("id", docId)
                put("title", cleanTitle)
                put("char_count", rawContent.length)
                put("chunk_count", chunks.size)
                put("enabled", 1)
                put("created_at", now)
            }
            db.insertOrThrow("rag_documents", null, docValues)
            chunks.forEachIndexed { index, chunk ->
                val chunkValues = ContentValues().apply {
                    put("doc_id", docId)
                    put("chunk_index", index)
                    put("content", chunk)
                }
                val rowId = db.insertOrThrow("rag_chunks", null, chunkValues)
                if (hasFts) {
                    val ftsValues = ContentValues().apply {
                        put("rowid", rowId)
                        put("content", chunk)
                        put("doc_id", docId)
                    }
                    try {
                        db.insert("rag_chunks_fts", null, ftsValues)
                    } catch (_: Throwable) {
                        // FTS 写入失败时保留普通分块，检索会自动回退到本地评分。
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        val summary = RagDocumentSummary(
            id = docId,
            title = cleanTitle,
            charCount = rawContent.length,
            chunkCount = chunks.size,
            enabled = true,
            scopedConversationId = null,
            createdAt = now,
        )
        _documents.value = queryDocumentsSync(db)
        return summary
    }

    suspend fun toggleDocumentEnabled(
        context: Context,
        docId: String,
        enabled: Boolean,
    ) = withContext(Dispatchers.IO) {
        val db = helper(context).writableDatabase
        val values = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        db.update("rag_documents", values, "id = ?", arrayOf(docId))
        _documents.value = queryDocumentsSync(db)
    }

    suspend fun setDocumentEnabled(context: Context, docId: String, enabled: Boolean) =
        toggleDocumentEnabled(context, docId, enabled)

    suspend fun setDocumentScope(context: Context, docId: String, conversationId: String?) =
        withContext(Dispatchers.IO) {
            val db = helper(context).writableDatabase
            val values = ContentValues().apply {
                put("scoped_conversation_id", conversationId?.trim()?.ifBlank { null })
            }
            db.update("rag_documents", values, "id = ?", arrayOf(docId))
            _documents.value = queryDocumentsSync(db)
        }

    suspend fun deleteDocument(context: Context, docId: String) = withContext(Dispatchers.IO) {
        val db = helper(context).writableDatabase
        val hasFts = hasFtsTable(db)
        db.beginTransaction()
        try {
            if (hasFts) {
                try {
                    db.delete("rag_chunks_fts", "doc_id = ?", arrayOf(docId))
                } catch (_: Throwable) {
                    // FTS 表不可用时仍继续删除普通分块和文档记录。
                }
            }
            db.delete("rag_chunks", "doc_id = ?", arrayOf(docId))
            db.delete("rag_documents", "id = ?", arrayOf(docId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _documents.value = queryDocumentsSync(db)
    }

    private fun hasFtsTable(db: SQLiteDatabase): Boolean = runCatching {
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='rag_chunks_fts'",
            null,
        ).use { it.moveToFirst() }
    }.getOrDefault(false)

    suspend fun searchRelevantChunks(
        context: Context,
        query: String,
        limit: Int = 4,
        currentConversationId: String? = null,
    ): List<RagHit> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return@withContext emptyList()
        val db = helper(context).readableDatabase
        val enabledDocs = queryDocumentsSync(db).filter { it.isAvailableIn(currentConversationId) }.associateBy { it.id }
        if (enabledDocs.isEmpty()) return@withContext emptyList()

        val ftsHits = if (hasFtsTable(db)) queryFts(db, enabledDocs, cleanQuery, limit, currentConversationId) else emptyList()
        if (ftsHits.isNotEmpty()) return@withContext ftsHits

        // 中文连续词在 unicode61 下不易拆词时，回退到本地双字/词项评分，确保离线稳定命中。
        val candidates = mutableListOf<RagHit>()
        val placeholders = enabledDocs.keys.joinToString(",") { "?" }
        val sql = "SELECT doc_id, chunk_index, content FROM rag_chunks WHERE doc_id IN ($placeholders)"
        db.rawQuery(sql, enabledDocs.keys.toTypedArray()).use { cursor ->
            val docIdx = cursor.getColumnIndexOrThrow("doc_id")
            val chunkIdx = cursor.getColumnIndexOrThrow("chunk_index")
            val contentIdx = cursor.getColumnIndexOrThrow("content")
            while (cursor.moveToNext()) {
                val docId = cursor.getString(docIdx)
                val content = cursor.getString(contentIdx)
                val score = LocalRagChunker.scoreLexicalOverlap(cleanQuery, content)
                if (score > 0.0) {
                    candidates.add(
                        RagHit(
                            docId = docId,
                            docTitle = enabledDocs[docId]?.title ?: docId,
                            chunkIndex = cursor.getInt(chunkIdx),
                            content = content,
                            score = score,
                        ),
                    )
                }
            }
        }
        candidates.sortedByDescending { it.score }.take(limit)
    }

    /** 只读检索预览，供 RAG 管理面板展示命中片段。 */
    fun previewMatches(
        query: String,
        conversationId: String? = null,
        limit: Int = 4,
    ): List<RagMatchPreview> {
        val db = dbHelper?.readableDatabase ?: return emptyList()
        return previewMatchesSync(db, query, conversationId, limit)
    }

    fun previewMatches(
        context: Context,
        query: String,
        conversationId: String? = null,
        limit: Int = 4,
    ): List<RagMatchPreview> = previewMatchesSync(helper(context).readableDatabase, query, conversationId, limit)

    private fun previewMatchesSync(
        db: SQLiteDatabase,
        query: String,
        conversationId: String?,
        limit: Int,
    ): List<RagMatchPreview> {
        val hits = searchRelevantChunksSync(db, query, limit.coerceAtLeast(1), conversationId)
        val terms = previewTerms(query)
        return hits.map { hit ->
            RagMatchPreview(
                docTitle = hit.docTitle,
                snippet = hit.content.trim().take(220),
                score = hit.score.toFloat(),
                matchedTerms = terms.filter { hit.content.contains(it, ignoreCase = true) }.distinct(),
            )
        }
    }

    private fun searchRelevantChunksSync(
        db: SQLiteDatabase,
        query: String,
        limit: Int,
        currentConversationId: String?,
    ): List<RagHit> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return emptyList()
        val availableDocs = queryDocumentsSync(db).filter { it.isAvailableIn(currentConversationId) }.associateBy { it.id }
        if (availableDocs.isEmpty()) return emptyList()
        val candidates = mutableListOf<RagHit>()
        val placeholders = availableDocs.keys.joinToString(",") { "?" }
        db.rawQuery("SELECT doc_id, chunk_index, content FROM rag_chunks WHERE doc_id IN ($placeholders)", availableDocs.keys.toTypedArray()).use { cursor ->
            val docIdx = cursor.getColumnIndexOrThrow("doc_id")
            val chunkIdx = cursor.getColumnIndexOrThrow("chunk_index")
            val contentIdx = cursor.getColumnIndexOrThrow("content")
            while (cursor.moveToNext()) {
                val docId = cursor.getString(docIdx)
                val content = cursor.getString(contentIdx)
                val score = LocalRagChunker.scoreLexicalOverlap(cleanQuery, content)
                if (score > 0.0) candidates += RagHit(docId, availableDocs[docId]?.title ?: docId, cursor.getInt(chunkIdx), content, score)
            }
        }
        return candidates.sortedByDescending { it.score }.take(limit)
    }

    private fun previewTerms(query: String): List<String> = buildList {
        addAll(Regex("[a-zA-Z0-9_]{2,}").findAll(query).map { it.value }.toList())
        val han = query.filter { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
        if (han.length >= 2) addAll((0 until han.length - 1).map { han.substring(it, it + 2) })
        if (han.length == 1) add(han)
    }.distinct()

    internal fun RagDocumentSummary.isAvailableIn(conversationId: String?): Boolean =
        enabled && (scopedConversationId == null || scopedConversationId == conversationId)

    fun formatContextInjection(hits: List<RagHit>): String? {
        if (hits.isEmpty()) return null
        return buildString {
            appendLine("<local_knowledge_context>")
            appendLine("以下是从本地知识库检索出的最相关文档片段，回答时请优先参考并在必要时注明出处文件名：")
            hits.forEachIndexed { idx, hit ->
                appendLine("[片段 ${idx + 1} | 来源: ${hit.docTitle} #${hit.chunkIndex + 1}]")
                appendLine(hit.content)
                appendLine()
            }
            append("</local_knowledge_context>")
        }
    }

    private fun queryFts(
        db: SQLiteDatabase,
        enabledDocs: Map<String, RagDocumentSummary>,
        query: String,
        limit: Int,
        conversationId: String?,
    ): List<RagHit> {
        val tokens = Regex("[\\p{L}\\p{N}_]{2,}")
            .findAll(query)
            .map { "\"${it.value.replace("\"", "")}\"*" }
            .distinct()
            .take(6)
            .toList()
        if (tokens.isEmpty()) return emptyList()
        val ftsExpr = tokens.joinToString(" OR ")
        val hits = mutableListOf<RagHit>()
        try {
            val sql = """
                SELECT c.doc_id, c.chunk_index, c.content, bm25(f) AS rank_score
                FROM rag_chunks_fts f
                JOIN rag_chunks c ON f.rowid = c.id
                JOIN rag_documents d ON d.id = c.doc_id
                WHERE f MATCH ?
                  AND d.enabled = 1
                  AND ${if (conversationId != null) "(d.scoped_conversation_id IS NULL OR d.scoped_conversation_id = ?)" else "d.scoped_conversation_id IS NULL"}
                ORDER BY rank_score ASC
                LIMIT ?
            """.trimIndent()
            val args = if (conversationId != null) {
                arrayOf(ftsExpr, conversationId, (limit * 3).toString())
            } else {
                arrayOf(ftsExpr, (limit * 3).toString())
            }
            db.rawQuery(sql, args).use { cursor ->
                val docIdx = cursor.getColumnIndexOrThrow("doc_id")
                val chunkIdx = cursor.getColumnIndexOrThrow("chunk_index")
                val contentIdx = cursor.getColumnIndexOrThrow("content")
                val rankIdx = cursor.getColumnIndexOrThrow("rank_score")
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(docIdx)
                    val doc = enabledDocs[docId] ?: continue
                    hits.add(
                        RagHit(
                            docId = docId,
                            docTitle = doc.title,
                            chunkIndex = cursor.getInt(chunkIdx),
                            content = cursor.getString(contentIdx),
                            score = -cursor.getDouble(rankIdx),
                        ),
                    )
                    if (hits.size >= limit) break
                }
            }
        } catch (_: Throwable) {
            // 不支持 FTS 查询时由调用方使用本地词项评分回退。
        }
        return hits
    }

    private fun queryDocumentsSync(db: SQLiteDatabase): List<RagDocumentSummary> {
        val list = mutableListOf<RagDocumentSummary>()
        db.rawQuery(
            "SELECT id, title, char_count, chunk_count, enabled, scoped_conversation_id, created_at FROM rag_documents ORDER BY created_at DESC",
            null,
        ).use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow("id")
            val titleIdx = cursor.getColumnIndexOrThrow("title")
            val charIdx = cursor.getColumnIndexOrThrow("char_count")
            val chunkIdx = cursor.getColumnIndexOrThrow("chunk_count")
            val enabledIdx = cursor.getColumnIndexOrThrow("enabled")
            val scopeIdx = cursor.getColumnIndexOrThrow("scoped_conversation_id")
            val createdIdx = cursor.getColumnIndexOrThrow("created_at")
            while (cursor.moveToNext()) {
                list.add(
                    RagDocumentSummary(
                        id = cursor.getString(idIdx),
                        title = cursor.getString(titleIdx),
                        charCount = cursor.getInt(charIdx),
                        chunkCount = cursor.getInt(chunkIdx),
                        enabled = cursor.getInt(enabledIdx) != 0,
                        scopedConversationId = cursor.getString(scopeIdx),
                        createdAt = cursor.getLong(createdIdx),
                    ),
                )
            }
        }
        return list
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
}

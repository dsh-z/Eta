package io.github.mangi.eta.ui.markdown

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.mangi.eta.R
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class ArtifactPreviewKind(val badgeLabel: String) {
    HTML("HTML"),
    SVG("SVG"),
    MERMAID("Mermaid"),
}

internal data class ArtifactPreviewSpec(
    val kind: ArtifactPreviewKind,
    val source: String,
)

internal data class WorkspaceArtifactFile(
    val fileName: String,
    val file: File,
    val kind: ArtifactPreviewKind,
)

internal object ArtifactPreviewEngine {
    internal const val SANDBOX_ORIGIN = "https://eta-artifact.invalid/"
    internal const val MERMAID_SCRIPT_URL = "${SANDBOX_ORIGIN}assets/mermaid.min.js"
    internal const val MERMAID_ASSET_PATH = "artifacts/mermaid.min.js"
    private const val MAX_PREVIEW_FILE_BYTES = 4L * 1024L * 1024L
    private val WORKSPACE_ARTIFACT_PATH_REGEX = Regex(
        """(/(?:data/(?:user/\d+|data)/[^\s`"'()<>]+|workspace)/[^\s`"'()<>]+\.(?:html?|svg|mmd|mermaid))""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 从助手回复正文中提取位于本应用私有目录内的 HTML / SVG / Mermaid 文件，
     * 严格限制在 `appFilesDir` 沙盒范围内，便于一键预览 AI 写入工作区的网页或图表。
     */
    fun extractWorkspaceArtifacts(content: String, appFilesDir: File): List<WorkspaceArtifactFile> {
        if (content.isBlank()) return emptyList()
        val canonicalRoot = runCatching { appFilesDir.canonicalFile }.getOrNull() ?: return emptyList()
        val workspaceRoot = File(canonicalRoot, "terminal-user/workspace")
        val seen = linkedSetOf<String>()
        val results = mutableListOf<WorkspaceArtifactFile>()

        WORKSPACE_ARTIFACT_PATH_REGEX.findAll(content).forEach { match ->
            val rawPath = match.groupValues[1].trimEnd('.', ',', ';', ':', ')', ']', '}')
            val candidateFile = when {
                rawPath.startsWith("/workspace/", ignoreCase = true) ->
                    File(workspaceRoot, rawPath.removePrefix("/workspace/"))
                else -> File(rawPath)
            }
            val canonical = runCatching { candidateFile.canonicalFile }.getOrNull() ?: return@forEach
            val rootPath = canonicalRoot.path
            val insideRoot = canonical.path == rootPath ||
                canonical.path.startsWith(rootPath + File.separator)
            if (!insideRoot || !canonical.isFile || !canonical.canRead()) return@forEach
            if (canonical.length() !in 1L..MAX_PREVIEW_FILE_BYTES) return@forEach
            if (!seen.add(canonical.path)) return@forEach
            val kind = kindForExtension(canonical.extension) ?: return@forEach
            results.add(
                WorkspaceArtifactFile(
                    fileName = canonical.name,
                    file = canonical,
                    kind = kind,
                ),
            )
        }
        return results
    }

    private fun kindForExtension(extension: String): ArtifactPreviewKind? = when (extension.lowercase(Locale.US)) {
        "html", "htm" -> ArtifactPreviewKind.HTML
        "svg" -> ArtifactPreviewKind.SVG
        "mmd", "mermaid" -> ArtifactPreviewKind.MERMAID
        else -> null
    }

    /**
     * 判断代码块是否支持交互式 Artifacts 预览（HTML / SVG / Mermaid）。
     */
    fun detect(language: String?, source: String): ArtifactPreviewSpec? {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return null
        val lang = language?.trim()?.lowercase(Locale.US).orEmpty()
        val lower = trimmed.lowercase(Locale.US)
        return when {
            lang == "mermaid" || lang == "mmd" ->
                ArtifactPreviewSpec(ArtifactPreviewKind.MERMAID, trimmed)
            lang == "svg" || (lang == "xml" && lower.contains("<svg")) || lower.startsWith("<svg") ->
                ArtifactPreviewSpec(ArtifactPreviewKind.SVG, trimmed)
            lang == "html" || lang == "htm" ||
                lower.startsWith("<!doctype html") ||
                lower.startsWith("<html") ->
                ArtifactPreviewSpec(ArtifactPreviewKind.HTML, trimmed)
            else -> null
        }
    }

    /**
     * 构造注入隔离沙盒 WebView 的完整 HTML 文档。
     */
    fun buildDocument(spec: ArtifactPreviewSpec, isDark: Boolean): String = when (spec.kind) {
        ArtifactPreviewKind.HTML -> buildHtmlDocument(spec.source, isDark)
        ArtifactPreviewKind.SVG -> buildSvgDocument(spec.source, isDark)
        ArtifactPreviewKind.MERMAID -> buildMermaidDocument(spec.source, isDark)
    }

    private fun buildHtmlDocument(source: String, isDark: Boolean): String {
        val lower = source.lowercase(Locale.US)
        if (lower.contains("<html") || lower.contains("<!doctype")) {
            return source
        }
        val bg = if (isDark) "#0E0F13" else "#FFFFFF"
        val fg = if (isDark) "#F2F2F7" else "#1C1C1E"
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=5.0" />
              <style>
                html, body {
                  margin: 0;
                  padding: 16px;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  box-sizing: border-box;
                }
                * { box-sizing: border-box; }
              </style>
            </head>
            <body>
            $source
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildSvgDocument(source: String, isDark: Boolean): String {
        val bg = if (isDark) "#0E0F13" else "#F7F8FA"
        val fg = if (isDark) "#F2F2F7" else "#1C1C1E"
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=6.0" />
              <style>
                html, body {
                  margin: 0;
                  padding: 16px;
                  min-height: 100vh;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  background: $bg;
                  color: $fg;
                  box-sizing: border-box;
                }
                svg {
                  max-width: 100%;
                  height: auto;
                  display: block;
                }
              </style>
            </head>
            <body>
            $source
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildMermaidDocument(source: String, isDark: Boolean): String {
        val bg = if (isDark) "#0E0F13" else "#FFFFFF"
        val fg = if (isDark) "#F2F2F7" else "#1C1C1E"
        val errBg = if (isDark) "#2C1618" else "#FFF1F0"
        val errFg = if (isDark) "#FF8A80" else "#CF1322"
        val theme = if (isDark) "dark" else "default"
        val escapedSource = escapeHtml(source)
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=6.0" />
              <style>
                html, body {
                  margin: 0;
                  padding: 18px 14px;
                  min-height: 100vh;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  box-sizing: border-box;
                }
                #stage {
                  display: flex;
                  justify-content: center;
                  align-items: flex-start;
                  width: 100%;
                  overflow: auto;
                }
                #stage svg {
                  max-width: 100%;
                  height: auto;
                }
                #error {
                  display: none;
                  padding: 12px 14px;
                  border-radius: 12px;
                  background: $errBg;
                  color: $errFg;
                  font-size: 13px;
                  line-height: 1.5;
                  white-space: pre-wrap;
                  word-break: break-word;
                }
              </style>
              <script src="$MERMAID_SCRIPT_URL"></script>
            </head>
            <body>
              <div id="stage"></div>
              <pre id="error"></pre>
              <script id="mermaid-source" type="text/plain">$escapedSource</script>
              <script>
                (async function() {
                  const stage = document.getElementById('stage');
                  const errBox = document.getElementById('error');
                  const raw = document.getElementById('mermaid-source').textContent || '';
                  try {
                    if (typeof mermaid === 'undefined') {
                      throw new Error('Mermaid offline script failed to load.');
                    }
                    mermaid.initialize({
                      startOnLoad: false,
                      securityLevel: 'strict',
                      theme: '$theme',
                      flowchart: { useMaxWidth: true, htmlLabels: true },
                    });
                    const rendered = await mermaid.render('eta-mermaid-graph', raw);
                    stage.innerHTML = rendered.svg;
                    if (typeof rendered.bindFunctions === 'function') {
                      rendered.bindFunctions(stage);
                    }
                  } catch (e) {
                    errBox.style.display = 'block';
                    errBox.textContent = (e && e.message) ? e.message : String(e);
                  }
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    internal fun escapeHtml(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(ch)
            }
        }
    }
}

@Composable
internal fun ArtifactPreviewButton(
    spec: ArtifactPreviewSpec,
) {
    var showPreview by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .padding(end = 4.dp)
            .clip(shape)
            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f), shape)
            .clickable(role = Role.Button, onClick = { showPreview = true })
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Play),
            contentDescription = null,
            modifier = Modifier.size(11.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.artifact_preview_action),
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MiuixTheme.colorScheme.primary,
        )
    }

    if (showPreview) {
        ArtifactPreviewDialog(
            spec = spec,
            onDismiss = { showPreview = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkspaceArtifactPreviewRow(
    content: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var artifacts by remember(content) { mutableStateOf<List<WorkspaceArtifactFile>>(emptyList()) }
    var activeSpec by remember { mutableStateOf<ArtifactPreviewSpec?>(null) }

    LaunchedEffect(content) {
        artifacts = withContext(Dispatchers.IO) {
            ArtifactPreviewEngine.extractWorkspaceArtifacts(content, context.filesDir)
        }
    }

    if (artifacts.isEmpty()) return

    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        artifacts.forEach { artifact ->
            val shape = RoundedCornerShape(999.dp)
            Row(
                modifier = Modifier
                    .clip(shape)
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f), shape)
                    .clickable(role = Role.Button) {
                        val text = runCatching { artifact.file.readText(Charsets.UTF_8) }.getOrNull()
                        if (!text.isNullOrBlank()) {
                            activeSpec = ArtifactPreviewSpec(artifact.kind, text)
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Play),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = MiuixTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.artifact_preview_file_action, artifact.fileName),
                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.primary,
                )
            }
        }
    }

    activeSpec?.let { spec ->
        ArtifactPreviewDialog(
            spec = spec,
            onDismiss = { activeSpec = null },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ArtifactPreviewDialog(
    spec: ArtifactPreviewSpec,
    onDismiss: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val document = remember(spec, isDark) { ArtifactPreviewEngine.buildDocument(spec, isDark) }
    var reloadGeneration by remember { mutableIntStateOf(0) }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MiuixTheme.colorScheme.background)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = spec.kind.badgeLabel,
                            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = stringResource(R.string.artifact_preview_title),
                        style = MiuixTheme.textStyles.title4,
                        color = MiuixTheme.colorScheme.onBackground,
                    )
                }
                IconButton(
                    onClick = { reloadGeneration++ },
                    minWidth = 36.dp,
                    minHeight = 36.dp,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                        contentDescription = stringResource(R.string.artifact_preview_reload),
                        modifier = Modifier.size(18.dp),
                        tint = MiuixTheme.colorScheme.onBackground,
                    )
                }
                Spacer(Modifier.width(2.dp))
                IconButton(
                    onClick = {
                        @Suppress("DEPRECATION")
                        clipboard.setText(AnnotatedString(spec.source))
                        copied = true
                    },
                    minWidth = 36.dp,
                    minHeight = 36.dp,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(if (copied) MiuixIcons.Symbol.Ok else MiuixIcons.Symbol.Copy),
                        contentDescription = stringResource(if (copied) R.string.copy_copied else R.string.copy_code),
                        modifier = Modifier.size(18.dp),
                        tint = if (copied) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackground,
                    )
                }
                Spacer(Modifier.width(2.dp))
                IconButton(
                    onClick = onDismiss,
                    minWidth = 36.dp,
                    minHeight = 36.dp,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                        contentDescription = stringResource(R.string.artifact_preview_close),
                        modifier = Modifier.size(18.dp),
                        tint = MiuixTheme.colorScheme.onBackground,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(MiuixTheme.colorScheme.dividerLine),
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val bgArgb = if (isDark) AndroidColor.parseColor("#0E0F13") else AndroidColor.WHITE
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            setBackgroundColor(bgArgb)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = false
                                allowFileAccess = false
                                allowContentAccess = false
                                builtInZoomControls = true
                                displayZoomControls = false
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString() ?: return null
                                    if (url == ArtifactPreviewEngine.MERMAID_SCRIPT_URL) {
                                        return runCatching {
                                            WebResourceResponse(
                                                "application/javascript",
                                                "UTF-8",
                                                context.assets.open(ArtifactPreviewEngine.MERMAID_ASSET_PATH),
                                            )
                                        }.getOrNull()
                                    }
                                    if (url.startsWith(ArtifactPreviewEngine.SANDBOX_ORIGIN)) {
                                        return WebResourceResponse(
                                            "text/plain",
                                            "UTF-8",
                                            ByteArrayInputStream(ByteArray(0)),
                                        )
                                    }
                                    return null
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean = true
                            }
                            tag = -1
                        }
                    },
                    update = { webView ->
                        val renderKey = document to reloadGeneration
                        if (webView.tag != renderKey) {
                            webView.tag = renderKey
                            webView.setBackgroundColor(bgArgb)
                            webView.loadDataWithBaseURL(
                                ArtifactPreviewEngine.SANDBOX_ORIGIN,
                                document,
                                "text/html",
                                "UTF-8",
                                null,
                            )
                        }
                    },
                    onRelease = { webView ->
                        webView.stopLoading()
                        webView.destroy()
                    },
                )
            }
        }
    }
}

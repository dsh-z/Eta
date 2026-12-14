package io.github.mangi.eta.data.model

import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import java.net.URI
import kotlinx.serialization.Serializable

@Serializable
internal enum class ImageGenBackend(val wireValue: String) {
    GEMINI("gemini"),
    OPENAI_COMPATIBLE("openai_compatible"),
    XAI("xai"),
    DOUBAO("doubao"),
    QWEN("qwen"),
    SILICONFLOW("siliconflow"),
    CUSTOM("custom");

    companion object {
        fun fromWireValue(value: String?): ImageGenBackend =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: GEMINI
    }
}

@Serializable
internal enum class ImageGenAspectRatio(
    val wireValue: String,
    @StringRes val displayLabelRes: Int,
    private val fallbackDisplayLabel: String,
) {
    AUTO("auto", R.string.imagegen_aspect_ratio_auto, "自动"),
    RATIO_1_1("1:1", R.string.imagegen_aspect_ratio_1_1, "1:1 正方形"),
    RATIO_16_9("16:9", R.string.imagegen_aspect_ratio_16_9, "16:9 横屏"),
    RATIO_9_16("9:16", R.string.imagegen_aspect_ratio_9_16, "9:16 竖屏"),
    RATIO_4_3("4:3", R.string.imagegen_aspect_ratio_4_3, "4:3 横图"),
    RATIO_3_4("3:4", R.string.imagegen_aspect_ratio_3_4, "3:4 竖图"),
    RATIO_3_2("3:2", R.string.imagegen_aspect_ratio_3_2, "3:2 相机横图"),
    RATIO_2_3("2:3", R.string.imagegen_aspect_ratio_2_3, "2:3 海报竖图");

    val displayLabel: String
        get() = AppStrings.get(displayLabelRes, fallbackDisplayLabel)

    companion object {
        fun fromWireValue(value: String?): ImageGenAspectRatio {
            val normalized = value?.trim()?.lowercase() ?: return AUTO
            return entries.firstOrNull { it.wireValue == normalized } ?: AUTO
        }
    }
}

@Serializable
internal enum class ImageGenResolution(
    val wireValue: String,
    @StringRes val displayLabelRes: Int,
    private val fallbackDisplayLabel: String,
) {
    R_1K("1K", R.string.imagegen_resolution_1k, "1K 标准"),
    R_2K("2K", R.string.imagegen_resolution_2k, "2K 高清"),
    R_4K("4K", R.string.imagegen_resolution_4k, "4K 超清");

    val displayLabel: String
        get() = AppStrings.get(displayLabelRes, fallbackDisplayLabel)

    companion object {
        fun fromWireValue(value: String?): ImageGenResolution {
            val normalized = value?.trim()?.uppercase() ?: return R_1K
            return when (normalized) {
                "1K", "STANDARD", "LOW", "MEDIUM" -> R_1K
                "2K", "HD", "HIGH" -> R_2K
                "4K", "ULTRA" -> R_4K
                else -> R_1K
            }
        }
    }
}

internal data class ImageGenModelPreset(
    val id: String,
    internal val rawLabel: String,
    @StringRes val noteRes: Int,
    private val fallbackNote: String,
    @StringRes val labelRes: Int? = null,
) {
    val label: String
        get() = labelRes?.let { AppStrings.get(it, rawLabel) } ?: rawLabel

    val note: String
        get() = AppStrings.get(noteRes, fallbackNote)
}

internal object ImageGenModelPresets {
    val GEMINI: List<ImageGenModelPreset> = listOf(
        ImageGenModelPreset(
            id = "gemini-nano-banana-2.1",
            rawLabel = "Nano Banana 2.1",
            noteRes = R.string.imagegen_preset_note_gemini_nano_banana_2_1,
            fallbackNote = "主力推荐 · 1K/2K/4K 与多图一致",
        ),
        ImageGenModelPreset(
            id = "gemini-3.1-flash-lite-image",
            rawLabel = "Nano Banana 2 Lite",
            noteRes = R.string.imagegen_preset_note_gemini_3_1_flash_lite,
            fallbackNote = "极速低价 · 仅 1K 分辨率",
        ),
        ImageGenModelPreset(
            id = "gemini-3.1-flash-image",
            rawLabel = "Nano Banana 2",
            noteRes = R.string.imagegen_preset_note_gemini_3_1_flash,
            fallbackNote = "支持 1K~4K 与多参考图",
        ),
        ImageGenModelPreset(
            id = "gemini-3-pro-image",
            rawLabel = "Nano Banana Pro",
            noteRes = R.string.imagegen_preset_note_gemini_3_pro,
            fallbackNote = "专业排版与复杂指令推理",
        ),
        ImageGenModelPreset(
            id = "gemini-2.5-flash-image",
            rawLabel = "Nano Banana 1",
            noteRes = R.string.imagegen_preset_note_gemini_2_5_flash,
            fallbackNote = "固定分辨率经典模型",
        ),
    )

    val OPENAI_COMPATIBLE: List<ImageGenModelPreset> = listOf(
        ImageGenModelPreset(
            id = "gpt-image-2.6-flare",
            rawLabel = "GPT-Image 2.6 Flare",
            noteRes = R.string.imagegen_preset_note_gpt_2_6_flare,
            fallbackNote = "OpenAI 快速高质量出图",
        ),
        ImageGenModelPreset(
            id = "gpt-image-2.6-sunburst",
            rawLabel = "GPT-Image 2.6 Sunburst",
            noteRes = R.string.imagegen_preset_note_gpt_2_6_sunburst,
            fallbackNote = "OpenAI 精细编辑与高保真",
        ),
        ImageGenModelPreset(
            id = "gpt-image-2.5-flare",
            rawLabel = "GPT-Image 2.5 Flare",
            noteRes = R.string.imagegen_preset_note_gpt_2_5_flare,
            fallbackNote = "OpenAI 2.5 快速主力",
        ),
        ImageGenModelPreset(
            id = "gpt-image-2.5-sunburst",
            rawLabel = "GPT-Image 2.5 Sunburst",
            noteRes = R.string.imagegen_preset_note_gpt_2_5_sunburst,
            fallbackNote = "OpenAI 2.5 精细编辑",
        ),
        ImageGenModelPreset(
            id = "gpt-image-1.5",
            rawLabel = "GPT-Image 1.5",
            noteRes = R.string.imagegen_preset_note_gpt_1_5,
            fallbackNote = "广泛兼容版本",
        ),
    )

    val XAI: List<ImageGenModelPreset> = listOf(
        ImageGenModelPreset(
            id = "grok-imagine-image-2.0",
            rawLabel = "Grok Imagine 2.0",
            noteRes = R.string.imagegen_preset_note_xai_grok_2_0,
            fallbackNote = "xAI 生图与最多 5 张参考图编辑",
        ),
    )

    val DOUBAO: List<ImageGenModelPreset> = listOf(
        ImageGenModelPreset(
            id = "doubao-seedream-5-5-261028",
            rawLabel = "Seedream 5.5",
            noteRes = R.string.imagegen_preset_note_doubao_5_5,
            fallbackNote = "最新主力 · 1K/2K 写实与原生透明底",
        ),
        ImageGenModelPreset(
            id = "doubao-seedream-5-0-pro-260628",
            rawLabel = "Seedream 5.0 Pro",
            noteRes = R.string.imagegen_preset_note_doubao_5_0_pro,
            fallbackNote = "1K/2K 精准编辑与高细节",
        ),
        ImageGenModelPreset(
            id = "doubao-seedream-5-0-flash-260915",
            rawLabel = "Seedream 5.0 Flash",
            noteRes = R.string.imagegen_preset_note_doubao_5_0_flash,
            fallbackNote = "1K/2K 响应迅速",
        ),
        ImageGenModelPreset(
            id = "doubao-seedream-5-0-lite-260128",
            rawLabel = "Seedream 5.0 Lite",
            noteRes = R.string.imagegen_preset_note_doubao_5_0_lite,
            fallbackNote = "支持 2K/4K 与高分辨率出图",
        ),
        ImageGenModelPreset(
            id = "doubao-seedream-4-5-251128",
            rawLabel = "Seedream 4.5",
            noteRes = R.string.imagegen_preset_note_doubao_4_5,
            fallbackNote = "经典 2K/4K 高质",
        ),
    )

    val QWEN: List<ImageGenModelPreset> = listOf(
        ImageGenModelPreset(
            id = "qwen-image-2.0-pro",
            rawLabel = "Qwen-Image 2.0 Pro",
            noteRes = R.string.imagegen_preset_note_qwen_2_0_pro,
            fallbackNote = "主力推荐 · 中文排版与写实极强",
        ),
        ImageGenModelPreset(
            id = "qwen-image-2.0",
            rawLabel = "Qwen-Image 2.0",
            noteRes = R.string.imagegen_preset_note_qwen_2_0,
            fallbackNote = "加速版 · 速度与效果均衡",
        ),
    )

    val SILICONFLOW: List<ImageGenModelPreset> = listOf(
        ImageGenModelPreset(
            id = "Qwen/Qwen-Image",
            rawLabel = "Qwen-Image",
            noteRes = R.string.imagegen_preset_note_sf_qwen_image,
            fallbackNote = "硅基流动 · 综合与中文表现优秀",
        ),
        ImageGenModelPreset(
            id = "Qwen/Qwen-Image-Edit-2509",
            rawLabel = "Qwen-Image-Edit",
            noteRes = R.string.imagegen_preset_note_sf_qwen_edit,
            fallbackNote = "硅基流动 · 支持图生图编辑",
        ),
        ImageGenModelPreset(
            id = "Kwai-Kolors/Kolors",
            rawLabel = "可图 Kolors",
            noteRes = R.string.imagegen_preset_note_sf_kolors,
            fallbackNote = "硅基流动 · 高性价比文生图",
            labelRes = R.string.imagegen_preset_label_kolors,
        ),
        ImageGenModelPreset(
            id = "black-forest-labs/FLUX.1-schnell",
            rawLabel = "FLUX.1 Schnell",
            noteRes = R.string.imagegen_preset_note_sf_flux_schnell,
            fallbackNote = "硅基流动 · 极速文生图",
        ),
    )

    fun forBackend(backend: ImageGenBackend): List<ImageGenModelPreset> = when (backend) {
        ImageGenBackend.GEMINI -> GEMINI
        ImageGenBackend.OPENAI_COMPATIBLE -> OPENAI_COMPATIBLE
        ImageGenBackend.XAI -> XAI
        ImageGenBackend.DOUBAO -> DOUBAO
        ImageGenBackend.QWEN -> QWEN
        ImageGenBackend.SILICONFLOW -> SILICONFLOW
        // 自定义接口的模型 ID 由用户手填，不提供固定预设。
        ImageGenBackend.CUSTOM -> emptyList()
    }
}

@Serializable
internal data class GeminiImageConfig(
    /** 为空时自动匹配已配置的内置 Gemini 服务商；显式设为 [ImageGenSettings.STANDALONE_LINK_ID] 表示独立配置。 */
    val linkedProviderId: String = "",
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = "",
    val endpointMode: String = GeminiEndpointMode.AI_STUDIO,
    val vertexProject: String = "",
    val vertexLocation: String = GeminiProviderSetting.DEFAULT_VERTEX_LOCATION,
) {
    companion object {
        const val DEFAULT_MODEL = "gemini-nano-banana-2.1"
    }
}

@Serializable
internal data class OpenAiImageConfig(
    val linkedProviderId: String = "",
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = DEFAULT_BASE_URL,
    val quality: String = "auto",
) {
    companion object {
        const val DEFAULT_MODEL = "gpt-image-2.6-flare"
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
    }
}

@Serializable
internal data class XaiImageConfig(
    val linkedProviderId: String = "",
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = DEFAULT_BASE_URL,
) {
    companion object {
        const val DEFAULT_MODEL = "grok-imagine-image-2.0"
        const val DEFAULT_BASE_URL = "https://api.x.ai/v1"
    }
}

@Serializable
internal data class DoubaoImageConfig(
    val linkedProviderId: String = ImageGenSettings.STANDALONE_LINK_ID,
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = DEFAULT_BASE_URL,
    val watermark: Boolean = false,
) {
    companion object {
        const val DEFAULT_MODEL = "doubao-seedream-5-5-261028"
        const val DEFAULT_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3"
    }
}

@Serializable
internal data class QwenImageConfig(
    val linkedProviderId: String = "",
    val region: SpeechRegion = SpeechRegion.BEIJING,
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = "",
    val promptExtend: Boolean = true,
    val watermark: Boolean = false,
) {
    fun defaultEndpoint(): String =
        if (region == SpeechRegion.BEIJING) "https://dashscope.aliyuncs.com"
        else "https://dashscope-intl.aliyuncs.com"

    companion object {
        const val DEFAULT_MODEL = "qwen-image-2.0-pro"
    }
}

@Serializable
internal data class SiliconFlowImageConfig(
    val linkedProviderId: String = "",
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = DEFAULT_BASE_URL,
) {
    companion object {
        const val DEFAULT_MODEL = "Qwen/Qwen-Image"
        const val DEFAULT_BASE_URL = "https://api.siliconflow.cn/v1"
    }
}

@Serializable
internal data class CustomImageConfig(
    /** 完整接口地址，例如 `https://example.com/v1/images/generations`。 */
    val endpointUrl: String = "",
    val model: String = "",
    val authHeaderName: String = "Authorization",
    val authValuePrefix: String = "Bearer ",
    val requestBodyTemplate: String = DEFAULT_REQUEST_TEMPLATE,
    /** 如 `data[0].url`、`data[0].b64_json`、`images[0]`；留空时自动兜底常见字段。 */
    val responseImagePath: String = "",
) {
    /**
     * 纯 Kotlin 本地配置校验（不访问网络、不依赖 Android Context）：
     * 返回所有需要用户修复的阻断性中文提示，空列表表示配置可安全发起请求。
     */
    fun validate(): List<String> = buildList {
        validateEndpointUrl()?.let { add(it) }
        validateAuthConfig()?.let { add(it) }
        validateRequestBodyTemplate()?.let { add(it) }
        validateResponseImagePath()?.let { add(it) }
    }

    /** 非阻断的配置建议：用于界面提醒可能的隐患，不拦截试画。 */
    fun hints(): List<String> = buildList {
        val template = requestBodyTemplate.trim()
        if (template.isEmpty()) {
            add("请求体模板为空，将自动使用默认模板：$DEFAULT_REQUEST_TEMPLATE")
        } else if (!template.contains(PROMPT_PLACEHOLDER)) {
            add("请求体模板未包含 {{prompt}} 占位符，提示词不会被发送；如接口支持提示词请补充该占位符")
        }
        if (authHeaderName.isBlank()) {
            add("鉴权 Header 名为空，将不携带 API Key（适用于本地 SD / ComfyUI 等无需鉴权的接口）")
        }
    }

    /** 第一条阻断性校验提示；null 表示本地校验通过。 */
    fun validationMessage(): String? = validate().firstOrNull()

    private fun validateEndpointUrl(): String? {
        val raw = endpointUrl.trim()
        if (raw.isEmpty()) {
            return "接口地址不能为空，请填写完整的图片生成接口 URL（例如 https://example.com/v1/images/generations）"
        }
        if (raw.any { it.isWhitespace() }) {
            return "接口地址不能包含空格或换行，请检查地址是否被截断或误粘贴"
        }
        val uri = runCatching { URI(raw) }.getOrNull()
            ?: return "接口地址格式无效，请填写完整的 http(s) URL（例如 https://example.com/v1/images/generations）"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return "接口地址必须以 http:// 或 https:// 开头（当前为「${raw.take(48)}」）"
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: uri.authority?.substringBefore(':')?.takeIf { it.isNotBlank() }
        if (host.isNullOrBlank()) {
            return "接口地址缺少有效主机名，请检查是否填写了完整的域名与端口（例如 https://example.com/v1/images/generations）"
        }
        return null
    }

    private fun validateAuthConfig(): String? {
        val header = authHeaderName.trim()
        if (header.isNotEmpty() && !AUTH_HEADER_NAME_REGEX.matches(header)) {
            return "鉴权 Header 名「${header.take(32)}」无效：仅支持字母、数字与连字符（例如 Authorization），留空表示不注入鉴权头"
        }
        if (authValuePrefix.contains('\n') || authValuePrefix.contains('\r')) {
            return "鉴权值前缀包含换行符，已拒绝使用；请删除换行后重试"
        }
        return null
    }

    private fun validateRequestBodyTemplate(): String? {
        val template = requestBodyTemplate.trim()
        if (template.isEmpty()) {
            return if (model.isBlank()) {
                "模型名为空：默认请求体模板包含 {{model}} 占位符，请填写模型名或改用不引用 {{model}} 的模板"
            } else {
                null
            }
        }
        val placeholders = scanPlaceholders(template)
        val unknown = placeholders
            .map { it.first }
            .filterNot { name -> name in SUPPORTED_PLACEHOLDERS }
            .distinct()
        if (unknown.isNotEmpty()) {
            return "请求体模板包含不支持的占位符 ${unknown.joinToString("、") { "{{$it}}" }}，支持的变量：" +
                SUPPORTED_PLACEHOLDERS.joinToString(" ") { "{{$it}}" }
        }
        if (!looksLikeJsonBody(template)) {
            return if (template.contains(PROMPT_PLACEHOLDER)) {
                "请求体模板不是合法 JSON：请检查大括号和中括号是否配对、字符串引号是否闭合、逗号是否缺失"
            } else {
                "请求体模板既不是合法 JSON，也不包含 {{prompt}} 占位符：请检查引号与逗号，或点击预设模板一键填充"
            }
        }
        val outsideString = placeholders
            .filter { !it.second && it.first in STRING_PLACEHOLDERS }
            .map { it.first }
            .distinct()
        if (outsideString.isNotEmpty()) {
            return "占位符 ${outsideString.joinToString("、") { "{{$it}}" }} 必须放在 JSON 字符串引号内" +
                "（例如 \"prompt\":\"{{prompt}}\"），否则替换后请求体会变成非法 JSON"
        }
        if (template.contains(MODEL_PLACEHOLDER) && model.isBlank()) {
            return "请求体模板引用了 {{model}}，但模型名为空；请填写模型名，或改用不引用 {{model}} 的模板"
        }
        return null
    }

    private fun validateResponseImagePath(): String? {
        val raw = responseImagePath.trim()
        if (raw.isEmpty()) {
            return "响应图片字段路径不能为空，请填写如 data[0].url / data[0].b64_json / images[0] 的提取路径（可点击预设模板一键填充）"
        }
        if (!isValidResponsePath(raw)) {
            return "响应图片字段路径「${raw.take(64)}」格式无效：请使用 data[0].url、images[0] 这类点号与数组下标写法（开头的 \$. 可省略）"
        }
        return null
    }

    /** 扫描模板中的 `{{var}}` 占位符，并记录其是否位于 JSON 字符串内部。 */
    private fun scanPlaceholders(template: String): List<Pair<String, Boolean>> {
        val result = mutableListOf<Pair<String, Boolean>>()
        var inString = false
        var escaped = false
        var index = 0
        while (index < template.length) {
            val c = template[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else if (c == '"') {
                inString = true
            }
            if (c == '{' && index + 1 < template.length && template[index + 1] == '{') {
                val end = template.indexOf("}}", index + 2)
                if (end > index + 2) {
                    val name = template.substring(index + 2, end).trim()
                    if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' }) {
                        result += name to inString
                        index = end + 2
                        continue
                    }
                }
            }
            index++
        }
        return result
    }

    /** 轻量 JSON 结构检查：不依赖 org.json，仅校验引号闭合、括号配对与顶层对象/数组形态。 */
    private fun looksLikeJsonBody(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.first() != '{' && trimmed.first() != '[') return false
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (c in trimmed) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> stack.addLast('}')
                '[' -> stack.addLast(']')
                '}', ']' -> if (stack.removeLastOrNull() != c) return false
            }
        }
        return !inString && !escaped && stack.isEmpty()
    }

    companion object {
        const val DEFAULT_REQUEST_TEMPLATE =
            """{"model":"{{model}}","prompt":"{{prompt}}","size":"{{size}}","n":1}"""
        const val GENERIC_JSON_REQUEST_TEMPLATE =
            """{"model":"{{model}}","prompt":"{{prompt}}","size":"{{size}}","n":{{n}},"response_format":"b64_json"}"""
        const val SD_WEBUI_REQUEST_TEMPLATE =
            """{"prompt":"{{prompt}}","width":{{width}},"height":{{height}},"steps":20,"batch_size":{{n}}}"""
        const val OPENAI_RESPONSE_PATH = "data[0].url"
        const val OPENAI_B64_RESPONSE_PATH = "data[0].b64_json"
        const val SD_WEBUI_RESPONSE_PATH = "images[0]"

        private const val PROMPT_PLACEHOLDER = "{{prompt}}"
        private const val MODEL_PLACEHOLDER = "{{model}}"

        /** 运行期替换时按 JSON 字符串注入的占位符，必须写在引号内。 */
        private val STRING_PLACEHOLDERS = setOf("prompt", "model", "size", "aspect_ratio")
        private val SUPPORTED_PLACEHOLDERS =
            listOf("prompt", "model", "size", "width", "height", "aspect_ratio", "n")
        private val AUTH_HEADER_NAME_REGEX = Regex("[A-Za-z0-9-]{1,64}")
        private val RESPONSE_PATH_REGEX =
            Regex("[A-Za-z0-9_-]+(\\[\\d+])*(\\.[A-Za-z0-9_-]+(\\[\\d+])*)*")

        /** 统一响应路径写法：去掉首尾空白与可选 `$.` 前缀。 */
        internal fun normalizeResponsePath(raw: String): String =
            raw.trim().let { path ->
                when {
                    path == "$" -> ""
                    path.startsWith("\$.") -> path.removePrefix("\$.")
                    else -> path
                }
            }

        internal fun isValidResponsePath(raw: String): Boolean {
            val normalized = normalizeResponsePath(raw)
            return normalized.isNotEmpty() && RESPONSE_PATH_REGEX.matches(normalized)
        }
    }
}

/** 自定义接口常用预设模板：一键填充模板、响应路径与鉴权头，保留用户已填的接口地址与模型名。 */
internal data class CustomImagePreset(
    val id: String,
    val label: String,
    val note: String,
    val endpointUrl: String,
    val requestBodyTemplate: String,
    val responseImagePath: String,
    val authHeaderName: String,
    val authValuePrefix: String,
) {
    fun applyTo(config: CustomImageConfig): CustomImageConfig = config.copy(
        endpointUrl = config.endpointUrl.trim().ifEmpty { endpointUrl },
        requestBodyTemplate = requestBodyTemplate,
        responseImagePath = responseImagePath,
        authHeaderName = authHeaderName,
        authValuePrefix = authValuePrefix,
    )
}

internal object CustomImagePresets {
    val OPENAI_COMPATIBLE: CustomImagePreset = CustomImagePreset(
        id = "openai-compatible",
        label = "OpenAI 兼容接口",
        note = "适配 OpenAI 与多数兼容中转站：POST /v1/images/generations，Bearer 鉴权，" +
            "请求体使用 {{model}}/{{prompt}}/{{size}}，响应读取 data[0].url。",
        endpointUrl = "https://api.openai.com/v1/images/generations",
        requestBodyTemplate = CustomImageConfig.DEFAULT_REQUEST_TEMPLATE,
        responseImagePath = CustomImageConfig.OPENAI_RESPONSE_PATH,
        authHeaderName = "Authorization",
        authValuePrefix = "Bearer ",
    )

    val GENERIC_JSON: CustomImagePreset = CustomImagePreset(
        id = "generic-json",
        label = "通用自定义 JSON 接口",
        note = "适配自建网关或中转服务：Bearer 鉴权，请求体带 {{n}} 张数与 b64_json 返回格式，" +
            "响应读取 data[0].b64_json；若接口只返回图片 URL，请把响应路径改为 data[0].url。",
        endpointUrl = "https://example.com/v1/images/generations",
        requestBodyTemplate = CustomImageConfig.GENERIC_JSON_REQUEST_TEMPLATE,
        responseImagePath = CustomImageConfig.OPENAI_B64_RESPONSE_PATH,
        authHeaderName = "Authorization",
        authValuePrefix = "Bearer ",
    )

    val SD_WEBUI: CustomImagePreset = CustomImagePreset(
        id = "sd-webui",
        label = "SD WebUI / ComfyUI 本地接口",
        note = "适配本地 Stable Diffusion WebUI：POST /sdapi/v1/txt2img，无需鉴权，" +
            "使用 width/height 像素尺寸，响应读取 images[0] 的 base64 图片。",
        endpointUrl = "http://127.0.0.1:7860/sdapi/v1/txt2img",
        requestBodyTemplate = CustomImageConfig.SD_WEBUI_REQUEST_TEMPLATE,
        responseImagePath = CustomImageConfig.SD_WEBUI_RESPONSE_PATH,
        authHeaderName = "",
        authValuePrefix = "",
    )

    /** 界面按顺序展示的快捷填充预设（前两个为常用公网接口，第三个为本地接口）。 */
    val all: List<CustomImagePreset> = listOf(OPENAI_COMPATIBLE, GENERIC_JSON, SD_WEBUI)

    /** 根据当前配置匹配已套用的预设（模板与响应路径一致即视为命中）。 */
    fun match(config: CustomImageConfig): CustomImagePreset? {
        val template = config.requestBodyTemplate.trim()
        val path = CustomImageConfig.normalizeResponsePath(config.responseImagePath)
        return all.firstOrNull { it.requestBodyTemplate.trim() == template && it.responseImagePath == path }
    }
}

@Serializable
internal data class ImageGenSettings(
    val enabled: Boolean = false,
    val backend: ImageGenBackend = ImageGenBackend.GEMINI,
    val defaultAspectRatio: ImageGenAspectRatio = ImageGenAspectRatio.AUTO,
    val defaultResolution: ImageGenResolution = ImageGenResolution.R_1K,
    val gemini: GeminiImageConfig = GeminiImageConfig(),
    val openAi: OpenAiImageConfig = OpenAiImageConfig(),
    val xai: XaiImageConfig = XaiImageConfig(),
    val doubao: DoubaoImageConfig = DoubaoImageConfig(),
    val qwen: QwenImageConfig = QwenImageConfig(),
    val siliconFlow: SiliconFlowImageConfig = SiliconFlowImageConfig(),
    val custom: CustomImageConfig = CustomImageConfig(),
) {
    companion object {
        const val STANDALONE_LINK_ID = "__standalone__"
    }
}

/** 独立凭据不随普通设置写入明文 DataStore，统一使用 AndroidKeyStore AES-GCM 加密。 */
@Serializable
internal data class ImageGenCredentials(
    val geminiApiKey: String = "",
    val openAiApiKey: String = "",
    val xaiApiKey: String = "",
    val doubaoApiKey: String = "",
    val qwenApiKey: String = "",
    val siliconFlowApiKey: String = "",
    val customApiKey: String = "",
) {
    override fun toString(): String = "ImageGenCredentials(redacted)"
}

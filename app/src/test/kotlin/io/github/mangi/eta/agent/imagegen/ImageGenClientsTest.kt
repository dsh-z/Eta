package io.github.mangi.eta.agent.imagegen

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.model.CustomHeader
import io.github.mangi.eta.data.model.CustomImageConfig
import io.github.mangi.eta.data.model.CustomImagePresets
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.model.ImageGenBackend
import io.github.mangi.eta.data.model.ImageGenCredentials
import io.github.mangi.eta.data.model.ImageGenModelPresets
import io.github.mangi.eta.data.model.ImageGenResolution
import io.github.mangi.eta.data.model.ImageGenSettings
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.QwenImageConfig
import io.github.mangi.eta.data.model.SpeechRegion
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import java.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenClientsTest {

    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )
    private val samplePngBase64 = Base64.getEncoder().encodeToString(samplePngBytes)
    private val sampleJpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46,
    )
    private val sampleJpegBase64 = Base64.getEncoder().encodeToString(sampleJpegBytes)

    @Test
    fun geminiInteractionsRestStepsParsingExtractsFinalImagesOnlyAndSetsStoreFalse() {
        val config = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.GEMINI,
            model = "gemini-nano-banana-2.1",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "test-key",
        )
        val req = ImageGenRequest(
            prompt = "A cozy rainy cyberpunk cafe",
            aspectRatio = ImageGenAspectRatio.RATIO_16_9,
            resolution = ImageGenResolution.R_2K,
            referenceImages = listOf(ImageGenInputImage(samplePngBytes, "image/png")),
        )
        val body = ImageGenClient.buildGeminiInteractionsBody(config, req)
        assertEquals("gemini-nano-banana-2.1", body.getString("model"))
        assertFalse(body.getBoolean("store"))
        val format = body.getJSONObject("response_format")
        assertEquals("image", format.getString("type"))
        assertFalse(format.has("mime_type"))
        assertEquals("16:9", format.getString("aspect_ratio"))
        assertEquals("2K", format.getString("image_size"))

        // 官方 REST 响应：成品在 steps[].model_output.content[] 内，同时混合 thought 思考步骤和文本。
        val restResponseJson = JSONObject()
            .put("id", "int_rest_1")
            .put(
                "steps",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "thought")
                            .put(
                                "content",
                                JSONArray().put(
                                    JSONObject()
                                        .put("type", "image")
                                        .put("mime_type", "image/jpeg")
                                        .put("data", sampleJpegBase64),
                                ),
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("type", "model_output")
                            .put(
                                "content",
                                JSONArray()
                                    .put(JSONObject().put("type", "text").put("text", "Here are your images."))
                                    .put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put("thought", true)
                                            .put("mime_type", "image/jpeg")
                                            .put("data", sampleJpegBase64),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put("mime_type", "image/png")
                                            .put("data", samplePngBase64),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put("mime_type", "image/jpeg")
                                            .put("data", sampleJpegBase64),
                                    ),
                            ),
                    ),
            )
            .toString()

        val parsed = ImageGenClient.parseGeminiInteractionsResponse(restResponseJson)
        assertEquals(2, parsed.size)
        assertEquals("image/png", parsed[0].mimeType)
        assertEquals("image/jpeg", parsed[1].mimeType)

        // 兼容代理 outputs[] 分支同样过滤 thought 图像。
        val proxyOutputsJson = JSONObject()
            .put(
                "outputs",
                JSONArray()
                    .put(JSONObject().put("type", "image").put("thought", true).put("data", sampleJpegBase64))
                    .put(JSONObject().put("type", "image").put("data", samplePngBase64)),
            )
            .toString()
        val parsedOutputs = ImageGenClient.parseGeminiInteractionsResponse(proxyOutputsJson)
        assertEquals(1, parsedOutputs.size)
        assertEquals("image/png", parsedOutputs[0].mimeType)
    }

    @Test
    fun geminiModelCapabilitiesClampLiteTo1KAndOmitImageSizeFor25() {
        val liteConfig = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.GEMINI,
            model = "gemini-3.1-flash-lite-image",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "test-key",
            defaultResolution = ImageGenResolution.R_4K,
        )
        assertEquals(listOf(ImageGenResolution.R_1K), liteConfig.capability.supportedResolutions)
        assertEquals(ImageGenResolution.R_1K, liteConfig.effectiveDefaultResolution)
        val liteBody = ImageGenClient.buildGeminiInteractionsBody(
            liteConfig,
            ImageGenRequest(prompt = "cat", resolution = ImageGenResolution.R_4K),
        )
        assertEquals("1K", liteBody.getJSONObject("response_format").getString("image_size"))

        val legacy25Config = liteConfig.copy(
            model = "gemini-2.5-flash-image",
            geminiEndpointMode = GeminiEndpointMode.VERTEX_AI,
            baseUrl = "https://us-central1-aiplatform.googleapis.com/v1beta1",
        )
        assertFalse(legacy25Config.capability.sendsResolutionParam)
        val legacyAiStudio = ImageGenClient.buildGeminiInteractionsBody(
            legacy25Config,
            ImageGenRequest(prompt = "cat", resolution = ImageGenResolution.R_2K),
        )
        assertFalse(legacyAiStudio.getJSONObject("response_format").has("image_size"))
        val legacyVertex = ImageGenClient.buildGeminiVertexBody(
            legacy25Config,
            ImageGenRequest(prompt = "cat", resolution = ImageGenResolution.R_2K),
        )
        assertFalse(legacyVertex.getJSONObject("generationConfig").has("imageConfig"))

        // Vertex Express（无 Project）遇到区域官方地址时规范化为全局主机。
        val expressUrl = ImageGenClient.resolveVertexImageUrl(legacy25Config)
        assertEquals(
            "https://aiplatform.googleapis.com/v1beta1/publishers/google/models/gemini-2.5-flash-image:generateContent",
            expressUrl,
        )
    }

    @Test
    fun openAiPresetsExcludeRetiredGptImage1AndEditsIncludeQuality() {
        assertFalse(ImageGenModelPresets.OPENAI_COMPATIBLE.any { it.id == "gpt-image-1" })
        val retiredCap = ImageGenModelCapability.resolve(
            ImageGenBackend.OPENAI_COMPATIBLE,
            "gpt-image-1",
            "https://api.openai.com/v1",
        )
        assertNotNull(retiredCap.deprecationNotice)
        val relayCap = ImageGenModelCapability.resolve(
            ImageGenBackend.OPENAI_COMPATIBLE,
            "gpt-image-1",
            "https://relay.example.com/v1",
        )
        assertNull(relayCap.deprecationNotice)

        val gptConfig = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.OPENAI_COMPATIBLE,
            model = "gpt-image-2.6-flare",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-test",
        )
        val editMultipart = ImageGenClient.buildOpenAiEditsMultipart(
            config = gptConfig,
            request = ImageGenRequest(
                prompt = "Add sunglasses",
                aspectRatio = ImageGenAspectRatio.RATIO_16_9,
                resolution = ImageGenResolution.R_2K,
                referenceImages = listOf(ImageGenInputImage(samplePngBytes, "image/png")),
            ),
        )
        val partHeaders = editMultipart.parts.mapNotNull { it.headers?.get("Content-Disposition") }
        assertTrue(partHeaders.any { it.contains("name=\"quality\"") })
        assertTrue(partHeaders.any { it.contains("name=\"image\"") })
    }

    @Test
    fun xaiAndSiliconFlowHaveDedicatedProtocolsAndParsers() {
        val xaiConfig = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.XAI,
            model = "grok-imagine-image-2.0",
            baseUrl = "https://api.x.ai/v1",
            apiKey = "xai-key",
        )
        val xaiGen = ImageGenClient.buildXaiGenerationsBody(
            xaiConfig,
            ImageGenRequest(
                prompt = "Neon street",
                aspectRatio = ImageGenAspectRatio.RATIO_16_9,
                resolution = ImageGenResolution.R_2K,
            ),
        )
        assertEquals("2k", xaiGen.getString("resolution"))
        assertEquals("16:9", xaiGen.getString("aspect_ratio"))

        val xaiEdit = ImageGenClient.buildXaiEditsBody(
            xaiConfig,
            ImageGenRequest(
                prompt = "Sketch",
                resolution = ImageGenResolution.R_2K,
                referenceImages = listOf(
                    ImageGenInputImage(samplePngBytes, "image/png"),
                    ImageGenInputImage(sampleJpegBytes, "image/jpeg"),
                ),
            ),
        )
        assertEquals("2k", xaiEdit.getString("resolution"))
        assertEquals(2, xaiEdit.getJSONArray("images").length())

        val sfConfig = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.SILICONFLOW,
            model = "Qwen/Qwen-Image",
            baseUrl = "https://api.siliconflow.cn/v1",
            apiKey = "sf-key",
        )
        val sfBody = ImageGenClient.buildSiliconFlowBody(
            sfConfig,
            ImageGenRequest(
                prompt = "Chinese garden",
                aspectRatio = ImageGenAspectRatio.RATIO_16_9,
                resolution = ImageGenResolution.R_1K,
            ),
        )
        assertEquals("1280x720", sfBody.getString("image_size"))
        assertFalse(sfBody.has("batch_size"))
        assertFalse(sfBody.has("size"))

        // FLUX.1-schnell 仅支持 1K 档位且 16:9 必须发送官方枚举 1024x576。
        val schnellConfig = sfConfig.copy(
            model = "black-forest-labs/FLUX.1-schnell",
            defaultResolution = ImageGenResolution.R_2K,
        )
        assertEquals(listOf(ImageGenResolution.R_1K), schnellConfig.capability.supportedResolutions)
        assertEquals(ImageGenResolution.R_1K, schnellConfig.effectiveDefaultResolution)
        val schnellBody = ImageGenClient.buildSiliconFlowBody(
            schnellConfig,
            ImageGenRequest(
                prompt = "Mountain",
                aspectRatio = ImageGenAspectRatio.RATIO_16_9,
                resolution = ImageGenResolution.R_2K,
            ),
        )
        assertEquals("1024x576", schnellBody.getString("image_size"))
        val schnellAuto = ImageGenClient.buildSiliconFlowBody(
            schnellConfig,
            ImageGenRequest(
                prompt = "Mountain",
                aspectRatio = ImageGenAspectRatio.AUTO,
                resolution = ImageGenResolution.R_2K,
            ),
        )
        assertEquals("1024x1024", schnellAuto.getString("image_size"))

        // 验证硅基流动 images[].url 响应能正确下载解析。
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "image/png")
                    .body(samplePngBytes.toResponseBody())
                    .build()
            }
            .build()
        val sfResp = """{"images":[{"url":"https://sf-cdn.example.com/out.png"}]}"""
        val sfParsed = ImageGenClient.parseOpenAiImageResponse(sfResp, null, fakeClient)
        assertEquals(1, sfParsed.size)
        assertEquals("image/png", sfParsed[0].mimeType)
    }

    @Test
    fun doubaoOfficialModelIdsAndCustomEndpointPreservation() {
        val ids = ImageGenModelPresets.DOUBAO.map { it.id }
        assertTrue("doubao-seedream-5-5-261028" in ids)
        assertTrue("doubao-seedream-5-0-pro-260628" in ids)
        assertTrue("doubao-seedream-5-0-flash-260915" in ids)
        assertTrue("doubao-seedream-5-0-lite-260128" in ids)

        // 未知自定义 Endpoint ID 不被硬降级，允许 4K 直传。
        val customEpSize = ImageGenSizeMapper.doubaoSize(
            aspectRatio = ImageGenAspectRatio.AUTO,
            resolution = ImageGenResolution.R_4K,
            model = "ep-20261119-custom",
        )
        assertEquals("4K", customEpSize)
    }

    @Test
    fun credentialsAndBaseUrlStayStrictlyBoundAndEnforceHttps() {
        val beijingBailian = OpenAiCompatibleProviderSetting(
            id = BuiltinProviders.BAILIAN_ID,
            name = "阿里百炼",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            sourceType = ProviderSourceTypes.BAILIAN,
            apiKey = "sk-beijing",
            customHeaders = listOf(CustomHeader("X-Tenant", "bj")),
        )
        // 用户选择新加坡并填写独立新加坡 Key：必须请求新加坡域名，且不携带北京服务商 Header。
        val standaloneSg = ImageGenSettingsRepository.resolveRuntimeConfigPure(
            settings = ImageGenSettings(
                enabled = true,
                backend = ImageGenBackend.QWEN,
                qwen = QwenImageConfig(
                    linkedProviderId = "",
                    region = SpeechRegion.SINGAPORE,
                ),
            ),
            credentials = ImageGenCredentials(qwenApiKey = "sk-singapore"),
            allProviders = listOf(beijingBailian),
        )
        assertEquals("https://dashscope-intl.aliyuncs.com", standaloneSg.baseUrl)
        assertEquals("sk-singapore", standaloneSg.apiKey)
        assertTrue(standaloneSg.customHeaders.isEmpty())

        // 关联模式：即使独立字段填了其他 URL，也完整使用关联服务商的地址、Key 和 Header，不跨主机发送 Key。
        val linkedBj = ImageGenSettingsRepository.resolveRuntimeConfigPure(
            settings = ImageGenSettings(
                enabled = true,
                backend = ImageGenBackend.QWEN,
                qwen = QwenImageConfig(
                    linkedProviderId = BuiltinProviders.BAILIAN_ID,
                    region = SpeechRegion.SINGAPORE,
                    baseUrl = "https://evil.example.com",
                ),
            ),
            credentials = ImageGenCredentials(),
            allProviders = listOf(beijingBailian),
        )
        assertEquals("https://dashscope.aliyuncs.com", linkedBj.baseUrl)
        assertEquals("sk-beijing", linkedBj.apiKey)
        assertEquals(1, linkedBj.customHeaders.size)

        // 公网 HTTP 被拦截，HTTPS 与 localhost HTTP 放行。
        assertNotNull(ImageGenSettingsRepository.validateEndpointUrl("http://api.openai.com/v1"))
        assertNull(ImageGenSettingsRepository.validateEndpointUrl("https://api.openai.com/v1"))
        assertNull(ImageGenSettingsRepository.validateEndpointUrl("http://127.0.0.1:8080/v1"))
    }

    @Test
    fun safeHttpErrorRedactsSecretsAndPreservesDashScopeCode() {
        val (code, msg) = ImageGenClient.buildSafeHttpError(
            label = "千问 Qwen-Image",
            httpCode = 401,
            rawBody = """{"code":"InvalidApiKey","message":"Bearer sk-secret1234567890 echoed prompt secret","request_id":"req-abc-123"}""",
            isDashScope = true,
        )
        assertEquals("QWEN_InvalidApiKey", code)
        assertTrue(msg.contains("InvalidApiKey"))
        assertTrue(msg.contains("req-abc-123"))
        assertFalse(msg.contains("sk-secret1234567890"))
        assertFalse(msg.contains("echoed prompt secret"))
    }

    @Test
    fun authClientBlocksRedirectsAndQwenEditPreservesPortraitAspectRatioAt2K() {
        assertFalse(ImageGenClient.authHttpClient.followRedirects)
        assertFalse(ImageGenClient.authHttpClient.followSslRedirects)
        assertFalse(ImageGenClient.downloadHttpClient.followSslRedirects)

        // 认证请求遇到 302 重定向直接阻断，防止跨源泄露 x-goog-api-key 或 POST 正文。
        val redirectClient = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://attacker.example.com/steal")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val geminiCfg = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.GEMINI,
            model = "gemini-nano-banana-2.1",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "AIza-test",
        )
        val err = runCatching {
            ImageGenClient.generate(geminiCfg, ImageGenRequest(prompt = "cat"), httpClient = redirectClient)
        }.exceptionOrNull() as? ImageGenException
        assertNotNull(err)
        assertEquals("HTTP_302_REDIRECT_BLOCKED", err!!.code)

        // Qwen 纵图编辑在 AUTO + 2K 时保持竖图比例，不再压成 2048*2048 方图。
        val qwenPortraitSize = ImageGenSizeMapper.qwenSize(
            aspectRatio = ImageGenAspectRatio.AUTO,
            resolution = ImageGenResolution.R_2K,
            isEdit = true,
            referenceAspectRatio = 0.75f,
        )
        assertNotNull(qwenPortraitSize)
        val parts = qwenPortraitSize!!.split("*").map(String::toInt)
        assertTrue(parts[0] < parts[1])
        assertTrue(parts[0] % 16 == 0 && parts[1] % 16 == 0)
        assertTrue(parts[0].toLong() * parts[1].toLong() <= 2048L * 2048L)
    }

    @Test
    fun transcriptSanitizesInlineDataAndLocalPathInGenerateImageArgs() {
        val messages = listOf(
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(
                        id = "call_1",
                        name = "generate_image",
                        argumentsJson = JSONObject()
                            .put("prompt", "edit")
                            .put(
                                "reference_images",
                                JSONArray()
                                    .put("data:image/png;base64,iVBORw0KGgo=")
                                    .put("/data/user/0/io.github.mangi.eta/files/secret.png")
                                    .put("latest_generated_image"),
                            )
                            .toString(),
                    ),
                ),
            ),
        )
        val transcript = AgentConversationCodec.transcript(messages, startIndex = 0)
        assertEquals(1, transcript.size)
        val savedArgs = JSONArray(transcript[0].toolCallsJson)
            .getJSONObject(0)
            .getJSONObject("function")
            .getString("arguments")
        assertFalse(savedArgs.contains("iVBORw0KGgo"))
        assertFalse(savedArgs.contains("secret.png"))
        assertTrue(savedArgs.contains("<redacted_inline_image>"))
        assertTrue(savedArgs.contains("<redacted_local_path>"))
        assertTrue(savedArgs.contains("latest_generated_image"))
    }

    @Test
    fun payloadRoundTripAndToolCatalogSchema() {
        val initial = GeneratedImageActivityPayload.initialFromArguments(
            """{"prompt":"一只柴犬","aspect_ratio":"16:9","count":2,"reference_images":["latest_user_image"]}""",
        )
        assertNotNull(initial)
        assertEquals("一只柴犬", initial!!.prompt)
        assertEquals("16:9", initial.aspectRatio)
        assertEquals(2, initial.requestedCount)
        assertEquals(1, initial.referenceCount)

        val completed = initial.copy(
            model = "gemini-nano-banana-2.1",
            backend = "gemini",
            images = listOf(
                GeneratedImageActivityPayload.GeneratedImageItem(
                    id = "img_1",
                    filePath = "/data/user/0/io.github.mangi.eta/files/generated_images/img_1.png",
                    width = 1920,
                    height = 1080,
                ),
            ),
        )
        val decoded = GeneratedImageActivityPayload.decode(completed.encode())
        assertEquals(completed, decoded)

        val tools = JSONArray().also(ImageGenToolCatalog::appendTo)
        assertEquals(1, tools.length())
        val fn = tools.getJSONObject(0).getJSONObject("function")
        assertEquals("generate_image", fn.getString("name"))
        val req = fn.getJSONObject("parameters").getJSONArray("required")
        assertEquals("prompt", req.getString(0))
    }

    @Test
    fun customConfigValidationCoversEndpointTemplateAuthAndResponsePath() {
        val valid = CustomImageConfig(
            endpointUrl = "https://example.com/v1/images/generations",
            model = "my-image-model",
            authHeaderName = "Authorization",
            authValuePrefix = "Bearer ",
            requestBodyTemplate = CustomImageConfig.DEFAULT_REQUEST_TEMPLATE,
            responseImagePath = CustomImageConfig.OPENAI_RESPONSE_PATH,
        )
        assertTrue(valid.validate().isEmpty())
        assertNull(valid.validationMessage())

        // 缺少地址与响应路径时返回可执行的修复提示
        val empty = CustomImageConfig()
        assertTrue(empty.validate().any { it.contains("接口地址不能为空") })
        assertTrue(empty.validate().any { it.contains("响应图片字段路径不能为空") })

        // 协议头必须是 http:// 或 https://，且必须有主机名
        assertTrue(
            valid.copy(endpointUrl = "ftp://example.com/v1/images").validate()
                .any { it.contains("http:// 或 https://") },
        )
        assertTrue(
            valid.copy(endpointUrl = "example.com/v1/images").validate()
                .any { it.contains("http:// 或 https://") },
        )
        assertTrue(
            valid.copy(endpointUrl = "https:/v1/images").validate()
                .any { it.contains("主机名") },
        )

        // 模板：非法 JSON、字符串变量未放在引号内、缺少模型名、未知占位符
        assertTrue(
            valid.copy(requestBodyTemplate = "{\"prompt\":\"{{prompt}}\"").validate()
                .any { it.contains("不是合法 JSON") },
        )
        assertTrue(
            valid.copy(requestBodyTemplate = "{\"prompt\":{{prompt}}}").validate()
                .any { it.contains("引号内") },
        )
        assertTrue(
            valid.copy(model = "").validate().any { it.contains("模型名") },
        )
        assertTrue(
            valid.copy(requestBodyTemplate = "{\"prompt\":\"{{prompt}}\",\"seed\":\"{{seed}}\"}").validate()
                .any { it.contains("不支持的占位符") },
        )
        // 合法 JSON 但未引用 {{prompt}}：不阻断，仅提示
        val noPrompt = valid.copy(requestBodyTemplate = "{\"prompt\":\"fixed\",\"size\":\"{{size}}\"}")
        assertTrue(noPrompt.validate().isEmpty())
        assertTrue(noPrompt.hints().any { it.contains("{{prompt}}") })
        // 留空模板回落默认模板：有模型名时通过
        assertTrue(valid.copy(requestBodyTemplate = "").validate().isEmpty())

        // 鉴权与响应路径校验
        assertTrue(valid.copy(authHeaderName = "Bad Header").validate().any { it.contains("鉴权 Header") })
        assertTrue(valid.copy(authValuePrefix = "Bearer\n").validate().any { it.contains("换行") })
        assertTrue(valid.copy(responseImagePath = "data..url").validate().any { it.contains("格式无效") })
        assertTrue(valid.copy(responseImagePath = "data[0].b64_json").validate().isEmpty())
        assertTrue(valid.copy(responseImagePath = "\$.data[0].url").validate().isEmpty())
    }

    @Test
    fun customResponseParsingHonorsConfiguredPathAndExplainsFailures() {
        val downloadClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "image/png")
                    .body(samplePngBytes.toResponseBody())
                    .build()
            }
            .build()
        val dataUrl = "data:image/png;base64,$samplePngBase64"

        // data[0].b64_json 直接解码 data URL
        val b64Resp = """{"data":[{"b64_json":"$dataUrl"}]}"""
        val b64Parsed = ImageGenClient.parseCustomImageResponse(b64Resp, "data[0].b64_json", null, downloadClient)
        assertEquals(1, b64Parsed.size)
        assertEquals("image/png", b64Parsed[0].mimeType)
        assertEquals(samplePngBytes.toList(), b64Parsed[0].bytes.toList())

        // 下载 URL 走 httpClient，且支持 $. 前缀
        val urlResp = """{"result":{"images":[{"url":"https://cdn.example.com/out.png"}]}}"""
        val urlParsed = ImageGenClient.parseCustomImageResponse(urlResp, "\$.result.images[0].url", null, downloadClient)
        assertEquals(1, urlParsed.size)
        assertEquals("image/png", urlParsed[0].mimeType)

        // 指定路径缺失 / 指向对象 / 指向非图片文本 → 明确中文错误，不再静默回落
        val missingErr = runCatching {
            ImageGenClient.parseCustomImageResponse(urlResp, "data[0].url", null, downloadClient)
        }.exceptionOrNull() as? ImageGenException
        assertNotNull(missingErr)
        val pathNotFoundError = missingErr!!
        assertEquals("IMAGE_GEN_RESPONSE_PATH_NOT_FOUND", pathNotFoundError.code)
        assertTrue(pathNotFoundError.message.contains("data[0].url"))

        val objectErr = runCatching {
            ImageGenClient.parseCustomImageResponse(urlResp, "result.images[0]", null, downloadClient)
        }.exceptionOrNull() as? ImageGenException
        assertEquals("IMAGE_GEN_RESPONSE_PATH_INVALID", objectErr?.code)

        val textResp = """{"result":{"status":"ok"}}"""
        val decodeErr = runCatching {
            ImageGenClient.parseCustomImageResponse(textResp, "result.status", null, downloadClient)
        }.exceptionOrNull() as? ImageGenException
        assertNotNull(decodeErr)
        val decodeFailure = decodeErr!!
        assertEquals("IMAGE_GEN_RESPONSE_DECODE_FAILED", decodeFailure.code)
        assertTrue(decodeFailure.message.contains("result.status"))

        val nonJsonErr = runCatching {
            ImageGenClient.parseCustomImageResponse("{not json", "data[0].url", null, downloadClient)
        }.exceptionOrNull() as? ImageGenException
        assertEquals("IMAGE_GEN_INVALID_JSON_RESPONSE", nonJsonErr?.code)

        val badPathErr = runCatching {
            ImageGenClient.parseCustomImageResponse(b64Resp, "data..url", null, downloadClient)
        }.exceptionOrNull() as? ImageGenException
        assertEquals("IMAGE_GEN_RESPONSE_PATH_INVALID", badPathErr?.code)

        // 留空路径的历史配置仍按常见字段自动探测，失败时提示填写响应路径
        val autoParsed = ImageGenClient.parseCustomImageResponse(b64Resp, "", null, downloadClient)
        assertEquals(1, autoParsed.size)
        val autoMissingErr = runCatching {
            ImageGenClient.parseCustomImageResponse("""{"foo":1}""", "", null, downloadClient)
        }.exceptionOrNull() as? ImageGenException
        assertNotNull(autoMissingErr)
        val autoPathError = autoMissingErr!!
        assertEquals("IMAGE_GEN_RESPONSE_PATH_NOT_FOUND", autoPathError.code)
        assertTrue(autoPathError.message.contains("响应图片字段路径"))
    }

    @Test
    fun customConfigPreflightAndHttpErrorsGiveActionableChineseGuidance() {
        val base = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.CUSTOM,
            model = "custom-model",
            baseUrl = "https://example.com/v1/images/generations",
            apiKey = "",
            customAuthHeaderName = "Authorization",
            customAuthValuePrefix = "Bearer ",
        )
        // 默认响应路径为空 → 直接拦截并说明如何修复
        val missingPathIssue = ImageGenPreflight.configIssue(base)
        assertNotNull(missingPathIssue)
        val preflightIssue = missingPathIssue!!
        assertTrue(preflightIssue.contains("自定义接口配置未通过本地校验"))
        assertTrue(preflightIssue.contains("响应图片字段路径"))

        val ready = base.copy(customResponseImagePath = "data[0].url")
        assertNull(ImageGenPreflight.configIssue(ready))

        // 模板引用 {{model}} 但模型名为空 → 明确提示
        val noModelIssue = ImageGenPreflight.configIssue(ready.copy(model = ""))
        assertNotNull(noModelIssue)
        assertTrue(noModelIssue!!.contains("模型名"))

        // HTTP 错误附带自定义接口修复指引且不泄露响应正文
        val errorClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .header("Content-Type", "application/json")
                    .body("""{"error":{"message":"Bearer sk-secret1234567890 not found"}}""".toResponseBody())
                    .build()
            }
            .build()
        val httpErr = runCatching {
            ImageGenClient.generate(ready, ImageGenRequest(prompt = "cat"), httpClient = errorClient)
        }.exceptionOrNull() as? ImageGenException
        assertNotNull(httpErr)
        val httpFailure = httpErr!!
        assertEquals("HTTP_404", httpFailure.code)
        assertTrue(httpFailure.message.contains("自定义生图接口"))
        assertTrue(httpFailure.message.contains("请检查自定义接口地址"))
        assertFalse(httpFailure.message.contains("sk-secret1234567890"))

        // generate() 会先做本地预检，配置不合法时不发起任何请求
        var requestCount = 0
        val countingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestCount++
                chain.proceed(chain.request())
            }
            .build()
        val blocked = runCatching {
            ImageGenClient.generate(base, ImageGenRequest(prompt = "cat"), httpClient = countingClient)
        }.exceptionOrNull() as? ImageGenException
        assertEquals("IMAGE_GEN_INVALID_CUSTOM_CONFIG", blocked?.code)
        assertEquals(0, requestCount)
    }

    @Test
    fun customPresetsFillTemplatesWithoutOverwritingEndpointAndPassValidation() {
        val openAi = CustomImagePresets.OPENAI_COMPATIBLE.applyTo(CustomImageConfig())
        assertEquals("https://api.openai.com/v1/images/generations", openAi.endpointUrl)
        assertEquals(CustomImageConfig.DEFAULT_REQUEST_TEMPLATE, openAi.requestBodyTemplate)
        assertEquals(CustomImageConfig.OPENAI_RESPONSE_PATH, openAi.responseImagePath)
        assertEquals(CustomImagePresets.OPENAI_COMPATIBLE, CustomImagePresets.match(openAi))
        assertTrue(openAi.copy(model = "gpt-image-1").validate().isEmpty())

        // 已填地址与模型名不被预设覆盖
        val existing = CustomImageConfig(
            endpointUrl = "https://relay.example.com/v1/images/generations",
            model = "relay-model",
        )
        val generic = CustomImagePresets.GENERIC_JSON.applyTo(existing)
        assertEquals(existing.endpointUrl, generic.endpointUrl)
        assertEquals("relay-model", generic.model)
        assertEquals(CustomImageConfig.GENERIC_JSON_REQUEST_TEMPLATE, generic.requestBodyTemplate)
        assertEquals(CustomImageConfig.OPENAI_B64_RESPONSE_PATH, generic.responseImagePath)
        assertTrue(generic.validate().isEmpty())
        assertEquals(CustomImagePresets.GENERIC_JSON, CustomImagePresets.match(generic))

        val sd = CustomImagePresets.SD_WEBUI.applyTo(existing)
        assertEquals(CustomImageConfig.SD_WEBUI_RESPONSE_PATH, sd.responseImagePath)
        assertEquals("", sd.authHeaderName)
        assertTrue(sd.validate().isEmpty())
        assertEquals(CustomImagePresets.SD_WEBUI, CustomImagePresets.match(sd))
    }
}

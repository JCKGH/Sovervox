package app.sovervox.assistant.llm

import app.sovervox.assistant.security.LocalCleartextPolicy
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String,
) {
    fun arguments(): JSONObject = runCatching { JSONObject(argumentsJson) }.getOrDefault(JSONObject())
}

sealed class LlmTurnResult {
    data class TextReply(val text: String, val rawAssistantMessage: JSONObject) : LlmTurnResult()
    data class ToolCalls(
        val calls: List<ToolCallRequest>,
        val preambleText: String?,
        val rawAssistantMessage: JSONObject,
    ) : LlmTurnResult()
    data class Error(val message: String) : LlmTurnResult()
}

data class ModelCatalog(
    val chatModels: List<String>,
    val visionModels: List<String>,
    val sttModels: List<String>,
    val ttsModels: List<String>,
    val ttsVoicesByModel: Map<String, List<String>>,
    val allIds: List<String>,
)

/**
 * OpenAI-compatible Chat Completions client.
 * Works directly with Venice AI, LiteLLM, Ollama, vLLM, llama.cpp, MLX, or any OpenAI-compatible server.
 */
class OpenAiClient(
    private val http: OkHttpClient = defaultHttpClient(),
) {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(LocalCleartextPolicy.appInterceptor)
            .addNetworkInterceptor(LocalCleartextPolicy.networkInterceptor)
            .build()

        /**
         * Normalizes a user-configured OpenAI-compatible base URL: trims whitespace and trailing
         * slashes, and strips a pasted `/chat/completions` or `/models` endpoint suffix so both
         * `.../v1` and `.../v1/chat/completions` resolve cleanly against `/chat/completions` and
         * `/models`.
         */
        internal fun normalizeBaseUrl(raw: String): String {
            var clean = raw.trim().trimEnd('/')
            for (suffix in listOf("/chat/completions", "/models")) {
                if (clean.endsWith(suffix, ignoreCase = true)) {
                    clean = clean.dropLast(suffix.length).trimEnd('/')
                }
            }
            return clean
        }

        internal fun buildRequestJson(
            model: String,
            messages: List<JSONObject>,
            tools: JSONArray,
            isVenice: Boolean,
            disableThinking: Boolean,
            enableVeniceWebSearch: Boolean,
            temperature: Double = 0.4,
            maxTokens: Int = 700,
        ): JSONObject {
            val body = JSONObject().apply {
                put("model", model)
                put("messages", JSONArray().apply { messages.forEach { put(it) } })
                put("temperature", temperature)
                put("max_tokens", maxTokens)
                if (tools.length() > 0) {
                    put("tools", tools)
                    put("tool_choice", "auto")
                }
                if (isVenice) {
                    val vp = JSONObject().apply {
                        put("include_venice_system_prompt", false)
                        if (disableThinking) {
                            put("disable_thinking", true)
                            put("strip_thinking_response", true)
                        }
                        if (enableVeniceWebSearch) {
                            put("enable_web_search", "auto")
                        }
                    }
                    put("venice_parameters", vp)
                }
            }
            return body
        }

        internal fun parseResponse(rawBody: String): LlmTurnResult {
            val root = runCatching { JSONObject(rawBody) }.getOrElse {
                return LlmTurnResult.Error("Invalid JSON from model server.")
            }
            root.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { err.toString() }
                return LlmTurnResult.Error(msg)
            }
            val choices = root.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                return LlmTurnResult.Error("Model returned no choices.")
            }
            val msg = choices.getJSONObject(0).optJSONObject("message")
                ?: return LlmTurnResult.Error("Model choice missing message.")

            val toolCallsArr = msg.optJSONArray("tool_calls")
            if (toolCallsArr != null && toolCallsArr.length() > 0) {
                val calls = buildList {
                    for (i in 0 until toolCallsArr.length()) {
                        val tc = toolCallsArr.getJSONObject(i)
                        val fn = tc.optJSONObject("function") ?: continue
                        val name = fn.optString("name").trim()
                        if (name.isEmpty()) continue
                        val args = when (val a = fn.opt("arguments")) {
                            is String -> a.ifBlank { "{}" }
                            is JSONObject -> a.toString()
                            null -> "{}"
                            else -> "{}"
                        }
                        add(
                            ToolCallRequest(
                                id = tc.optString("id").ifBlank { "call_$i" },
                                name = name,
                                argumentsJson = args,
                            ),
                        )
                    }
                }
                if (calls.isNotEmpty()) {
                    val preamble = stripThinkBlocks(msg.optString("content", "")).takeIf { it.isNotBlank() }
                    return LlmTurnResult.ToolCalls(calls, preamble, msg)
                }
            }

            val content = stripThinkBlocks(msg.optString("content", "")).trim()
            return LlmTurnResult.TextReply(content.ifBlank { "Done." }, msg)
        }

        internal fun stripThinkBlocks(text: String): String {
            return text.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "").trim()
        }
    }

    fun chat(
        baseUrl: String,
        apiKey: String?,
        model: String,
        messages: List<JSONObject>,
        tools: JSONArray,
        disableThinking: Boolean,
        enableVeniceWebSearch: Boolean,
    ): LlmTurnResult {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val url = "$cleanBase/chat/completions"
        val isVenice = cleanBase.contains("venice.ai", ignoreCase = true)

        val payload = buildRequestJson(
            model = model,
            messages = messages,
            tools = tools,
            isVenice = isVenice,
            disableThinking = disableThinking,
            enableVeniceWebSearch = enableVeniceWebSearch,
        )

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        return try {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val parsed = runCatching {
                        JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                    }.getOrNull()
                    LlmTurnResult.Error("HTTP ${resp.code}: ${parsed?.takeIf { it.isNotBlank() } ?: bodyStr.take(240)}")
                } else {
                    parseResponse(bodyStr)
                }
            }
        } catch (e: IOException) {
            LlmTurnResult.Error("Network error reaching model: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun fetchModels(baseUrl: String, apiKey: String?): Result<List<String>> =
        fetchModelCatalog(baseUrl, apiKey).map { it.allIds }

    /**
     * Queries the OpenAI-compatible `/models` endpoint (using `?type=all` on Venice AI so ASR/TTS models
     * and per-model TTS voice lists are returned as well) and splits results into chat/tool, vision, STT,
     * and TTS dropdown lists.
     */
    fun fetchModelCatalog(baseUrl: String, apiKey: String?): Result<ModelCatalog> {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val isVenice = cleanBase.contains("venice.ai", ignoreCase = true)
        val url = if (isVenice) "$cleanBase/models?type=all" else "$cleanBase/models"
        val reqBuilder = Request.Builder().url(url).get().header("Accept", "application/json")
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        return runCatching {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(180)}")
                parseModelCatalog(body)
            }
        }
    }

    internal fun parseModelCatalog(rawJson: String): ModelCatalog {
        val arr = JSONObject(rawJson).optJSONArray("data") ?: JSONArray()
        val chat = mutableListOf<String>()
        val toolChat = mutableListOf<String>()
        val vision = mutableListOf<String>()
        val stt = mutableListOf<String>()
        val tts = mutableListOf<String>()
        val voicesMap = LinkedHashMap<String, List<String>>()
        val all = mutableListOf<String>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty()) continue
            all += id

            val type = o.optString("type").lowercase()
            val spec = o.optJSONObject("model_spec")
            val caps = spec?.optJSONObject("capabilities")

            when (type) {
                "asr", "stt", "audio" -> stt += id
                "tts" -> {
                    tts += id
                    val vArr = spec?.optJSONArray("voices")
                    if (vArr != null && vArr.length() > 0) {
                        val vs = buildList {
                            for (j in 0 until vArr.length()) {
                                val v = vArr.optString(j).trim()
                                if (v.isNotEmpty()) add(v)
                            }
                        }
                        if (vs.isNotEmpty()) voicesMap[id] = vs
                    }
                }
                "text", "" -> {
                    val low = id.lowercase()
                    if (type.isEmpty() && (low.contains("whisper") || low.contains("parakeet") || low.contains("scribe") || low.startsWith("stt-"))) {
                        stt += id
                    } else if (type.isEmpty() && (low.startsWith("tts-") || low.contains("kokoro") || low.contains("piper"))) {
                        tts += id
                    } else {
                        chat += id
                        if (caps?.optBoolean("supportsFunctionCalling", false) == true) {
                            toolChat += id
                        }
                        // The catalog's `supportsVision` flag is unreliable (Venice omits it for models that do
                        // accept images, e.g. deepseek-v4-1-flash*), so known-multimodal families are matched by name.
                        if (caps?.optBoolean("supportsVision", false) == true || low.contains("vision") || low.contains("vl") || low.contains("mistral-31") || low.contains("gemini") || low.contains("gpt-4o") || low.contains("claude-sonnet") || low.contains("claude-opus") || low.contains("grok-4") || low.contains("deepseek-v4") || low.contains("qwen3-vl") || low.contains("llama-4")) {
                            vision += id
                        }
                    }
                }
            }
        }

        val finalChat = (if (toolChat.isNotEmpty()) toolChat else chat).distinct().sorted()
        val finalVision = (if (vision.isNotEmpty()) vision else finalChat).distinct().sorted()
        return ModelCatalog(
            chatModels = finalChat,
            visionModels = finalVision,
            sttModels = stt.distinct().sorted(),
            ttsModels = tts.distinct().sorted(),
            ttsVoicesByModel = voicesMap,
            allIds = all.distinct().sorted(),
        )
    }
}

package app.sovervox.assistant.config

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM secret store.
 * Secrets are never logged, never placed in intents, and excluded from Android backups.
 */
object SecretStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    private fun dir(ctx: Context): File = File(ctx.filesDir, "secrets").apply { mkdirs() }

    private fun aliasFor(name: String): String = "sovervox_secret_$name"

    /** Pre-rename (Voxa) alias, read as a fallback so existing installs keep their stored secrets. */
    private fun legacyAliasFor(name: String): String = "voxa_secret_$name"

    private fun secretFile(ctx: Context, name: String): File = File(dir(ctx), "$name.bin")

    private fun getOrCreateKey(alias: String): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun getKey(alias: String): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.getKey(alias, null) as? SecretKey
    }

    fun save(ctx: Context, name: String, value: String) {
        if (value.isBlank()) {
            delete(ctx, name)
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(aliasFor(name)))
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
            .putInt(iv.size)
            .put(iv)
            .put(ciphertext)
            .array()
        val target = secretFile(ctx, name)
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        tmp.writeBytes(packed)
        if (!tmp.renameTo(target)) {
            target.writeBytes(packed)
            tmp.delete()
        }
    }

    fun read(ctx: Context, name: String): String? {
        val file = secretFile(ctx, name)
        if (!file.isFile) return null
        val key = getKey(aliasFor(name)) ?: getKey(legacyAliasFor(name)) ?: return null
        return runCatching {
            val raw = file.readBytes()
            val buf = ByteBuffer.wrap(raw)
            val ivLen = buf.int
            if (ivLen !in 12..32 || ivLen > buf.remaining()) return null
            val iv = ByteArray(ivLen).also { buf.get(it) }
            val ct = ByteArray(buf.remaining()).also { buf.get(it) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    fun has(ctx: Context, name: String): Boolean = secretFile(ctx, name).isFile

    fun delete(ctx: Context, name: String) {
        secretFile(ctx, name).delete()
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            ks.deleteEntry(aliasFor(name))
            ks.deleteEntry(legacyAliasFor(name))
        }
    }
}

private val RETENTION_DAYS = setOf(1, 3, 7, 14, 30)

data class SovervoxConfig(
    val llmBaseUrl: String = "https://api.venice.ai/api/v1",
    val llmModel: String = "deepseek-v4-1-flash-1017-uncensored",
    val visionModel: String = "deepseek-v4-1-flash-1017-uncensored",
    val disableThinking: Boolean = true,
    val enableVeniceWebSearch: Boolean = true,
    val sttBaseUrl: String = "https://api.venice.ai/api/v1",
    val sttModel: String = "nvidia/parakeet-tdt-0.6b-v3",
    val ttsBaseUrl: String = "https://api.venice.ai/api/v1",
    val ttsModel: String = "tts-kokoro",
    val ttsVoice: String = "af_heart",
    val speakReplies: Boolean = true,
    val speakWhenLocked: Boolean = false,
    val useAndroidTtsFallback: Boolean = true,
    val useLocalStt: Boolean = true,
    val useLocalTts: Boolean = true,
    val preferKittenTts: Boolean = false,
    val localTtsSpeakerId: Int = 3,
    val wakeWordEnabled: Boolean = false,
    val wakePhrase: String = "Hey Sovervox",
    val wakeSensitivity: Float = 0.18f,
    /** Short "I'm ready" chime once a voice turn's microphone is live. */
    val wakeChimeEnabled: Boolean = true,
    val silenceStopMs: Long = 2_000L,
    val offlineFastPathEnabled: Boolean = true,
    val followUpConversationMode: Boolean = false,
    val voiceConfirmationEnabled: Boolean = true,
    val speakerVerificationEnabled: Boolean = false,
    /** Master switch for AssistStructure text + screenshots; off means the screen is never captured. */
    val screenReadingEnabled: Boolean = true,
    val allowWritesWhenLocked: Boolean = false,
    val weatherFahrenheit: Boolean = true,
    val keepChatHistory: Boolean = false,
    val chatHistoryRetentionDays: Int = 3,
    val notesBackend: String = "joplin_server",
    val joplinServerUrl: String = "",
    val joplinEmail: String = "",
    val joplinDefaultNotebook: String = "",
    val homeAssistantUrl: String = "",
    val nextcloudUrl: String = "",
    val nextcloudUsername: String = "",
    val nextcloudDefaultTaskList: String = "",
    val searxngUrl: String = "",
    val nominatimUrl: String = "https://nominatim.openstreetmap.org",
    val directCallAfterConfirm: Boolean = true,
    val directSmsAfterConfirm: Boolean = true,
    /** Blank = system dialer / default SMS app. Otherwise a [ChatApps] id chosen by the user. */
    val preferredCallApp: String = "",
    val preferredMessageApp: String = "",
    val preferredClockPackage: String = "com.google.android.deskclock",
    /** Blank = follow Android's default maps app (System default). */
    val preferredMapsPackage: String = "",
    /** True once the user explicitly picked a Maps App in Settings; false means the old HERE default was implicit. */
    val preferredMapsPackageExplicit: Boolean = false,
    val preferredMusicPackage: String = "com.apple.android.music",
    val preferredPodcastPackage: String = "de.danoeh.antennapod",
    val preferredCalendarId: Long? = null,
    val systemPromptExtra: String = "",
    val useDynamicColors: Boolean = false,
)

private const val LEGACY_DEFAULT_MAPS_PACKAGE = "com.here.app.maps"

object ConfigStore {
    const val SECRET_LLM_KEY = "llm_api_key"
    const val SECRET_HA_TOKEN = "ha_token"
    const val SECRET_NEXTCLOUD_PASS = "nextcloud_app_password"
    const val SECRET_JOPLIN_PASS = "joplin_password"
    const val SECRET_JOPLIN_E2EE_PASS = "joplin_e2ee_master_password"
    const val SECRET_LOCAL_NOTES = "local_notes"

    private fun file(ctx: Context): File = File(ctx.filesDir, "sovervox_config.json")

    /** Pre-rename settings file; read once when the new name does not exist yet. */
    private fun legacyFile(ctx: Context): File = File(ctx.filesDir, "voxa_config.json")

    fun load(ctx: Context): SovervoxConfig {
        val f = file(ctx).takeIf { it.isFile } ?: legacyFile(ctx).takeIf { it.isFile } ?: return SovervoxConfig()
        return runCatching {
            val j = JSONObject(f.readText())
            SovervoxConfig(
                llmBaseUrl = j.optString("llmBaseUrl", "https://api.venice.ai/api/v1"),
                llmModel = j.optString("llmModel", "deepseek-v4-1-flash-1017-uncensored"),
                visionModel = j.optString("visionModel", "deepseek-v4-1-flash-1017-uncensored"),
                disableThinking = j.optBoolean("disableThinking", true),
                enableVeniceWebSearch = j.optBoolean("enableVeniceWebSearch", true),
                sttBaseUrl = j.optString("sttBaseUrl", "https://api.venice.ai/api/v1"),
                sttModel = j.optString("sttModel", "nvidia/parakeet-tdt-0.6b-v3"),
                ttsBaseUrl = j.optString("ttsBaseUrl", "https://api.venice.ai/api/v1"),
                ttsModel = j.optString("ttsModel", "tts-kokoro"),
                ttsVoice = j.optString("ttsVoice", "af_heart"),
                speakReplies = j.optBoolean("speakReplies", true),
                speakWhenLocked = j.optBoolean("speakWhenLocked", false),
                useAndroidTtsFallback = j.optBoolean("useAndroidTtsFallback", true),
                useLocalStt = j.optBoolean("useLocalStt", true),
                useLocalTts = j.optBoolean("useLocalTts", true),
                preferKittenTts = j.optBoolean("preferKittenTts", false),
                localTtsSpeakerId = j.optInt("localTtsSpeakerId", 3),
                wakeWordEnabled = j.optBoolean("wakeWordEnabled", false),
                wakePhrase = j.optString("wakePhrase", "Hey Sovervox"),
                wakeSensitivity = j.optDouble("wakeSensitivity", 0.18).toFloat().coerceIn(0.10f, 0.70f),
                wakeChimeEnabled = j.optBoolean("wakeChimeEnabled", true),
                silenceStopMs = j.optLong("silenceStopMs", 2_000L).coerceIn(1_000L, 4_500L),
                offlineFastPathEnabled = j.optBoolean("offlineFastPathEnabled", true),
                followUpConversationMode = j.optBoolean("followUpConversationMode", false),
                voiceConfirmationEnabled = j.optBoolean("voiceConfirmationEnabled", true),
                speakerVerificationEnabled = j.optBoolean("speakerVerificationEnabled", false),
                screenReadingEnabled = j.optBoolean("screenReadingEnabled", true),
                allowWritesWhenLocked = j.optBoolean("allowWritesWhenLocked", false),
                weatherFahrenheit = j.optBoolean("weatherFahrenheit", true),
                keepChatHistory = j.optBoolean("keepChatHistory", false),
                chatHistoryRetentionDays = j.optInt("chatHistoryRetentionDays", 3).let { if (it in RETENTION_DAYS) it else 3 },
                notesBackend = j.optString("notesBackend", "joplin_server"),
                joplinServerUrl = j.optString("joplinServerUrl", ""),
                joplinEmail = j.optString("joplinEmail", ""),
                joplinDefaultNotebook = j.optString("joplinDefaultNotebook", ""),
                homeAssistantUrl = j.optString("homeAssistantUrl", ""),
                nextcloudUrl = j.optString("nextcloudUrl", ""),
                nextcloudUsername = j.optString("nextcloudUsername", ""),
                nextcloudDefaultTaskList = j.optString("nextcloudDefaultTaskList", ""),
                searxngUrl = j.optString("searxngUrl", ""),
                nominatimUrl = j.optString("nominatimUrl", "https://nominatim.openstreetmap.org"),
                directCallAfterConfirm = j.optBoolean("directCallAfterConfirm", true),
                directSmsAfterConfirm = j.optBoolean("directSmsAfterConfirm", true),
                preferredCallApp = j.optString("preferredCallApp", ""),
                preferredMessageApp = j.optString("preferredMessageApp", ""),
                preferredClockPackage = j.optString("preferredClockPackage", "com.google.android.deskclock"),
                preferredMapsPackage = run {
                    val saved = j.optString("preferredMapsPackage", "")
                    val explicit = j.optBoolean("preferredMapsPackageExplicit", false)
                    // 0.9.5 and earlier wrote com.here.app.maps as an implicit default into every saved
                    // config. Migrate that legacy value to System default once; an explicit HERE choice
                    // (made in Settings on 0.9.6+) sets preferredMapsPackageExplicit and is preserved.
                    if (!explicit && saved == LEGACY_DEFAULT_MAPS_PACKAGE) "" else saved
                },
                preferredMapsPackageExplicit = j.optBoolean("preferredMapsPackageExplicit", false),
                preferredMusicPackage = j.optString("preferredMusicPackage", "com.apple.android.music"),
                preferredPodcastPackage = j.optString("preferredPodcastPackage", "de.danoeh.antennapod"),
                preferredCalendarId = if (j.has("preferredCalendarId") && !j.isNull("preferredCalendarId")) j.getLong("preferredCalendarId") else null,
                systemPromptExtra = j.optString("systemPromptExtra", ""),
                useDynamicColors = j.optBoolean("useDynamicColors", false),
            )
        }.getOrDefault(SovervoxConfig())
    }

    fun save(ctx: Context, cfg: SovervoxConfig) {
        val j = JSONObject().apply {
            put("llmBaseUrl", cfg.llmBaseUrl.trim().trimEnd('/'))
            put("llmModel", cfg.llmModel.trim())
            put("visionModel", cfg.visionModel.trim())
            put("disableThinking", cfg.disableThinking)
            put("enableVeniceWebSearch", cfg.enableVeniceWebSearch)
            put("sttBaseUrl", cfg.sttBaseUrl.trim().trimEnd('/'))
            put("sttModel", cfg.sttModel.trim())
            put("ttsBaseUrl", cfg.ttsBaseUrl.trim().trimEnd('/'))
            put("ttsModel", cfg.ttsModel.trim())
            put("ttsVoice", cfg.ttsVoice.trim())
            put("speakReplies", cfg.speakReplies)
            put("speakWhenLocked", cfg.speakWhenLocked)
            put("useAndroidTtsFallback", cfg.useAndroidTtsFallback)
            put("useLocalStt", cfg.useLocalStt)
            put("useLocalTts", cfg.useLocalTts)
            put("preferKittenTts", cfg.preferKittenTts)
            put("localTtsSpeakerId", cfg.localTtsSpeakerId)
            put("wakeWordEnabled", cfg.wakeWordEnabled)
            put("wakePhrase", cfg.wakePhrase.trim().ifEmpty { "Hey Sovervox" })
            put("wakeSensitivity", cfg.wakeSensitivity.toDouble())
            put("wakeChimeEnabled", cfg.wakeChimeEnabled)
            put("silenceStopMs", cfg.silenceStopMs)
            put("offlineFastPathEnabled", cfg.offlineFastPathEnabled)
            put("followUpConversationMode", cfg.followUpConversationMode)
            put("voiceConfirmationEnabled", cfg.voiceConfirmationEnabled)
            put("speakerVerificationEnabled", cfg.speakerVerificationEnabled)
            put("screenReadingEnabled", cfg.screenReadingEnabled)
            put("allowWritesWhenLocked", cfg.allowWritesWhenLocked)
            put("weatherFahrenheit", cfg.weatherFahrenheit)
            put("keepChatHistory", cfg.keepChatHistory)
            put("chatHistoryRetentionDays", cfg.chatHistoryRetentionDays.let { if (it in RETENTION_DAYS) it else 3 })
            put("notesBackend", cfg.notesBackend)
            put("joplinServerUrl", cfg.joplinServerUrl.trim().trimEnd('/'))
            put("joplinEmail", cfg.joplinEmail.trim())
            put("joplinDefaultNotebook", cfg.joplinDefaultNotebook.trim())
            put("homeAssistantUrl", cfg.homeAssistantUrl.trim().trimEnd('/'))
            put("nextcloudUrl", cfg.nextcloudUrl.trim().trimEnd('/'))
            put("nextcloudUsername", cfg.nextcloudUsername.trim())
            put("nextcloudDefaultTaskList", cfg.nextcloudDefaultTaskList.trim())
            put("searxngUrl", cfg.searxngUrl.trim().trimEnd('/'))
            put("nominatimUrl", cfg.nominatimUrl.trim().trimEnd('/'))
            put("directCallAfterConfirm", cfg.directCallAfterConfirm)
            put("directSmsAfterConfirm", cfg.directSmsAfterConfirm)
            put("preferredCallApp", cfg.preferredCallApp.trim())
            put("preferredMessageApp", cfg.preferredMessageApp.trim())
            put("preferredClockPackage", cfg.preferredClockPackage.trim())
            put("preferredMapsPackage", cfg.preferredMapsPackage.trim())
            put("preferredMapsPackageExplicit", cfg.preferredMapsPackageExplicit)
            put("preferredMusicPackage", cfg.preferredMusicPackage.trim())
            put("preferredPodcastPackage", cfg.preferredPodcastPackage.trim())
            if (cfg.preferredCalendarId != null) put("preferredCalendarId", cfg.preferredCalendarId) else put("preferredCalendarId", JSONObject.NULL)
            put("systemPromptExtra", cfg.systemPromptExtra)
            put("useDynamicColors", cfg.useDynamicColors)
        }
        val f = file(ctx)
        val tmp = File(f.parentFile, ".${f.name}.tmp")
        tmp.writeText(j.toString(2))
        if (!tmp.renameTo(f)) {
            f.writeText(j.toString(2))
            tmp.delete()
        }
    }
}

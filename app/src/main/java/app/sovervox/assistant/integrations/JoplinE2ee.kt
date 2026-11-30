package app.sovervox.assistant.integrations

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin/JVM implementation of Joplin's modern E2EE protocol (JED01, EncryptionMethod.KeyV1=8,
 * StringKeyV1=11, and StringV1=10 — AES-256-GCM + PBKDF2WithHmacSHA512).
 *
 * Allows Sovervox to BOTH decrypt existing encrypted Joplin notes AND encrypt new notes using your
 * existing Joplin master key before uploading to Joplin Server, so notes stay end-to-end encrypted
 * at rest on the server and sync seamlessly to Joplin Desktop/Mobile!
 *
 * Reference: joplin/packages/lib/services/e2ee/EncryptionService.ts & crypto.ts
 */
object JoplinE2ee {
    const val METHOD_KEY_V1 = 8
    const val METHOD_STRING_V1 = 10
    const val METHOD_STRING_KEY_V1 = 11

    private val rng = SecureRandom()

    data class MasterKeyRecord(
        val id: String,
        val encryptionMethod: Int,
        val contentJson: String,
    )

    /**
     * Parses `info.json` from Joplin Server sync root to extract active master key metadata.
     */
    fun parseActiveMasterKey(infoJson: String): MasterKeyRecord? {
        val root = runCatching { JSONObject(infoJson) }.getOrNull() ?: return null
        val activeObj = root.optJSONObject("activeMasterKeyId")
        val activeId = activeObj?.optString("value")?.takeIf { it.isNotBlank() }
            ?: root.optString("activeMasterKeyId").takeIf { it.isNotBlank() }
        val keysArr = root.optJSONArray("masterKeys") ?: return null
        var fallback: MasterKeyRecord? = null
        for (i in 0 until keysArr.length()) {
            val mk = keysArr.optJSONObject(i) ?: continue
            val id = mk.optString("id").trim()
            val method = mk.optInt("encryption_method", 0)
            val content = mk.optString("content").trim()
            if (id.length == 32 && content.isNotBlank()) {
                val rec = MasterKeyRecord(id, method, content)
                if (activeId == null || id == activeId) return rec
                if (fallback == null) fallback = rec
            }
        }
        return fallback
    }

    /**
     * Decrypts a Joplin Master Key (`KeyV1 = 8` or `StringKeyV1 = 11`) with the user's E2EE master password.
     * Returns the plaintext hex master key string (512 hex chars / 256 random bytes).
     */
    fun decryptMasterKey(record: MasterKeyRecord, masterPassword: String): String {
        val json = JSONObject(record.contentJson)
        val aad = if (record.encryptionMethod == METHOD_STRING_KEY_V1) {
            byteArrayOf(METHOD_STRING_KEY_V1.toByte())
        } else {
            ByteArray(0)
        }
        val plainBytes = when (record.encryptionMethod) {
            METHOD_KEY_V1, METHOD_STRING_KEY_V1 -> decryptAesGcmPbkdf2(
                password = masterPassword,
                json = json,
                iterations = 220_000,
                aad = aad,
            )
            else -> error(
                "Unsupported Joplin master key encryption_method=${record.encryptionMethod}. " +
                    "Upgrade your Joplin master key in Joplin Desktop/Mobile (KeyV1/AES-256-GCM) or use Joplin App Share mode.",
            )
        }
        return if (record.encryptionMethod == METHOD_KEY_V1) {
            plainBytes.joinToString("") { "%02x".format(it) }
        } else {
            String(plainBytes, Charsets.UTF_16LE)
        }
    }

    /**
     * Encrypts a serialized Joplin note string using `JED01` + `StringV1` (method 0a, AES-256-GCM,
     * PBKDF2-HMAC-SHA512 iter=3, UTF-16LE encoding, 64KB chunks) — byte-compatible with Joplin 3.x.
     */
    fun encryptStringV1(plainText: String, masterKeyId: String, masterKeyPlainHex: String): String {
        require(masterKeyId.length == 32) { "masterKeyId must be 32 hex chars" }
        val sb = StringBuilder()
        // Header: JED01 + 6-hex-char metadata length (34 = 0x000022) + 2-hex-char method (0a) + 32-char masterKeyId
        val meta = "%02x%s".format(METHOD_STRING_V1, masterKeyId.lowercase())
        sb.append("JED01")
        sb.append("%06x".format(meta.length))
        sb.append(meta)

        val chunkSize = 65_536
        var idx = 0
        while (idx < plainText.length) {
            val end = minOf(idx + chunkSize, plainText.length)
            val chunk = plainText.substring(idx, end)
            idx = end

            // Match Joplin's SHA-256 of 36-byte random nonce -> 32-byte salt
            val rawNonce = ByteArray(36).also { rng.nextBytes(it) }
            val salt = MessageDigest.getInstance("SHA-256").digest(rawNonce)
            val iv = ByteArray(12).also { rng.nextBytes(it) }
            val dataBytes = chunk.toByteArray(Charsets.UTF_16LE)
            val cipherJson = encryptAesGcmPbkdf2(
                password = masterKeyPlainHex,
                salt = salt,
                iv = iv,
                plainBytes = dataBytes,
                iterations = 3,
                aad = ByteArray(0),
            )
            sb.append("%06x".format(cipherJson.length))
            sb.append(cipherJson)
        }
        return sb.toString()
    }

    /**
     * Decrypts a `JED01` ciphertext block (supports `StringV1 = 10`) using the decrypted master key.
     */
    fun decryptString(cipherText: String, masterKeyPlainHex: String): String {
        require(cipherText.startsWith("JED01") && cipherText.length >= 11) { "Not a JED01 ciphertext" }
        val metaLen = cipherText.substring(5, 11).toInt(16)
        val metaStart = 11
        val metaEnd = metaStart + metaLen
        val method = cipherText.substring(metaStart, metaStart + 2).toInt(16)
        require(method == METHOD_STRING_V1) { "Unsupported Joplin item encryption method=$method (only StringV1/10 is supported)" }

        val out = StringBuilder()
        var pos = metaEnd
        while (pos + 6 <= cipherText.length) {
            val blockLen = cipherText.substring(pos, pos + 6).toInt(16)
            pos += 6
            if (blockLen == 0) continue
            val block = cipherText.substring(pos, pos + blockLen)
            pos += blockLen
            val plainBytes = decryptAesGcmPbkdf2(
                password = masterKeyPlainHex,
                json = JSONObject(block),
                iterations = 3,
                aad = ByteArray(0),
            )
            out.append(String(plainBytes, Charsets.UTF_16LE))
        }
        return out.toString()
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun encryptAesGcmPbkdf2(
        password: String,
        salt: ByteArray,
        iv: ByteArray,
        plainBytes: ByteArray,
        iterations: Int,
        aad: ByteArray,
    ): String {
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val ct = cipher.doFinal(plainBytes)
        val b64 = Base64.getEncoder()
        return JSONObject()
            .put("salt", b64.encodeToString(salt))
            .put("iv", b64.encodeToString(iv))
            .put("ct", b64.encodeToString(ct))
            .toString()
    }

    private fun decryptAesGcmPbkdf2(
        password: String,
        json: JSONObject,
        iterations: Int,
        aad: ByteArray,
    ): ByteArray {
        val b64 = Base64.getDecoder()
        val salt = b64.decode(json.getString("salt"))
        val iv = b64.decode(json.getString("iv"))
        val ct = b64.decode(json.getString("ct"))
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }
}

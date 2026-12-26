package dev.nova.tv.finder.streamflix.extractors

import org.json.JSONObject
import java.security.DigestException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streamflix's shared extractor crypto helpers, ported (§58):
 * [DecryptHelper] (rot13+pattern-strip+base64+shift+reverse blob),
 * [CryptoAES] (IV-prefixed AES-CBC), [AesHelper] (OpenSSL EVP
 * MD5 KDF, CloudStream lineage). android.util.Base64 and Gson
 * replaced by [sfB64Decode] and org.json; behavior identical.
 */
object DecryptHelper {
    private val encodedRegex = Regex("""<script\s+type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    fun findEncodedRegex(source: String): String? {
        return encodedRegex.find(source)?.groupValues?.getOrNull(1)
    }

    fun decrypt(encodedString: String): JSONObject {
        return decryptF7(encodedString)
    }

    private fun decryptF7(p8: String): JSONObject {
        return try {
            val vF = rot13(p8)
            val vF2 = replacePatterns(vF)
            val vF3 = removeUnderscores(vF2)
            val vF4 = sfB64DecodeString(vF3)
            val vF5 = charShift(vF4, 3)
            val vF6 = reverse(vF5)
            val vAtob = sfB64DecodeString(vF6)

            JSONObject(vAtob)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    private fun rot13(input: String): String {
        return input.map { c ->
            when (c) {
                in 'A'..'Z' -> ((c - 'A' + 13) % 26 + 'A'.code).toChar()
                in 'a'..'z' -> ((c - 'a' + 13) % 26 + 'a'.code).toChar()
                else -> c
            }
        }.joinToString("")
    }

    private fun replacePatterns(input: String): String {
        val patterns = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")
        return patterns.fold(input) { result, pattern ->
            result.replace(Regex(Regex.escape(pattern)), "_")
        }
    }

    private fun removeUnderscores(input: String): String = input.replace("_", "")

    private fun charShift(input: String, shift: Int): String {
        return input.map { (it.code - shift).toChar() }.joinToString("")
    }

    private fun reverse(input: String): String = input.reversed()
}

object CryptoAES {
    fun decrypt(encryptedData: String, key: String): String {
        return try {
            val decodedData = sfB64Decode(encryptedData)

            // Extraemos el IV de los primeros 16 bytes de los datos decodificados
            val iv = decodedData.copyOfRange(0, 16)

            // El resto son los datos cifrados
            val ciphertext = decodedData.copyOfRange(16, decodedData.size)

            val secretKeySpec = SecretKeySpec(key.toByteArray(), "AES")
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, secretKeySpec, IvParameterSpec(iv))

            val decryptedData = cipher.doFinal(ciphertext)

            String(decryptedData)
        } catch (e: Exception) {
            ""
        }
    }
}

// https://github.com/recloudstream/cloudstream/blob/master/library/src/commonMain/kotlin/com/lagradost/cloudstream3/extractors/helper/AesHelper.kt
object AesHelper {

    private const val HASH = "AES/CBC/PKCS5PADDING"
    private const val KDF = "MD5"

    fun cryptoAESHandler(
        data: String,
        pass: ByteArray,
        encrypt: Boolean = true,
        padding: String = HASH,
    ): String? {
        val root = org.json.JSONObject(data)
        val ct = root.optString("ct")
        val ivHex = root.optString("iv")
        val sHex = root.optString("s")

        val (key, iv) = generateKeyAndIv(
            pass,
            sHex.hexToByteArray(),
            ivLength = ivHex.length / 2,
            saltLength = sHex.length / 2
        ) ?: return null
        val cipher = Cipher.getInstance(padding)
        return if (!encrypt) {
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            String(cipher.doFinal(sfB64Decode(ct)))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            sfB64Encode(cipher.doFinal(ct.toByteArray()))
        }
    }

    // https://stackoverflow.com/a/41434590/8166854
    fun generateKeyAndIv(
        password: ByteArray,
        salt: ByteArray,
        hashAlgorithm: String = KDF,
        keyLength: Int = 32,
        ivLength: Int,
        saltLength: Int,
        iterations: Int = 1
    ): Pair<ByteArray,ByteArray>? {
        val md = MessageDigest.getInstance(hashAlgorithm)
        val digestLength = md.digestLength
        val targetKeySize = keyLength + ivLength
        val requiredLength = (targetKeySize + digestLength - 1) / digestLength * digestLength
        val generatedData = ByteArray(requiredLength)
        var generatedLength = 0

        try {
            md.reset()

            while (generatedLength < targetKeySize) {
                if (generatedLength > 0)
                    md.update(
                        generatedData,
                        generatedLength - digestLength,
                        digestLength
                    )

                md.update(password)
                md.update(salt, 0, saltLength)
                md.digest(generatedData, generatedLength, digestLength)

                for (i in 1 until iterations) {
                    md.update(generatedData, generatedLength, digestLength)
                    md.digest(generatedData, generatedLength, digestLength)
                }

                generatedLength += digestLength
            }
            return generatedData.copyOfRange(0, keyLength) to generatedData.copyOfRange(keyLength, targetKeySize)
        } catch (e: DigestException) {
            return null
        }
    }

    fun String.hexToByteArray(): ByteArray {
        check(length % 2 == 0) { "Must have an even length" }
        return chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()
    }
}

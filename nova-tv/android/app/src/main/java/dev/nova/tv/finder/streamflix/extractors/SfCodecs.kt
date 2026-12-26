package dev.nova.tv.finder.streamflix.extractors

/** android.util.Base64 encode replacement (JVM-testable, minSdk-safe). */
fun sfB64Encode(
    data: ByteArray,
    urlSafe: Boolean = false,
    noPad: Boolean = false,
    noWrap: Boolean = true
): String {
    val encoder = if (urlSafe) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
    var out = encoder.encodeToString(data)
    if (noPad) out = out.trimEnd('=')
    if (!noWrap) {
        out = out.chunked(76).joinToString("\n")
    }
    return out
}

/** android.util.Base64 decode replacement: tolerates url-safe alphabets,
 *  missing padding and embedded whitespace, like the Android decoder. */
fun sfB64Decode(text: String): ByteArray {
    var cleaned = text.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' || it == '-' || it == '_' }
    cleaned = cleaned.replace('-', '+').replace('_', '/')
    val trimmed = cleaned.trimEnd('=')
    val padded = trimmed + "=".repeat((4 - trimmed.length % 4) % 4)
    return java.util.Base64.getDecoder().decode(padded)
}

fun sfB64DecodeString(text: String): String = String(sfB64Decode(text), Charsets.UTF_8)

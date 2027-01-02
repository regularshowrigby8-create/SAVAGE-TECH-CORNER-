package app.nova.plane.v3

/**
 * Compile-time obstacle bitmask taxonomy from `nova-engine-core.md` §3 & §20.
 *
 * A provider declares its obstacles instead of a fixed engine class; the
 * [Ladder] assigns the minimum solver rung capable of surviving them.
 */
@JvmInline
value class ObstacleSet(val bits: UShort) {
    operator fun contains(o: Obstacle): Boolean = (bits.toInt() and (1 shl o.bit)) != 0
    fun plus(o: Obstacle): ObstacleSet = ObstacleSet((bits.toInt() or (1 shl o.bit)).toUShort())
    val highest: Obstacle? get() = Obstacle.entries.lastOrNull { it in this }
    val minRung: Int get() = Obstacle.entries.filter { it in this }.maxOfOrNull { it.rung } ?: 0
    val isEmpty: Boolean get() = bits == 0u.toUShort()

    fun labels(): List<String> = Obstacle.entries.filter { it in this }.map { it.name }

    companion object {
        val NONE = ObstacleSet(0u.toUShort())
        fun of(vararg obstacles: Obstacle): ObstacleSet {
            var b = 0
            for (o in obstacles) b = b or (1 shl o.bit)
            return ObstacleSet(b.toUShort())
        }
    }
}

enum class Obstacle(val bit: Int, val rung: Int, val label: String) {
    TLS_FP(0, 1, "TLS/JA3 shape"),
    HDR_SYNTH(1, 2, "client-hint + ordering consistency"),
    COOKIE_GATE(2, 2, "clearance cookie required"),
    JS_CRYPTO(3, 3, "page decrypts in JS"),
    JS_OBFUSCATED(4, 4, "obfuscated decrypt routine"),
    SRI_TOKEN(5, 3, "signed request token"),
    WASM_CRYPTO(6, 4, "WebAssembly decryptor"),
    CF_MANAGED(7, 5, "Cloudflare managed challenge"),
    TURNSTILE(8, 5, "Turnstile — needs real renderer"),
    POPUP_CHAIN(9, 6, "ad interstitial owns the navigation"),
    DRM_ONLY(10, 6, "no plain-HLS, player-only")
}

/**
 * Six-regex obstacle guesser applied to scraped adapter source text (§20).
 */
object ObstacleGuesser {
    private val CF_RE = Regex("""cf_clearance|challenge-platform|just a moment|cf-mitigated""", RegexOption.IGNORE_CASE)
    private val TURNSTILE_RE = Regex("""turnstile|recaptcha|hcaptcha|captcha""", RegexOption.IGNORE_CASE)
    private val JS_CRYPTO_RE = Regex("""crypto-js|CryptoJS\.AES|\batob\s*\(|\bAES\.decrypt""", RegexOption.IGNORE_CASE)
    private val TLS_FP_RE = Regex("""--impersonate|tls_client\.Session|curl_cffi|ja3|chrome_12""", RegexOption.IGNORE_CASE)
    private val HEX_IDENT_RE = Regex("""_0x[0-9a-f]{3,}""", RegexOption.IGNORE_CASE)
    private val WASM_RE = Regex("""WebAssembly\.instantiate|\.wasm\b""", RegexOption.IGNORE_CASE)
    private val SRI_RE = Regex("""integrity\s*=\s*["']sha384-""", RegexOption.IGNORE_CASE)

    fun guess(sourceText: String): ObstacleSet {
        if (sourceText.isBlank()) return ObstacleSet.NONE
        var set = ObstacleSet.NONE
        if (CF_RE.containsMatchIn(sourceText)) set = set.plus(Obstacle.CF_MANAGED)
        if (TURNSTILE_RE.containsMatchIn(sourceText)) set = set.plus(Obstacle.TURNSTILE)
        if (JS_CRYPTO_RE.containsMatchIn(sourceText)) set = set.plus(Obstacle.JS_CRYPTO)
        if (TLS_FP_RE.containsMatchIn(sourceText)) set = set.plus(Obstacle.TLS_FP)
        if (WASM_RE.containsMatchIn(sourceText)) set = set.plus(Obstacle.WASM_CRYPTO)
        if (SRI_RE.containsMatchIn(sourceText)) set = set.plus(Obstacle.SRI_TOKEN)
        val hexHits = HEX_IDENT_RE.findAll(sourceText).take(8).count()
        if (hexHits >= 4) set = set.plus(Obstacle.JS_OBFUSCATED)
        return set
    }
}

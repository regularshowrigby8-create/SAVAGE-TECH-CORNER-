package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

/**
 * Engine 5 — Declarative JSON Recipe Pack & Scalable Direct-Server Catalog
 *
 * Modeled on `iamrz1/source-packs` `RECIPE_SPEC.md`: executes plain-JSON
 * provider recipes (`vars`, `set`, `require`, `extract`, `get`, `foreach`,
 * `tryEach`, `emit` + `when` guards + filters) AND loads an arbitrarily large
 * `directServers` template catalog (hundreds or thousands of straight
 * TMDB/IMDb server URLs — zero torrents, zero addons).
 *
 * Updating or adding direct servers becomes a JSON pack update instead of
 * editing Kotlin and rebuilding the APK.
 */
class RecipePackEngine(
    private val http: HttpClient? = null
) {
    @Serializable
    data class Pack(
        val version: String = "1",
        val recipes: List<Recipe> = emptyList(),
        val directServers: List<DirectServerTemplate> = emptyList()
    )

    @Serializable
    data class DirectServerTemplate(
        val id: String,
        val name: String,
        val homeUrl: String,
        val movieUrl: String,
        val tvUrl: String = "",
        val tier: Int = 2,
        val enabled: Boolean = true
    ) {
        fun buildMovieUrl(tmdbId: Long): String = movieUrl.replace("{tmdb}", tmdbId.toString())
        fun buildTvUrl(tmdbId: Long, season: Int, episode: Int): String =
            if (tvUrl.isBlank()) "" else tvUrl
                .replace("{tmdb}", tmdbId.toString())
                .replace("{s}", season.toString())
                .replace("{e}", episode.toString())
    }

    @Serializable
    data class Recipe(
        val id: String,
        val name: String,
        val rank: Int = 100,
        val defaultEnabled: Boolean = true,
        val vars: Map<String, JsonElement> = emptyMap(),
        val steps: List<JsonObject> = emptyList()
    )

    data class EmittedStream(
        val recipeId: String,
        val title: String,
        val url: String,
        val format: String = "",
        val headers: Map<String, String> = emptyMap(),
        val height: Int = 0
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(packJson: String): Pack = json.decodeFromString(packJson)

    /**
     * Expands every enabled template in [pack] into concrete movie/TV URLs.
     * Supports arbitrarily large packs (100s–1000s+) cleanly in O(n).
     */
    fun expandDirectCatalog(
        pack: Pack,
        tmdbId: Long,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<Pair<DirectServerTemplate, String>> = pack.directServers.mapNotNull { tpl ->
        if (!tpl.enabled) return@mapNotNull null
        val url = if (isSeries) tpl.buildTvUrl(tmdbId, season.coerceAtLeast(1), episode.coerceAtLeast(1))
        else tpl.buildMovieUrl(tmdbId)
        if (url.isBlank()) null else tpl to url
    }

    suspend fun runRecipe(recipe: Recipe, inputs: Map<String, String>): List<EmittedStream> {
        val env = HashMap<String, Any?>()
        for ((k, v) in recipe.vars) env[k] = jsonToAny(v)
        for ((k, v) in inputs) env[k] = v
        val out = java.util.Collections.synchronizedList(ArrayList<EmittedStream>())
        try {
            execSteps(recipe.id, recipe.steps, env, out)
        } catch (_: RequireStop) {
            // Normal early stop when a recipe's `require` guard fails.
        }
        return out.toList()
    }

    private class RequireStop(msg: String) : Exception(msg)

    private suspend fun execSteps(
        recipeId: String,
        steps: List<JsonObject>,
        env: MutableMap<String, Any?>,
        out: MutableList<EmittedStream>
    ) {
        for (step in steps) {
            val whenObj = step["when"] as? JsonObject
            if (whenObj != null && !evalWhen(whenObj, env)) continue

            when (step.str("op")) {
                "set" -> {
                    val key = step.str("as")
                    if (key.isNotEmpty()) env[key] = evalValue(step["value"], env)
                }
                "require" -> {
                    val v = evalValue(step["value"], env)
                    val equalsTarget = step["equals"]?.let { evalValue(it, env)?.toString() }
                    val negate = (step["not"] as? JsonPrimitive)?.booleanOrNull == true
                    val ok = if (equalsTarget != null) {
                        val eq = v?.toString() == equalsTarget
                        if (negate) !eq else eq
                    } else {
                        val present = isTruthy(v)
                        if (negate) !present else present
                    }
                    if (!ok) throw RequireStop(step.str("msg"))
                }
                "extract" -> {
                    val from = evalValue(step["from"], env)?.toString().orEmpty()
                    val group = (step["group"] as? JsonPrimitive)?.intOrNull ?: 1
                    val regexes = when (val r = step["regex"]) {
                        is JsonArray -> r.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        is JsonPrimitive -> listOfNotNull(r.contentOrNull)
                        else -> emptyList()
                    }
                    var found = ""
                    for (pattern in regexes) {
                        val m = runCatching { Regex(pattern).find(from) }.getOrNull()
                        if (m != null) {
                            found = m.groupValues.getOrNull(group).orEmpty()
                            if (found.isNotEmpty()) break
                        }
                    }
                    val target = step.str("as")
                    if (target.isNotEmpty()) env[target] = found
                }
                "select" -> {
                    // 3.27.0 (`ani-next` pattern): declarative CSS-lite selector with `a | b`
                    // fallbacks, `@attr`, `::text`, and `html` extraction — zero APK rebuilds.
                    val from = evalValue(step["from"], env)?.toString().orEmpty()
                    val selector = evalValue(step["selector"], env)?.toString().orEmpty()
                    val baseUrl = evalValue(step["baseUrl"], env)?.toString().orEmpty()
                    val target = step.str("as")
                    if (target.isNotEmpty()) {
                        env[target] = selectCssLite(from, selector, baseUrl)
                    }
                }
                "selectAll" -> {
                    val from = evalValue(step["from"], env)?.toString().orEmpty()
                    val itemsSelector = evalValue(step["items"], env)?.toString().orEmpty()
                    val baseUrl = evalValue(step["baseUrl"], env)?.toString().orEmpty()
                    val fieldsObj = step["fields"] as? JsonObject
                    val target = step.str("as")
                    if (target.isNotEmpty()) {
                        val fieldMap = fieldsObj?.entries?.associate { (k, v) ->
                            k to evalValue(v, env)?.toString().orEmpty()
                        }.orEmpty()
                        env[target] = selectCssLiteAll(from, itemsSelector, fieldMap, baseUrl)
                    }
                }
                "get" -> {
                    val client = http ?: throw RequireStop("no HttpClient wired")
                    val baseUrl = evalValue(step["url"], env)?.toString().orEmpty()
                    if (!baseUrl.startsWith("http")) throw RequireStop("bad get url")
                    val queryObj = step["query"] as? JsonObject
                    val url = if (queryObj != null && queryObj.isNotEmpty()) {
                        val q = queryObj.entries.mapNotNull { (k, ve) ->
                            val value = evalValue(ve, env)?.toString().orEmpty()
                            if (value.isEmpty()) null
                            else "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
                        }.joinToString("&")
                        if (q.isEmpty()) baseUrl else "$baseUrl${if ('?' in baseUrl) "&" else "?"}$q"
                    } else baseUrl
                    val headers = buildMap {
                        put("User-Agent", SF_BROWSER_UA)
                        val hObj = step["headers"] as? JsonObject
                        if (hObj != null) {
                            for ((k, ve) in hObj) {
                                val v = evalValue(ve, env)?.toString().orEmpty()
                                if (v.isNotEmpty()) put(k, v)
                            }
                        }
                    }
                    val body = client.get(url, headers)
                    val respMode = step.str("response").ifBlank { "text" }
                    val target = step.str("as")
                    if (target.isNotEmpty()) {
                        env[target] = if (respMode == "json") {
                            runCatching { jsonToAny(json.parseToJsonElement(body)) }.getOrNull()
                        } else body
                    }
                }
                "foreach" -> {
                    val items = (evalValue(step["in"], env) as? List<*>) ?: continue
                    val asName = step.str("as").ifBlank { "item" }
                    val nested = (step["steps"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: continue
                    val parallel = (step["parallel"] as? JsonPrimitive)?.booleanOrNull == true
                    if (parallel) {
                        coroutineScope {
                            items.map { item ->
                                async {
                                    val child = HashMap(env).apply { this[asName] = item }
                                    runCatching { execSteps(recipeId, nested, child, out) }
                                }
                            }.awaitAll()
                        }
                    } else {
                        for (item in items) {
                            val child = HashMap(env).apply { this[asName] = item }
                            runCatching { execSteps(recipeId, nested, child, out) }
                        }
                    }
                }
                "tryEach" -> {
                    val items = (evalValue(step["in"], env) as? List<*>) ?: continue
                    val asName = step.str("as").ifBlank { "item" }
                    val nested = (step["steps"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: continue
                    val before = out.size
                    for (item in items) {
                        val child = HashMap(env).apply { this[asName] = item }
                        runCatching { execSteps(recipeId, nested, child, out) }
                        if (out.size > before) break
                    }
                }
                "emit" -> {
                    val streamObj = step["stream"] as? JsonObject ?: continue
                    val url = evalValue(streamObj["url"], env)?.toString()?.trim().orEmpty()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                    val title = evalValue(streamObj["title"], env)?.toString().orEmpty().ifBlank { recipeId }
                    val format = evalValue(streamObj["format"], env)?.toString().orEmpty()
                    val height = evalValue(streamObj["height"], env)?.toString()?.toIntOrNull() ?: 0
                    val headers = buildMap {
                        val hObj = streamObj["headers"] as? JsonObject
                        if (hObj != null) {
                            for ((k, ve) in hObj) {
                                val v = evalValue(ve, env)?.toString().orEmpty()
                                if (v.isNotEmpty()) put(k, v)
                            }
                        }
                    }
                    out.add(EmittedStream(recipeId, title, url, format, headers, height))
                }
            }
        }
    }

    private fun evalWhen(w: JsonObject, env: Map<String, Any?>): Boolean {
        val v = evalValue(w["value"], env)
        val negate = (w["not"] as? JsonPrimitive)?.booleanOrNull == true
        val eqElem = w["equals"]
        val ok = if (eqElem != null) {
            v?.toString() == evalValue(eqElem, env)?.toString()
        } else {
            isTruthy(v)
        }
        return if (negate) !ok else ok
    }

    private fun evalValue(el: JsonElement?, env: Map<String, Any?>): Any? = when (el) {
        null -> null
        is JsonPrimitive -> if (el.isString) evalTemplate(el.content, env) else jsonToAny(el)
        is JsonArray -> el.map { evalValue(it, env) }
        is JsonObject -> {
            val firstArr = el["\$first"] as? JsonArray
            if (firstArr != null) {
                firstArr.map { evalValue(it, env) }.firstOrNull { isTruthy(it) } ?: ""
            } else {
                el.entries.associate { (k, v) -> k to evalValue(v, env) }
            }
        }
    }

    private fun evalTemplate(raw: String, env: Map<String, Any?>): Any? {
        val whole = Regex("""^\s*\{\{\s*([^{}]+?)\s*\}\}\s*$""").matchEntire(raw)
        if (whole != null) return evalExpr(whole.groupValues[1], env)
        return Regex("""\{\{\s*([^{}]+?)\s*\}\}""").replace(raw) { m ->
            evalExpr(m.groupValues[1], env)?.toString().orEmpty()
        }
    }

    private fun evalExpr(expr: String, env: Map<String, Any?>): Any? {
        val parts = expr.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var cur: Any? = resolvePath(parts.first(), env)
        for (filter in parts.drop(1)) {
            val name = filter.substringBefore(':').trim()
            val arg = if (':' in filter) filter.substringAfter(':').trim().trim('\'', '"') else ""
            cur = when (name) {
                "urlenc" -> cur?.toString()?.let { URLEncoder.encode(it, "UTF-8") } ?: ""
                "lower" -> cur?.toString()?.lowercase() ?: ""
                "trim" -> cur?.toString()?.trim() ?: ""
                "split" -> cur?.toString()?.split(arg).orEmpty()
                "at" -> {
                    val idx = arg.toIntOrNull() ?: return null
                    (cur as? List<*>)?.getOrNull(idx) ?: ""
                }
                "digits" -> Regex("""\d+""").find(cur?.toString().orEmpty())?.value.orEmpty()
                "prefix" -> cur?.toString()?.let { if (it.startsWith(arg)) it else "" } ?: ""
                "default" -> if (isTruthy(cur)) cur else arg
                "height" -> {
                    val s = cur?.toString()?.lowercase().orEmpty()
                    if ("4k" in s || "2160" in s) 2160 else Regex("""\d{3,4}""").find(s)?.value?.toIntOrNull() ?: 0
                }
                "map" -> {
                    val target = cur?.toString().orEmpty()
                    val pairs = arg.split(',').mapNotNull { entry ->
                        val kv = entry.split('=', limit = 2)
                        if (kv.size == 2) kv[0].trim() to kv[1].trim() else null
                    }.toMap()
                    pairs[target] ?: ""
                }
                else -> cur
            }
        }
        return cur
    }

    private fun resolvePath(token: String, env: Map<String, Any?>): Any? {
        if ((token.startsWith("'") && token.endsWith("'")) || (token.startsWith("\"") && token.endsWith("\""))) {
            return token.substring(1, token.length - 1)
        }
        var cur: Any? = env
        for (seg in token.split('.')) {
            cur = when (cur) {
                is Map<*, *> -> cur[seg]
                is List<*> -> seg.toIntOrNull()?.let { cur.getOrNull(it) }
                else -> return null
            }
        }
        return cur
    }

    private fun isTruthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is String -> v.isNotBlank()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        is Number -> v.toInt() != 0
        else -> true
    }

    private fun jsonToAny(el: JsonElement): Any? = when (el) {
        is JsonPrimitive -> when {
            el.isString -> el.content
            el.booleanOrNull != null -> el.booleanOrNull
            el.intOrNull != null -> el.intOrNull
            else -> el.contentOrNull
        }
        is JsonArray -> el.map { jsonToAny(it) }
        is JsonObject -> el.entries.associate { (k, v) -> k to jsonToAny(v) }
    }

    private fun JsonObject.str(key: String): String =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()

    companion object {
        /**
         * `Orbitlol/ani-next` declarative CSS-lite selector with `a | b` fallbacks.
         * Supports:
         *  - `selector @attr` (e.g. `a.server @data-embed`, `img @data-src | img @src`)
         *  - `selector ::text` (text content of the matched node)
         *  - `selector html` (inner HTML of the matched node)
         *  - `@attr` / `::text` / `html` directly on the current root element
         * Relative `href`/`src`/`data-src`/`data-embed`/`data-id` URLs resolve against [baseUrl].
         */
        fun selectCssLite(html: String, expr: String, baseUrl: String = ""): String {
            if (html.isBlank() || expr.isBlank()) return ""
            val doc = Jsoup.parse(html, baseUrl)
            return selectFromElement(doc, expr, baseUrl)
        }

        /**
         * Extracts a list of objects from [html] matching [itemsSelector] (`a | b` allowed).
         * If [fields] is empty, returns inner HTML strings for each match; otherwise returns
         * `Map<String, String>` records evaluated per item element.
         */
        fun selectCssLiteAll(
            html: String,
            itemsSelector: String,
            fields: Map<String, String> = emptyMap(),
            baseUrl: String = ""
        ): List<Any> {
            if (html.isBlank() || itemsSelector.isBlank()) return emptyList()
            val doc = Jsoup.parse(html, baseUrl)
            val branches = itemsSelector.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            var matched = emptyList<Element>()
            for (css in branches) {
                val found = runCatching { doc.select(css) }.getOrNull()
                if (found != null && found.isNotEmpty()) {
                    matched = found
                    break
                }
            }
            if (matched.isEmpty()) return emptyList()
            if (fields.isEmpty()) return matched.map { it.outerHtml() }
            return matched.map { el ->
                fields.entries.associate { (k, fExpr) ->
                    k to selectFromElement(el, fExpr, baseUrl)
                }
            }
        }

        private fun selectFromElement(root: Element, expr: String, baseUrl: String): String {
            val branches = expr.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            for (branch in branches) {
                val value = evalSingleSelector(root, branch, baseUrl)
                if (value.isNotEmpty()) return value
            }
            return ""
        }

        private fun evalSingleSelector(root: Element, rawBranch: String, baseUrl: String): String {
            val branch = rawBranch.trim()
            if (branch.isEmpty()) return ""
            var css = ""
            var mode = "text"
            var attrName = ""
            when {
                branch.endsWith("::text") -> {
                    css = branch.removeSuffix("::text").trim()
                    mode = "text"
                }
                branch.endsWith(" html") || branch == "html" -> {
                    css = branch.removeSuffix("html").trim()
                    mode = "html"
                }
                Regex("""(?:^|\s)@([A-Za-z0-9_:\-]+)$""").containsMatchIn(branch) -> {
                    val m = Regex("""^(.*?)(?:^|\s)@([A-Za-z0-9_:\-]+)$""").find(branch)
                    css = m?.groupValues?.getOrNull(1)?.trim().orEmpty()
                    attrName = m?.groupValues?.getOrNull(2)?.trim().orEmpty()
                    mode = "attr"
                }
                else -> {
                    css = branch
                    mode = "text"
                }
            }
            val el: Element = if (css.isEmpty()) {
                root
            } else {
                runCatching { root.selectFirst(css) }.getOrNull() ?: return ""
            }
            return when (mode) {
                "html" -> el.html().trim()
                "attr" -> {
                    val v = el.attr(attrName).trim()
                    if (v.isEmpty()) return ""
                    if (baseUrl.isNotBlank() && isUrlAttribute(attrName) && !v.startsWith("http", true) && !v.startsWith("javascript:", true)) {
                        runCatching { URI(baseUrl).resolve(v).toString() }.getOrDefault(v)
                    } else v
                }
                else -> el.text().trim()
            }
        }

        private fun isUrlAttribute(attr: String): Boolean {
            val low = attr.lowercase()
            return low == "href" || low == "src" || low == "data-src" ||
                low == "data-embed" || low == "data-url" || low == "data-id" || low == "action"
        }

        /** Built-in pure-JSON direct-API recipe pack (zero torrents, zero addons). */
        const val BUNDLED_PACK_JSON: String = """
        {
          "version": "2.1.0",
          "recipes": [
            {
              "id": "vidzee-dcloud",
              "name": "Vidzee DCloud (Recipe)",
              "rank": 10,
              "vars": {
                "core": "https://core.vidzee.wtf",
                "player": "https://player.vidzee.wtf"
              },
              "steps": [
                { "op": "set", "as": "path", "value": "movie/{{tmdb | digits}}" },
                { "op": "set", "as": "path", "value": "tv/{{tmdb | digits}}/{{season}}/{{episode}}", "when": { "value": "{{type}}", "equals": "series" } },
                {
                  "op": "get",
                  "url": "{{core}}/streams/{{path}}",
                  "query": { "s": "dcloud", "e": "0" },
                  "headers": { "Referer": "{{player}}/", "Origin": "{{player}}" },
                  "response": "json",
                  "as": "reply"
                },
                { "op": "require", "value": "{{reply.url}}", "msg": "no stream" },
                {
                  "op": "emit",
                  "stream": {
                    "title": "Vidzee DCloud",
                    "url": "{{reply.url}}",
                    "format": "hls",
                    "headers": { "Referer": "{{player}}/", "Origin": "{{player}}" }
                  }
                }
              ]
            },
            {
              "id": "vidzee-v6-en",
              "name": "Vidzee V6 EN (Recipe)",
              "rank": 12,
              "vars": {
                "core": "https://core.vidzee.wtf",
                "player": "https://player.vidzee.wtf"
              },
              "steps": [
                { "op": "set", "as": "path", "value": "movie/{{tmdb | digits}}" },
                { "op": "set", "as": "path", "value": "tv/{{tmdb | digits}}/{{season}}/{{episode}}", "when": { "value": "{{type}}", "equals": "series" } },
                {
                  "op": "get",
                  "url": "{{core}}/streams/{{path}}",
                  "query": { "s": "v6:English", "e": "0" },
                  "headers": { "Referer": "{{player}}/", "Origin": "{{player}}" },
                  "response": "json",
                  "as": "reply"
                },
                { "op": "require", "value": "{{reply.url}}", "msg": "no stream" },
                {
                  "op": "emit",
                  "stream": {
                    "title": "Vidzee V6 EN",
                    "url": "{{reply.url}}",
                    "format": "hls",
                    "headers": { "Referer": "{{player}}/", "Origin": "{{player}}" }
                  }
                }
              ]
            }
          ],
          "directServers": []
        }
        """
    }
}

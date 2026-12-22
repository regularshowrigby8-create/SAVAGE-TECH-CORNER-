import com.ead.lib.moongetter.MoonFactory
import com.ead.lib.moongetter.MoonGetter
import com.ead.lib.moongetter.client.MoonClient
import com.ead.lib.moongetter.client.cookie.managment.MoonCookie
import com.ead.lib.moongetter.client.ktor.KtorMoonClient
import com.ead.lib.moongetter.client.trust.manager.MoonTrust
import com.ead.lib.moongetter.models.builder.Engine
import com.ead.lib.moongetter.server.bundle.serverBundle
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Runs the real MoonGetter library (Maven Central, per its README) against a
 * list of embed URLs and writes a JSON results file:
 *   [{"url": "...", "identifier": "...", "videos": ["..."], "error": "..."}]
 *
 * Usage: gradlew run --args="<embeds.txt> <out.json>"
 */
fun main(args: Array<String>) {
    val inFile = File(args[0])
    val outFile = File(args[1])
    val urls = inFile.readLines().map { it.trim() }.filter { it.isNotBlank() }
    println("moonggetter-harness: ${urls.size} urls")

    val client: MoonClient = KtorMoonClient(
        engineFactory = OkHttp,
        cookieManagement = MoonCookie.Management.newEmptyFactory(),
        trustManager = MoonTrust.Manager.newEmptyFactory(),
    )
    MoonGetter.start(
        MoonFactory.Builder()
            .setClient(client)
            .setTimeout(60_000L)
            .setEngine(Engine.Builder().onCore(serverBundle).build())
    )

    val sb = StringBuilder("[")
    urls.forEachIndexed { index, url ->
        if (index > 0) sb.append(",")
        sb.append("{\"url\":").append(jsonStr(url))
        try {
            val identifier = MoonGetter.identifier(url)
            sb.append(",\"identifier\":").append(jsonStr(identifier.toString()))
            val videos = runBlocking { MoonGetter.get(url).videos }
            val videoUrls = videos.map { it.request.url }
            sb.append(",\"videos\":[")
                .append(videoUrls.joinToString(",") { jsonStr(it) })
                .append("]")
            println("[$index] $url -> identifier=$identifier videos=${videoUrls.size}")
        } catch (e: Exception) {
            val message = (e.message ?: e.javaClass.simpleName).take(300)
            sb.append(",\"error\":").append(jsonStr(message))
            println("[$index] $url -> ERROR $message")
        }
        sb.append("}")
    }
    sb.append("]")
    outFile.parentFile?.mkdirs()
    outFile.writeText(sb.toString())
    println("wrote ${outFile.path}")
}

private fun jsonStr(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

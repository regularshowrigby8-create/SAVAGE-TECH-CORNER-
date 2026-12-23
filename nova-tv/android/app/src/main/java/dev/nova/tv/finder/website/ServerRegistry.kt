package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.LibraryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * One hardcoded embed server: a single mirror domain routed to a family
 * extractor (see HosterExtractors.Host). Sites come and go \u2014 these are
 * the servers behind them, extracted individually per mirror domain.
 */
data class ServerEntry(val domain: String, val family: String)

/**
 * The hardcoded embed-server registry: every known mirror domain per
 * family, extracted from the upstream extractor registries (MoonGetter
 * generated host lists, MIT; MediaFlow Proxy domain lists, MIT) and
 * deduped by domain. HosterExtractors consults [familyOf] after its
 * substring table, so a listed mirror routes to its family extractor
 * even when no substring matches. Removal/health state lives in
 * LibraryStore; see [ServerHealth] for the disposal sweep.
 */
object ServerRegistry {

    val ALL: List<ServerEntry> = listOf(
        ServerEntry("1azayf9w.xyz", "FILEMOON"),
        ServerEntry("byse.sx", "FILEMOON"),
        ServerEntry("bysebuho.com", "FILEMOON"),
        ServerEntry("bysedikamoum.com", "FILEMOON"),
        ServerEntry("bysefujedu.com", "FILEMOON"),
        ServerEntry("bysejikuar.com", "FILEMOON"),
        ServerEntry("bysekoze.com", "FILEMOON"),
        ServerEntry("byselapuix.com", "FILEMOON"),
        ServerEntry("byseqekaho.com", "FILEMOON"),
        ServerEntry("bysesayeveum.com", "FILEMOON"),
        ServerEntry("bysesukior.com", "FILEMOON"),
        ServerEntry("bysetayico.com", "FILEMOON"),
        ServerEntry("bysevepoin.com", "FILEMOON"),
        ServerEntry("bysewihe.com", "FILEMOON"),
        ServerEntry("bysezejataos.com", "FILEMOON"),
        ServerEntry("bysezoxexe.com", "FILEMOON"),
        ServerEntry("embedplaybyse.top", "FILEMOON"),
        ServerEntry("filemoon.eu", "FILEMOON"),
        ServerEntry("filemoon.link", "FILEMOON"),
        ServerEntry("filemoon.nl", "FILEMOON"),
        ServerEntry("filemoon.sx", "FILEMOON"),
        ServerEntry("filemoon.to", "FILEMOON"),
        ServerEntry("filemoon.wf", "FILEMOON"),
        ServerEntry("streamlyplayero.online", "FILEMOON"),
        ServerEntry("aiavh.com", "STREAMWISH"),
        ServerEntry("asnwish.com", "STREAMWISH"),
        ServerEntry("cdnwish.com", "STREAMWISH"),
        ServerEntry("dwish.pro", "STREAMWISH"),
        ServerEntry("embedwish.com", "STREAMWISH"),
        ServerEntry("flaswish.com", "STREAMWISH"),
        ServerEntry("ghbrisk.com", "STREAMWISH"),
        ServerEntry("gsfqzmqu.sbs", "STREAMWISH"),
        ServerEntry("hlswish.com", "STREAMWISH"),
        ServerEntry("iplayerhls.com", "STREAMWISH"),
        ServerEntry("jodwish.com", "STREAMWISH"),
        ServerEntry("nekowish.my.id", "STREAMWISH"),
        ServerEntry("obeywish.com", "STREAMWISH"),
        ServerEntry("playerwish.com", "STREAMWISH"),
        ServerEntry("sfastwish.com", "STREAMWISH"),
        ServerEntry("streamhls.to", "STREAMWISH"),
        ServerEntry("streamwish.com", "STREAMWISH"),
        ServerEntry("streamwish.fun", "STREAMWISH"),
        ServerEntry("streamwish.to", "STREAMWISH"),
        ServerEntry("strwish.com", "STREAMWISH"),
        ServerEntry("swdyu.com", "STREAMWISH"),
        ServerEntry("swhoi.com", "STREAMWISH"),
        ServerEntry("swishsrv.com", "STREAMWISH"),
        ServerEntry("uqloads.xyz", "STREAMWISH"),
        ServerEntry("wishembed.pro", "STREAMWISH"),
        ServerEntry("wishonly.site", "STREAMWISH"),
        ServerEntry("callistanise.com", "VIDHIDE"),
        ServerEntry("dhtpre.com", "VIDHIDE"),
        ServerEntry("earnvids.xyz", "VIDHIDE"),
        ServerEntry("fdewsdc.sbs", "VIDHIDE"),
        ServerEntry("filelions.online", "VIDHIDE"),
        ServerEntry("filelions.to", "VIDHIDE"),
        ServerEntry("gsfomqu.sbs", "VIDHIDE"),
        ServerEntry("javplaya.com", "VIDHIDE"),
        ServerEntry("kinoger.be", "VIDHIDE"),
        ServerEntry("moflix-stream.click", "VIDHIDE"),
        ServerEntry("niikaplayerr.com", "VIDHIDE"),
        ServerEntry("peytonepre.com", "VIDHIDE"),
        ServerEntry("ryderjet.com", "VIDHIDE"),
        ServerEntry("smoothpre.com", "VIDHIDE"),
        ServerEntry("vidhide.com", "VIDHIDE"),
        ServerEntry("vidhidefast.com", "VIDHIDE"),
        ServerEntry("vidhidehub.com", "VIDHIDE"),
        ServerEntry("vidhideplus.com", "VIDHIDE"),
        ServerEntry("vidhidepre.com", "VIDHIDE"),
        ServerEntry("vidhidepro.com", "VIDHIDE"),
        ServerEntry("vidhidevip.com", "VIDHIDE"),
        ServerEntry("20demidistance9elongations.com", "VOE"),
        ServerEntry("30sensualizeexpression.com", "VOE"),
        ServerEntry("35volitantplimsoles5.com", "VOE"),
        ServerEntry("alleneconomicmatter.com", "VOE"),
        ServerEntry("availedsmallest.com", "VOE"),
        ServerEntry("benjaminreducecommunity.com", "VOE"),
        ServerEntry("boonlessbestselling244.com", "VOE"),
        ServerEntry("brittanyaheadnew.com", "VOE"),
        ServerEntry("caseyimpactstation.com", "VOE"),
        ServerEntry("charlessheimprove.com", "VOE"),
        ServerEntry("charlestoughrace.com", "VOE"),
        ServerEntry("christopheruntilpoint.com", "VOE"),
        ServerEntry("chuckle-tube.com", "VOE"),
        ServerEntry("cindyeyefinal.com", "VOE"),
        ServerEntry("cindyeyefinal.sx", "VOE"),
        ServerEntry("crystaltreatmenteast.com", "VOE"),
        ServerEntry("dianaavoidthey.com", "VOE"),
        ServerEntry("diananatureforeign.com", "VOE"),
        ServerEntry("ellenpoliticalfollow.com", "VOE"),
        ServerEntry("erikcoldperson.com", "VOE"),
        ServerEntry("eugenemakedraw.com", "VOE"),
        ServerEntry("gamoneinterrupted.com", "VOE"),
        ServerEntry("garylargeavailable.com", "VOE"),
        ServerEntry("goofy-banana.com", "VOE"),
        ServerEntry("ianrequireadult.com", "VOE"),
        ServerEntry("jamesbornmain.com", "VOE"),
        ServerEntry("jeanprofessorcentral.com", "VOE"),
        ServerEntry("jefferycontrolmodel.com", "VOE"),
        ServerEntry("jennifereconomicgive.com", "VOE"),
        ServerEntry("jeremyparticipantanything.com", "VOE"),
        ServerEntry("jessicachoosemake.com", "VOE"),
        ServerEntry("jessicaclearout.com", "VOE"),
        ServerEntry("jessicayeahcatch.com", "VOE"),
        ServerEntry("johnbeyondnation.com", "VOE"),
        ServerEntry("johnfullwonder.com", "VOE"),
        ServerEntry("juliewomanwish.com", "VOE"),
        ServerEntry("katherineschoolphone.com", "VOE"),
        ServerEntry("kinoger.ru", "VOE"),
        ServerEntry("lancewhosedifficult.com", "VOE"),
        ServerEntry("lauradaydo.com", "VOE"),
        ServerEntry("loriwithinfamily.com", "VOE"),
        ServerEntry("lukesitturn.com", "VOE"),
        ServerEntry("marissasharecareer.com", "VOE"),
        ServerEntry("markstyleall.com", "VOE"),
        ServerEntry("maryspecialwatch.com", "VOE"),
        ServerEntry("matthewhotelscience.com", "VOE"),
        ServerEntry("maxfinishseveral.com", "VOE"),
        ServerEntry("megankiddifference.com", "VOE"),
        ServerEntry("mikaylaarealike.com", "VOE"),
        ServerEntry("ogladaj.me", "VOE"),
        ServerEntry("pamelachangemission.com", "VOE"),
        ServerEntry("richardsignfish.com", "VOE"),
        ServerEntry("robertordercharacter.com", "VOE"),
        ServerEntry("shannonpersonalcost.com", "VOE"),
        ServerEntry("smoki.cc", "VOE"),
        ServerEntry("stevenfamilyedge.com", "VOE"),
        ServerEntry("strawberriesporail.com", "VOE"),
        ServerEntry("teresapoliticallearn.com", "VOE"),
        ServerEntry("timmaybealready.com", "VOE"),
        ServerEntry("toddpartneranimal.com", "VOE"),
        ServerEntry("tracylocalschool.com", "VOE"),
        ServerEntry("un-block-voe.net", "VOE"),
        ServerEntry("v-o-e-unblock.com", "VOE"),
        ServerEntry("voe-unblock.net", "VOE"),
        ServerEntry("voe.sx", "VOE"),
        ServerEntry("voeun-block.net", "VOE"),
        ServerEntry("voeunblock1.com", "VOE"),
        ServerEntry("voeunblock3.com", "VOE"),
        ServerEntry("walterprettytheir.com", "VOE"),
        ServerEntry("all3do.com", "DOODSTREAM"),
        ServerEntry("d-s.io", "DOODSTREAM"),
        ServerEntry("d0000d.com", "DOODSTREAM"),
        ServerEntry("d000d.com", "DOODSTREAM"),
        ServerEntry("d0o0d.com", "DOODSTREAM"),
        ServerEntry("do0od.com", "DOODSTREAM"),
        ServerEntry("do7go.com", "DOODSTREAM"),
        ServerEntry("dood.la", "DOODSTREAM"),
        ServerEntry("dood.li", "DOODSTREAM"),
        ServerEntry("dood.pm", "DOODSTREAM"),
        ServerEntry("dood.re", "DOODSTREAM"),
        ServerEntry("dood.sh", "DOODSTREAM"),
        ServerEntry("dood.so", "DOODSTREAM"),
        ServerEntry("dood.stream", "DOODSTREAM"),
        ServerEntry("dood.to", "DOODSTREAM"),
        ServerEntry("dood.watch", "DOODSTREAM"),
        ServerEntry("dood.wf", "DOODSTREAM"),
        ServerEntry("dood.ws", "DOODSTREAM"),
        ServerEntry("dood.yt", "DOODSTREAM"),
        ServerEntry("doods.pro", "DOODSTREAM"),
        ServerEntry("doodstream.co", "DOODSTREAM"),
        ServerEntry("doodstream.com", "DOODSTREAM"),
        ServerEntry("dooodster.com", "DOODSTREAM"),
        ServerEntry("dooood.com", "DOODSTREAM"),
        ServerEntry("doply.net", "DOODSTREAM"),
        ServerEntry("ds2play.com", "DOODSTREAM"),
        ServerEntry("ds2video.com", "DOODSTREAM"),
        ServerEntry("dsvplay.com", "DOODSTREAM"),
        ServerEntry("myvidplay.com", "DOODSTREAM"),
        ServerEntry("playmogo.com", "DOODSTREAM"),
        ServerEntry("adblocktape.wiki", "STREAMTAPE"),
        ServerEntry("advertape.net", "STREAMTAPE"),
        ServerEntry("advtpe.com", "STREAMTAPE"),
        ServerEntry("antiadtape.com", "STREAMTAPE"),
        ServerEntry("gettapeads.com", "STREAMTAPE"),
        ServerEntry("scloud.online", "STREAMTAPE"),
        ServerEntry("shavetape.cash", "STREAMTAPE"),
        ServerEntry("stape.fun", "STREAMTAPE"),
        ServerEntry("strcloud.club", "STREAMTAPE"),
        ServerEntry("strcloud.link", "STREAMTAPE"),
        ServerEntry("streamadblocker.xyz", "STREAMTAPE"),
        ServerEntry("streamadblockplus.com", "STREAMTAPE"),
        ServerEntry("streamnoads.com", "STREAMTAPE"),
        ServerEntry("streamta.pe", "STREAMTAPE"),
        ServerEntry("streamta.site", "STREAMTAPE"),
        ServerEntry("streamtape.cc", "STREAMTAPE"),
        ServerEntry("streamtape.com", "STREAMTAPE"),
        ServerEntry("streamtape.net", "STREAMTAPE"),
        ServerEntry("streamtape.site", "STREAMTAPE"),
        ServerEntry("streamtape.to", "STREAMTAPE"),
        ServerEntry("streamtape.xyz", "STREAMTAPE"),
        ServerEntry("streamtapeadblock.art", "STREAMTAPE"),
        ServerEntry("streamtapeadblockuser.xyz", "STREAMTAPE"),
        ServerEntry("strtape.cloud", "STREAMTAPE"),
        ServerEntry("strtape.site", "STREAMTAPE"),
        ServerEntry("strtape.tech", "STREAMTAPE"),
        ServerEntry("strtapeadblock.me", "STREAMTAPE"),
        ServerEntry("strtpe.link", "STREAMTAPE"),
        ServerEntry("tapeadsenjoyer.com", "STREAMTAPE"),
        ServerEntry("tapeadvertisement.com", "STREAMTAPE"),
        ServerEntry("tapeblocker.com", "STREAMTAPE"),
        ServerEntry("tapewithadblock.org", "STREAMTAPE"),
        ServerEntry("tpead.net", "STREAMTAPE"),
        ServerEntry("watchadsontape.com", "STREAMTAPE"),
        ServerEntry("abyss.to", "ABYSS"),
        ServerEntry("abysscdn.com", "ABYSS"),
        ServerEntry("abyssplayer.com", "ABYSS"),
        ServerEntry("argtesa.top", "ABYSS"),
        ServerEntry("player.abyssplayer.com", "ABYSS"),
        ServerEntry("m1xdrop.click", "MIXDROP"),
        ServerEntry("m1xdrop.com", "MIXDROP"),
        ServerEntry("m1xdrop.net", "MIXDROP"),
        ServerEntry("md3b0j6hj.com", "MIXDROP"),
        ServerEntry("mdbekjwqa.pw", "MIXDROP"),
        ServerEntry("mdfx9dc8n.net", "MIXDROP"),
        ServerEntry("mdy48tn97.com", "MIXDROP"),
        ServerEntry("mdzsmutpcvykb.net", "MIXDROP"),
        ServerEntry("miiiixdrop.net", "MIXDROP"),
        ServerEntry("miiixdrop.net", "MIXDROP"),
        ServerEntry("miixdrop.net", "MIXDROP"),
        ServerEntry("mixdroop.co", "MIXDROP"),
        ServerEntry("mixdrop.ag", "MIXDROP"),
        ServerEntry("mixdrop.bz", "MIXDROP"),
        ServerEntry("mixdrop.ch", "MIXDROP"),
        ServerEntry("mixdrop.club", "MIXDROP"),
        ServerEntry("mixdrop.co", "MIXDROP"),
        ServerEntry("mixdrop.is", "MIXDROP"),
        ServerEntry("mixdrop.my", "MIXDROP"),
        ServerEntry("mixdrop.ps", "MIXDROP"),
        ServerEntry("mixdrop.sb", "MIXDROP"),
        ServerEntry("mixdrop.si", "MIXDROP"),
        ServerEntry("mixdrop.sx", "MIXDROP"),
        ServerEntry("mixdrop.to", "MIXDROP"),
        ServerEntry("mixdrop.top", "MIXDROP"),
        ServerEntry("mixdrop21.net", "MIXDROP"),
        ServerEntry("mixdrop23.net", "MIXDROP"),
        ServerEntry("mixdropjmk.pw", "MIXDROP"),
        ServerEntry("mixdrp.click", "MIXDROP"),
        ServerEntry("mixdrp.co", "MIXDROP"),
        ServerEntry("mixdrp.to", "MIXDROP"),
        ServerEntry("mxdrop.sx", "MIXDROP"),
        ServerEntry("mxdrop.to", "MIXDROP"),
        ServerEntry("mxdrop.top", "MIXDROP"),
        ServerEntry("cdn1.site", "LULUSTREAM"),
        ServerEntry("lulust.com", "LULUSTREAM"),
        ServerEntry("lulustream.com", "LULUSTREAM"),
        ServerEntry("luluvdo.com", "LULUSTREAM"),
        ServerEntry("luluvdoo.com", "LULUSTREAM"),
        ServerEntry("luluvid.com", "LULUSTREAM"),
        ServerEntry("luluvido.com", "LULUSTREAM"),
        ServerEntry("streamhihi.com", "LULUSTREAM"),
        ServerEntry("desidubanime.rpmstream.live", "RPMSTREAM"),
        ServerEntry("gf21.rpmstream.live", "RPMSTREAM"),
        ServerEntry("rpmstream.live", "RPMSTREAM"),
        ServerEntry("rpmvid.com", "RPMSTREAM"),
        ServerEntry("mp4upload.com", "MP4UPLOAD"),
        ServerEntry("gupload.xyz", "GUPLOAD"),
        ServerEntry("videzz.net", "VIDOZA"),
        ServerEntry("vidoza.net", "VIDOZA"),
        ServerEntry("emturbovid.com", "TURBOVIDPLAY"),
        ServerEntry("javggvideo.xyz", "TURBOVIDPLAY"),
        ServerEntry("stbturbo.xyz", "TURBOVIDPLAY"),
        ServerEntry("tuborstb.co", "TURBOVIDPLAY"),
        ServerEntry("turbovidhls.com", "TURBOVIDPLAY"),
        ServerEntry("turboviplay.com", "TURBOVIDPLAY"),
    )

    private val BY_DOMAIN: Map<String, ServerEntry> = ALL.associateBy { it.domain }

    private val FAMILY_LABELS: Map<String, String> = mapOf(
        "FILEMOON" to "Filemoon",
        "STREAMWISH" to "StreamWish",
        "VIDHIDE" to "VidHide",
        "VOE" to "Voe",
        "DOODSTREAM" to "Doodstream",
        "STREAMTAPE" to "Streamtape",
        "ABYSS" to "Abyss",
        "MIXDROP" to "Mixdrop",
        "LULUSTREAM" to "Lulustream",
        "RPMSTREAM" to "RPMStream",
        "MP4UPLOAD" to "Mp4Upload",
        "GUPLOAD" to "GUpload",
        "VIDOZA" to "Vidoza",
        "TURBOVIDPLAY" to "TurboVidPlay",
    )

    fun label(family: String): String = FAMILY_LABELS[family] ?: family

    /**
     * Family enum name for [host]: exact registry domain first, then
     * parent-domain suffixes (a mirror may sit on a random subdomain).
     */
    fun familyOf(host: String): String? {
        var cur = host.lowercase().removePrefix("www.")
        while (true) {
            BY_DOMAIN[cur]?.let { return it.family }
            val idx = cur.indexOf('.')
            if (idx < 0) return null
            cur = cur.substring(idx + 1)
        }
    }
}

/**
 * Periodic disposal sweep for the embed-server registry. At most once
 * every [INTERVAL_MS] each listed server domain gets one guarded GET;
 * any HTTP response counts as alive, connection/DNS/timeout failures
 * count dead. LibraryStore turns two consecutive dead sweeps into an
 * automatic removal; an alive answer clears strikes and any dead mark.
 */
object ServerHealth {

    private const val INTERVAL_MS = 3L * 24 * 60 * 60 * 1000
    private const val HOST_TIMEOUT_MS = 6_000L
    private const val CONCURRENCY = 16

    suspend fun sweepIfDue(http: HttpClient, library: LibraryStore) {
        val now = System.currentTimeMillis()
        val last = library.lastServerSweepMs()
        if (last > 0 && now - last < INTERVAL_MS) return
        val targets = library.embedServerSweepTargets()
        if (targets.isEmpty()) {
            library.recordServerSweep(emptyMap(), now)
            return
        }
        val client = http.okHttp.newBuilder()
            .callTimeout(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
        val gate = Semaphore(CONCURRENCY)
        val results = coroutineScope {
            targets.map { entry ->
                async {
                    gate.withPermit {
                        entry.domain to alive(client, "https://${entry.domain}")
                    }
                }
            }.awaitAll()
        }.toMap()
        library.recordServerSweep(results, now)
    }

    private suspend fun alive(client: OkHttpClient, url: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                WebsiteRules.guardUrl(url) ?: return@runCatching false
                val request = Request.Builder().url(url)
                    .header("User-Agent", WebsiteRules.BROWSER_UA)
                    .header("Accept", "text/html,*/*;q=0.8")
                    .build()
                client.newCall(request).execute().use { it.code in 100..599 }
            }.getOrDefault(false)
        }
}

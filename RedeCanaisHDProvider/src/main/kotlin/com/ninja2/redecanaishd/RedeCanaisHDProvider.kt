package com.ninja2.redecanaishd

import android.util.Log
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Rede Canais HD (www.redecanaishd.diy). Site em Invision Community + app "videobox";
 * nada a ver com o /player3/ do Rede Canais, então não usa o RcEngine.
 *
 * Conferido no HAR (filme, série e episódio):
 *  - página: #view[data-video-id][data-tmdb-id], h2.one (título), .tagline, .sinopse-text,
 *    .meta-info (nota • ano • duração), .meta-generos, .fields-right (diretor/elenco),
 *    a.trailer[data-trailer-id] (YouTube), og:image (pôster TMDB).
 *  - série: section.vbEpisodes[data-video-id]; temporadas em .vbSeasonSelect__option
 *    [data-season][data-for-audio]; episódios por JSON:
 *    index.php?app=videobox&module=video&controller=view&do=episodesList&id=ID&season=N&audio=Dublado
 *  - links: index.php?...&do=playerData&id=ID (X-Requested-With) -> players + servers_dub/servers_leg
 *    ("byse=CODIGO&doodstream=...&mixdrop=...&streamtape=hide").
 *  - Byse (bysebuho.com/e/...): desafio + assinatura ECDSA + resposta AES-GCM; resolvido no
 *    WebView, capturando o master.m3u8. DoodStream/MixDrop/Streamtape: extratores do app.
 *
 * NÃO conferido (faltou no HAR): home, /filmes/, /series/ e a busca (/buscar). Os cartões são
 * lidos de forma genérica (qualquer link /online/ com imagem e título).
 *
 * Logs: adb logcat -s RedeCanaisHD
 */
class RedeCanaisHDProvider : MainAPI() {

    override var name = "Rede Canais HD V1"
    override var mainUrl = "https://www.redecanaishd.diy"
    override var lang = "pt-br"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "/" to "Destaques",
        "/filmes/" to "Filmes",
        "/series/" to "Séries",
    )

    private val pageHeaders = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7",
    )

    private fun log(msg: String) { Log.d(TAG, msg) }

    private suspend fun getDoc(url: String, referer: String = "$mainUrl/"): Document {
        val res = try {
            app.get(url, headers = pageHeaders, referer = referer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ErrorLoadingException("Falha de rede: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
        }
        if (!res.isSuccessful) throw ErrorLoadingException("HTTP ${res.code} em $url")
        return res.document
    }

    private suspend fun getJson(url: String, referer: String): JSONObject {
        val text = app.get(
            url,
            headers = pageHeaders + mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json"),
            referer = referer,
        ).text
        return JSONObject(text)
    }

    // ------------------------------------------------------------------ home / busca

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data
        if (path == "/") {
            if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
            val doc = getDoc("$mainUrl/")
            val sections = sectionsIn(doc)
            if (sections.isNotEmpty()) return newHomePageResponse(sections, hasNext = false)
            return newHomePageResponse(request.name, cardsIn(doc), hasNext = false)
        }
        val url = if (page <= 1) mainUrl + path else "$mainUrl${path}page/$page/"
        val doc = getDoc(url)
        val items = cardsIn(doc)
        val hasNext = items.isNotEmpty() && doc.select("a[href]").any {
            val h = it.attr("href")
            h.contains("/page/${page + 1}/") || h.contains("page=${page + 1}") || it.attr("rel") == "next"
        }
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim().ifEmpty { return emptyList() }, "UTF-8")
        val tries = listOf(
            "$mainUrl/buscar/?q=$q",
            "$mainUrl/buscar?q=$q",
            "$mainUrl/search/?q=$q&type=videobox_video",
        )
        for (u in tries) {
            val doc = runCatching { getDoc(u) }.getOrNull() ?: continue
            val items = cardsIn(doc)
            log("busca $u -> ${items.size}")
            if (items.isNotEmpty()) return items
        }
        return emptyList()
    }

    /** Cartão: link /filmes/online/... ou /series/online/... com imagem e título (h3, title ou alt). */
    private fun cardsIn(root: Element): List<SearchResponse> {
        val out = LinkedHashMap<String, SearchResponse>()
        for (a in root.select("a[href*=/filmes/online/], a[href*=/series/online/]")) {
            val href = fixUrl(a.attr("href")).substringBefore("#")
            if (href in out) continue
            val img = a.selectFirst("img")
            val title = (a.selectFirst("h3")?.text()
                ?: a.attr("title").takeIf { it.isNotBlank() }
                ?: img?.attr("alt"))
                ?.let { cleanTitle(it) }?.takeIf { it.length > 1 } ?: continue
            val poster = img?.let { i ->
                listOf("data-src", "data-lazy-src", "src").map { i.attr(it) }.firstOrNull { it.startsWith("http") }
            }
            val year = a.selectFirst(".info p")?.text()?.trim()?.toIntOrNull()
            val tags = a.select(".top div").map { it.text().trim().uppercase() }
            val isSeries = "/series/" in href
            out[href] = newMovieSearchResponse(title, href, if (isSeries) TvType.TvSeries else TvType.Movie) {
                posterUrl = poster
                this.year = year
            }.also { if (tags.isNotEmpty()) log("tags $title=$tags") }
        }
        return out.values.toList()
    }

    /** Home dividida por títulos de seção (h2/h3 seguidos de cartões). */
    private fun sectionsIn(doc: Document): List<HomePageList> {
        val lists = mutableListOf<HomePageList>()
        val seen = HashSet<String>()
        for (h in doc.select("h2, .vbSection-title")) {
            val title = h.text().trim().takeIf { it.length in 2..60 } ?: continue
            val box = generateSequence(h.parent()) { it.parent() }.take(4)
                .firstOrNull { it.select("a[href*=/online/] img").size >= 3 } ?: continue
            val items = cardsIn(box).filter { seen.add(it.url) }
            if (items.size >= 3) lists.add(HomePageList(title, items))
        }
        return lists
    }

    // ------------------------------------------------------------------ página

    override suspend fun load(url: String): LoadResponse {
        val doc = getDoc(url)
        val view = doc.selectFirst("#view")
        val videoId = view?.attr("data-video-id")?.takeIf { it.isNotBlank() } ?: idFromUrl(url)
        val tmdbId = view?.attr("data-tmdb-id")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("section.vbEpisodes")?.attr("data-tmdb-id")

        val title = doc.selectFirst("#extraFields h2.one")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: cleanTitle(doc.selectFirst("#extraFields h1, h1")?.text() ?: doc.title())
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.replace("/w342/", "/w500/")
            ?: doc.selectFirst(".vbItemImage img")?.attr("src")
        val tagline = doc.selectFirst(".tagline")?.text()?.trim().orEmpty()
        val synopsis = doc.selectFirst(".sinopse-text")?.text()?.trim().orEmpty()
        val plot = listOf(tagline, synopsis).filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { null }

        val meta = doc.selectFirst(".meta-info")?.text().orEmpty()
        val rating = doc.selectFirst(".meta-info .nota")?.text()?.trim()?.replace(',', '.')?.toDoubleOrNull()
        val year = Regex("""\b(19|20)\d{2}\b""").find(meta)?.value?.toIntOrNull()
        val minutes = parseMinutes(meta)
        val genres = doc.selectFirst(".meta-generos")?.text()?.split('•')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val quality = doc.selectFirst(".infos .cam")?.text()?.trim()
        val cast = doc.select(".fields-right p.extra").firstOrNull { "Elenco" in it.text() }
            ?.let { p -> p.ownText().split(',').map { it.trim().trim('•').trim() }.filter { it.isNotEmpty() } }.orEmpty()
        val trailer = doc.selectFirst("a.trailer[data-trailer-id]")?.attr("data-trailer-id")
            ?.takeIf { it.isNotBlank() }?.let { "https://www.youtube.com/watch?v=$it" }
        val related = doc.selectFirst("#vbRelatedSlider")?.let { cardsIn(it) }.orEmpty().filter { it.url != url }

        val episodesSection = doc.selectFirst("section.vbEpisodes")
        val isSeries = episodesSection != null || "/series/" in url

        val fill: suspend LoadResponse.() -> Unit = {
            posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = genres + listOfNotNull(quality?.takeIf { it.isNotEmpty() })
            duration = minutes
            score = Score.from10(rating)
            actors = cast.map { ActorData(Actor(it)) }
            addTMDbId(tmdbId)
            trailer?.let { addTrailer(it) }
            recommendations = related
        }

        if (!isSeries) {
            return newMovieLoadResponse(title, url, TvType.Movie, url) { fill() }
        }

        val sid = episodesSection?.attr("data-video-id")?.takeIf { it.isNotBlank() } ?: videoId
            ?: throw ErrorLoadingException("Série sem id")
        val episodes = loadEpisodes(doc, sid, url)
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) { fill() }
    }

    private data class Ep(val season: Int, val number: Int, val url: String, val title: String?,
                          val thumb: String?, val synopsis: String?, val minutes: Int?, val audio: String)

    /** Todas as temporadas (Dublado e Legendado). Mesmo episódio nos dois: fica o Dublado (a página tem os dois áudios). */
    private suspend fun loadEpisodes(doc: Document, seriesId: String, pageUrl: String): List<Episode> {
        val pairs = doc.select(".vbSeasonSelect__option[data-season]").mapNotNull { b ->
            val s = b.attr("data-season").toIntOrNull() ?: return@mapNotNull null
            s to b.attr("data-for-audio").ifBlank { "Dublado" }
        }.distinct().ifEmpty { listOf(1 to "Dublado") }

        val all = pairs.amap { (season, audio) ->
            val api = "$mainUrl/index.php?app=videobox&module=video&controller=view&do=episodesList" +
                "&id=$seriesId&season=$season&audio=" + URLEncoder.encode(audio, "UTF-8")
            val list = try {
                val arr = getJson(api, pageUrl).optJSONArray("episodes")
                (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                    val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
                    val u = o.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
                    Ep(season, o.optInt("number", i + 1), u, o.str("title"), o.str("thumb"),
                        o.str("synopsis"), o.optString("duration").toIntOrNull(), audio)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("episodesList T$season $audio falhou: ${e.message}")
                // Temporada já renderizada na página
                if (season == (doc.selectFirst("section.vbEpisodes")?.attr("data-current-season")?.toIntOrNull() ?: 1) &&
                    audio == doc.selectFirst("section.vbEpisodes")?.attr("data-current-audio")
                ) episodesFromHtml(doc, season, audio) else emptyList()
            }
            list
        }.flatten()

        val merged = LinkedHashMap<Pair<Int, Int>, Ep>()
        for (e in all.sortedWith(compareBy({ it.season }, { it.number }, { if (it.audio == "Dublado") 0 else 1 }))) {
            merged.putIfAbsent(e.season to e.number, e)
        }
        return merged.values.map { e ->
            newEpisode(e.url) {
                name = e.title
                season = e.season
                episode = e.number
                posterUrl = e.thumb
                description = e.synopsis
                runTime = e.minutes
            }
        }
    }

    private fun episodesFromHtml(doc: Document, season: Int, audio: String): List<Ep> =
        doc.select("li.vbEpisodeCard").mapNotNull { li ->
            val a = li.selectFirst("a[href]") ?: return@mapNotNull null
            Ep(
                season, li.attr("data-number").toIntOrNull() ?: return@mapNotNull null, fixUrl(a.attr("href")),
                li.attr("data-title").ifBlank { null }, li.selectFirst("img")?.attr("src"),
                li.selectFirst(".vbEpisodeCard__synopsis")?.text(),
                li.selectFirst(".vbEpisodeCard__duration")?.text()?.filter { it.isDigit() }?.toIntOrNull(), audio,
            )
        }

    // ------------------------------------------------------------------ links

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val id = idFromUrl(data) ?: getDoc(data).selectFirst("#view")?.attr("data-video-id")
            ?: throw ErrorLoadingException("Id do vídeo não encontrado")
        val json = getJson("$mainUrl/index.php?app=videobox&module=video&controller=view&do=playerData&id=$id", data)

        val bases = HashMap<String, String>()   // "byse" -> "https://bysebuho.com/e/"
        json.optJSONArray("players")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                bases[serverKey(p.optString("label"))] = p.optString("url")
            }
        }
        data class Src(val server: String, val url: String, val audio: String)
        val sources = listOf("servers_dub" to "Dublado", "servers_leg" to "Legendado").flatMap { (field, audio) ->
            json.optString(field).replace("&amp;", "&").split('&').mapNotNull { kv ->
                val key = serverKey(kv.substringBefore('='))
                val code = kv.substringAfter('=', "").trim()
                if (code.isEmpty() || code == "hide") return@mapNotNull null
                val base = bases[key] ?: DEFAULT_BASES[key] ?: return@mapNotNull null
                Src(key, base + code, audio)
            }
        }.distinctBy { it.url }
        log("id=$id fontes=${sources.map { "${it.server}/${it.audio}" }}")
        if (sources.isEmpty()) throw ErrorLoadingException("Nenhum servidor para este vídeo")

        val found = sources.amap { s ->
            try {
                if (s.server == "byse") resolveByse(s.url, data, s.audio, callback)
                else resolveExtractor(s.server, s.url, s.audio, subtitleCallback, callback)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("${s.server} falhou: ${e.message}")
                false
            }
        }
        return found.any { it }
    }

    /**
     * Byse: a página pede um desafio, assina com uma chave gerada no navegador e recebe o link
     * cifrado. Fica com o WebView, que entrega o master.m3u8 já assinado (válido ~3 h, preso à
     * rede de quem abriu). O Referer da página do site é o que libera o embed (x-embed-origin).
     */
    private suspend fun resolveByse(embed: String, pageUrl: String, audio: String, callback: (ExtractorLink) -> Unit): Boolean {
        val (req, _) = WebViewResolver(
            interceptUrl = Regex("""\.m3u8(\?|$)"""),
            useOkhttp = false,
        ).resolveUsingWebView(embed, pageUrl)
        val m3u8 = req?.url?.toString() ?: run { log("byse: WebView sem m3u8 ($embed)"); return false }
        val frameRef = req.headers["Referer"]?.takeIf { it.startsWith("http") }
        val frameOrigin = req.headers["Origin"] ?: frameRef?.let { it.substringBefore("://") + "://" + it.substringAfter("://").substringBefore('/') }
        log("byse $audio -> $m3u8 (ref=$frameRef)")
        callback(
            newExtractorLink(
                source = "Byse",
                name = "Byse $audio",
                url = m3u8,
                type = ExtractorLinkType.M3U8,
            ) {
                referer = frameRef ?: "$frameOrigin/"
                quality = Qualities.Unknown.value
                headers = buildMap {
                    put("User-Agent", req.headers["User-Agent"] ?: USER_AGENT)
                    frameOrigin?.let { put("Origin", it) }
                }
            }
        )
        return true
    }

    /** DoodStream / MixDrop / Streamtape pelos extratores do app; domínio novo -> tenta os conhecidos. */
    private suspend fun resolveExtractor(
        server: String, url: String, audio: String,
        subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val path = "/" + url.substringAfter("://").substringAfter('/')
        val candidates = listOf(url) + ALT_HOSTS[server].orEmpty().map { it + path }
        for (u in candidates.distinct()) {
            val links = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
            loadExtractor(u, "$mainUrl/", subtitleCallback) { links.add(it) }
            if (links.isNotEmpty()) {
                links.toList().forEach { callback(it.withSuffix(audio)) }
                return true
            }
        }
        log("$server: nenhum extrator aceitou $url")
        return false
    }

    private suspend fun ExtractorLink.withSuffix(audio: String): ExtractorLink {
        val src = this
        return newExtractorLink(src.source, "${src.name} $audio", src.url, src.type) {
            referer = src.referer
            quality = src.quality
            headers = src.headers
        }
    }

    // ------------------------------------------------------------------ util

    private fun idFromUrl(url: String): String? = Regex("""-(\d+)/?(?:[?#].*)?$""").find(url)?.groupValues?.get(1)

    private fun serverKey(s: String) = s.lowercase().replace(Regex("[^a-z]"), "")

    private fun cleanTitle(t: String) = t.trim()
        .removePrefix("Assistir ").removeSuffix(" Online").removeSuffix(" Online Gratis").trim()

    /** "2h, 8min" / "47min" -> minutos. */
    private fun parseMinutes(s: String): Int? {
        val h = Regex("""(\d+)\s*h""").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val m = Regex("""(\d+)\s*min""").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return (h * 60 + m).takeIf { it > 0 }
    }

    private fun JSONObject.str(k: String): String? = optString(k).takeIf { it.isNotBlank() && it != "null" }

    private companion object {
        const val TAG = "RedeCanaisHD"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        val DEFAULT_BASES = mapOf(
            "byse" to "https://bysebuho.com/e/",
            "doodstream" to "https://playmogo.com/e/",
            "mixdrop" to "https://mxdrop.click/e/",
            "streamtape" to "https://streamtape.com/e/",
        )
        /** Domínios que os extratores do CloudStream reconhecem (o site troca os dele). */
        val ALT_HOSTS = mapOf(
            "doodstream" to listOf("https://dood.la", "https://d000d.com", "https://dood.wf", "https://ds2play.com"),
            "mixdrop" to listOf("https://mixdrop.co", "https://mixdrop.ag", "https://mixdrop.to"),
            "streamtape" to listOf("https://streamtape.com", "https://streamtape.to"),
        )
    }
}

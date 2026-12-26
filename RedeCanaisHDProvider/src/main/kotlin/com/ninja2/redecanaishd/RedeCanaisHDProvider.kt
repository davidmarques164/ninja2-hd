package com.ninja2.redecanaishd

import android.util.Log
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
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
 * Rede Canais HD (www.redecanaishd.host). Site em Invision Community + app "videobox";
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
 * Listas (2º HAR): /filmes/ e /series/ carregam por
 *   index.php?app=videobox&module=video&controller=index&do=filterContent&type=filmes|series&genre=&audio=&year=&sort=&page=
 * e a busca por ...&do=buscarContent&q=&type=todos&genre=&year=&page= (JSON {"html"}; 32 por página).
 * Cartão: a.block[href*=/online/] com img, .info h3 (título), .info p (ano), .top div (HD/CAM, DUB/LEG/DUAL).
 *
 * Logs: adb logcat -s RedeCanaisHD
 */
class RedeCanaisHDProvider : MainAPI() {

    override var name = "Rede Canais HD V2"
    override var mainUrl = "https://www.redecanaishd.host"
    override var lang = "pt-br"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    /**
     * "home:N" = N-ésimo bloco da home (section.vbTabSlider: 0 = Lançamentos de filmes,
     * 1 = Novos episódios). O resto usa a API das páginas /filmes/ e /series/:
     * "tipo|gênero|ordem" (ordem: recentes, altas, populares, avaliados, az).
     */
    override val mainPage = mainPageOf(
        "home:0" to "Lançamentos",
        "home:1" to "Séries recentes",
        "filmes||altas" to "Filmes em alta",
        "series||altas" to "Séries em alta",
        "filmes||recentes" to "Filmes recentes",
        "series||recentes" to "Séries recentes",
        "filmes||populares" to "Filmes populares",
        "filmes|Ação|recentes" to "Ação",
        "filmes|Comédia|recentes" to "Comédia",
        "filmes|Terror|recentes" to "Terror",
        "filmes|Animação|recentes" to "Animação",
        "filmes||avaliados" to "Filmes mais avaliados",
        "series||avaliados" to "Séries mais avaliadas",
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
        val response = app.get(
            url,
            headers = pageHeaders + mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json"),
            referer = referer,
        )
        if (!response.isSuccessful) throw ErrorLoadingException("HTTP ${response.code} na API")
        return try { JSONObject(response.text) } catch (e: org.json.JSONException) {
            throw ErrorLoadingException("Resposta da API não é JSON")
        }
    }

    // ------------------------------------------------------------------ home / busca

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data
        if (data.startsWith("home:")) {
            if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
            val idx = data.substringAfter(':').toIntOrNull() ?: 0
            val blocks = getDoc("$mainUrl/").select("section[id=vbTabSlider]")
            val label = if (idx == 0) "Filmes" else "Séries"
            val block = blocks.firstOrNull { it.attr("aria-label").equals(label, ignoreCase = true) }
                ?: blocks.getOrNull(idx)
            val items = block?.let { cardsIn(it) }.orEmpty()
            return newHomePageResponse(request.name, items, hasNext = false)
        }
        val (type, genre, sort) = data.split('|').let { Triple(it[0], it.getOrElse(1) { "" }, it.getOrElse(2) { "recentes" }) }
        val api = "$mainUrl/index.php?app=videobox&module=video&controller=index&do=filterContent" +
            "&type=$type&genre=${enc(genre)}&audio=&year=&sort=$sort&page=$page"
        val (items, pages) = listApi(api, "$mainUrl/$type/")
        return newHomePageResponse(request.name, items, hasNext = page < pages)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim().ifEmpty { return emptyList() }
        val out = LinkedHashMap<String, SearchResponse>()
        for (page in 1..3) {
            val api = "$mainUrl/index.php?app=videobox&module=video&controller=index&do=buscarContent" +
                "&q=${enc(q)}&type=todos&genre=&year=&page=$page"
            val (items, pages) = listApi(api, "$mainUrl/buscar/?q=${enc(q)}")
            items.forEach { out.putIfAbsent(it.url, it) }
            if (page >= pages || items.isEmpty()) break
        }
        log("busca '$q' -> ${out.size}")
        return out.values.toList()
    }

    /** As listas vêm em JSON {"html": "..."}: 32 cartões por página; total em ul.ipsPagination[data-pages]. */
    private suspend fun listApi(url: String, referer: String): Pair<List<SearchResponse>, Int> {
        val html = getJson(url, referer).let { it.optString("html").ifBlank { it.optString("content") } }
        val doc = org.jsoup.Jsoup.parse(html, "$mainUrl/")
        val pages = doc.selectFirst("ul.ipsPagination[data-pages]")?.attr("data-pages")?.toIntOrNull() ?: 1
        return cardsIn(doc) to pages
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Cartão: link /filmes/online/... ou /series/online/... com imagem e título (h3, title ou alt). */
    private fun cardsIn(root: Element): List<SearchResponse> {
        val out = LinkedHashMap<String, SearchResponse>()
        for (a in root.select("a[href*=/filmes/online/], a[href*=/series/online/]")) {
            val href = fixUrl(a.attr("href")).substringBefore("#")
            if (!a.hasClass("block") && a.selectFirst("img") == null && a.selectFirst("h3") == null) continue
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

        val currentSeason = doc.selectFirst("section.vbEpisodes")?.attr("data-current-season")?.toIntOrNull() ?: 1
        val currentAudio = doc.selectFirst("section.vbEpisodes")?.attr("data-current-audio")?.ifBlank { "Dublado" } ?: "Dublado"
        val rendered = episodesFromHtml(doc, currentSeason, currentAudio)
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
        for (e in (all + rendered).sortedWith(compareBy({ it.season }, { it.number }, { if (it.audio == "Dublado") 0 else 1 }))) {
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

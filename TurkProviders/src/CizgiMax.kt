package com.turk

import android.util.Base64
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*

class CizgiMax : AdaptiveProvider() {
    override var mainUrl = "https://cizgimax.online"
    override var name = "ÇizgiMax"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Cartoon, TvType.Anime, TvType.TvSeries, TvType.Movie)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Son Bölümler",
        "$mainUrl/diziler/cizgi-film/" to "Çizgi Filmler",
        "$mainUrl/diziler/anime/" to "Animeler"
    )

    override suspend fun mainPageProvider(page: Int, request: MainPageRequest): HomePageResponse {
        val targetUrl = if (page <= 1) request.data else "${request.data}?page=$page"
        val document = app.get(targetUrl).document.requireContent(name)
        val items = mutableListOf<SearchResponse>()

        document.select(".poster-card, .video-card, a[href*='-izle/']").forEach { el ->
            val href = fixUrlNull(if (el.tagName() == "a") el.attr("href") else el.selectFirst("a")?.attr("href")) ?: return@forEach
            val title = el.selectFirst(".title, h2, h3, .card-title")?.text()?.trim()
                ?: el.text().trim().takeIf { it.isNotBlank() } ?: return@forEach
            val img = el.selectFirst("img")
            val isMovie = href.contains("/film/")
            val res = if (isMovie) {
                newMovieSearchResponse(title, href, TvType.Movie) {
                    addPoster(img, mainUrl)
                }
            } else {
                newTvSeriesSearchResponse(title, href, TvType.Cartoon) {
                    addPoster(img, mainUrl)
                }
            }
            items.add(res)
        }

        return newHomePageResponse(request.name, items.distinctBy { it.url })
    }

    data class SuggestAnimeItem(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("poster") val poster: String? = null,
        @JsonProperty("year") val year: Int? = null,
        @JsonProperty("kind") val kind: String? = null
    )

    data class SuggestResponse(
        @JsonProperty("animes") val animes: List<SuggestAnimeItem>? = null
    )

    override suspend fun searchProvider(query: String): List<SearchResponse> {
        val searchUrl = "$mainUrl/api/search/suggest/?q=${encodeQuery(query)}"
        return try {
            val json = app.get(
                searchUrl,
                headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
                    "X-Requested-With" to "XMLHttpRequest",
                    "Referer" to "$mainUrl/"
                )
            ).text
            val data = AppUtils.parseJson<SuggestResponse>(json)
            data.animes?.mapNotNull { item ->
                val link = fixUrlNull(item.url) ?: return@mapNotNull null
                val title = item.name ?: "Çizgi Film"
                if (!isSearchMatch(title, link, query)) return@mapNotNull null
                val poster = item.poster
                val type = if (item.kind == "anime") TvType.Anime else TvType.Cartoon

                newTvSeriesSearchResponse(title, link, type) {
                    addPoster(poster, mainUrl)
                }
            } ?: emptyList()
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
            emptyList()
        }
    }

    override suspend fun loadProvider(url: String): LoadResponse {
        val document = app.get(url).document.requireContent(name)
        val isMovie = url.contains("/film/")
        val isEpisodePage = url.contains("-bolum-izle")

        if (isEpisodePage) {
            // Find parent show link if present
            val parentShow = document.selectFirst("a[href*='/diziler/']")?.attr("href")
            if (!parentShow.isNullOrBlank()) {
                val showDoc = app.get(fixUrl(parentShow)).document.requireContent(name)
                return parseShowPage(showDoc, fixUrl(parentShow))
            }
        }

        return parseShowPage(document, url)
    }

    private suspend fun parseShowPage(document: org.jsoup.nodes.Document, url: String): LoadResponse {
        val title = document.selectFirst("h1, .anime-title, .film-title")?.text()?.replace("izle", "", ignoreCase = true)?.trim()
            ?: "Bilinmeyen Yapım"

        val poster = document.selectFirst("meta[property='og:image']")?.attr("content")
            ?: cleanPosterUrl(document.selectFirst(".poster img, .locandina img, img"), mainUrl)

        val description = document.selectFirst("meta[property='og:description']")?.attr("content")
            ?: document.selectFirst(".summary, .trama, .description, p.synopsis")?.text()?.trim()

        val year = document.selectFirst(".meta-year, .year")?.text()?.filter { it.isDigit() }?.toIntOrNull()

        val episodeElements = document.select("a[href*='-bolum-izle']")
        if (episodeElements.isNotEmpty()) {
            val episodes = episodeElements.mapNotNull { ep ->
                val epHref = fixUrlNull(ep.attr("href")) ?: return@mapNotNull null
                val epText = ep.text().trim()
                val seasonNum = Regex("(\\d+)\\s*\\.?\\s*Sezon", RegexOption.IGNORE_CASE).find(epText)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("(\\d+)-sezon", RegexOption.IGNORE_CASE).find(epHref)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val epNum = Regex("(\\d+)\\s*\\.?\\s*Bölüm", RegexOption.IGNORE_CASE).find(epText)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("(\\d+)-bolum", RegexOption.IGNORE_CASE).find(epHref)?.groupValues?.get(1)?.toIntOrNull()

                newEpisode(epHref) {
                    this.name = if (epText.isNotBlank()) epText else "Bölüm $epNum"
                    this.season = seasonNum
                    this.episode = epNum
                }
            }
            return newTvSeriesLoadResponse(title, url, TvType.Cartoon, episodes.distinctBy { it.data }) {
                addPoster(poster, mainUrl)
                this.plot = description
                this.year = year
            }.withMetadata(document)
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            addPoster(poster, mainUrl)
            this.plot = description
            this.year = year
        }.withMetadata(document)
    }

    data class ServerItem(
        @JsonProperty("type") val type: String? = null,
        @JsonProperty("streamUrl") val streamUrl: String? = null,
        @JsonProperty("resolveUrl") val resolveUrl: String? = null,
        @JsonProperty("src") val src: String? = null,
        @JsonProperty("fallbackSrc") val fallbackSrc: String? = null,
        @JsonProperty("label") val label: String? = null,
        @JsonProperty("lang") val lang: String? = null
    )

    data class NpResolveResponse(
        @JsonProperty("id") val id: String? = null
    )

    data class TauVideoUrl(
        @JsonProperty("label") val label: String? = null,
        @JsonProperty("url") val url: String? = null
    )

    data class TauVideoData(
        @JsonProperty("urls") val urls: List<TauVideoUrl>? = null
    )

    override suspend fun resolveLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document.requireContent(name)
        val html = document.html()
        var foundAny = false

        val b64Match = Regex("""var\s+servers\s*=\s*JSON\.parse\(\s*atob\("([^"]+)"\)\s*\)\s*;?""").find(html)
        if (b64Match != null) {
            try {
                // JS string literals inside atob("...") escape '/' as '\/'; unescape before Base64 decode.
                val b64Str = b64Match.groupValues[1].replace("\\/", "/")
                val decodedJson = String(Base64.decode(b64Str, Base64.DEFAULT), Charsets.UTF_8)
                val serversArr = org.json.JSONArray(decodedJson)

                for (idx in 0 until serversArr.length()) {
                    val sObj = serversArr.optJSONObject(idx) ?: continue
                    val sLabel = sObj.optString("label").takeIf { it.isNotBlank() }
                    val sLang = sObj.optString("lang").takeIf { it.isNotBlank() }
                    val resolvePath = sObj.optString("resolveUrl").takeIf { it.isNotBlank() }
                    val sSrc = sObj.optString("src").takeIf { it.isNotBlank() }
                    val sFallbackSrc = sObj.optString("fallbackSrc").takeIf { it.isNotBlank() }

                    val langPrefix = when (sLang?.lowercase()) {
                        "dub" -> "Dublaj"
                        "sub" -> "Altyazı"
                        else -> sLabel
                    }
                    // Dzen / NP resolve -> Tau video
                    if (!resolvePath.isNullOrBlank()) {
                        val resolveUrl = fixUrl(resolvePath)
                        try {
                            val resolveJson = app.get(
                                resolveUrl,
                                headers = mapOf(
                                    "Referer" to data,
                                    "X-Requested-With" to "XMLHttpRequest"
                                )
                            ).text
                            val tauId = org.json.JSONObject(resolveJson).optString("id")
                            if (tauId.isNotBlank()) {
                                val tauJson = app.get(
                                    "https://tau-video.xyz/api/video/$tauId",
                                    headers = mapOf("Referer" to "https://tau-video.xyz/")
                                ).text
                                val urlsArr = org.json.JSONObject(tauJson).optJSONArray("urls")
                                if (urlsArr != null) {
                                    for (uIdx in 0 until urlsArr.length()) {
                                        val uObj = urlsArr.optJSONObject(uIdx) ?: continue
                                        val streamUrl = uObj.optString("url").takeIf { it.isNotBlank() } ?: continue
                                        val uLabel = uObj.optString("label").takeIf { it.isNotBlank() }
                                        val quality = uLabel?.filter { it.isDigit() }?.toIntOrNull() ?: Qualities.Unknown.value
                                        callback.invoke(
                                            newExtractorLink(
                                                source = "ÇizgiMax",
                                                name = "ÇizgiMax [${uLabel ?: "Bilinmeyen"}] (${sLabel ?: "Ana"})",
                                                url = streamUrl,
                                                type = ExtractorLinkType.VIDEO
                                            ) {
                                                this.headers = mapOf("Referer" to "https://tau-video.xyz/")
                                                this.quality = quality
                                            }
                                        )
                                        foundAny = true
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (e is java.util.concurrent.CancellationException) throw e
                            reportStage("adapter", e)
                        }
                    }

                    // Iframe / embed source (/oynat/?t=... redirects via 302 to Dzen / Sibnet / Vidmoly / etc.)
                    val iframeSrc = sSrc ?: sFallbackSrc
                    if (!iframeSrc.isNullOrBlank()) {
                        val resolvedIframe = fixUrl(iframeSrc)
                        try {
                            if (resolvedIframe.contains("/oynat/")) {
                                val oynatResp = app.get(
                                    resolvedIframe,
                                    headers = mapOf("Referer" to data, "User-Agent" to TURK_USER_AGENT),
                                    allowRedirects = false
                                )
                                val redirectLoc = resolveHttpUrl(oynatResp.headers["Location"] ?: oynatResp.headers["location"], resolvedIframe)
                                if (redirectLoc != null) {
                                    try { oynatResp.okhttpResponse.close() } catch (_: Exception) {}
                                    val loaded = loadTurkExtractor(redirectLoc, "$mainUrl/", subtitleCallback) { link ->
                                        callback(if (!langPrefix.isNullOrBlank() && !link.name.contains(langPrefix, true)) link.withPrefix(langPrefix) else link)
                                    }
                                    if (loaded) foundAny = true
                                } else {
                                    val oynatDoc = oynatResp.document.requireContent(name)
                                    oynatDoc.select("iframe").forEach { innerIframe ->
                                        val innerSrc = fixUrlNull(innerIframe.attr("src")) ?: return@forEach
                                        if (loadTurkExtractor(innerSrc, resolvedIframe, subtitleCallback, callback)) {
                                            foundAny = true
                                        }
                                    }
                                }
                            } else {
                                if (loadTurkExtractor(resolvedIframe, data, subtitleCallback, callback)) {
                                    foundAny = true
                                }
                            }
                        } catch (e: Exception) {
                            if (e is java.util.concurrent.CancellationException) throw e
                            reportStage("adapter", e)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is java.util.concurrent.CancellationException) throw e
                reportStage("adapter", e)
            }
        }

        // Direct iframes fallback
        document.select("iframe").forEach { iframe ->
            val src = fixUrlNull(iframe.attr("src")) ?: return@forEach
            if (!src.contains("ad") && !src.contains("beacon")) {
                if (loadTurkExtractor(src, data, subtitleCallback, callback)) {
                    foundAny = true
                }
            }
        }

        return foundAny
    }
}

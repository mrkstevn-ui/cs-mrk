package com.turk

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class DiziPal : AdaptiveProvider() {
    override var mainUrl = "https://dizipal1.rest"
    override var name = "DiziPal"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private val cfInterceptor = WebViewResolver(Regex(""".*dizipal.*"""))

    override val mainPage = mainPageOf(
        "$mainUrl/filmler" to "Son Eklenen Filmler",
        "$mainUrl/diziler" to "Son Eklenen Diziler",
        "$mainUrl/trend" to "Trendler & Popüler",
        "$mainUrl/animeler" to "Animeler"
    )

    override suspend fun mainPageProvider(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)

        val document = app.get(
            request.data,
            interceptor = cfInterceptor,
            headers = mapOf("Referer" to "$mainUrl/", "User-Agent" to TURK_USER_AGENT)
        ).document.requireContent(name)

        val items = document.select(
            "article.content-card, li.content-card, .card-link, a[href*='/film/'], a[href*='/dizi/'], a[href*='/anime/']"
        ).mapNotNull { card ->
            toSearchResult(card)
        }.distinctBy { it.url }

        return newHomePageResponse(request.name, items, hasNext = false)
    }

    private fun toSearchResult(card: Element): SearchResponse? {
        val linkEl = if (card.tagName() == "a") card else card.selectFirst("a")
        val href = fixUrlNull(linkEl?.attr("href")) ?: return null
        val validPath = href.contains("/film/") || href.contains("/dizi/") ||
            href.contains("/anime/") || href.contains("/movies/") || href.contains("/series/")
        if (!validPath) return null

        val ariaLabel = linkEl?.attr("aria-label")?.trim().orEmpty()
        val img = card.selectFirst("img")
        val cardTitle = card.selectFirst(".card-title, h2, h3")?.text()?.trim()
        val title = when {
            !cardTitle.isNullOrBlank() -> cardTitle
            ariaLabel.isNotBlank() -> ariaLabel.split(",").firstOrNull()?.trim()
            else -> img?.attr("alt")?.trim()?.ifBlank { null }
                ?: href.trimEnd('/').substringAfterLast("/").replace("-", " ").capitalizeWords()
        } ?: return null

        return when {
            href.contains("/anime/") -> newAnimeSearchResponse(title, href, TvType.Anime) {
                addPoster(img, mainUrl)
            }
            href.contains("/series/") || href.contains("/dizi/") -> newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                addPoster(img, mainUrl)
            }
            else -> newMovieSearchResponse(title, href, TvType.Movie) {
                addPoster(img, mainUrl)
            }
        }
    }

    private fun String.capitalizeWords(): String =
        split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    override suspend fun searchProvider(query: String): List<SearchResponse> {
        val searchUrl = "$mainUrl/search?q=${encodeQuery(query)}"
        val results = mutableListOf<SearchResponse>()

        // 1. Live JSON search API (/search?q=... with XMLHttpRequest)
        try {
            val resText = app.get(
                searchUrl,
                interceptor = cfInterceptor,
                headers = mapOf(
                    "Referer" to "$mainUrl/",
                    "User-Agent" to TURK_USER_AGENT,
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "application/json"
                )
            ).text

            if (resText.trimStart().startsWith("{")) {
                val arr = JSONObject(resText).optJSONArray("results")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val title = obj.optString("title").trim()
                        val rawUrl = obj.optString("url").ifBlank {
                            val type = obj.optString("type", "film")
                            val slug = obj.optString("slug")
                            if (slug.isNotBlank()) "$mainUrl/$type/$slug" else ""
                        }
                        val itemUrl = fixUrlNull(rawUrl) ?: continue
                        if (title.isBlank() || !isSearchMatch(title, itemUrl, query)) continue
                        val poster = obj.optString("poster").takeIf { it.isNotBlank() }
                        val year = obj.optInt("year").takeIf { it > 0 }
                        val typeStr = obj.optString("type").lowercase()

                        val response = when {
                            typeStr == "anime" || itemUrl.contains("/anime/") ->
                                newAnimeSearchResponse(title, itemUrl, TvType.Anime) {
                                    addPoster(poster, mainUrl)
                                    this.year = year
                                }
                            typeStr == "dizi" || typeStr == "series" || itemUrl.contains("/dizi/") || itemUrl.contains("/series/") ->
                                newTvSeriesSearchResponse(title, itemUrl, TvType.TvSeries) {
                                    addPoster(poster, mainUrl)
                                    this.year = year
                                }
                            else ->
                                newMovieSearchResponse(title, itemUrl, TvType.Movie) {
                                    addPoster(poster, mainUrl)
                                    this.year = year
                                }
                        }
                        results.add(response)
                    }
                    if (results.isNotEmpty()) return results.distinctBy { it.url }
                }
            }
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
        }

        // 2. HTML fallback
        try {
            val document = app.get(
                searchUrl,
                interceptor = cfInterceptor,
                headers = mapOf("Referer" to "$mainUrl/", "User-Agent" to TURK_USER_AGENT)
            ).document.requireContent(name).cleanNoise()
            val container = document.selectFirst(".search-results, .site-main, #main, #content, .content-area, .items, main") ?: document
            container.select("article.content-card, li.content-card, .card-link, a[href*='/film/'], a[href*='/dizi/'], a[href*='/anime/']").forEach { card ->
                toSearchResult(card)?.let { results.add(it) }
            }
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
        }

        return results.filter { it.isMatch(query) }.distinctBy { it.url }
    }

    override suspend fun loadProvider(url: String): LoadResponse {
        val document = app.get(
            url,
            interceptor = cfInterceptor,
            headers = mapOf("Referer" to "$mainUrl/", "User-Agent" to TURK_USER_AGENT)
        ).document.requireContent(name)
        val fullHtml = document.html()

        val rawTitle = document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("title")?.text().orEmpty()
        val title = rawTitle
            .replace("Dizipal", "", ignoreCase = true)
            .replace("1080P Türkçe Dublaj & Altyazılı izle", "", ignoreCase = true)
            .replace("Türkçe Altyazılı & Dublaj İzle", "", ignoreCase = true)
            .replace("izle", "", ignoreCase = true)
            .replace("&amp;", "&")
            .trim(' ', '-', '|')
            .ifBlank { "DiziPal" }

        val poster = document.selectFirst("meta[property='og:image']")?.attr("content")
            ?: cleanPosterUrl(document.selectFirst(".poster img, img"), mainUrl)

        val description = document.selectFirst("meta[name='description'], meta[property='og:description']")?.attr("content")?.trim()

        val isSeries = url.contains("/series/") || url.contains("/dizi/") || url.contains("/anime/")
        if (isSeries) {
            val cleanSeriesUrl = url.substringBefore("?").trimEnd('/')
            val episodes = mutableListOf<Episode>()

            // 1. Parse complete multi-season window.episodesData JSON
            val episodesDataMatch = Regex("""window\.episodesData\s*=\s*(\{.*?\});""", setOf(RegexOption.DOT_MATCHES_ALL))
                .find(fullHtml)?.groupValues?.get(1)
            if (!episodesDataMatch.isNullOrBlank()) {
                try {
                    val seasonsObj = JSONObject(episodesDataMatch)
                    val seasonKeys = seasonsObj.keys().asSequence().toList()
                        .sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
                    for (sKey in seasonKeys) {
                        val sNum = sKey.toIntOrNull() ?: 1
                        val epsNode = seasonsObj.opt(sKey)
                        when (epsNode) {
                            is JSONObject -> {
                                val epKeys = epsNode.keys().asSequence().toList()
                                    .sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
                                for (epKey in epKeys) {
                                    val epNum = epKey.toIntOrNull() ?: 1
                                    val epObj = epsNode.optJSONObject(epKey) ?: continue
                                    val epTitle = epObj.optString("title").takeIf { it.isNotBlank() && it != "null" }
                                        ?: "$sNum. Sezon $epNum. Bölüm"
                                    val epPoster = epObj.optString("still_url").takeIf { it.startsWith("http") }
                                    val epSummary = epObj.optString("summary").takeIf { it.isNotBlank() && it != "null" }
                                    val epUrl = "$cleanSeriesUrl/$sNum-sezon/$epNum-bolum"
                                    episodes.add(newEpisode(epUrl) {
                                        this.name = epTitle
                                        this.season = sNum
                                        this.episode = epNum
                                        this.posterUrl = epPoster
                                        this.description = epSummary
                                    })
                                }
                            }
                            is org.json.JSONArray -> {
                                for (idx in 0 until epsNode.length()) {
                                    val epObj = epsNode.optJSONObject(idx) ?: continue
                                    val epNum = idx + 1
                                    val epTitle = epObj.optString("title").takeIf { it.isNotBlank() && it != "null" }
                                        ?: "$sNum. Sezon $epNum. Bölüm"
                                    val epPoster = epObj.optString("still_url").takeIf { it.startsWith("http") }
                                    val epSummary = epObj.optString("summary").takeIf { it.isNotBlank() && it != "null" }
                                    val epUrl = "$cleanSeriesUrl/$sNum-sezon/$epNum-bolum"
                                    episodes.add(newEpisode(epUrl) {
                                        this.name = epTitle
                                        this.season = sNum
                                        this.episode = epNum
                                        this.posterUrl = epPoster
                                        this.description = epSummary
                                    })
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is java.util.concurrent.CancellationException) throw e
                    reportStage("adapter", e)
                }
            }

            // 2. HTML episode cards fallback (/s-sezon/e-bolum or /bolum/slug)
            if (episodes.isEmpty()) {
                document.select("a.episode-card-link, a[href*='-sezon/'][href*='-bolum']").forEach { a ->
                    val epUrl = fixUrlNull(a.attr("href")) ?: return@forEach
                    val sNum = a.attr("data-season").toIntOrNull()
                        ?: Regex("""/(\d+)-sezon/""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                    val epNum = a.attr("data-episode").toIntOrNull()
                        ?: Regex("""/(\d+)-bolum""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull()
                    val epTitle = a.attr("data-title").takeIf { it.isNotBlank() }
                        ?: a.selectFirst(".episode-title")?.text()?.trim()?.takeIf { it.isNotBlank() }
                        ?: if (epNum != null) "$sNum. Sezon $epNum. Bölüm" else "Bölüm"
                    val epThumb = cleanPosterUrl(a.selectFirst("img"), mainUrl)
                    episodes.add(newEpisode(epUrl) {
                        this.name = epTitle
                        this.season = sNum
                        this.episode = epNum
                        this.posterUrl = epThumb
                    })
                }
            }

            if (episodes.isEmpty()) {
                val seriesSlug = cleanSeriesUrl.substringAfterLast('/')
                val scopedContainer = document.clone().cleanNoise()
                val allMatches = Regex("""/bolum/([a-zA-Z0-9_-]+)""").findAll(scopedContainer.html())
                    .map { it.groupValues[1] }.distinct().toList()
                val filteredSlugs = allMatches.filter { it.startsWith(seriesSlug, ignoreCase = true) }.ifEmpty { allMatches }
                filteredSlugs.forEach { epSlug ->
                    val epUrl = "$mainUrl/bolum/$epSlug"
                    val seasonEpisodeMatch = Regex("""-(\d+)-sezon-(\d+)-bolum""").find(epSlug)
                        ?: Regex("""-(\d+)x(\d+)""").find(epSlug)
                    val sNum = seasonEpisodeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 1
                    val epNum = seasonEpisodeMatch?.groupValues?.get(2)?.toIntOrNull()
                    episodes.add(newEpisode(epUrl) {
                        this.name = if (epNum != null) "$sNum. Sezon $epNum. Bölüm" else epSlug.replace("-", " ")
                        this.season = sNum
                        this.episode = epNum
                    })
                }
            }

            val sortedEpisodes = episodes.distinctBy { it.data }
                .sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: Int.MAX_VALUE }))
            val tvType = if (url.contains("/anime/")) TvType.Anime else TvType.TvSeries

            return newTvSeriesLoadResponse(title, url, tvType, sortedEpisodes) {
                addPoster(poster, mainUrl)
                this.plot = description
            }.withMetadata(document)
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            addPoster(poster, mainUrl)
            this.plot = description
        }.withMetadata(document)
    }

    private suspend fun resolvePlayerEmbed(
        embedUrl: String,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var resolvedUrl = resolveHttpUrl(embedUrl, pageUrl) ?: return false
        if (resolvedUrl.contains("/embed/?token=")) {
            val tokenResp = app.get(
                resolvedUrl,
                interceptor = cfInterceptor,
                headers = mapOf("Referer" to pageUrl, "User-Agent" to TURK_USER_AGENT)
            )
            val innerIframe = tokenResp.document.selectFirst("iframe[src]")?.attr("src")
            resolvedUrl = resolveHttpUrl(innerIframe, tokenResp.url) ?: tokenResp.url
        }

        val playerResp = app.get(
            resolvedUrl,
            headers = mapOf("Referer" to "$mainUrl/", "User-Agent" to TURK_USER_AGENT)
        )
        val playerHtml = playerResp.text
        val playerDoc = Jsoup.parse(playerHtml, playerResp.url)

        // 1. Montana Player (<div id="player" data-src="/p/.../master.m3u8">)
        val dataSrc = playerDoc.selectFirst("#player[data-src], [data-src*='.m3u8']")?.attr("data-src")
        val m3u8Url = resolveHttpUrl(dataSrc, playerResp.url)
        if (m3u8Url != null) {
            val origin = httpOrigin(playerResp.url) ?: "https://vod.mntplayer.com:8443"
            callback(
                newExtractorLink(
                    source = name,
                    name = name,
                    url = m3u8Url,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = playerResp.url
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf(
                        "Referer" to playerResp.url,
                        "Origin" to origin,
                        "User-Agent" to TURK_USER_AGENT
                    )
                }
            )
            playerDoc.select("track[src][kind=subtitles], track[src][kind=captions]").forEach { track ->
                val subUrl = resolveHttpUrl(track.attr("src"), playerResp.url) ?: return@forEach
                val label = track.attr("label").ifBlank { track.attr("srclang").ifBlank { "Altyazı" } }
                subtitleCallback(newSubtitleFile(label, subUrl))
            }
            return true
        }

        // 2. Legacy openPlayer('TOKEN') -> /source2.php?v=...
        val playlistToken = Regex("""openPlayer\(['"]([^'"]+)['"]""").find(playerHtml)?.groupValues?.get(1)
        if (!playlistToken.isNullOrBlank()) {
            val encodedPlaylist = URLEncoder.encode(playlistToken, "UTF-8")
            val iframeUri = URI(playerResp.url)
            val sourceUrl = "${iframeUri.scheme}://${iframeUri.rawAuthority}/source2.php?v=$encodedPlaylist"
            val sourceJson = app.get(
                sourceUrl,
                headers = mapOf("Referer" to playerResp.url, "X-Requested-With" to "XMLHttpRequest")
            ).text
            val mFile = Regex(""""file"\s*:\s*"([^"]+)"""").find(sourceJson)?.groupValues?.get(1)?.replace("\\/", "/")
            if (!mFile.isNullOrBlank()) {
                val masterUrl = mFile.replace("m.php", "master.m3u8")
                val origin = httpOrigin(playerResp.url) ?: "https://${iframeUri.host}"
                callback(
                    newExtractorLink(
                        source = name,
                        name = name,
                        url = masterUrl,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = playerResp.url
                        this.quality = Qualities.Unknown.value
                        this.headers = mapOf("Referer" to playerResp.url, "Origin" to origin)
                    }
                )
                return true
            }
        }

        // 3. Generic Cloudstream extractor fallback (skip dead fakeplayer placeholders)
        if (resolvedUrl.contains("/fakeplayer.php", ignoreCase = true)) return false
        return loadTurkExtractor(resolvedUrl, pageUrl, subtitleCallback, callback)
    }

    override suspend fun resolveLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val resp = app.get(
            data,
            interceptor = cfInterceptor,
            headers = mapOf("Referer" to "$mainUrl/", "User-Agent" to TURK_USER_AGENT)
        )
        val html = resp.text
        val doc = resp.document.requireContent(name)
        var foundAny = false

        // 1. Modern iframe / Montana player extraction
        val candidateUrls = mutableListOf<String>()
        doc.select("iframe#montana-frame, .player-container iframe, .video-player-section iframe, iframe").forEach { iframe ->
            if (iframe.id() == "trailer-iframe" || iframe.hasClass("trailer-iframe")) return@forEach
            val raw = iframe.attr("src").ifBlank { iframe.attr("data-base").ifBlank { iframe.attr("data-src") } }
            val resolved = resolveHttpUrl(raw, resp.url) ?: return@forEach
            if (!resolved.contains("youtube.com", true) && !resolved.contains("youtu.be", true)) {
                candidateUrls.add(resolved)
            }
        }

        for (embedUrl in candidateUrls.distinct()) {
            try {
                if (resolvePlayerEmbed(embedUrl, resp.url, subtitleCallback, callback)) {
                    foundAny = true
                }
            } catch (e: Exception) {
                if (e is java.util.concurrent.CancellationException) throw e
                reportStage("adapter", e)
            }
        }
        if (foundAny) return true

        // 2. Legacy AES/PBKDF2 ciphertext fallback
        val ciphertext = Regex("""ciphertext[^a-zA-Z0-9]+([a-zA-Z0-9+/=]+)""").find(html)?.groupValues?.get(1) ?: return false
        val ivHex = Regex("""iv[^a-zA-Z0-9]+([a-f0-9]{32})""").find(html)?.groupValues?.get(1) ?: return false
        val saltHex = Regex("""salt[^a-zA-Z0-9]+([a-f0-9]{256,})""").find(html)?.groupValues?.get(1) ?: return false
        val k = Regex("""k[^a-zA-Z0-9]+([a-zA-Z0-9]{50,})""").find(html)?.groupValues?.get(1) ?: return false

        val decryptedRaw = try {
            decryptDizipal(ciphertext, ivHex, saltHex, k)
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
            return false
        }

        val iframeUrl = if (decryptedRaw.startsWith("//")) "https:$decryptedRaw" else decryptedRaw
        if (!iframeUrl.startsWith("http")) return false
        return resolvePlayerEmbed(iframeUrl, resp.url, subtitleCallback, callback)
    }

    private fun decryptDizipal(ciphertext: String, ivHex: String, saltHex: String, k: String): String {
        val salt = hexToByteArray(saltHex)
        val iv = hexToByteArray(ivHex)

        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
        val spec = PBEKeySpec(k.toCharArray(), salt, 999, 256)
        val tmp = factory.generateSecret(spec)
        val secretKey = SecretKeySpec(tmp.encoded, "AES")

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, IvParameterSpec(iv))

        val decodedCipher = Base64.decode(ciphertext.replace("\\/", "/"), Base64.DEFAULT)
        val decryptedBytes = cipher.doFinal(decodedCipher)
        return String(decryptedBytes, StandardCharsets.UTF_8).trim()
    }

    private fun hexToByteArray(hex: String): ByteArray {
        val cleanHex = if (hex.length % 2 != 0) "0$hex" else hex
        val bytes = ByteArray(cleanHex.length / 2)
        for (i in bytes.indices) {
            val index = i * 2
            bytes[i] = cleanHex.substring(index, index + 2).toInt(16).toByte()
        }
        return bytes
    }
}

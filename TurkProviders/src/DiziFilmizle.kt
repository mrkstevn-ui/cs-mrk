package com.turk

import android.util.Base64
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.regex.Pattern
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DiziFilmizle : AdaptiveProvider() {
    override var mainUrl = "https://dizifilmizle.to"
    override var name = "DiziFilmizle"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "$mainUrl/yabanci-dizi-izle" to "Yabancı Diziler",
        "$mainUrl/turkce-altyazili-filmler" to "Filmler"
    )

    override suspend fun mainPageProvider(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val document = app.get(
            request.data,
            headers = mapOf(
                "User-Agent" to TURK_USER_AGENT,
                "Referer" to "$mainUrl/"
            )
        ).document.requireContent(name)
        val items = mutableListOf<SearchResponse>()

        document.select("a[href*='/film/'], a[href*='/dizi/']").forEach { a ->
            val href = fixUrlNull(a.attr("href")) ?: return@forEach
            val img = a.selectFirst("img")
            val title = img?.attr("alt")?.ifBlank { null }
                ?: a.selectFirst("h2, h3, .title")?.text()?.ifBlank { null }
                ?: return@forEach
            val isSeries = href.contains("/dizi/")

            val res = if (isSeries) {
                newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    addPoster(img, mainUrl)
                }
            } else {
                newMovieSearchResponse(title, href, TvType.Movie) {
                    addPoster(img, mainUrl)
                }
            }
            items.add(res)
        }

        return newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = false)
    }

    data class SearchItem(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("original_title") val originalTitle: String? = null,
        @JsonProperty("slug") val slug: String? = null,
        @JsonProperty("poster_url") val posterUrl: String? = null,
        @JsonProperty("year") val year: Int? = null,
        @JsonProperty("type") val type: String? = null,
        @JsonProperty("content_type") val contentType: String? = null
    )

    data class SearchApiResponse(
        @JsonProperty("success") val success: Boolean? = null,
        @JsonProperty("results") val results: List<SearchItem>? = null
    )

    override suspend fun searchProvider(query: String): List<SearchResponse> {
        val searchUrl = "$mainUrl/api/search?q=${encodeQuery(query)}"
        return try {
            val json = app.get(
                searchUrl,
                headers = mapOf(
                    "User-Agent" to TURK_USER_AGENT,
                    "Referer" to "$mainUrl/"
                )
            ).text
            val data = AppUtils.parseJson<SearchApiResponse>(json)
            data.results?.mapNotNull { r ->
                val slug = r.slug ?: return@mapNotNull null
                val kind = (r.contentType ?: r.type).orEmpty().lowercase()
                if (kind in setOf("person", "actor", "cast", "oyuncu", "director")) return@mapNotNull null
                val isSeries = kind == "series" || kind == "dizi" || kind == "tv"
                val href = if (isSeries) "$mainUrl/dizi/$slug" else "$mainUrl/film/$slug"
                val title = r.title ?: r.originalTitle ?: "Film"
                if (!isSearchMatch(title, href, query) && !matchesQuery(r.originalTitle, query)) return@mapNotNull null
                val poster = r.posterUrl

                if (isSeries) {
                    newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                        addPoster(poster, mainUrl)
                    }
                } else {
                    newMovieSearchResponse(title, href, TvType.Movie) {
                        addPoster(poster, mainUrl)
                    }
                }
            } ?: emptyList()
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
            emptyList()
        }
    }

    override suspend fun loadProvider(url: String): LoadResponse {
        val document = app.get(
            url,
            headers = mapOf(
                "User-Agent" to TURK_USER_AGENT,
                "Referer" to "$mainUrl/"
            )
        ).document.requireContent(name)
        val isSeries = url.contains("/dizi/")

        val title = document.selectFirst("h1, meta[property='og:title']")?.let {
            if (it.tagName() == "meta") it.attr("content") else it.text()
        }?.replace("izle", "", ignoreCase = true)?.trim() ?: "Bilinmeyen Yapım"

        val poster = document.selectFirst("meta[property='og:image']")?.attr("content")
            ?: cleanPosterUrl(document.selectFirst("picture img, .poster img, img"), mainUrl)

        val description = document.selectFirst("meta[property='og:description']")?.attr("content")
            ?: document.selectFirst(".story, .summary, p.description")?.text()?.trim()

        val year = document.selectFirst(".year, [class*='year']")?.text()?.filter { it.isDigit() }?.toIntOrNull()

        if (isSeries) {
            val episodes = mutableListOf<Episode>()
            document.select("a[href*='/sezon-'], a[href*='/bolum-']").forEach { ep ->
                val epHref = fixUrlNull(ep.attr("href")) ?: return@forEach
                val epText = ep.text().trim()
                val seasonNum = Regex("(\\d+)\\s*\\.?\\s*Sezon", RegexOption.IGNORE_CASE).find(epText)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("sezon-(\\d+)", RegexOption.IGNORE_CASE).find(epHref)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val epNum = Regex("(\\d+)\\s*\\.?\\s*Bölüm", RegexOption.IGNORE_CASE).find(epText)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("bolum-(\\d+)", RegexOption.IGNORE_CASE).find(epHref)?.groupValues?.get(1)?.toIntOrNull()

                episodes.add(newEpisode(epHref) {
                    this.name = if (epText.isNotBlank()) epText else "Bölüm $epNum"
                    this.season = seasonNum
                    this.episode = epNum
                })
            }
            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes.distinctBy { it.data }) {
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

    override suspend fun resolveLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(
            data,
            headers = mapOf(
                "User-Agent" to TURK_USER_AGENT,
                "Referer" to "$mainUrl/"
            )
        ).document.requireContent(name)
        val html = document.html()
        var foundAny = false

        // Extract Vidmixi embed links
        val vidmixiUrls = Regex("https://vidmixi\\.com/embed/[a-zA-Z0-9]+").findAll(html).map { it.value }.toSet()
        for (embedUrl in vidmixiUrls) {
            if (resolveVidmixi(embedUrl, "DiziFilmizle", subtitleCallback, callback)) {
                foundAny = true
            }
        }

        // Other iframes fallback
        document.select("iframe").forEach { iframe ->
            val src = fixUrlNull(iframe.attr("src")) ?: return@forEach
            if (!src.contains("vidmixi.com")) {
                if (loadTurkExtractor(src, data, subtitleCallback, callback)) {
                    foundAny = true
                }
            }
        }

        return foundAny
    }

    private suspend fun resolveVidmixi(
        embedUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var emitted = false
        try {
            val html = app.get(embedUrl, referer = "$mainUrl/").text

            val bePlayerPattern = Pattern.compile("""bePlayer\s*\(\s*['"]([^'"]+)['"]\s*,\s*['"](\{.+?\})['"]\s*\)""", Pattern.DOTALL)
            val matcher = bePlayerPattern.matcher(html)
            if (!matcher.find()) return false

            val hash = matcher.group(1) ?: return false
            val jsonStr = matcher.group(2) ?: return false
            val jsonObj = JSONObject(jsonStr)

            val ct = Base64.decode(jsonObj.getString("ct"), Base64.DEFAULT)
            val iv = hexStringToByteArray(jsonObj.getString("iv"))
            val salt = hexStringToByteArray(jsonObj.getString("s"))

            val key = evpBytesToKey(hash.toByteArray(Charsets.UTF_8), salt, 32)

            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val decryptedBytes = cipher.doFinal(ct)
            val decryptedJson = JSONObject(String(decryptedBytes, Charsets.UTF_8))

            val videoLocation = decryptedJson.optString("video_location")
                .ifBlank { decryptedJson.optString("videoLocation") }
            if (videoLocation.isNotEmpty()) {
                val streamHeaders = mapOf(
                    "Referer" to "https://vidmixi.com/",
                    "Origin" to "https://vidmixi.com",
                    "User-Agent" to TURK_USER_AGENT
                )

                val hlsUrl = if (videoLocation.contains("?")) "$videoLocation&ext=.m3u8" else "$videoLocation?ext=.m3u8"

                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "$name ($label)",
                        url = hlsUrl,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = "https://vidmixi.com/"
                        this.quality = Qualities.Unknown.value
                        this.headers = streamHeaders
                    }
                )
                emitted = true
            }

            val subArray = decryptedJson.optJSONArray("strSubtitles")
            if (subArray != null) {
                for (i in 0 until subArray.length()) {
                    val subObj = subArray.getJSONObject(i)
                    val subFile = subObj.optString("file")
                    val subLabel = subObj.optString("label").ifEmpty { "Altyazı" }
                    if (subFile.isNotEmpty()) {
                        val fullSubUrl = if (subFile.startsWith("http")) subFile else "https://vidmixi.com$subFile"
                        subtitleCallback.invoke(newSubtitleFile(subLabel, fullSubUrl))
                    }
                }
            }
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
        }
        return emitted
    }

    private fun evpBytesToKey(password: ByteArray, salt: ByteArray?, keyLen: Int): ByteArray {
        val md = MessageDigest.getInstance("MD5")
        var currentHash = ByteArray(0)
        val result = ByteArrayOutputStream()
        while (result.size() < keyLen) {
            md.reset()
            md.update(currentHash)
            md.update(password)
            if (salt != null) md.update(salt)
            currentHash = md.digest()
            result.write(currentHash)
        }
        return result.toByteArray().copyOfRange(0, keyLen)
    }

    private fun hexStringToByteArray(s: String): ByteArray {
        val len = s.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(s[i], 16) shl 4) + Character.digit(s[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }
}

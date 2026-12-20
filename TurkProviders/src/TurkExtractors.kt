package com.turk

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray

open class DzenExtractor(
    override var name: String = "Dzen",
    override var mainUrl: String = "https://dzen.ru"
) : ExtractorApi() {
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val headers = mapOf(
            "User-Agent" to TURK_USER_AGENT,
            "Referer" to (referer ?: "$mainUrl/")
        )
        val raw = app.get(url, headers = headers).text
        val unescaped = raw
            .replace("\\u0026", "&")
            .replace("\\/", "/")
            .replace("&amp;", "&")

        val seen = LinkedHashSet<String>()
        Regex("""https?://vd\d+\.okcdn\.ru/video\.m3u8\?[^"'\s\\<>]+""").findAll(unescaped).forEach { m ->
            seen.add(m.value)
        }
        Regex("""https?://[^"'\s\\<>]+\.m3u8(?:\?[^"'\s\\<>]+)?""").findAll(unescaped).forEach { m ->
            if ("okcdn.ru" in m.value || "dzen" in m.value) seen.add(m.value)
        }

        for (streamUrl in seen) {
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = name,
                    url = streamUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = "$mainUrl/"
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf(
                        "User-Agent" to TURK_USER_AGENT,
                        "Referer" to "$mainUrl/",
                        "Origin" to mainUrl
                    )
                }
            )
        }
    }
}

open class OkRuFixedExtractor(
    override var name: String = "Odnoklassniki",
    override var mainUrl: String = "https://ok.ru"
) : ExtractorApi() {
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val embedUrl = url
            .replace("odnoklassniki.ru", "ok.ru")
            .replace("/video/", "/videoembed/")
        val reqHeaders = mapOf(
            "Accept" to "*/*",
            "Origin" to "https://ok.ru",
            "Referer" to (referer ?: "https://ok.ru/"),
            "User-Agent" to TURK_USER_AGENT
        )
        val raw = app.get(embedUrl, headers = reqHeaders).text
        val cleaned = raw
            .replace("\\&quot;", "\"")
            .replace("&quot;", "\"")
            .replace("\\\\", "\\")
            .replace("\\/", "/")
            .replace(Regex("""\\u([0-9A-Fa-f]{4})""")) { m ->
                m.groupValues[1].toInt(16).toChar().toString()
            }
            .replace("&amp;", "&")

        // 1. HLS manifest (ondemandHls / hlsManifestUrl / hlsMasterPlaylistUrl)
        for (hlsKey in listOf("ondemandHls", "hlsManifestUrl", "hlsMasterPlaylistUrl")) {
            val hlsUrl = Regex(""""$hlsKey"\s*:\s*"(https?://[^"]+)"""").find(cleaned)?.groupValues?.get(1)
            if (!hlsUrl.isNullOrBlank()) {
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "$name HLS",
                        url = hlsUrl,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = "https://ok.ru/"
                        this.quality = Qualities.Unknown.value
                        this.headers = mapOf(
                            "User-Agent" to TURK_USER_AGENT,
                            "Referer" to "https://ok.ru/",
                            "Origin" to "https://ok.ru"
                        )
                    }
                )
            }
        }

        // 2. Direct MP4 progressive qualities ("videos":[...])
        val videosJson = Regex(""""videos"\s*:\s*(\[\s*\{[^]]*\])""").find(cleaned)?.groupValues?.get(1)
        if (!videosJson.isNullOrBlank()) {
            val arr = JSONArray(videosJson)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val rawVideoUrl = item.optString("url")
                if (rawVideoUrl.isBlank()) continue
                val videoUrl = if (rawVideoUrl.startsWith("//")) "https:$rawVideoUrl" else rawVideoUrl
                val qLabel = when (item.optString("name").uppercase()) {
                    "MOBILE" -> "144p"
                    "LOWEST" -> "240p"
                    "LOW" -> "360p"
                    "SD" -> "480p"
                    "HD" -> "720p"
                    "FULL" -> "1080p"
                    "QUAD" -> "1440p"
                    "ULTRA" -> "2160p"
                    else -> item.optString("name")
                }
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "$name $qLabel".trim(),
                        url = videoUrl,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.referer = "https://ok.ru/"
                        this.quality = getQualityFromName(qLabel)
                        this.headers = mapOf(
                            "User-Agent" to TURK_USER_AGENT,
                            "Referer" to "https://ok.ru/",
                            "Origin" to "https://ok.ru"
                        )
                    }
                )
            }
        }
    }
}

class OdnoklassnikiFixedExtractor : OkRuFixedExtractor(name = "Odnoklassniki", mainUrl = "https://odnoklassniki.ru")

/**
 * Routes embeds through fixed custom extractors first (Ok.ru, Dzen, Byse) so broken or missing
 * upstream extractors do not drop streams, then falls back to Cloudstream's loadExtractor.
 */
suspend fun loadTurkExtractor(
    url: String,
    referer: String? = null,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit
): Boolean {
    val cleanUrl = when {
        url.startsWith("//") -> "https:$url"
        else -> url.trim()
    }
    if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) return false

    var emitted = false
    val trackingCallback: (ExtractorLink) -> Unit = { link ->
        emitted = true
        callback(link)
    }

    val host = try { java.net.URI(cleanUrl).host?.lowercase().orEmpty() } catch (_: Exception) { "" }
    try {
        when {
            host == "dzen.ru" || host.endsWith(".dzen.ru") -> {
                DzenExtractor().getUrl(cleanUrl, referer, subtitleCallback, trackingCallback)
            }
            host == "ok.ru" || host.endsWith(".ok.ru") || host == "odnoklassniki.ru" || host.endsWith(".odnoklassniki.ru") -> {
                OkRuFixedExtractor().getUrl(cleanUrl, referer, subtitleCallback, trackingCallback)
            }
            "byse" in host && "/e/" in cleanUrl -> {
                ByseExtractor().getUrl(cleanUrl, referer, subtitleCallback, trackingCallback)
            }
        }
    } catch (e: Exception) {
        if (e is java.util.concurrent.CancellationException) throw e
    }
    if (emitted) return true

    return try {
        loadExtractor(cleanUrl, referer, subtitleCallback, trackingCallback)
        emitted
    } catch (e: Exception) {
        if (e is java.util.concurrent.CancellationException) throw e
        emitted
    }
}

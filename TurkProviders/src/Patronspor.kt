package com.turk

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*

class Patronspor : LiveProvider() {
    override var mainUrl = "https://patronizle60.cfd"
    override var name = "Patronspor"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Live)

    override var apiUrl = "https://patronsports2.cfd"

    override val mainPage = mainPageOf(
        "$mainUrl/matches" to "Günün Canlı Maçları",
        "$mainUrl/channels" to "Canlı TV & Spor Kanalları",
        "$mainUrl/sports" to "Özel Spor Kanalları",
        "$mainUrl/national" to "Ulusal Kanallar"
    )

    private fun withTitleParam(baseUrl: String, title: String): String {
        val sep = if ('?' in baseUrl) '&' else '?'
        return "$baseUrl${sep}name=${encodeQuery(title)}"
    }

    private suspend fun fetchChannels(): List<SearchResponse> {
        val list = mutableListOf<SearchResponse>()
        try {
            val jsonArray = liveArray(channelsApi)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val chName = obj.optString("Mac").trim()
                if (chName.isBlank()) continue
                val logo = resolveHttpUrl(obj.optString("Logo"), "$apiUrl/")
                val rawUrl = obj.optString("URL")
                val baseTarget = resolveHttpUrl(rawUrl, "$mainUrl/") ?: continue
                val targetUrl = withTitleParam(baseTarget, chName)

                list.add(
                    newLiveSearchResponse(chName, targetUrl, TvType.Live) {
                        addPoster(logo, mainUrl)
                    }
                )
            }
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
        }
        return list
    }

    private suspend fun fetchMatches(): List<SearchResponse> {
        val list = mutableListOf<SearchResponse>()
        try {
            val jsonArray = liveArray(matchesApi)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val home = obj.optString("HomeTeam")
                val away = obj.optString("AwayTeam")
                val time = obj.optString("Time")
                val league = obj.optString("league")
                val rawUrl = obj.optString("URL")
                val logo = resolveHttpUrl(obj.optString("HomeLogo"), "$apiUrl/")

                val title = if (away.isNotBlank()) "$time | $home - $away ($league)" else "$time | $home ($league)"
                val baseTarget = resolveHttpUrl(rawUrl, "$mainUrl/") ?: continue
                val targetUrl = withTitleParam(baseTarget, title)

                list.add(
                    newLiveSearchResponse(title, targetUrl, TvType.Live) {
                        addPoster(logo, mainUrl)
                    }
                )
            }
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
        }
        return list
    }

    override suspend fun mainPageProvider(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val nationalKeywords = listOf("trt 1", "atv", "tv 8", "a spor", "trt spor", "ht spor", "sıfır tv", "sifir tv", "bi kanal")
        val items = when (request.data) {
            "$mainUrl/matches" -> fetchMatches()
            "$mainUrl/sports" -> fetchChannels().filter { item ->
                val n = normalizeForSearch(item.name)
                nationalKeywords.none { kw -> n.contains(normalizeForSearch(kw)) }
            }
            "$mainUrl/national" -> fetchChannels().filter { item ->
                val n = normalizeForSearch(item.name)
                nationalKeywords.any { kw -> n.contains(normalizeForSearch(kw)) }
            }
            else -> fetchChannels()
        }

        return newHomePageResponse(request.name, items, hasNext = false)
    }

    override suspend fun searchProvider(query: String): List<SearchResponse> {
        val all = mutableListOf<SearchResponse>()
        all.addAll(fetchMatches())
        all.addAll(fetchChannels())
        return all.filter { matchesQuery(it.name, query) }.distinctBy { it.url }
    }

    override suspend fun loadProvider(url: String): LoadResponse {
        val title = queryValue(url, "name")?.takeIf { it.isNotBlank() }
            ?: queryValue(url, "id")?.takeIf { it.isNotBlank() }
            ?: "Canlı Yayın"
        return newLiveStreamLoadResponse(title, url, url)
    }
}

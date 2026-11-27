package com.turk

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*

class InatTV : LiveProvider() {
    override var mainUrl = "https://patronizle60.cfd"
    override var name = "İnatTV"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Live)

    override var apiUrl = "https://patronsports2.cfd"

    data class ChannelDef(
        val id: String,
        val name: String,
        val category: String,
        val logo: String? = null
    )

    private val channelList = listOf(
        // Yurtdışı & Spor
        ChannelDef("patron", "BeIN Sports 1 HD", "Spor", "$apiUrl/img/beinsports1.png"),
        ChannelDef("b2", "BeIN Sports 2 HD", "Spor", "$apiUrl/img/beinsports2.png"),
        ChannelDef("b3", "BeIN Sports 3 HD", "Spor", "$apiUrl/img/beinsports3.png"),
        ChannelDef("b4", "BeIN Sports 4 HD", "Spor", "$apiUrl/img/beinsports4.png"),
        ChannelDef("b5", "BeIN Sports 5 HD", "Spor", "$apiUrl/img/beinsports5.png"),
        ChannelDef("bm1", "BeIN Max 1 HD", "Spor", "$apiUrl/img/beinsportsmax1.png"),
        ChannelDef("bm2", "BeIN Max 2 HD", "Spor", "$apiUrl/img/beinsportsmax2.png"),
        ChannelDef("ss", "S Sport 1 HD", "Spor", "$apiUrl/img/ssport1.png"),
        ChannelDef("ss2", "S Sport 2 HD", "Spor", "$apiUrl/img/ssport2.png"),
        ChannelDef("t0", "Tivibu Spor HD", "Spor", "$apiUrl/img/t0.png"),
        ChannelDef("t1", "Tivibu Spor 1 HD", "Spor", "$apiUrl/img/tivibu1.png"),
        ChannelDef("t2", "Tivibu Spor 2 HD", "Spor", "$apiUrl/img/tivibu2.png"),
        ChannelDef("t3", "Tivibu Spor 3 HD", "Spor", "$apiUrl/img/tivibu3.png"),
        ChannelDef("t4", "Tivibu Spor 4 HD", "Spor", "$apiUrl/img/tivibu4.png"),
        ChannelDef("smarts", "Smart Spor 1 HD", "Spor", "$apiUrl/img/smartspor.png"),
        ChannelDef("smarts2", "Smart Spor 2 HD", "Spor", "$apiUrl/img/smartspor2.png"),
        ChannelDef("ex1", "Exxen / Tabii Spor 1 HD", "Spor", "$apiUrl/img/exxen.png"),
        ChannelDef("ex2", "Tabii Spor 2 HD", "Spor", "$apiUrl/img/tabii.png"),
        ChannelDef("ex3", "Tabii Spor 3 HD", "Spor", "$apiUrl/img/tabii.png"),
        ChannelDef("ex4", "Tabii Spor 4 HD", "Spor", "$apiUrl/img/tabii.png"),
        ChannelDef("ex5", "Tabii Spor 5 HD", "Spor", "$apiUrl/img/tabii.png"),
        ChannelDef("ex6", "Tabii Spor 6 HD", "Spor", "$apiUrl/img/tabii.png"),
        ChannelDef("ex7", "Tabii Spor HD", "Spor", "$apiUrl/img/tabii.png"),
        ChannelDef("eu1", "Euro Sport 1 HD", "Yurtdışı Spor", "$apiUrl/img/eurosport1.png"),
        ChannelDef("eu2", "Euro Sport 2 HD", "Yurtdışı Spor", "$apiUrl/img/eurosport2.png"),
        ChannelDef("skyf1", "Sky Sports F1 HD", "Yurtdışı Spor", "$apiUrl/img/skysportsf1.png"),
        ChannelDef("cbc", "CBC Sport HD", "Yurtdışı Spor", "$apiUrl/img/cbc.png"),

        // Ulusal & Açık Kanallar
        ChannelDef("trt1", "TRT 1 HD", "Ulusal", "$apiUrl/img/trt1.png"),
        ChannelDef("trtspor", "TRT Spor HD", "Ulusal", "$apiUrl/img/trtspornew.png"),
        ChannelDef("trtspor2", "TRT Spor Yıldız HD", "Ulusal", "$apiUrl/img/trtspor2.png"),
        ChannelDef("as", "A Spor HD", "Ulusal", "$apiUrl/img/aspornew.png"),
        ChannelDef("htspor", "HT Spor HD", "Ulusal", "$apiUrl/img/htspor.png"),
        ChannelDef("sifirtv", "Sıfır TV HD", "Ulusal", "$apiUrl/img/sifirtv.png"),
        ChannelDef("atv", "ATV HD", "Ulusal", "$apiUrl/img/atv.png"),
        ChannelDef("tv8", "TV 8 HD", "Ulusal", "$apiUrl/img/tv8.png"),
        ChannelDef("tv85", "TV 8,5 HD", "Ulusal", "$apiUrl/img/tv85.png")
    )

    override val mainPage = mainPageOf(
        "$mainUrl/matches" to "Günün Canlı Maçları",
        "$mainUrl/all" to "7/24 Tüm Kanallar",
        "$mainUrl/foreign" to "Yurtdışı & Spor Kanalları",
        "$mainUrl/national" to "Ulusal Kanallar"
    )

    private fun withTitleParam(baseUrl: String, title: String): String {
        val sep = if ('?' in baseUrl) '&' else '?'
        return "$baseUrl${sep}name=${encodeQuery(title)}"
    }

    private fun channelToResponse(ch: ChannelDef): SearchResponse {
        val url = withTitleParam("$mainUrl/ch.html?id=${ch.id}", ch.name)
        return newLiveSearchResponse(ch.name, url, TvType.Live) {
            addPoster(ch.logo, mainUrl)
        }
    }

    override suspend fun mainPageProvider(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val items = mutableListOf<SearchResponse>()

        when (request.data) {
            "$mainUrl/matches" -> {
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

                        items.add(
                            newLiveSearchResponse(title, targetUrl, TvType.Live) {
                                addPoster(logo, mainUrl)
                            }
                        )
                    }
                } catch (e: Exception) {
                    if (e is java.util.concurrent.CancellationException) throw e
                    reportStage("adapter", e)
                }
            }
            "$mainUrl/foreign" -> {
                channelList.filter { it.category == "Yurtdışı Spor" || it.category == "Spor" }.forEach { ch ->
                    items.add(channelToResponse(ch))
                }
            }
            "$mainUrl/national" -> {
                channelList.filter { it.category == "Ulusal" }.forEach { ch ->
                    items.add(channelToResponse(ch))
                }
            }
            else -> {
                channelList.forEach { ch ->
                    items.add(channelToResponse(ch))
                }
            }
        }

        return newHomePageResponse(request.name, items, hasNext = false)
    }

    override suspend fun searchProvider(query: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()

        channelList.filter { matchesQuery("${it.name} ${it.category}", query) }.forEach { ch ->
            results.add(channelToResponse(ch))
        }

        try {
            val jsonArray = liveArray(matchesApi)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val home = obj.optString("HomeTeam")
                val away = obj.optString("AwayTeam")
                val league = obj.optString("league")

                if (matchesQuery("$home $away $league", query)) {
                    val time = obj.optString("Time")
                    val rawUrl = obj.optString("URL")
                    val logo = resolveHttpUrl(obj.optString("HomeLogo"), "$apiUrl/")
                    val title = if (away.isNotBlank()) "$time | $home - $away ($league)" else "$time | $home ($league)"
                    val baseTarget = resolveHttpUrl(rawUrl, "$mainUrl/") ?: continue
                    val targetUrl = withTitleParam(baseTarget, title)

                    results.add(
                        newLiveSearchResponse(title, targetUrl, TvType.Live) {
                            addPoster(logo, mainUrl)
                        }
                    )
                }
            }
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            reportStage("adapter", e)
        }

        return results
    }

    override suspend fun loadProvider(url: String): LoadResponse {
        val explicitTitle = queryValue(url, "name")?.takeIf { it.isNotBlank() }
        val channelId = queryValue(url, "id").orEmpty()
        val matchedChannel = channelList.firstOrNull { it.id == channelId }
        val title = explicitTitle ?: matchedChannel?.name ?: "Canlı Yayın"

        return newLiveStreamLoadResponse(title, url, url) {
            matchedChannel?.logo?.let { addPoster(it, mainUrl) }
        }
    }
}

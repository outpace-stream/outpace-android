package io.github.outpacestream.android.core

import java.net.URLEncoder

/** URLs that reach an engine's HTTP API, on this device or on another one. */
object StreamUrls {
    fun live(e: Endpoint, ref: StreamRef): String = "${e.base}/streams/${ref.network}/${ref.selector}"

    fun hls(e: Endpoint, ref: StreamRef): String = live(e, ref) + ".m3u8"

    fun health(e: Endpoint): String = "${e.base}/healthz"

    fun streams(e: Endpoint): String = "${e.base}/streams"

    /** One stream's `/status`; `id` is the engine's selector as `/streams` lists it. */
    fun status(e: Endpoint, network: String, id: String): String = "${streams(e)}/${segment(network)}/${segment(id)}/status"

    /** The places the engine can search (from v1.9.0). */
    fun searchSources(e: Endpoint): String = "${e.base}/search/sources"

    /** One merged page from [sources] (from v1.9.0); [cursor] continues an earlier page. */
    fun searchStreams(e: Endpoint, query: String, sources: List<String>, limit: Int, cursor: String?): String =
        "${e.base}/search/streams?query=${segment(query)}&sources=${segment(sources.joinToString(","))}&limit=$limit" +
            if (cursor == null) "" else "&cursor=${segment(cursor)}"

    /** The older, AceStream-only `GET /search`. */
    fun search(e: Endpoint, query: String, page: Int, pageSize: Int): String =
        "${e.base}/search?query=${segment(query)}&page=$page&page_size=$pageSize"

    /** The compat `get_version` call; only engines with the AceStream compat API answer it. */
    fun version(e: Endpoint): String = "${e.base}/server/api?method=get_version"

    /** DLNA renderers the engine found; [refresh] makes it search again instead of using its 60 s cache. */
    fun castTargets(e: Endpoint, refresh: Boolean = false): String = "${e.base}/cast/targets" + if (refresh) "?refresh=1" else ""

    fun castPlay(e: Endpoint, target: String): String = castTarget(e, target) + "/play"

    fun castStop(e: Endpoint, target: String): String = castTarget(e, target) + "/stop"

    fun castStatus(e: Endpoint, target: String): String = castTarget(e, target) + "/status"

    private fun castTarget(e: Endpoint, target: String): String = "${e.base}/cast/targets/${segment(target)}"

    private fun segment(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

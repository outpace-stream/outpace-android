package io.github.outpacestream.android.core

import org.json.JSONArray
import org.json.JSONObject

/** One playable search hit. Metadata is discovery data only, not proof that it plays. */
data class SearchItem(
    val ref: StreamRef,
    val name: String,
    val categories: List<String>,
    val bitrate: Long?,
    val availability: Double?,
    val languages: List<String>,
    val countries: List<String>,
    val disabled: Boolean,
)

/** A place the engine searches. */
data class SearchSource(val id: String, val name: String, val enabled: Boolean)

/** What an engine can search; [legacy] engines have only `GET /search`, which is AceStream alone. */
data class SearchSources(val list: List<SearchSource>, val legacy: Boolean) {
    /** The ids to ask: the enabled sources not [skipped], or every enabled one if that leaves none. */
    fun selected(skipped: Set<String>): List<String> {
        val enabled = list.filter { it.enabled }.map { it.id }
        return enabled.filterNot { it in skipped }.ifEmpty { enabled }
    }

    /** What to save as skipped once [chosen] is picked; sources that are off or gone keep their choice. */
    fun skipping(chosen: List<String>, skipped: Set<String>): Set<String> {
        val enabled = list.filter { it.enabled }.map { it.id }.toSet()
        return skipped - enabled + (enabled - chosen.toSet())
    }

    companion object {
        const val ACESTREAM = "acestream"
        private const val ACESTREAM_NAME = "AceStream"

        /** An engine without `GET /search/sources`, or one that has not been asked yet. */
        val LEGACY = SearchSources(listOf(SearchSource(ACESTREAM, ACESTREAM_NAME, true)), legacy = true)
    }
}

/** A channel name with the streams that [source] (a display name) lists under it. */
data class SearchGroup(val name: String, val items: List<SearchItem>, val source: String)

/** A source that returned nothing because it failed. */
data class FailedSource(val name: String, val failure: SearchFailure)

/** One page of results. Only streams this app can play are kept; [next] is null on the last page. */
data class SearchPage(val groups: List<SearchGroup>, val failed: List<FailedSource>, val next: String?)

/** Why a search, or one of its sources, returned no results. */
enum class SearchFailure {
    /** The running engine has search turned off (or predates it). */
    Unavailable,
    Invalid,
    RateLimited,
    Busy,
    Upstream,
    Timeout,
    Other,
    ;

    companion object {
        /** From the HTTP status of the older `GET /search`. */
        fun fromStatus(code: Int): SearchFailure = when (code) {
            404 -> Unavailable
            400 -> Invalid
            429 -> RateLimited
            503 -> Busy
            502 -> Upstream
            504 -> Timeout
            else -> Other
        }

        /** From a `search_*` error code. */
        fun fromCode(code: String): SearchFailure = when (code) {
            "search_disabled", "search_source_disabled" -> Unavailable
            "search_invalid_query" -> Invalid
            "search_rate_limited" -> RateLimited
            "search_busy" -> Busy
            "search_upstream_unavailable", "search_invalid_upstream_response", "search_response_too_large" -> Upstream
            "search_timeout" -> Timeout
            else -> Other
        }
    }
}

/** Parses the engine's search answers. Streams this app cannot play are dropped. */
object SearchJson {
    const val MAX_NAME = 256

    /** `GET /search/sources`. */
    fun parseSources(json: String): SearchSources {
        val list = objects(JSONObject(json).getJSONArray("sources")).mapNotNull { o ->
            val id = text(o, "id") ?: return@mapNotNull null
            SearchSource(id, text(o, "name") ?: id, o.optBoolean("enabled", false))
        }
        return SearchSources(list, legacy = false)
    }

    /** `GET /search/streams`: consecutive results of one source and group become one [SearchGroup]. */
    fun parse(json: String): SearchPage {
        val root = JSONObject(json)
        val sources = objects(root.getJSONArray("sources"))
        val names = sources.associate { it.optString("id") to (text(it, "name") ?: it.optString("id")) }
        val groups = ArrayList<SearchGroup>()
        var lastKey: Pair<String, String>? = null
        for (o in objects(root.getJSONArray("results"))) {
            val ref = StreamRef.fromEngine(o.optString("network"), o.optString("id")) ?: continue
            val item = item(o, ref)
            val source = o.optString("source")
            val group = text(o, "group")
            val key = group?.let { source to it }
            if (key != null && key == lastKey) {
                val last = groups.removeAt(groups.lastIndex)
                groups += last.copy(items = last.items + item)
            } else {
                groups += SearchGroup(group ?: item.name, listOf(item), names[source] ?: source)
            }
            lastKey = key
        }
        val failed = sources.mapNotNull { o ->
            val code = text(o, "error") ?: return@mapNotNull null
            FailedSource(names.getValue(o.optString("id")), SearchFailure.fromCode(code))
        }
        return SearchPage(groups, failed, text(root, "next", MAX_CURSOR))
    }

    /** The `{"error":{"code"}}` body of a refused `GET /search/streams`. */
    fun failure(body: String): SearchFailure = try {
        SearchFailure.fromCode(JSONObject(body).getJSONObject("error").getString("code"))
    } catch (_: org.json.JSONException) {
        SearchFailure.Other
    }

    /** The older `GET /search`, for the zero-based [page] of [pageSize] groups. */
    fun parseLegacy(json: String, page: Int, pageSize: Int): SearchPage {
        val result = JSONObject(json).optJSONObject("result") ?: throw IllegalArgumentException("no result")
        val raw = result.optJSONArray("results") ?: JSONArray()
        val source = SearchSources.LEGACY.list.single().name
        val groups = objects(raw).mapNotNull { g ->
            val items = objects(g.optJSONArray("items")).mapNotNull { o ->
                val hash = o.optString("infohash").lowercase()
                if (ContentId.isValid(hash)) item(o, StreamRef.infohash(hash)) else null
            }
            if (items.isEmpty()) null else SearchGroup(text(g, "name") ?: items.first().name, items, source)
        }
        // A full page from the engine means there may be more, even if some groups were dropped.
        val more = raw.length() >= pageSize && (page + 1L) * pageSize < result.optLong("total")
        return SearchPage(groups, emptyList(), if (more) "${page + 1}" else null)
    }

    private fun item(o: JSONObject, ref: StreamRef) = SearchItem(
        ref = ref,
        name = text(o, "name") ?: "",
        categories = strings(o, "categories"),
        bitrate = o.takeIf { it.has("bitrate") && !it.isNull("bitrate") }?.optLong("bitrate")?.takeIf { it > 0 },
        availability = o.takeIf { it.has("availability") && !it.isNull("availability") }
            ?.optDouble("availability")?.takeIf { !it.isNaN() && it in 0.0..1.0 },
        languages = strings(o, "languages"),
        countries = strings(o, "countries"),
        disabled = o.optBoolean("disabled", false),
    )

    private fun objects(a: JSONArray?): List<JSONObject> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    private fun text(o: JSONObject, key: String, max: Int = MAX_NAME): String? =
        o.takeIf { it.has(key) && !it.isNull(key) }?.optString(key)?.trim()?.take(max)?.ifEmpty { null }

    private fun strings(o: JSONObject, key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).trim().ifEmpty { null } }.take(8)
    }

    /** The engine's own limit on a cursor it accepts. */
    private const val MAX_CURSOR = 2048
}

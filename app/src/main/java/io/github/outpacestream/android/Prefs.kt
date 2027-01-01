package io.github.outpacestream.android

import android.content.Context
import android.content.SharedPreferences
import io.github.outpacestream.android.core.DescriptorRelay
import io.github.outpacestream.android.core.EngineSettings
import io.github.outpacestream.android.core.HlsStart
import io.github.outpacestream.android.core.ProxyMode
import io.github.outpacestream.android.core.RecentEntry
import io.github.outpacestream.android.core.RecentList
import io.github.outpacestream.android.core.RemoteEngine
import io.github.outpacestream.android.core.RemoteEngines
import io.github.outpacestream.android.core.SocksProxy
import io.github.outpacestream.android.core.StartupBuffer
import io.github.outpacestream.android.core.UploadLimit
import io.github.outpacestream.android.core.WhatsNew
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Everything the app remembers. Small values only; engine files live in [EngineFiles]. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.applicationContext.getSharedPreferences("outpace", Context.MODE_PRIVATE)
    private val tv = Device.isTv(context)

    var settings: EngineSettings
        get() = EngineSettings(
            lan = sp.getBoolean("lan", false),
            port = sp.getInt("port", EngineSettings.DEFAULT_PORT),
            seeding = sp.getBoolean("seeding", true),
            inbound = sp.getBoolean("inbound", true),
            portMapping = sp.getBoolean("port_mapping", false),
            // Stored under a new key so the old default (off), which every settings save wrote
            // even for users who never touched the toggle, does not survive the change to on.
            aceCompat = sp.getBoolean(ACE_COMPAT_KEY, true),
            search = sp.getBoolean("search", false),
            startupBuffer = StartupBuffer.fromKey(sp.getString("startup_buffer", null)),
            hlsStart = HlsStart.fromKey(sp.getString("hls_start", null)),
            catalogFallback = sp.getBoolean("catalog_fallback", false),
            lowMemory = sp.getBoolean("low_memory", false),
            uploadLimit = UploadLimit.fromKey(sp.getString("upload_limit", null)),
            peerPort = sp.getInt("peer_port", EngineSettings.DEFAULT_PEER_PORT),
            tvBus = sp.getBoolean("tvbus", false),
            lists = sp.getBoolean("lists", false),
            acestreamIdentity = sp.getBoolean("acestream_identity", false),
            proxyMode = ProxyMode.fromKey(sp.getString("proxy_mode", null)),
            proxy = storedProxy(),
            cast = sp.getBoolean("cast", false),
            descriptorRelay = storedDescriptorRelay(),
        )
        set(s) = sp.edit()
            .putBoolean("lan", s.lan).putInt("port", s.port).putBoolean("seeding", s.seeding)
            .putBoolean("inbound", s.inbound).putBoolean("port_mapping", s.portMapping)
            .remove("ace_compat").putBoolean(ACE_COMPAT_KEY, s.aceCompat).putBoolean("search", s.search)
            .putString("startup_buffer", s.startupBuffer.key).putString("hls_start", s.hlsStart.key)
            .putBoolean("catalog_fallback", s.catalogFallback).putBoolean("low_memory", s.lowMemory)
            .putString("upload_limit", s.uploadLimit.key).putInt("peer_port", s.peerPort)
            .putBoolean("tvbus", s.tvBus)
            .putBoolean("lists", s.lists)
            .putBoolean("acestream_identity", s.acestreamIdentity)
            .putString("proxy_mode", s.proxyMode.key).also { putProxy(it, s.proxy) }
            .putBoolean("cast", s.cast)
            .putString("descriptor_relay", s.descriptorRelay?.let {
                JSONObject().put("url", it.url).put("token", it.token).toString()
            }).apply()

    /** Keep the URL and bearer token together in one app-private preference. */
    private fun storedDescriptorRelay(): DescriptorRelay? {
        val saved = sp.getString("descriptor_relay", null) ?: return null
        val relay = try { JSONObject(saved) } catch (_: Exception) { return null }
        return DescriptorRelay.parse(relay.optString("url"), relay.optString("token"))
    }

    /**
     * The proxy, stored as one JSON value so a read never mixes fields from two writes, and
     * revalidated on read so a bad stored value never reaches the engine. The password lives only in
     * these app-private preferences (backups are off) and is never logged.
     */
    private fun storedProxy(): SocksProxy? {
        val o = try { JSONObject(sp.getString("proxy", null) ?: return null) } catch (_: Exception) { return null }
        val host = o.optString("host").takeIf { it.isNotEmpty() } ?: return null
        return SocksProxy.of(SocksProxy(host, o.optInt("port", 0)).address, o.optString("user"), o.optString("password"))
    }

    private fun putProxy(e: SharedPreferences.Editor, p: SocksProxy?) {
        if (p == null) {
            e.remove("proxy")
        } else {
            val o = JSONObject().put("host", p.host).put("port", p.port).put("user", p.username).put("password", p.password)
            e.putString("proxy", o.toString())
        }
    }

    /** Before engine selection existed: the chosen local version. Read once, to migrate. */
    val legacyActiveVersion: String? get() = sp.getString("active_version", null)

    /** The encoded [io.github.outpacestream.android.core.EngineChoice]; null until first stored. */
    var engineChoiceRaw: String?
        get() = sp.getString("engine_selection", null)
        set(v) = sp.edit().putString("engine_selection", v).remove("active_version").apply()

    /** The local version last selected, so choosing this device again after a remote restores it. */
    var lastLocalVersion: String?
        get() = sp.getString("last_local_version", null)
        set(v) = sp.edit().putString("last_local_version", v).apply()

    var remotes: List<RemoteEngine>
        get() = RemoteEngines.decode(sp.getString("remote_engines", null))
        set(v) = sp.edit().putString("remote_engines", RemoteEngines.encode(v.take(RemoteEngines.MAX_REMOTES))).apply()

    var startOnBoot: Boolean
        get() = sp.getBoolean("start_on_boot", tv)
        set(v) = sp.edit().putBoolean("start_on_boot", v).apply()

    var idleStop: Boolean
        get() = sp.getBoolean("idle_stop", !tv)
        set(v) = sp.edit().putBoolean("idle_stop", v).apply()

    var showPrereleases: Boolean
        get() = sp.getBoolean("show_prereleases", false)
        set(v) = sp.edit().putBoolean("show_prereleases", v).apply()

    var batteryPromptShown: Boolean
        get() = sp.getBoolean("battery_prompt_shown", false)
        set(v) = sp.edit().putBoolean("battery_prompt_shown", v).apply()

    /** The play screen's "install VLC" hint was dismissed; it stays hidden from then on. */
    var vlcHintDismissed: Boolean
        get() = sp.getBoolean("vlc_hint_dismissed", false)
        set(v) = sp.edit().putBoolean("vlc_hint_dismissed", v).apply()

    /** Latest release version from the redirect check, and when it was fetched. */
    var latestVersion: String?
        get() = sp.getString("latest_version", null)
        set(v) = sp.edit().putString("latest_version", v).putLong("latest_checked_at", System.currentTimeMillis()).apply()

    val latestCheckedAt: Long get() = sp.getLong("latest_checked_at", 0)

    var releaseListJson: String?
        get() = sp.getString("release_list", null)
        set(v) = sp.edit().putString("release_list", v).putLong("release_list_at", System.currentTimeMillis()).apply()

    val releaseListAt: Long get() = sp.getLong("release_list_at", 0)

    /** Whether the main screen may show the app update dialog ("Never ask again" turns it off). */
    var appUpdateNotify: Boolean
        get() = sp.getBoolean("app_update_notify", true)
        set(v) = sp.edit().putBoolean("app_update_notify", v).apply()

    /** Latest app release from the last successful check, and when that check ran. */
    var appLatestVersion: String?
        get() = sp.getString("app_latest_version", null)
        set(v) = sp.edit().putString("app_latest_version", v).putLong("app_latest_checked_at", System.currentTimeMillis()).apply()

    val appLatestCheckedAt: Long get() = sp.getLong("app_latest_checked_at", 0)

    /** When the app update dialog was last shown. */
    var appPromptedAt: Long
        get() = sp.getLong("app_prompted_at", 0)
        set(v) = sp.edit().putLong("app_prompted_at", v).apply()

    /** The last app build that ran, so the first launch after an update can show its notes. */
    var whatsNewSeen: WhatsNew.Seen?
        get() {
            val name = sp.getString("seen_version_name", null) ?: return null
            return WhatsNew.Seen(sp.getInt("seen_version_code", 0), name)
        }
        set(v) = sp.edit().putInt("seen_version_code", v?.code ?: 0).putString("seen_version_name", v?.name).apply()

    /** Streams played from this device, newest first. Older versions stored bare content ids. */
    val recent: List<RecentEntry>
        get() = if (sp.contains("recent_streams")) RecentList.decode(sp.getString("recent_streams", null))
        else RecentList.decodeLegacy(sp.getString("recent", null))

    fun addRecent(entry: RecentEntry) = saveRecent(RecentList.add(recent, entry))

    fun removeRecent(entry: RecentEntry) = saveRecent(recent.filter { it.ref != entry.ref })

    fun clearRecent() = saveRecent(emptyList())

    private fun saveRecent(list: List<RecentEntry>) =
        sp.edit().putString("recent_streams", RecentList.encode(list)).remove("recent").apply()

    /** Recent search queries, newest first, so a TV remote rarely has to type. */
    var recentQueries: List<String>
        get() = try {
            val a = JSONArray(sp.getString("recent_queries", "[]"))
            (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.take(RecentList.MAX_QUERIES)
        } catch (_: Exception) {
            emptyList()
        }
        set(v) = sp.edit().putString("recent_queries", JSONArray(v.take(RecentList.MAX_QUERIES)).toString()).apply()

    /**
     * Search sources turned off for the engine [engine]. Kept instead of the chosen ones, so a
     * source the engine gains later is searched until the user says otherwise.
     */
    fun skippedSources(engine: String): Set<String> = try {
        val a = JSONObject(sp.getString("search_skipped", "{}") ?: "{}").optJSONArray(engine) ?: JSONArray()
        (0 until a.length()).map { a.optString(it) }.toSet()
    } catch (_: JSONException) {
        emptySet()
    }

    fun setSkippedSources(engine: String, ids: Set<String>) {
        val all = try {
            JSONObject(sp.getString("search_skipped", "{}") ?: "{}")
        } catch (_: JSONException) {
            JSONObject()
        }
        if (ids.isEmpty()) all.remove(engine) else all.put(engine, JSONArray(ids.toList()))
        sp.edit().putString("search_skipped", all.toString()).apply()
    }

    companion object {
        private const val ACE_COMPAT_KEY = "ace_compat_v2"
        const val IDLE_STOP_MS = 10 * 60_000L
        const val DAY_MS = 24 * 60 * 60_000L
    }
}

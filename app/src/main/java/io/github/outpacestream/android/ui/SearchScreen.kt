package io.github.outpacestream.android.ui

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import io.github.outpacestream.android.Device
import io.github.outpacestream.android.R
import io.github.outpacestream.android.core.EngineChoice
import io.github.outpacestream.android.core.Endpoint
import io.github.outpacestream.android.core.EngineSettings
import io.github.outpacestream.android.core.RecentList
import io.github.outpacestream.android.core.Releases
import io.github.outpacestream.android.core.SearchFailure
import io.github.outpacestream.android.core.SearchGroup
import io.github.outpacestream.android.core.SearchItem
import io.github.outpacestream.android.core.SearchJson
import io.github.outpacestream.android.core.SearchPage
import io.github.outpacestream.android.core.SearchSources
import io.github.outpacestream.android.core.StreamUrls
import io.github.outpacestream.android.engine.EngineController
import io.github.outpacestream.android.engine.EngineSelection
import io.github.outpacestream.android.engine.EngineService
import io.github.outpacestream.android.engine.EngineState
import io.github.outpacestream.android.net.Http
import io.github.outpacestream.android.net.HttpStatusException
import kotlin.math.roundToInt

/**
 * Stream-name search through the engine, over the sources the user picks. Every result says which
 * source found it, and has a Play button that hands the stream to [PlayActivity]. Engines before
 * v1.9.0 have only `GET /search`, shown as the single source AceStream.
 */
class SearchScreen(host: MainActivity, parent: ViewGroup) : Screen(host, parent, R.layout.screen_search) {
    private val scroll = find<ScrollView>(R.id.search_scroll)
    private val query = find<EditText>(R.id.query)
    private val searchButton = find<Button>(R.id.search)
    private val notice = find<View>(R.id.notice)
    private val noticeTitle = find<TextView>(R.id.notice_title)
    private val noticeText = find<TextView>(R.id.notice_text)
    private val noticeAction = find<Button>(R.id.notice_action)
    private val progress = find<ProgressBar>(R.id.progress)
    private val status = find<TextView>(R.id.status)
    private val queriesTitle = find<View>(R.id.queries_title)
    private val queriesScroll = find<View>(R.id.queries_scroll)
    private val queries = find<LinearLayout>(R.id.queries)
    private val results = find<LinearLayout>(R.id.results)
    private val more = find<Button>(R.id.more)
    private val sourceRow = find<LinearLayout>(R.id.sources)

    private var shownQuery: String? = null
    private var nextCursor: String? = null
    private var groupsShown = 0

    /** What the shown search asked; its next pages ask the same. */
    private var asked: Asked? = null
    private var inFlight = false

    private class Asked(val sources: List<String>, val legacy: Boolean)

    /** What [sourcesEngine] can search. Until it has answered, AceStream is assumed. */
    private var sources = SearchSources.LEGACY
    private var sourcesEngine: SearchEngine? = null

    /** Bumped per request, so a late answer for an older query is dropped. */
    private var generation = 0

    /**
     * Which engine answers a search: the selection, plus the address for a remote, since editing
     * a remote's address points the same entry at another server.
     */
    private data class SearchEngine(val choice: EngineChoice?, val endpoint: Endpoint?)

    /** The engine the shown results and [nextCursor] came from; results never mix two engines. */
    private var resultsEngine: SearchEngine? = null

    private fun searchEngine(): SearchEngine {
        val choice = EngineSelection.current(host)
        return SearchEngine(choice, if (choice is EngineChoice.Remote) EngineSelection.remote(host)?.endpoint else null)
    }

    init {
        find<Button>(R.id.open_lists).setOnClickListener {
            host.askNotificationPermission()
            host.startActivity(android.content.Intent(host, ListsActivity::class.java))
        }
        searchButton.setOnClickListener { submit(query.text.toString()) }
        query.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP
            if (action == EditorInfo.IME_ACTION_SEARCH || enter) { submit(query.text.toString()); true } else false
        }
        more.setOnClickListener { loadMore() }
    }

    override fun focusTarget(): View = query

    override fun render() {
        dropIfEngineChanged()
        loadSources()
        renderSources()
        renderNotice()
        renderQueries()
        searchButton.isEnabled = !inFlight
    }

    /** The preferences key of an engine: the choice of sources outlives a local version change. */
    private fun sourcesKey(): String = when (val c = EngineSelection.current(host)) {
        is EngineChoice.Remote -> "remote:${c.id}"
        else -> "local"
    }

    /** Asks a running engine once what it can search; a search asks again. */
    private fun loadSources() {
        val engine = searchEngine()
        val running = EngineController.state == EngineState.Running
        if (running && sourcesEngine == engine) return
        // A stopped engine may come back with other settings.
        sources = SearchSources.LEGACY
        sourcesEngine = null
        if (!running) return
        val endpoint = EngineController.endpointFor(host) ?: return
        if (engine.endpoint != null && endpoint != engine.endpoint) return
        sourcesEngine = engine
        searchExecutor.execute {
            val found = try {
                fetchSources(endpoint)
            } catch (_: Exception) {
                return@execute
            }
            host.onMain { showSources(engine, found) }
        }
    }

    private fun showSources(engine: SearchEngine?, found: SearchSources) {
        if (searchEngine() != engine) return
        sourcesEngine = engine
        sources = found
        renderSources()
    }

    private fun renderSources() {
        val key = sourcesKey()
        val selected = sources.selected(prefs.skippedSources(key))
        sourceRow.syncRows(sources.list, { it }, { CheckBox(host).apply { minHeight = host.dp(48) } }) { view, source ->
            val box = view as CheckBox
            box.text = if (source.enabled) source.name else host.getString(R.string.search_source_off, source.name)
            box.isEnabled = source.enabled
            box.isChecked = source.id in selected
            box.setOnClickListener { toggle(key, source.id) }
        }
    }

    private fun toggle(key: String, id: String) {
        val skipped = prefs.skippedSources(key)
        val selected = sources.selected(skipped)
        val next = if (id in selected) selected - id else selected + id
        // The box stays focusable on a TV, so the last one is refused here instead of disabled.
        if (next.isEmpty()) host.toast(host.getString(R.string.search_source_last))
        else prefs.setSkippedSources(key, sources.skipping(next, skipped))
        renderSources()
    }

    private sealed interface Block {
        data object NoEngine : Block
        data object Off : Block
        data class Old(val version: String) : Block
        data object NeedsRestart : Block
    }

    /** What stops a search from working, decided from local facts before any request. */
    private fun block(): Block? {
        val choice = EngineSelection.current(host) ?: return Block.NoEngine
        // A remote engine's configuration is its own; a refused search says so after the request.
        val active = (choice as? EngineChoice.Local)?.version ?: return null
        if (!prefs.settings.search) return Block.Off
        val version = EngineController.runningVersion ?: active
        if (Releases.compareVersions(version, EngineSettings.SEARCH_MIN_VERSION) < 0) return Block.Old(version)
        val running = EngineController.runningSettings
        if (EngineController.state == EngineState.Running && running != null && !running.search) return Block.NeedsRestart
        return null
    }

    private fun renderNotice() {
        val b = block()
        notice.visibility = if (b == null) View.GONE else View.VISIBLE
        when (b) {
            null -> Unit
            Block.NoEngine -> showNotice(R.string.notice_none_title_any, host.getString(R.string.notice_none_text_any), R.string.action_configure) {
                host.select(MainActivity.TAB_SETTINGS, focus = true)
            }
            Block.Off -> showNotice(R.string.notice_off_title, host.getString(R.string.notice_off_text), R.string.notice_off_action) {
                prefs.settings = prefs.settings.copy(search = true)
                val s = EngineController.state
                if (s == EngineState.Running || s == EngineState.Starting) EngineController.restart(host)
                render()
                query.requestFocus()
            }
            is Block.Old -> showNotice(
                R.string.notice_old_title,
                host.getString(R.string.notice_old_text, EngineSettings.SEARCH_MIN_VERSION, b.version),
                R.string.notice_old_action,
            ) { host.open(VersionsActivity::class.java) }
            Block.NeedsRestart -> showNotice(R.string.notice_restart_title, host.getString(R.string.notice_restart_text), R.string.action_restart_short) {
                EngineController.restart(host)
            }
        }
    }

    private fun showNotice(title: Int, text: String, action: Int, onAction: () -> Unit) {
        noticeTitle.setText(title)
        noticeText.text = text
        noticeAction.setText(action)
        noticeAction.setOnClickListener { onAction() }
    }

    private fun renderQueries() {
        val list = prefs.recentQueries
        val show = list.isNotEmpty() && !inFlight
        queriesTitle.visibility = if (show) View.VISIBLE else View.GONE
        queriesScroll.visibility = queriesTitle.visibility
        if (!show) return
        queries.syncRows(list, { it }, { LayoutInflater.from(host).inflate(R.layout.item_chip, queries, false) }) { chip, q ->
            (chip as Button).text = q
            chip.setOnClickListener {
                query.setText(q)
                query.setSelection(q.length)
                submit(q)
            }
        }
    }

    private fun submit(raw: String) {
        val q = raw.trim()
        if (q.isEmpty() || inFlight) return
        query.hideKeyboard()
        if (block() != null) {
            renderNotice()
            noticeAction.requestFocus()
            return
        }
        prefs.recentQueries = RecentList.addQuery(prefs.recentQueries, q)
        shownQuery = q
        nextCursor = null
        groupsShown = 0
        asked = null
        results.removeAllViews()
        more.visibility = View.GONE
        run(q, null, searchEngine())
    }

    /**
     * Results, paging and any request in flight belong to the engine that was selected when the
     * search ran. After a switch they are dropped, so Load more never appends another engine's page.
     */
    private fun dropIfEngineChanged() {
        if (shownQuery == null && !inFlight) return
        if (searchEngine() == resultsEngine) return
        generation++
        inFlight = false
        progress.visibility = View.GONE
        more.isEnabled = true
        more.visibility = View.GONE
        results.removeAllViews()
        shownQuery = null
        nextCursor = null
        resultsEngine = null
        status.visibility = View.VISIBLE
        status.setText(R.string.search_engine_changed)
    }

    /** Next page, under the same checks as a new search: search may have been turned off since. */
    private fun loadMore() {
        val q = shownQuery ?: return
        if (block() != null) {
            renderNotice()
            noticeAction.requestFocus()
            return
        }
        run(q, nextCursor ?: return, resultsEngine)
    }

    private fun run(q: String, cursor: String?, engine: SearchEngine?) {
        if (inFlight) return
        inFlight = true
        resultsEngine = engine
        val gen = ++generation
        progress.visibility = View.VISIBLE
        status.visibility = View.VISIBLE
        status.setText(R.string.search_searching)
        more.isEnabled = false
        render()
        val skipped = prefs.skippedSources(sourcesKey())
        val before = asked.takeIf { cursor != null }
        searchExecutor.execute {
            val outcome = fetch(q, cursor, engine, before, skipped)
            host.onMain {
                if (gen != generation) return@onMain
                if (searchEngine() != engine) return@onMain dropIfEngineChanged()
                inFlight = false
                progress.visibility = View.GONE
                more.isEnabled = true
                when (outcome) {
                    is Outcome.Page -> {
                        asked = outcome.asked
                        showPage(q, cursor != null, outcome.page)
                    }
                    is Outcome.Failed -> status.text = outcome.message
                }
                render()
            }
        }
    }

    private sealed interface Outcome {
        class Page(val asked: Asked, val page: SearchPage) : Outcome
        data class Failed(val message: String) : Outcome
    }

    /** What the engine can search; an engine without the route gets [SearchSources.LEGACY]. */
    private fun fetchSources(endpoint: Endpoint): SearchSources {
        val r = Http.requestWithin("GET", StreamUrls.searchSources(endpoint), SOURCES_TIMEOUT_MS)
        return when (r.code) {
            in 200..299 -> SearchJson.parseSources(r.body)
            404 -> SearchSources.LEGACY
            else -> throw HttpStatusException(r.code, StreamUrls.searchSources(endpoint))
        }
    }

    /**
     * Runs on [searchExecutor]: starts the engine if needed, then asks it for one page. A first page
     * ([before] is null) asks the engine's sources again and picks all but the [skipped] ones.
     */
    private fun fetch(q: String, cursor: String?, engine: SearchEngine?, before: Asked?, skipped: Set<String>): Outcome {
        // A request queued before a switch must not start, or wait for, the engine chosen since.
        val changed = Outcome.Failed(host.getString(R.string.search_engine_changed))
        if (searchEngine() != engine) return changed
        val remote = EngineController.isRemote(host)
        if (EngineController.state != EngineState.Running) {
            host.onMain {
                status.setText(if (remote) R.string.search_connecting else R.string.search_starting_engine)
                host.askNotificationPermission()
            }
            // Started from this thread so the Starting state is set before the wait begins.
            EngineController.start(host)
            if (!EngineController.awaitRunning(EngineService.START_TIMEOUT_MS + 5_000)) {
                val reason = EngineController.failureReason() ?: host.getString(R.string.state_stopped)
                return Outcome.Failed(host.getString(R.string.search_err_engine, reason))
            }
            host.onMain { if (searchEngine() == engine) status.setText(R.string.search_searching) }
        }
        // The user may have switched engines while this one started; never ask the new one for
        // the old one's page. The main thread drops this answer anyway.
        if (searchEngine() != engine) return changed
        val endpoint = EngineController.endpointFor(host) ?: return Outcome.Failed(host.getString(R.string.no_engine_selected))
        // An address edit restarts the connection asynchronously; until it runs, the session still
        // answers at the old address, which is not the engine these results would be filed under.
        if (engine?.endpoint != null && endpoint != engine.endpoint) return changed
        val unavailable = Outcome.Failed(
            if (remote) host.getString(R.string.search_err_remote_off) else failureText(SearchFailure.Unavailable, null),
        )
        return try {
            val ask = before ?: fetchSources(endpoint).let {
                host.onMain { showSources(engine, it) }
                Asked(it.selected(skipped), it.legacy)
            }
            if (ask.sources.isEmpty()) return unavailable
            if (ask.legacy) {
                val page = cursor?.toIntOrNull() ?: 0
                val body = Http.get(StreamUrls.search(endpoint, q, page, PAGE_SIZE), readTimeout = READ_TIMEOUT_MS)
                return Outcome.Page(ask, SearchJson.parseLegacy(body, page, PAGE_SIZE))
            }
            val url = StreamUrls.searchStreams(endpoint, q, ask.sources, PAGE_SIZE, cursor)
            val r = Http.requestWithin("GET", url, READ_TIMEOUT_MS, maxBytes = MAX_PAGE_BYTES)
            if (r.code in 200..299) return Outcome.Page(ask, SearchJson.parse(r.body))
            val failure = SearchJson.failure(r.body)
            if (failure == SearchFailure.Unavailable) unavailable else Outcome.Failed(failureText(failure, "HTTP ${r.code}"))
        } catch (e: HttpStatusException) {
            val failure = SearchFailure.fromStatus(e.code)
            if (failure == SearchFailure.Unavailable) unavailable else Outcome.Failed(failureText(failure, e.message))
        } catch (e: Exception) {
            Outcome.Failed(failureText(SearchFailure.Other, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun failureText(f: SearchFailure, detail: String?): String = when (f) {
        SearchFailure.Unavailable -> host.getString(R.string.search_err_unavailable)
        SearchFailure.Invalid -> host.getString(R.string.search_err_invalid)
        SearchFailure.RateLimited -> host.getString(R.string.search_err_rate)
        SearchFailure.Busy -> host.getString(R.string.search_err_busy)
        SearchFailure.Upstream -> host.getString(R.string.search_err_upstream)
        SearchFailure.Timeout -> host.getString(R.string.search_err_timeout)
        SearchFailure.Other -> host.getString(R.string.search_err_other, detail.orEmpty())
    }

    private fun showPage(q: String, isMore: Boolean, result: SearchPage) {
        nextCursor = result.next
        val firstNew = results.childCount
        for (g in result.groups) results.addView(groupView(g))
        groupsShown += result.groups.size
        // A failed source keeps its place in the cursor, so the button also tries it again.
        // A page with nothing playable can still have pages after it.
        more.visibility = if (result.next != null) View.VISIBLE else View.GONE
        val lines = result.failed.map {
            host.getString(R.string.search_source_failed, it.name, failureText(it.failure, null))
        }.toMutableList()
        if (groupsShown > 0) lines += host.resources.getQuantityString(R.plurals.search_count, groupsShown, groupsShown)
        else if (lines.isEmpty()) lines += host.getString(R.string.search_empty, q)
        status.text = lines.joinToString("\n")
        // On a remote, land on the first new result instead of making the user walk down to it.
        if (Device.isTv(host) || isMore) {
            results.getChildAt(firstNew)?.findViewById<View>(R.id.play)?.let { first ->
                first.requestFocus()
                if (isMore) scroll.post { scroll.smoothScrollTo(0, results.top + results.getChildAt(firstNew).top) }
            }
        }
    }

    private fun groupView(g: SearchGroup): View {
        val inflater = LayoutInflater.from(host)
        val card = inflater.inflate(R.layout.item_search_group, results, false)
        card.findViewById<TextView>(R.id.group_name).text = g.name.ifEmpty { host.getString(R.string.untitled) }
        card.findViewById<TextView>(R.id.source).text = g.source
        val items = card.findViewById<LinearLayout>(R.id.items)
        for (item in g.items) {
            val row = inflater.inflate(R.layout.item_search_result, items, false)
            val title = row.findViewById<TextView>(R.id.title)
            val sameAsGroup = item.name.isEmpty() || (g.items.size == 1 && item.name.equals(g.name, ignoreCase = true))
            title.visibility = if (sameAsGroup) View.GONE else View.VISIBLE
            title.text = item.name
            row.findViewById<TextView>(R.id.meta).text = meta(item)
            if (item.disabled) row.alpha = 0.6f
            val name = item.name.ifEmpty { g.name }.ifEmpty { null }
            val play = row.findViewById<Button>(R.id.play)
            play.contentDescription = host.getString(R.string.action_play) + " " + (name ?: "")
            play.setOnClickListener { host.play(item.ref, name) }
            play.setOnLongClickListener {
                host.copyText("id", item.ref.id)
                host.toast(host.getString(R.string.id_copied))
                true
            }
            items.addView(row)
        }
        return card
    }

    private fun meta(item: SearchItem): String = host.joinMeta(
        listOf(
            item.categories.joinToString(", ").ifEmpty { null },
            item.languages.joinToString(", ") { it.uppercase() }.ifEmpty { null },
            item.availability?.let { host.getString(R.string.search_availability, (it * 100).roundToInt()) },
            if (item.disabled) host.getString(R.string.search_disabled_badge) else null,
            item.ref.short,
        ),
    )

    private companion object {
        /**
         * Channels per source and page. The engine caps a page at 200 streams in total and answers 502 above
         * that, then cools down; its default of 10 keeps broad queries under the cap.
         */
        const val PAGE_SIZE = 10

        /** The engine answers from memory. */
        const val SOURCES_TIMEOUT_MS = 5_000

        /** Several sources can share a page, each with up to 200 streams. */
        const val MAX_PAGE_BYTES = 4 * 1024 * 1024

        /** The engine gives up on a search after twelve seconds; leave room for its answer. */
        const val READ_TIMEOUT_MS = 15_000
    }
}

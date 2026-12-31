package io.github.outpacestream.android.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import io.github.outpacestream.android.R
import io.github.outpacestream.android.core.ChannelLists
import io.github.outpacestream.android.core.Subscription
import io.github.outpacestream.android.core.Endpoint
import io.github.outpacestream.android.engine.EngineController
import io.github.outpacestream.android.engine.EngineSelection
import io.github.outpacestream.android.engine.EngineService
import io.github.outpacestream.android.engine.EngineState
import io.github.outpacestream.android.net.Http
import io.github.outpacestream.android.net.HttpStatusException

/** A single engine per screen. All reads are user initiated, including after writes. */
class ListsActivity : Activity() {
    private val rows by lazy { LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(20))
    } }
    private val selection by lazy { EngineSelection.current(this) }
    private var address: Endpoint? = null
    private var fileName: String? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ScrollView(this).apply { addView(rows) })
        if (selection == null) { rows.addRow(getString(R.string.no_engine_selected)) { finish() }; return }
        address = EngineSelection.remote(this)?.endpoint
        fileName = savedInstanceState?.getString("fileName")
        // A recreated picker owner must leave the executor free for its result.
        if (fileName == null) load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("fileName", fileName)
        super.onSaveInstanceState(outState)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1) return
        val name = fileName
        fileName = null
        val uri = data?.data?.takeIf { it.scheme == "content" }
        if (resultCode != RESULT_OK || uri == null || name == null) {
            if (resultCode == RESULT_OK) toast(getString(R.string.lists_error))
            load()
            return
        }
        // Reserve the screen now. Reading and posting are one executor job, with no
        // main-thread callback between them. A replacement activity queues its GET behind it.
        load(method = "POST", path = "/lists", document = uri to name)
    }

    private fun unchanged() = selection == EngineSelection.current(this) && address == EngineSelection.remote(this)?.endpoint

    private fun load(list: Subscription? = null, query: String = "", group: String = "",
                     method: String = "GET", path: String = "", body: String? = null, document: Pair<Uri, String>? = null) {
        if (busy) return
        busy = true
        rows.removeAllViews()
        rows.addView(ProgressBar(this))
        searchExecutor.execute {
            var written = false
            try {
                val payload = if (document == null) body else {
                    val (uri, name) = document
                    val text = checkNotNull(applicationContext.contentResolver.openInputStream(uri)).use { ChannelLists.readFile(it) }
                    ChannelLists.payload(name, text, file = true)
                }
                check(unchanged())
                if (EngineController.state != EngineState.Running) {
                    EngineController.start(this)
                    check(EngineController.awaitRunning(EngineService.START_TIMEOUT_MS + 5000))
                }
                val endpoint = checkNotNull(EngineController.endpointFor(this))
                check(unchanged() && (address == null || address == endpoint))
                val root = endpoint.base
                if (method != "GET") {
                    val response = Http.requestWithin(method, root + path, 25000, payload, followRedirects = false)
                    if (response.code !in 200..299) throw HttpStatusException(response.code, path)
                    written = true
                }
                fun get(route: String): String {
                    val response = Http.requestWithin("GET", root + route, 10000, maxBytes = 8 * 1024 * 1024, followRedirects = false)
                    if (response.code != 200) throw HttpStatusException(response.code, route)
                    return response.body
                }
                val prefix = list?.let { "/lists/${it.id}" }.orEmpty()
                val filters = Uri.Builder().appendQueryParameter("q", query)
                if (group.isNotEmpty()) filters.appendQueryParameter("group", group)
                val lists = if (list == null) ChannelLists.subscriptions(get("/lists")) else emptyList()
                // A failed channel read must not hide the controls that rename or remove a list.
                val channels = try {
                    ChannelLists.channels(get("$prefix/channels$filters"))
                } catch (e: Exception) {
                    if (e is HttpStatusException && e.code == 404) throw e
                    null
                }
                onMain {
                    busy = false
                    if (!unchanged()) return@onMain finish()
                    rows.removeAllViews()
                    if (list != null) rows.addRow(getString(R.string.lists_all)) { load() }
                    rows.addRow(joinMeta(listOf(list?.name ?: getString(R.string.lists_all), getString(R.string.versions_refresh)))) {
                        load(list, query, group)
                    }.requestFocus()
                    if (list == null) {
                        rows.addRow(getString(R.string.lists_add)) { edit(null) }
                        lists.forEach { item ->
                            rows.addRow(joinMeta(listOf(item.name, item.size.toString(), if (item.failed) getString(R.string.lists_error) else null))) { load(item) }
                        }
                    } else {
                        rows.addRow(getString(R.string.remote_name)) { edit(list) }
                        if (list.remote) rows.addRow(getString(R.string.versions_refresh)) {
                            load(method = "POST", path = "$prefix/refresh")
                        }
                        rows.addRow(getString(R.string.version_remove)) {
                            AlertDialog.Builder(this).setTitle(list.name).setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.version_remove) { _, _ -> load(method = "DELETE", path = prefix) }.show()
                        }
                    }
                    rows.addRow(joinMeta(listOf("M3U", getString(R.string.play_copy)))) {
                        copyText("M3U", "$root$prefix/playlist.m3u$filters")
                        toast(getString(R.string.play_copied))
                    }
                    val name = field(rows, R.string.search_hint, query)
                    val category = field(rows, R.string.lists_group, group)
                    rows.addRow(getString(R.string.action_search)) { load(list, name.text.toString(), category.text.toString()) }
                    if (channels == null) {
                        rows.addRow(getString(R.string.lists_error), null)
                        return@onMain
                    }
                    if (channels.isEmpty() && (query.isNotBlank() || group.isNotBlank())) rows.addRow(getString(R.string.search_empty, query.ifBlank { group }), null)
                    val start = rows.childCount
                    fun page(offset: Int) {
                        rows.removeViews(start, rows.childCount - start)
                        if (offset > 0) rows.addRow("‹ ${offset - 39} – $offset") { page(offset - 40) }

                        channels.subList(offset, minOf(offset + 40, channels.size)).forEach { channel ->
                            rows.addRow(joinMeta(listOf(channel.name, channel.group))) {
                                if (unchanged()) startActivity(playIntent(channel.ref, channel.name)) else finish()
                            }
                        }
                        if (offset + 40 < channels.size) rows.addRow(getString(R.string.search_more)) {
                            page(offset + 40)
                        }
                        if (offset > 0) rows.getChildAt(start + 1).requestFocus()
                    }
                    page(0)
                }
            } catch (e: Exception) {
                if (document != null && !written) mainHandler.post { applicationContext.toast(getString(R.string.lists_error)) }
                onMain {
                    busy = false
                    rows.removeAllViews()
                    val reason = if (e is HttpStatusException && e.code == 404) R.string.lists_help else R.string.lists_error
                    rows.addRow(getString(reason), null)
                    rows.addRow(getString(R.string.versions_refresh)) { load() }.requestFocus()
                }
            }
        }
    }

    private fun field(parent: LinearLayout, hint: Int, value: String) = EditText(this).apply {
        setHint(hint)
        setText(value)
        isSingleLine = true
        isSaveEnabled = false
        parent.addView(this)
    }

    private fun edit(list: Subscription?) {
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = field(form, R.string.remote_name, list?.name.orEmpty())
        val source = if (list == null) field(form, R.string.lists_source, "").apply {
            isSingleLine = false
            maxLines = 4
        } else null
        val dialog = AlertDialog.Builder(this).setView(form).setNegativeButton(R.string.cancel, null)
        if (list == null) dialog.setNeutralButton(R.string.lists_file) { _, _ ->
            fileName = name.text.toString().trim().ifEmpty { "M3U" }
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "*/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                }, 1)
            } catch (_: ActivityNotFoundException) {
                fileName = null
                toast(getString(R.string.version_import_no_picker))
            }
        }
        dialog
            .setPositiveButton(R.string.action_save) { _, _ ->
                save(list, name.text.toString().trim(), source?.text?.toString()?.trim().orEmpty())
            }.show()
    }

    private fun save(list: Subscription?, name: String, text: String) {
        val body = try {
            ChannelLists.payload(name, if (list == null) text else null)
        } catch (_: IllegalArgumentException) {
            toast(getString(R.string.lists_error))
            return
        }
        load(method = if (list == null) "POST" else "PATCH", path = list?.let { "/lists/${it.id}" } ?: "/lists", body = body)
    }
}

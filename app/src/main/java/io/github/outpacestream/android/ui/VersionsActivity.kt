package io.github.outpacestream.android.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import io.github.outpacestream.android.Device
import io.github.outpacestream.android.EngineFiles
import io.github.outpacestream.android.Prefs
import io.github.outpacestream.android.R
import io.github.outpacestream.android.core.EngineChoice
import io.github.outpacestream.android.core.EngineImport
import io.github.outpacestream.android.core.EngineStore
import io.github.outpacestream.android.core.Release
import io.github.outpacestream.android.core.Releases
import io.github.outpacestream.android.engine.EngineController
import io.github.outpacestream.android.engine.EngineSelection
import io.github.outpacestream.android.net.EngineReleases
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Executors

/**
 * Engine versions for this device: each release with its own Install, Use and Remove buttons, and
 * the download in progress with Cancel. Nothing installs on its own; the user picks the version.
 */
class VersionsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var releases: EngineReleases
    private lateinit var running: TextView
    private lateinit var latest: TextView
    private lateinit var note: TextView
    private lateinit var list: LinearLayout
    private lateinit var download: View
    private lateinit var downloadText: TextView
    private lateinit var downloadProgress: ProgressBar
    private lateinit var importButton: Button
    private var result: EngineReleases.ListResult? = null
    private var pendingArchive: Uri? = null
    private var choosingChecksum = false
    @Volatile private var cancel = false
    private var busy = false
    private val listener: () -> Unit = { renderHeader(); renderList() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.versions_title)
        setContentView(R.layout.activity_versions)
        prefs = Prefs(this)
        releases = EngineReleases(this)
        running = findViewById(R.id.running)
        latest = findViewById(R.id.latest)
        note = findViewById(R.id.note)
        list = findViewById(R.id.list)
        download = findViewById(R.id.download)
        downloadText = findViewById(R.id.download_text)
        downloadProgress = findViewById(R.id.download_progress)
        importButton = findViewById<Button>(R.id.import_engine).apply {
            setOnClickListener { showImportInstructions() }
        }
        findViewById<Button>(R.id.refresh).setOnClickListener { load(force = true) }
        findViewById<Button>(R.id.download_cancel).setOnClickListener { cancel = true }
        findViewById<CheckBox>(R.id.show_pre).apply {
            isChecked = prefs.showPrereleases
            setOnCheckedChangeListener { _, checked -> prefs.showPrereleases = checked; renderList() }
        }
        pendingArchive = savedInstanceState?.getString(STATE_ARCHIVE)?.let(Uri::parse)
        choosingChecksum = savedInstanceState?.getBoolean(STATE_CHOOSING_CHECKSUM) == true
        if (pendingArchive != null && !choosingChecksum) askForChecksum()
        renderList()
        load(force = false)
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_REINSTALL)?.let { reinstallNow(it) }
    }

    override fun onStart() {
        super.onStart()
        EngineController.addListener(listener)
        renderHeader()
    }

    override fun onStop() {
        EngineController.removeListener(listener)
        super.onStop()
    }

    override fun onDestroy() {
        cancel = true
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ARCHIVE, pendingArchive?.toString())
        outState.putBoolean(STATE_CHOOSING_CHECKSUM, choosingChecksum)
    }

    private fun load(force: Boolean) {
        note.visibility = View.GONE
        background.execute {
            val r = releases.list(force)
            if (force || prefs.latestVersion == null) runCatching { releases.latest(force = true) }
            onMain {
                result = r
                if (r.error != null) {
                    note.visibility = View.VISIBLE
                    note.text = if (r.fromApi) getString(R.string.versions_error, r.error) else getString(R.string.versions_partial, r.error)
                }
                renderHeader()
                renderList()
            }
        }
    }

    private fun renderHeader() {
        running.text = getString(R.string.versions_running, EngineController.runningVersion?.let { "v$it" } ?: getString(R.string.versions_none_running))
        latest.text = getString(R.string.versions_latest, prefs.latestVersion?.let { "v$it" } ?: getString(R.string.versions_unknown))
    }

    private fun visibleReleases(): List<Release> {
        val installed = EngineFiles.store(this).installed()
        val all = result?.releases.orEmpty().filter { prefs.showPrereleases || !it.prerelease || it.version in installed }
        // Installed versions that have left the list (for example deleted releases) stay manageable.
        val extra = installed.filter { v -> all.none { it.version == v } }.map { Release("v$it", it, "", false, emptySet()) }
        return (all + extra).sortedWith { a, b -> Releases.compareVersions(b.version, a.version) }
    }

    private fun renderList() {
        importButton.isEnabled = !busy
        list.removeAllViews()
        val store = EngineFiles.store(this)
        val active = EngineSelection.localVersion(this)
        val targets = Device.targets()
        val fromApi = result?.fromApi == true
        for (rel in visibleReleases()) {
            val badges = ArrayList<String>()
            val installed = store.isInstalled(rel.version)
            if (rel.version == EngineController.runningVersion) badges += getString(R.string.badge_running)
            else if (rel.version == active) badges += getString(R.string.badge_active)
            if (installed) badges += getString(R.string.badge_installed)
            if (rel.version == prefs.latestVersion) badges += getString(R.string.badge_latest)
            if (rel.prerelease) badges += getString(R.string.badge_prerelease)
            // Only API entries carry asset names; entries from the latest redirect are probed on install.
            val fromList = fromApi && result?.releases?.contains(rel) == true
            val unavailable = !installed && fromList && Releases.pickTarget(rel, targets) == null
            if (unavailable) badges += getString(R.string.badge_unavailable)
            val row = LayoutInflater.from(this).inflate(R.layout.item_version, list, false)
            row.findViewById<TextView>(R.id.title).text = getString(R.string.version_label, rel.version)
            val meta = (listOf(rel.publishedAt.take(10)) + badges).filter { it.isNotEmpty() }.joinToString(getString(R.string.meta_separator))
            row.findViewById<TextView>(R.id.meta).apply {
                text = meta
                visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
            }
            val action = row.findViewById<Button>(R.id.action)
            val remove = row.findViewById<Button>(R.id.remove)
            when {
                // The badge already says why; a dimmed button would still read as an action.
                unavailable -> action.visibility = View.GONE
                !installed -> {
                    action.setText(R.string.version_install)
                    action.isEnabled = !busy
                    action.setOnClickListener { install(rel, replace = false) }
                }
                rel.version != active -> {
                    action.setText(R.string.version_use)
                    action.isEnabled = !busy
                    action.setOnClickListener { activate(rel.version) }
                }
                else -> action.visibility = View.GONE
            }
            remove.visibility = if (installed) View.VISIBLE else View.GONE
            remove.isEnabled = !busy
            // The button backgrounds have no disabled state; dim them while a download runs.
            for (b in listOf(action, remove)) b.alpha = if (b.isEnabled) 1f else DISABLED_ALPHA
            remove.setOnClickListener { remove(rel.version) }
            list.addView(row)
        }
    }

    private fun activate(version: String) {
        EngineSelection.select(this, EngineChoice.Local(version))
        renderList()
    }

    private fun remove(version: String) {
        if (!EngineSelection.removeLocal(this, version)) {
            toast(getString(R.string.version_remove_running))
            return
        }
        renderList()
    }

    private fun hasFreeVersionSlot(): Boolean {
        val max = EngineStore.MAX_INSTALLED
        if (EngineFiles.store(this).installed().size < max) return true
        toast(resources.getQuantityString(R.plurals.version_full, max, max))
        return false
    }

    private fun showImportInstructions() {
        if (!hasFreeVersionSlot()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.version_import)
            .setMessage(getString(R.string.version_import_source, Device.targets().joinToString()))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.version_import_archive) { _, _ -> pickImportFile(PICK_ARCHIVE) }
            .show()
    }

    private fun askForChecksum() {
        AlertDialog.Builder(this)
            .setTitle(R.string.version_import)
            .setMessage(R.string.version_import_checksum_message)
            .setNegativeButton(R.string.cancel) { _, _ -> pendingArchive = null }
            .setOnCancelListener { pendingArchive = null }
            .setPositiveButton(R.string.version_import_checksum) { _, _ ->
                choosingChecksum = pickImportFile(PICK_CHECKSUM)
                if (!choosingChecksum) pendingArchive = null
            }
            .show()
    }

    // The app supports API 21 without AndroidX. Some TVs have only a file manager handling GET_CONTENT.
    @Suppress("DEPRECATION")
    private fun pickImportFile(request: Int): Boolean {
        for (action in listOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT)) {
            val picker = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            // Look for a general file manager without matching photo-only pickers. Launch it
            // with */* so archives and checksum files are both visible.
            val probe = if (action == Intent.ACTION_GET_CONTENT) Intent(picker).setType("application/*") else picker
            val handler = packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
                .firstOrNull { it.activityInfo.packageName != TV_FRAMEWORK_STUBS }?.activityInfo ?: continue
            try {
                startActivityForResult(picker.setComponent(ComponentName(handler.packageName, handler.name)), request)
                return true
            } catch (_: ActivityNotFoundException) {
                // Try the next picker before asking the user for a compatible file manager.
            }
        }
        AlertDialog.Builder(this)
            .setMessage(R.string.version_import_no_picker)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        return false
    }

    @Deprecated("Uses the platform activity result API on API 21")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_ARCHIVE && requestCode != PICK_CHECKSUM) return
        val file = data?.data?.takeIf { resultCode == RESULT_OK && it.scheme == "content" }
        if (resultCode == RESULT_OK && file == null) {
            toast(getString(R.string.version_failed, "could not open the selected file"))
        }
        when (requestCode) {
            PICK_ARCHIVE -> if (file != null) {
                pendingArchive = file
                askForChecksum()
            }
            PICK_CHECKSUM -> {
                val archive = pendingArchive
                pendingArchive = null
                choosingChecksum = false
                if (archive != null && file != null) importEngine(archive, file)
            }
        }
    }

    private fun importEngine(archive: Uri, checksum: Uri) {
        runInstall(getString(R.string.version_import_progress), replace = false) {
            val name = contentResolver.query(archive, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?: throw IOException("could not read the archive name")
            val importer = EngineImport(EngineFiles.store(this), EngineFiles.downloadDir(this), Device.targets())
            importer.install(name, { openImportFile(archive) }, { openImportFile(checksum) }, cancelled = { cancel })
        }
    }

    private fun openImportFile(uri: Uri) =
        contentResolver.openInputStream(uri) ?: throw IOException("could not open the selected file")

    /** Downloads [rel]; with [replace], over the installed copy of the same version. */
    private fun install(rel: Release, replace: Boolean) {
        if (busy || (!replace && !hasFreeVersionSlot())) return
        runInstall(getString(R.string.version_downloading, rel.version, ""), replace) {
            releases.install(rel, cancelled = { cancel }) { done, total ->
                onMain {
                    val mb = Formatter.formatShortFileSize(this, done)
                    downloadText.text = getString(R.string.version_downloading, rel.version, mb)
                    if (total > 0) {
                        downloadProgress.isIndeterminate = false
                        downloadProgress.progress = (done * 1000 / total).toInt()
                    }
                }
            }
        }
    }

    private fun runInstall(status: String, replace: Boolean, install: () -> String) {
        if (busy) return
        busy = true
        cancel = false
        renderList()
        download.visibility = View.VISIBLE
        downloadProgress.isIndeterminate = true
        downloadText.text = status
        installs.execute {
            val outcome = runCatching(install)
            onMain {
                busy = false
                download.visibility = View.GONE
                outcome.fold(
                    onSuccess = { version ->
                        toast(getString(if (replace) R.string.version_reinstalled else R.string.version_installed, version))
                        EngineSelection.installed(this, version)
                        // The running engine still holds the old binary; restart it onto the new one.
                        if (replace && EngineController.runningVersion == version) EngineController.restart(this)
                    },
                    onFailure = { error ->
                        when (error) {
                            is InterruptedIOException -> Unit
                            is Exception -> toast(getString(R.string.version_failed, EngineReleases.describe(error)))
                            else -> throw error
                        }
                    },
                )
                renderList()
            }
        }
    }

    /** Downloads [version] again over the installed copy, for an install that has gone bad. */
    private fun reinstallNow(version: String) {
        if (!EngineFiles.store(this).isInstalled(version)) return
        install(Release("v$version", version, "", false, emptySet()), replace = true)
    }

    companion object {
        private const val EXTRA_REINSTALL = "io.github.outpacestream.android.REINSTALL"
        private const val DISABLED_ALPHA = 0.4f
        private const val PICK_ARCHIVE = 1
        private const val PICK_CHECKSUM = 2
        private const val STATE_ARCHIVE = "import_archive"
        private const val STATE_CHOOSING_CHECKSUM = "import_choosing_checksum"
        // Android TV advertises a Documents activity that closes immediately without a result.
        private const val TV_FRAMEWORK_STUBS = "com.android.tv.frameworkpackagestubs"

        // Serialize installs while letting offline imports run independently of the release list.
        private val installs = Executors.newSingleThreadExecutor { Thread(it, "engine-install") }

        /** Opens the versions screen and reinstalls [version] there, with its progress and Cancel. */
        fun reinstall(context: Context, version: String) {
            context.startActivity(Intent(context, VersionsActivity::class.java).putExtra(EXTRA_REINSTALL, version))
        }
    }
}

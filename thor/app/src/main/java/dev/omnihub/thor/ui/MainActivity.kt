package dev.omnihub.thor.ui

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.Presentation
import android.app.usage.StorageStatsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import dev.omnihub.thor.OpenProvider
import dev.omnihub.thor.ShareService
import dev.omnihub.thor.core.*
import dev.omnihub.thor.volumeDirs
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class Tab(val label: String) {
    HOME("Home"), MAP("Map"), LARGEST("Largest"), GAMES("Games"), CLEAN("Clean up"), TRANSFER("Transfer"),
    DUPES("Duplicates"), TYPES("Types"), APPS("Apps"), PHOTOS("Photos"), SEARCH("Search"), GROWTH("Growth"), TRASH("Trash"),
}

private data class AppSize(val name: String, val pkg: String, val app: Long, val data: Long, val cache: Long) {
    val total get() = app + data + cache
}

class MainActivity : Activity() {
    lateinit var top: TopView
    lateinit var pane: BottomPane
    private var second: Presentation? = null
    private val prefs by lazy { getSharedPreferences("thor", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private val cancel = AtomicBoolean(false)
    @Volatile private var working = false

    private var tab = Tab.HOME
    private var volumes: List<Pair<String, File>> = emptyList()
    private var volume = 0
    private val scans = HashMap<String, Node>()
    private val changes = HashMap<String, List<Change>>()
    private var dir: Node? = null
    private var system: String? = null
    private var dupes: List<DupeGroup>? = null
    private var photos: List<List<Node>>? = null
    private var apps: List<AppSize>? = null
    private var suggestions: List<Suggestion> = emptyList()
    private var query = ""
    private var typeFilter: String? = null
    private var sunburst = false
    private var lastPreview: Node? = null

    private val root: Node? get() = volumes.getOrNull(volume)?.let { scans[it.second.absolutePath] }
    private val rootPaths get() = volumes.map { it.second.absolutePath }
    private val trash get() = Trash(rootPaths)
    private val share get() = ShareService.server(this)
    private val out get() = File(Environment.getExternalStorageDirectory(), "Download/OmniStorage")

    // ---------- screens ----------

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        sunburst = prefs.getBoolean("sunburst", false)
        top = TopView(this)
        pane = BottomPane(this)
        pane.onSelect = { updateTop() }
        pane.onLongPress = { actions() }
        top.onTap = { tapMap(it) }
        layoutScreens()
        refreshVolumes()
    }

    override fun onStart() {
        super.onStart()
        ShareService.changed = { runOnUiThread { if (tab == Tab.TRANSFER && !working) render(keep = true) } }
    }

    override fun onResume() {
        super.onResume()
        refreshVolumes()
        if (second == null) layoutScreens()
        apps = null
        if (hasAccess() && root == null && !working) scan() else if (!working) render(keep = true)
    }

    override fun onStop() {
        ShareService.changed = null
        second?.dismiss()
        second = null
        super.onStop()
    }

    override fun onDestroy() {
        cancel.set(true)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun otherDisplay(): Display? {
        val mine = windowManager.defaultDisplay.displayId
        return getSystemService(DisplayManager::class.java).displays.firstOrNull { it.displayId != mine && it.state != Display.STATE_OFF && it.flags and Display.FLAG_PRIVATE == 0 }
    }

    private fun detach(v: View) = (v.parent as? android.view.ViewGroup)?.removeView(v)

    /** Both screens when there are two; otherwise the two halves of one. */
    private fun layoutScreens() {
        second?.dismiss()
        second = null
        detach(top)
        detach(pane)
        val other = otherDisplay()
        val here = windowManager.defaultDisplay
        // Start on the big screen, even when launched from the small one.
        if (other != null && here.displayId != Display.DEFAULT_DISPLAY && !intent.getBooleanExtra("moved", false)) {
            val again = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("moved", true)
            val ok = runCatching { startActivity(again, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()) }.isSuccess
            if (ok) return finish()
        }
        if (other != null && !prefs.getBoolean("single", false)) {
            val swapped = prefs.getBoolean("swap", false)
            val mine: View = if (swapped) pane else top
            val theirs: View = if (swapped) top else pane
            val p = object : Presentation(this, other) {
                override fun dispatchKeyEvent(e: KeyEvent): Boolean = handleKey(e) || super.dispatchKeyEvent(e)
            }
            p.setContentView(theirs)
            p.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (runCatching { p.show() }.isSuccess) {
                second = p
                setContentView(mine)
                return
            }
            detach(theirs)
        }
        val split = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        split.addView(top, LinearLayout.LayoutParams(-1, 0, 0.45f))
        split.addView(pane, LinearLayout.LayoutParams(-1, 0, 0.55f))
        setContentView(split)
    }

    // ---------- buttons ----------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean = handleKey(e) || super.dispatchKeyEvent(e)

    private fun handleKey(e: KeyEvent): Boolean {
        var code = e.keyCode
        if (prefs.getBoolean("swapAB", false)) {
            if (code == KeyEvent.KEYCODE_BUTTON_A) code = KeyEvent.KEYCODE_BUTTON_B else if (code == KeyEvent.KEYCODE_BUTTON_B) code = KeyEvent.KEYCODE_BUTTON_A
        }
        val typing = (currentFocus ?: second?.currentFocus) is EditText
        val run: () -> Unit = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> ({ pane.move(-1) })
            KeyEvent.KEYCODE_DPAD_DOWN -> ({ pane.move(1) })
            KeyEvent.KEYCODE_DPAD_LEFT -> if (typing) return false else ({ pane.move(-8) })
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (typing) return false else ({ pane.move(8) })
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> ({ if (pane.overlayOpen) pane.press() else pane.current?.open?.invoke() ?: Unit })
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> ({ goBack() })
            KeyEvent.KEYCODE_BUTTON_X -> ({ if (!pane.overlayOpen) actions() })
            KeyEvent.KEYCODE_BUTTON_Y -> ({ if (!pane.overlayOpen) mark() })
            KeyEvent.KEYCODE_BUTTON_L1 -> ({ if (!pane.overlayOpen) go(Tab.entries[(tab.ordinal + Tab.entries.size - 1) % Tab.entries.size]) })
            KeyEvent.KEYCODE_BUTTON_R1 -> ({ if (!pane.overlayOpen) go(Tab.entries[(tab.ordinal + 1) % Tab.entries.size]) })
            KeyEvent.KEYCODE_BUTTON_START -> ({ if (!pane.overlayOpen) scan() })
            KeyEvent.KEYCODE_BUTTON_SELECT -> ({ if (!pane.overlayOpen) toggleMapStyle() })
            else -> return false
        }
        if (e.action == KeyEvent.ACTION_DOWN) run()
        return true
    }

    private fun goBack() {
        val d = dir
        when {
            pane.overlayOpen -> pane.back()
            pane.marked.isNotEmpty() -> {
                pane.marked.clear()
                render(keep = true)
            }
            tab == Tab.MAP && d?.parent != null -> {
                dir = d.parent
                render()
                val i = pane.rows.indexOfFirst { it.node === d }
                if (i >= 0) pane.select(i, scroll = true)
            }
            tab == Tab.GAMES && system != null -> {
                system = null
                render()
            }
            typeFilter != null && tab == Tab.TYPES -> {
                typeFilter = null
                render()
            }
            tab != Tab.HOME -> go(Tab.HOME)
            else -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = goBack()

    private fun go(t: Tab) {
        if (working) return
        tab = t
        system = null
        typeFilter = null
        pane.marked.clear()
        render()
    }

    private fun toggleMapStyle() {
        sunburst = !sunburst
        prefs.edit().putBoolean("sunburst", sunburst).apply()
        updateTop()
    }

    private fun tapMap(n: Node) {
        if (tab != Tab.MAP || working) return
        val again = pane.current?.node === n
        if (n.isDir && again) dir = n else dir = n.parent
        render()
        val i = pane.rows.indexOfFirst { it.node === n }
        if (i >= 0) pane.select(i, scroll = true)
    }

    // ---------- work ----------

    private fun hasAccess() = accessCheck()

    companion object {
        /** Replaced by tests, which have no real Android permission to ask. */
        internal var accessCheck: () -> Boolean = { Environment.isExternalStorageManager() }
    }

    private fun refreshVolumes() {
        volumes = volumeDirs(this)
        volume = volume.coerceIn(0, volumes.size - 1)
    }

    /** Runs slow work off the screen thread, with a progress box and a stop button. */
    private fun <T> task(title: String, work: (say: (String) -> Unit) -> T, done: (T) -> Unit) {
        if (working) return
        working = true
        cancel.set(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pane.busy(title) { cancel.set(true) }
        worker.execute {
            var last = 0L
            val result = runCatching {
                work { text ->
                    val now = System.currentTimeMillis()
                    if (now - last > 150) {
                        last = now
                        runOnUiThread { if (working && !cancel.get()) pane.busy("$title\n$text") { cancel.set(true) } }
                    }
                }
            }
            runOnUiThread {
                working = false
                pane.dismiss()
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                result.onSuccess(done).onFailure {
                    render(keep = true)
                    message(it.message ?: it.javaClass.simpleName)
                }
            }
        }
    }

    private fun message(text: String, vararg options: Pair<String, () -> Unit>) = pane.menu(text, options.toList(), "Close")

    private fun confirm(text: String, yes: String, run: () -> Unit) = pane.menu(text, listOf(yes to run))

    private fun scan() {
        if (!hasAccess()) return render()
        val (name, at) = volumes.getOrNull(volume) ?: return
        task<Pair<Node, List<Change>>?>("Reading $name…", { say ->
            val tree = Scanner.scan(at, cancel) { files, bytes -> say("$files files · ${formatBytes(bytes)}") }
            if (cancel.get()) return@task null
            val file = File(filesDir, "snapshot-${at.absolutePath.hashCode()}")
            val old = Growth.load(file)
            val now = Growth.snapshot(tree)
            Growth.save(file, now)
            val grew: List<Change> = if (old.isEmpty()) emptyList() else Growth.changes(old, now)
            tree to grew
        }) { r ->
            if (r != null) {
                scans[at.absolutePath] = r.first
                changes[at.absolutePath] = r.second
                dir = r.first
                dupes = null
                photos = null
                pane.marked.clear()
            }
            render()
        }
    }

    // ---------- lists ----------

    private fun fileRow(n: Node, sub: String = n.parent?.path?.removePrefix(root?.path ?: "")?.ifEmpty { "/" } ?: "") =
        Row(n.name, sub, formatBytes(n.size), if (n.isDir) ACCENT else Category.of(n).color, n) { open(n) }

    fun render(keep: Boolean = false) {
        val at = if (keep) pane.selected else 0
        pane.tabs(Tab.entries.map { it.label }, tab.ordinal) { go(Tab.entries[it]) }
        pane.input(null)
        val volumeName = volumes.getOrNull(volume)?.first ?: "Storage"
        pane.title.text = "${tab.label} · $volumeName"
        pane.subtitle.text = "A open · X actions · Y mark · B back · L1/R1 tabs"
        var buttons = mutableListOf<Pair<String, () -> Unit>>()
        var empty = "Nothing here."
        var rows: List<Row> = emptyList()
        val tree = root

        if (!hasAccess()) {
            rows = listOf(Row("Allow access to all files", "Needed to measure and manage your storage", color = WARN) { askAccess() })
        } else if (tab == Tab.TRANSFER) {
            rows = transferRows()
            empty = "Start receiving, then open the address on the top screen on your PC or Mac."
            buttons = transferButtons()
        } else if (tab == Tab.HOME) {
            rows = homeRows()
        } else if (tab == Tab.APPS) {
            rows = appRows()
            empty = if (usageAllowed()) "No apps found." else "Allow usage access to see how much space each app takes."
            if (!usageAllowed()) buttons.add("Allow usage access" to { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) })
        } else if (tab == Tab.TRASH) {
            val items = trash.list()
            rows = items.map { t -> Row(File(t.original).name, t.original, formatBytes(t.size), DIM.toInt(), key = t.id) { trashMenu(t) } }
            empty = "The trash is empty."
            if (items.isNotEmpty()) buttons.add("Empty trash (${formatBytes(items.sumOf { it.size })})" to {
                confirm("Delete ${items.size} items for good? This cannot be undone.", "Delete for good") {
                    task("Emptying trash…", { _ -> items.forEach { trash.erase(it) } }) { render() }
                }
            })
        } else if (tree == null) {
            rows = listOf(Row("Scan $volumeName", "Reads every folder to find what takes space", color = ACCENT) { scan() })
        } else when (tab) {
            Tab.MAP -> {
                val d = dir ?: tree
                pane.title.text = "${if (d === tree) volumeName else d.name} · ${formatBytes(d.size)}"
                rows = d.children.map { fileRow(it, if (it.isDir) count(it.fileCount, "file") else formatDate(it.modified)) }
                empty = "Empty, or Android does not let apps look inside."
                buttons.add((if (sunburst) "Blocks" else "Rings") to { toggleMapStyle() })
                if (d.parent != null) buttons.add("Up" to { goBack() })
            }
            Tab.LARGEST -> rows = Analysis.largest(tree).map { fileRow(it) }
            Tab.GAMES -> {
                val library = Roms.library(tree)
                empty = "No games found. Put them in ROMs/<system> folders."
                rows = if (system == null) {
                    Roms.tips(tree).map { tip -> Row(tip.title, tip.detail, "save ~${formatBytes(tip.saves)}", WARN) { tipMenu(tip) } } +
                        library.mapIndexed { i, s ->
                            Row(s.system, count(s.games.size, "file"), formatBytes(s.size), PALETTE[i % PALETTE.size], key = s.system) {
                                system = s.system
                                render()
                            }
                        }
                } else {
                    library.firstOrNull { it.system == system }?.games?.map { fileRow(it) } ?: emptyList()
                }
                buttons.add("Back up saves" to { backUpSaves() })
            }
            Tab.CLEAN -> {
                val list = Cleanup.suggest(tree, System.currentTimeMillis(), installed(), ::apkInfo)
                suggestions = list
                pane.subtitle.text = "Suggestions only. Nothing goes until you say so."
                rows = list.map { s -> Row(s.title, "${s.risk.label} · ${count(s.nodes.size, "item")}", formatBytes(s.size), if (s.risk == Risk.SAFE) 0xFF10B981.toInt() else WARN, key = s.id) { suggestionMenu(s) } }
                empty = "Nothing obvious to clean."
            }
            Tab.TYPES -> {
                val f = typeFilter
                rows = if (f == null) {
                    Analysis.types(tree).map { t ->
                        Row(if (t.extension.isEmpty()) "(no extension)" else ".${t.extension}", count(t.count, "file"), formatBytes(t.size), ACCENT, key = "type:${t.extension}") {
                            typeFilter = t.extension
                            render()
                        }
                    }
                } else {
                    tree.files().filter { it.extension == f }.sortedByDescending { it.size }.take(500).map { fileRow(it) }.toList()
                }
            }
            Tab.DUPES -> {
                val found = dupes
                if (found == null) {
                    empty = "Finds identical files over 1 MB and compares their contents."
                    buttons.add("Find duplicates" to { findDupes(tree) })
                } else {
                    empty = "No duplicates."
                    pane.subtitle.text = "${formatBytes(found.sumOf { it.wasted })} in extra copies. A on a group marks the extras."
                    rows = found.flatMap { g ->
                        listOf(Row("${g.files.size} copies of ${g.files[0].name}", "A: mark all but the first", formatBytes(g.wasted), WARN, key = g) { markExtras(g) }) +
                            g.files.map { fileRow(it) }
                    }
                    buttons.add("Search again" to { findDupes(tree) })
                }
            }
            Tab.PHOTOS -> {
                val found = photos
                if (found == null) {
                    empty = "Finds pictures that look alike, such as bursts and resized copies."
                    buttons.add("Compare pictures" to { findPhotos(tree) })
                } else {
                    empty = "No look-alike pictures."
                    rows = found.flatMapIndexed { i, g -> g.map { fileRow(it, "Set ${i + 1} · ${it.parent?.name}") } }
                }
            }
            Tab.SEARCH -> {
                rows = Analysis.search(tree, query).map { fileRow(it) }
                empty = if (query.isEmpty()) "Type a name and press enter." else "Nothing called \"$query\"."
                pane.input("Search file and folder names") {
                    query = it
                    render()
                }
            }
            Tab.GROWTH -> {
                val list = changes[volumes[volume].second.absolutePath] ?: emptyList()
                pane.subtitle.text = "Compared with the scan before this one"
                empty = "No folder changed by 1 MB or more since the previous scan."
                rows = list.map { c ->
                    Row(c.path.substringAfterLast('/'), c.path, (if (c.delta > 0) "+" else "−") + formatBytes(kotlin.math.abs(c.delta)), if (c.delta > 0) WARN else 0xFF10B981.toInt(), tree.find(c.path), c.path) {
                        tree.find(c.path)?.let { open(it) }
                    }
                }
            }
            else -> Unit
        }

        if (tab != Tab.TRANSFER && hasAccess()) {
            if (tree != null) buttons.add("Actions" to { actions() })
            if (pane.marked.isNotEmpty()) buttons.add(0, "${pane.marked.size} marked" to { actions() })
            buttons.add("Rescan" to { scan() })
            if (volumes.size > 1) buttons.add("Switch to ${volumes[(volume + 1) % volumes.size].first}" to { switchVolume() })
        }
        pane.buttons(buttons)
        pane.show(rows, empty, at)
    }

    private fun switchVolume() {
        volume = (volume + 1) % volumes.size
        dir = root
        dupes = null
        photos = null
        system = null
        pane.marked.clear()
        if (root == null) scan() else render()
    }

    private fun gauges() = volumes.map { (name, at) ->
        val s = runCatching { StatFs(at.absolutePath) }.getOrNull()
        val total = s?.totalBytes ?: 0
        Gauge(name, total - (s?.availableBytes ?: 0), total)
    }

    private fun homeRows(): List<Row> {
        val rows = mutableListOf<Row>()
        gauges().forEachIndexed { i, g ->
            rows.add(Row(g.name, "${formatBytes(g.total - g.used)} free of ${formatBytes(g.total)}", if (i == volume) "selected" else "", PALETTE[i % PALETTE.size], key = "vol$i") {
                volume = i
                dir = root
                dupes = null
                photos = null
                if (root == null) scan() else go(Tab.MAP)
            })
        }
        fun option(title: String, sub: String, key: String, on: () -> Unit) = rows.add(Row(title, sub, "", LINE, key = key, open = on))
        option("Move to the other screen", "Swap which screen has the map and which has the list", "swap") {
            prefs.edit().putBoolean("swap", !prefs.getBoolean("swap", false)).apply()
            layoutScreens()
            render()
        }
        val single = prefs.getBoolean("single", false)
        option(if (single) "Use both screens" else "Use one screen", "Leave the other screen free for a game or video", "single") {
            prefs.edit().putBoolean("single", !single).apply()
            layoutScreens()
            render()
        }
        option("Swap A and B", if (prefs.getBoolean("swapAB", false)) "On" else "Off", "ab") {
            prefs.edit().putBoolean("swapAB", !prefs.getBoolean("swapAB", false)).apply()
            render(keep = true)
        }
        option("Test card write speed", "Writes 256 MB to the selected storage, then removes it", "speed") { speedTest() }
        option("Back up game saves", "Zips every saves and states folder into Download/OmniStorage", "backup") { backUpSaves() }
        option("Export a spreadsheet", "Every file and folder with its size, as CSV", "csv") { exportCsv() }
        return rows
    }

    private fun updateTop() {
        val tree = root
        val row = pane.current
        val node = row?.node
        top.model = when {
            tab == Tab.TRANSFER -> {
                val s = share
                val addresses = if (s.running) ShareServer.addresses().map { "http://${it.second}:${s.port}" } + "http://localhost:${s.port}  (cable with adb)" else emptyList()
                Top.Share(addresses, s.code, s.running, s.transfers.take(12).map {
                    val color = when (it.state) { "done" -> 0xFF10B981.toInt(); "stopped" -> WARN; else -> CYAN }
                    val note = "${if (it.incoming) "in" else "out"} · ${formatBytes(it.done)} of ${formatBytes(it.total)} · ${formatBytes(it.speed())}/s"
                    Bar(it.name, if (it.total > 0) it.done * 1000 / it.total else 1000, color, note)
                }.let { list -> if (list.isEmpty()) list else list + Bar("", 1000, BG, " ") })
            }
            !hasAccess() -> Top.Detail("OmniStorage", listOf("Allow \"All files access\" so the app can measure your storage.", "Nothing is uploaded anywhere."))
            tab == Tab.HOME -> {
                val cats = tree?.let { Analysis.categories(it) }.orEmpty()
                Top.Home(gauges(), cats.map { Bar(it.key.label, it.value, it.key.color) }, if (tree == null) "Scan to see what takes the space" else "What takes the space on ${volumes[volume].first}")
            }
            tab == Tab.MAP && tree != null -> Top.Map(dir ?: tree, node, sunburst)
            tab == Tab.APPS -> Top.Bars("Apps", "App, data and cache together", apps.orEmpty().map { Bar(it.name, it.total, ACCENT) }, pane.selected)
            tab == Tab.GAMES && system == null && tree != null -> {
                val lib = Roms.library(tree)
                Top.Bars("Game library", "${formatBytes(lib.sumOf { it.size })} of games", lib.mapIndexed { i, s -> Bar(s.system, s.size, PALETTE[i % PALETTE.size]) }, lib.indexOfFirst { it.system == row?.key })
            }
            node != null -> detailOf(node)
            tab == Tab.CLEAN && tree != null -> {
                val list = pane.rows.mapNotNull { r -> suggestions.firstOrNull { it.id == r.key } }
                Top.Bars("Clean up", "${formatBytes(list.sumOf { it.size })} to look at", list.map {
                    Bar(it.title, it.size, if (it.risk == Risk.SAFE) 0xFF10B981.toInt() else WARN)
                }, pane.selected)
            }
            row != null -> Top.Detail(row.title, listOfNotNull(row.sub.ifEmpty { null }, row.right.ifEmpty { null }))
            else -> Top.Detail(tab.label, listOf(when (tab) {
                Tab.DUPES -> "Identical files are found by their contents, not their names."
                Tab.PHOTOS -> "Select a picture to see it large here."
                Tab.SEARCH -> "Type on the bottom screen. The result you select shows here."
                Tab.TRASH -> "Items here still use space until the trash is emptied."
                Tab.GROWTH -> "Scan again later to see which folders grew."
                else -> ""
            }))
        }
    }

    private fun detailOf(n: Node): Top.Detail {
        val lines = mutableListOf("${formatBytes(n.size)}${if (n.isDir) " · " + count(n.fileCount, "file") else ""}", "Changed ${formatDate(n.modified)}", n.path)
        Roms.systemOf(n)?.let { lines.add("Game for $it") }
        if (Cleanup.protectedFromCleanup(n)) lines.add("Looks like a game save. It is never suggested for removal.")
        val image = if (Category.of(n) == Category.IMAGE) preview(n) else null
        val bars = if (n.isDir) n.children.take(8).mapIndexed { i, c -> Bar(c.name, c.size, PALETTE[i % PALETTE.size]) } else emptyList()
        return Top.Detail(n.name, lines, image, bars)
    }

    private var previewBitmap: Bitmap? = null

    private fun preview(n: Node): Bitmap? {
        if (n !== lastPreview) {
            lastPreview = n
            previewBitmap = decode(n.path, 900)
        }
        return previewBitmap
    }

    private fun decode(path: String, side: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        o.inSampleSize = Integer.highestOneBit((maxOf(o.outWidth, o.outHeight) / side).coerceAtLeast(1))
        o.inJustDecodeBounds = false
        BitmapFactory.decodeFile(path, o)
    }.getOrNull()

    // ---------- actions ----------

    private fun askAccess() {
        val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        runCatching { startActivity(own) }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }

    private fun open(n: Node) {
        if (n.isDir) {
            tab = Tab.MAP
            dir = n
            render()
            return
        }
        pane.menu("${n.name}\n${formatBytes(n.size)}", nodeActions(listOf(n)))
    }

    private fun openFile(n: Node) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(OpenProvider.uri(n.file), OpenProvider.typeOf(n.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(i) }.onFailure { message("No app can open this file.") }
    }

    /** The marked entries, or else the selected one. */
    private fun chosen(): List<Node> {
        val marked = pane.marked.filterIsInstance<Node>()
        return marked.ifEmpty { listOfNotNull(pane.current?.node) }
    }

    private fun actions() {
        val list = chosen()
        if (list.isEmpty()) return
        val heading = if (list.size == 1) "${list[0].name}\n${formatBytes(list[0].size)}" else "${list.size} items · ${formatBytes(list.sumOf { it.size })}"
        pane.menu(heading, nodeActions(list))
    }

    private fun mark() {
        val row = pane.current ?: return
        val node = row.node ?: return
        if (!pane.marked.remove(node)) pane.marked.add(node)
        val i = pane.selected
        render(keep = true)
        pane.select((i + 1).coerceAtMost(pane.rows.size - 1), scroll = true)
    }

    private fun nodeActions(list: List<Node>): List<Pair<String, () -> Unit>> {
        val out = mutableListOf<Pair<String, () -> Unit>>()
        val one = list.singleOrNull()
        if (one != null && !one.isDir) out.add("Open" to { openFile(one) })
        if (one != null) {
            out.add("Show in map" to {
                tab = Tab.MAP
                dir = one.parent
                render()
                val i = pane.rows.indexOfFirst { it.node === one }
                if (i >= 0) pane.select(i, scroll = true)
            })
        }
        if (volumes.size > 1) {
            val to = (volume + 1) % volumes.size
            out.add("Move to ${volumes[to].first}" to { move(list, to) })
        }
        out.add("Move to trash" to { remove(list, forGood = false) })
        out.add("Delete for good" to {
            confirm("Delete ${list.size} item(s), ${formatBytes(list.sumOf { it.size })}, for good? This cannot be undone.", "Delete for good") { remove(list, forGood = true) }
        })
        return out
    }

    private fun remove(list: List<Node>, forGood: Boolean) {
        task(if (forGood) "Deleting…" else "Moving to trash…", { say ->
            val done = ArrayList<Node>()
            for (n in list) {
                if (cancel.get()) break
                say(n.name)
                if (isProtected(n.path, rootPaths)) continue
                val ok = if (forGood) n.file.deleteRecursively() else trash.put(n.file, n.size)
                if (ok) done.add(n)
            }
            done
        }) { done ->
            forget(done)
            val failed = list.size - done.size
            if (failed > 0) message("$failed item(s) could not be removed. Android protects some folders.")
        }
    }

    private fun forget(done: List<Node>) {
        done.forEach { gone ->
            if (dir === gone) dir = gone.parent
            gone.detach()
        }
        pane.marked.clear()
        val paths = done.map { it.path }.toSet()
        dupes = dupes?.map { g -> g.copy(files = g.files.filter { it.parent != null && it.path !in paths }) }?.filter { it.files.size > 1 }
        photos = photos?.map { g -> g.filter { it.parent != null } }?.filter { it.size > 1 }
        render(keep = true)
    }

    private fun move(list: List<Node>, to: Int) {
        val from = volumes[volume].second.absolutePath
        val dest = volumes[to].second
        val total = list.sumOf { it.size }
        val free = runCatching { StatFs(dest.absolutePath).availableBytes }.getOrDefault(0)
        if (total > free) return message("Not enough room: ${formatBytes(total)} to move, ${formatBytes(free)} free.")
        task("Moving to ${volumes[to].first}…", { say ->
            val done = ArrayList<Node>()
            var copied = 0L
            var failure: String? = null
            for (n in list) {
                if (cancel.get()) break
                if (isProtected(n.path, rootPaths)) continue
                runCatching {
                    Mover.move(n.file, Mover.target(n.file, from, dest.absolutePath)) {
                        if (cancel.get()) throw java.io.IOException("Stopped. The file being copied stays where it was.")
                        copied += it
                        say("${formatBytes(copied)} of ${formatBytes(total)}\n${n.name}")
                    }
                }.onSuccess { done.add(n) }.onFailure { failure = it.message }
            }
            done to failure
        }) { (done, failure) ->
            scans.remove(dest.absolutePath)
            forget(done)
            failure?.let { message(it) }
        }
    }

    private fun suggestionMenu(s: Suggestion) {
        val names = s.nodes.take(3).joinToString("\n") { it.name }
        pane.menu("${s.title}\n${s.detail}\n$names${if (s.nodes.size > 3) "\n…" else ""}", listOf(
            "Move all ${s.nodes.size} to trash" to { remove(s.nodes, forGood = false) },
            "Mark them to check one by one" to {
                pane.marked.clear()
                pane.marked.addAll(s.nodes)
                pane.show(s.nodes.map { fileRow(it) }, "")
                pane.title.text = s.title
            },
        ))
    }

    private fun tipMenu(tip: RomTip) {
        pane.menu("${tip.title}\n${tip.detail}", listOf("Show the files" to {
            pane.show(tip.nodes.map { fileRow(it) }, "")
            pane.title.text = tip.title
        }))
    }

    private fun trashMenu(t: Trashed) {
        pane.menu("${File(t.original).name}\n${t.original}", listOf(
            "Put back" to {
                if (trash.restore(t)) {
                    scans.clear()
                    render(keep = true)
                } else message("Could not put it back: something with that name is already there.")
            },
            "Delete for good" to {
                trash.erase(t)
                render(keep = true)
            },
        ))
    }

    private fun findDupes(tree: Node) = task("Comparing files…", { say ->
        Duplicates.find(tree, cancel = cancel) { done, total -> say("$done of $total") }
    }) {
        dupes = it
        render()
    }

    private fun markExtras(g: DupeGroup) {
        pane.marked.addAll(g.files.drop(1).filterNot { Cleanup.protectedFromCleanup(it) })
        render(keep = true)
    }

    private fun findPhotos(tree: Node) = task("Comparing pictures…", { say ->
        val all = tree.files().filter { Category.of(it) == Category.IMAGE && it.extension != "svg" && it.size > 20_000 }.sortedByDescending { it.modified }.take(4000).toList()
        val hashes = ArrayList<Pair<Node, Long>>()
        for ((i, n) in all.withIndex()) {
            if (cancel.get()) break
            say("${i + 1} of ${all.size}")
            val small = decode(n.path, 64) ?: continue
            val tiny = Bitmap.createScaledBitmap(small, 9, 8, true)
            val grey = IntArray(72) {
                val c = tiny.getPixel(it % 9, it / 9)
                ((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000
            }
            hashes.add(n to PhotoHash.dhash(grey))
        }
        PhotoHash.groups(hashes)
    }) {
        photos = it
        render()
    }

    private fun speedTest() {
        val (name, at) = volumes[volume]
        if (StatFs(at.absolutePath).availableBytes < 400L shl 20) return message("Needs 400 MB free.")
        task("Writing to $name…", { _ -> SpeedTest.run(at) }) {
            render(keep = true)
            message("$name writes at ${"%.0f".format(it.writeMBs)} MB/s.\n(Reading back is not measured: Android would answer from memory.)")
        }
    }

    private fun backUpSaves() {
        val tree = root ?: return message("Scan this storage first.")
        val folders = SaveBackup.folders(tree)
        if (folders.isEmpty()) return message("No saves or states folders found.")
        val zip = File(out, "saves-${volumes[volume].first.filter { it.isLetterOrDigit() }}-${System.currentTimeMillis() / 1000}.zip")
        task("Backing up saves…", { _ -> SaveBackup.zip(folders, tree.path, zip) }) {
            render(keep = true)
            message("$it files from ${folders.size} folders saved to\n${zip.path}\nSaves kept inside Android/data cannot be read by other apps and are not included.")
        }
    }

    private fun exportCsv() {
        val tree = root ?: return message("Scan this storage first.")
        val file = File(out, "storage-${System.currentTimeMillis() / 1000}.csv")
        task("Writing the spreadsheet…", { _ ->
            file.parentFile?.mkdirs()
            file.writeText(Analysis.csv(tree))
        }) {
            render(keep = true)
            message("Saved to\n${file.path}")
        }
    }

    // ---------- apps ----------

    private fun usageAllowed(): Boolean {
        val ops = getSystemService(android.app.AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow("android:get_usage_stats", Process.myUid(), packageName) == android.app.AppOpsManager.MODE_ALLOWED
    }

    private fun appRows(): List<Row> {
        if (!usageAllowed()) return emptyList()
        val list = apps ?: run {
            val stats = getSystemService(StorageStatsManager::class.java)
            packageManager.getInstalledApplications(0).mapNotNull { a ->
                runCatching {
                    val s = stats.queryStatsForPackage(StorageManager.UUID_DEFAULT, a.packageName, Process.myUserHandle())
                    AppSize(packageManager.getApplicationLabel(a).toString(), a.packageName, s.appBytes, s.dataBytes - s.cacheBytes, s.cacheBytes)
                }.getOrNull()
            }.filter { it.total > 1L shl 20 }.sortedByDescending { it.total }.also { apps = it }
        }
        return list.map { a ->
            Row(a.name, "app ${formatBytes(a.app)} · data ${formatBytes(a.data)} · cache ${formatBytes(a.cache)}", formatBytes(a.total), ACCENT, key = a.pkg) {
                pane.menu("${a.name}\n${formatBytes(a.total)}", listOf(
                    "Uninstall" to { runCatching { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.pkg}"))) } },
                    "Open its settings (clear cache there)" to { runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))) } },
                ))
            }
        }
    }

    private fun installed(): Map<String, Long> = packageManager.getInstalledPackages(0).associate { it.packageName to it.longVersionCode }

    private val apkCache = HashMap<String, Pair<String, Long>?>()

    private fun apkInfo(n: Node): Pair<String, Long>? = apkCache.getOrPut("${n.path}:${n.size}") {
        runCatching { packageManager.getPackageArchiveInfo(n.path, 0)?.let { it.packageName to it.longVersionCode } }.getOrNull()
    }

    // ---------- transfer ----------

    private fun transferRows(): List<Row> = share.messages.asReversed().map { m ->
        Row(m.text.replace('\n', ' '), if (m.fromThor) "from the Thor" else "from your computer", "", if (m.fromThor) ACCENT else CYAN, key = m.id) {
            pane.menu(m.text.take(400), buildList {
                add("Copy" to { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("message", m.text)) })
                Regex("https?://\\S+").find(m.text)?.let { link ->
                    add("Open the link" to { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.value))) }; Unit })
                }
            })
        }
    }

    private fun transferButtons(): MutableList<Pair<String, () -> Unit>> {
        val s = share
        pane.subtitle.text = if (s.running) "Receiving is on, also while you use other apps" else "Your home network or a USB cable. Nothing goes online."
        val buttons = mutableListOf<Pair<String, () -> Unit>>()
        if (!s.running) {
            buttons.add("Start receiving" to { startSharing() })
        } else {
            pane.input("Message to your computer") {
                share.send(it)
                render()
            }
            buttons.add("Send" to {
                share.send(pane.typed())
                render()
            })
            buttons.add("Send clipboard" to {
                val clip = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                if (clip.isNullOrBlank()) message("The clipboard is empty.") else {
                    share.send(clip)
                    render()
                }
            })
            buttons.add("Stop" to {
                stopService(Intent(this, ShareService::class.java))
                share.stop()
                render()
            })
        }
        return buttons
    }

    private fun startSharing() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        runCatching {
            share.start()
            startForegroundService(Intent(this, ShareService::class.java))
        }.onFailure { message("Could not start: ${it.message}") }
        render()
    }
}

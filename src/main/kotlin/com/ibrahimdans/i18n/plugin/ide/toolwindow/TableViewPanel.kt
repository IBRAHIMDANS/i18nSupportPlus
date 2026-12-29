package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.history.GitStaleKeys
import com.ibrahimdans.i18n.plugin.history.GitStaleTranslations
import com.ibrahimdans.i18n.plugin.history.KeyFreshness
import com.ibrahimdans.i18n.plugin.ide.inspection.UntranslatedValueInspection
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.usages.KeyUsageCounts
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.review.ShownReview
import com.ibrahimdans.i18n.plugin.review.ui.ReviewCell
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.table.JBTable
import com.intellij.util.messages.MessageBusConnection
import java.awt.BorderLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.RowSorter
import javax.swing.SortOrder
import javax.swing.event.ChangeEvent
import javax.swing.event.ListSelectionEvent
import javax.swing.event.TableColumnModelEvent
import javax.swing.event.TableColumnModelListener
import javax.swing.table.TableRowSorter

/**
 * Panel displaying translations in a flat table format.
 * Columns: "Key" + one column per visible locale, the reference first, + "Usage", with a "Namespace" column in
 * front of the key while the rows span several namespaces (see
 * [TableViewModel.showsNamespaceColumn]). The key cell always holds the full key, prefix
 * included — every action reads it from there — and only *displays* it without the prefix
 * when the Namespace column or the Namespace filter carries it: under *All namespaces* the rows used to run as one
 * flow of `auth:…`, `common:…` with nothing marking where one namespace ended.
 * Includes a namespace combo box to filter rows by namespace prefix, and a status combo keeping
 * only the keys missing or empty in a shown locale, or found unused by the last scan. *Open file* keeps
 * the keys the code file open in the editor uses, see [OpenFileKeys].
 *
 * Every cell state is written out — an icon and a word — and only *then* tinted: a background
 * shade was the sole carrier of "missing" and "empty", which a greyscale screen, a colour
 * vision deficiency or a theme flattening both turns into three states that read as one.
 *
 * Locale cells are editable in place, see [TranslationTableModel]; double-clicking the read-only
 * key column opens the edit dialog. The keyboard is a spreadsheet's, see [TableKeyboard].
 * Right-clicking a row or the header opens the menus of [TableContextMenu]; the locales hidden
 * from the header are kept in the workspace, per module, by [ToolWindowViewState]. Counting the
 * usages is [TableUsageScan], started by [com.ibrahimdans.i18n.plugin.ide.actions.ScanOrphanKeysAction]
 * from the tool window toolbar.
 *
 * Where the module has a `.i18n-reviews/` folder, each locale cell carries its review — icon and
 * tooltip, see [ReviewBadge] — read against the source text the key holds now in the reference
 * locale, taken from the row even when its column is hidden. The reviews are read again on
 * [ReviewStore.CHANGED]. Without the folder the table is the one it always was. Git history is
 * never waited for: the load takes what is known, and loads again when a background read ends
 * ([GitStaleTranslations.READ]), so that a translation found stale there shows by itself.
 *
 * When [moduleConfig] is non-null, only translations from that module are shown.
 */
class TableViewPanel(private val project: Project, private val moduleConfig: ModuleConfig? = null) : JPanel(BorderLayout()) {

    private val viewModel = TableViewModel()

    /** Where the hidden locales outlive the panel; `moduleConfig == null` is the project scope. */
    private val viewState = ToolWindowViewState.getInstance(project)
    private val tableModel = TranslationTableModel(
        leadingColumns = { leadingColumns },
        // moduleConfig is mandatory here: it scopes the write to the same module
        // the rows were loaded from (see TableViewModel.saveValue).
        save = { key, locale, value -> viewModel.saveValue(project, key, locale, value, moduleConfig) },
        onSaved = { key, locale, value ->
            // Keep the row cache in sync so filtering/rebuilds show the new value.
            allRows = allRows.map {
                if (it.key == key) it.copy(values = it.values + (locale to value), fuzzy = it.fuzzy - locale) else it
            }
        },
        onFailed = { key, locale ->
            Messages.showErrorDialog(
                project,
                PluginBundle.message("toolwindow.table.edit.failed", key, locale),
                PluginBundle.message("toolwindow.table.edit.failed.title")
            )
        },
    )
    private val table = JBTable(tableModel)

    /** Every locale the module owns, whether shown or not, the reference first. */
    private var locales: List<String> = emptyList()

    /**
     * The locales the user hid from the header menu, restricted to [locales] once loaded.
     * The saved set is the reference: see [refresh] for why this one is never written back as is.
     */
    private var hiddenLocales: Set<String> = viewState.hiddenLocales(moduleConfig)

    /** The locales currently laid out as columns, i.e. [locales] minus [hiddenLocales]. */
    private var shownLocales: List<String> = emptyList()

    /**
     * How many columns precede the locales: the key alone, or Namespace + Key. Every column
     * index of the panel derives from it, so laying the Namespace column out or not moves
     * nothing else.
     */
    private var leadingColumns: Int = 1
    private val keyColumn: Int get() = leadingColumns - 1

    private var allRows: List<TranslationRow> = emptyList()
        set(value) {
            field = value
            rowsByKey = value.associateBy { it.key }
        }

    /** [allRows] by key: where a cell finds its row's source text, whatever locales are shown. */
    private var rowsByKey: Map<String, TranslationRow> = emptyMap()

    /** The configuration the rows were loaded under; what the default group is called depends on it. */
    private var config: Config = Config()

    /** The locale laid out first, which the *Same as reference* filter compares with; resolved at each load. */
    private var referenceLocale: String? = null

    /** The sources the rows were read from; whether the default group has a namespace to name depends on them. */
    private var sources: List<LocalizationSource> = emptyList()
    private var currentFilter: String = ""

    /** True while a rebuild waits for the cell edit in progress to end, see [applyFilters]. */
    private var rebuildPending = false

    /**
     * Where the module's reviews folder hangs, resolved at each load; replaced by tests, whose
     * project-relative paths are not where a light fixture keeps its files.
     */
    internal var resolveReviewRoot: () -> VirtualFile? = { viewModel.reviewRoot(project, moduleConfig) }

    /** Counts the usages of the rows, off the EDT; replaced by tests to fail or be interrupted. */
    internal var countUsages: (List<TranslationRow>) -> List<TranslationRow> =
        { rows -> KeyUsageCounts.count(project, rows, moduleConfig) }
    private var reviewRoot: VirtualFile? = null

    /** The reviews of the loaded locales; [TableReviews.OFF] while the module has no reviews folder. */
    private var reviews: TableReviews = TableReviews.OFF

    /** What git history found stale at the last load, kept when only the reviews are read again. */
    @Volatile
    private var gitStaleCells: Map<String, Map<String, KeyFreshness>> = emptyMap()

    /** Listens to [ReviewStore.CHANGED] and [GitStaleTranslations.READ] while the panel is on screen, see [addNotify]. */
    private var reviewConnection: MessageBusConnection? = null

    /**
     * Empties the tool window's search field, which owns the query: the field then filters the
     * table back through its usual path. Set by the tool window; a lone panel has no field.
     */
    var onClearSearch: () -> Unit = {}

    /** Loads started by [refresh] and not finished yet; the table paints busy while any is. */
    private var loading: Int = 0

    /** Loads are numbered in the order they start: two may run at once and end in the other order. */
    private var startedLoad = 0
    private var appliedLoad = 0

    /** Counts the usages of [allRows]; [countUsages] is read when the count runs, so a test can replace it. */
    private val usageScan = TableUsageScan(project, { allRows }, { countUsages(it) }) { scanned ->
        // Merge scanned usage counts back into allRows, preserving original order
        val usageByKey = scanned.associate { it.key to it.usageCount }
        allRows = allRows.map { row ->
            row.copy(usageCount = usageByKey[row.key] ?: row.usageCount)
        }
        applyFilters()
    }

    /** True while a usage scan is running, so the action does not queue a second one. */
    val isScanning: Boolean get() = usageScan.isScanning

    /** The keys the *Open file* filter keeps, read when it is ticked, the rows are loaded or another file is selected. */
    private val openFileKeys = OpenFileKeys(project, moduleConfig, { allRows }, ::applyFilters)

    private val filters = TableFilters(viewModel, { config }, { sources }, { allRows }, { openFileKeys.read() }, ::applyFilters)

    /**
     * The Namespace and Status filters. Laid out above the table, unless the tool window lends it
     * a place in its own top bar — see [ShellContent.fitToWidth] — and gives it back with
     * [dockFilterBar].
     */
    internal val filterBar: JComponent = filters.bar

    /** The row and header menus; they read the panel through [TableMenuHost], its state staying private. */
    private val menus = TableContextMenu(project, moduleConfig, viewModel, object : TableMenuHost {
        override val table: JTable get() = this@TableViewPanel.table
        override val keyColumn: Int get() = this@TableViewPanel.keyColumn
        override val usageColumn: Int get() = leadingColumns + shownLocales.size
        override val locales: List<String> get() = this@TableViewPanel.locales
        override val shownLocales: List<String> get() = this@TableViewPanel.shownLocales
        override val hiddenLocales: Set<String> get() = this@TableViewPanel.hiddenLocales
        override val rows: List<TranslationRow> get() = allRows
        override val reviews: TableReviews get() = this@TableViewPanel.reviews
        override val reviewRoot: VirtualFile? get() = this@TableViewPanel.reviewRoot
        override fun localeAt(column: Int): String? = this@TableViewPanel.localeAt(column)
        override fun sourceText(key: String): String? = this@TableViewPanel.sourceText(key)
        override fun toggleLocale(locale: String) = this@TableViewPanel.toggleLocale(locale)
        override fun refresh() = this@TableViewPanel.refresh()
        override fun reloadReviews() = this@TableViewPanel.reloadReviews()
    })

    private val scrollPane = JScrollPane(table)

    /** The widths the user dragged, by column name: a reload keeps them over the automatic layout. */
    private val draggedWidths = mutableMapOf<String, Int>()

    private fun stretchLocales() =
        stretchLocaleColumns(table, leadingColumns, shownLocales.size, scrollPane.viewport.width) {
            tableModel.getColumnName(it.modelIndex) in draggedWidths
        }

    init {
        // Not AUTO_RESIZE_ALL_COLUMNS: that split the viewport in equal shares, so the key
        // column — the longest text of the table — got no more room than "Usage". Columns now
        // keep the widths TableViewModel.columnWidths gives them, stay draggable, and the
        // table scrolls sideways instead of crushing every column past the fourth locale. What
        // the viewport has left goes to the values: see [stretchLocaleColumns].
        table.autoResizeMode = JTable.AUTO_RESIZE_OFF
        // Cell rather than row selection: which *column* is selected is what tells Enter
        // whether to start the in-place editor and F4 which locale's file to open. With row
        // selection alone JTable reports no column at all, and both would have to guess.
        table.cellSelectionEnabled = true
        // A column's place on screen tells its locale: once dragged, the right-click acted on another one's
        // value. A reload put the columns back in order anyway.
        table.tableHeader.reorderingAllowed = false
        table.columnModel.addColumnModelListener(object : TableColumnModelListener {
            override fun columnMarginChanged(e: ChangeEvent) {
                // Set only while a header border is dragged: the layout's own widths are not the user's.
                val column = table.tableHeader.resizingColumn ?: return
                draggedWidths[tableModel.getColumnName(column.modelIndex)] = column.width
            }

            override fun columnAdded(e: TableColumnModelEvent) = Unit
            override fun columnRemoved(e: TableColumnModelEvent) = Unit
            override fun columnMoved(e: TableColumnModelEvent) = Unit
            override fun columnSelectionChanged(e: ListSelectionEvent) = Unit
        })
        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                // Only the read-only key column opens the edit dialog: on locale
                // columns a double-click starts the in-place cell editor instead.
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1 && table.columnAtPoint(e.point) in 0 until leadingColumns) {
                    menus.editSelectedRow()
                }
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) menus.showRowMenu(e)
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) menus.showRowMenu(e)
            }
        })
        table.tableHeader.addMouseListener(object : MouseAdapter() {
            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) menus.showLocaleMenu(e)
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) menus.showLocaleMenu(e)
            }
        })
        // The Usage header, the one place that says the column waits for a scan, says how to run it.
        table.tableHeader.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val header = table.tableHeader
                val onUsage = header.columnAtPoint(e.point) == table.columnCount - 1
                header.toolTipText = if (onUsage && !usageScanned) PluginBundle.message("toolwindow.table.usage.not.scanned") else null
            }
        })
        installShowMenuShortcut(table) { menus.showSelectionMenu() }
        TableKeyboard.install(table, { tableModel.isCellEditable(0, it) }, menus::editSelectedRow, menus::openSelectedRowFile)

        // Set to null when the edit ends, committed or cancelled. Rebuilt later: the table is still
        // removing its editor, and Tab or Enter have yet to move the selection.
        table.addPropertyChangeListener("tableCellEditor") {
            if (it.newValue == null && rebuildPending) {
                ApplicationManager.getApplication().invokeLater({ if (rebuildPending) applyFilters() }, project.disposed)
            }
        }

        add(filterBar, BorderLayout.NORTH)
        scrollPane.viewport.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = stretchLocales()
        })
        add(scrollPane, BorderLayout.CENTER)
        updateEmptyText()
    }

    /** True while a load started by [refresh] is not applied yet; for the tests. */
    internal val isLoading: Boolean get() = loading > 0

    /**
     * True once a scan has counted the keys: until then the Usage column has nothing to show, and
     * its header says so — see [rebuildTable]. A key added after a scan still reads "Not scanned"
     * on its own row, where it tells that row apart from the others.
     */
    internal val usageScanned: Boolean
        get() = allRows.any { viewModel.usageStatus(it.usageCount) != UsageStatus.NOT_SCANNED }

    /** The width the header of view column [index] needs to show its text whole, margin included. */
    internal fun headerWidth(index: Int): Int = headerWidth(table, index)

    /** The Usage column's width; for the tests. */
    internal fun usageColumnWidth(): Int =
        table.columnModel.columns.toList().lastOrNull()?.preferredWidth ?: 0

    /** The header text of the Usage column, as drawn; for the tests. */
    internal fun usageHeader(): String? =
        table.columnModel.columns.toList().lastOrNull()?.headerValue?.toString()

    /** Puts [filterBar] back above the table, wherever it was lent. */
    internal fun dockFilterBar() {
        if (filterBar.parent === this) return
        add(filterBar, BorderLayout.NORTH)
        revalidate()
        repaint()
    }

    /**
     * Reloads translation data and rebuilds the table, keeping the usage counts already found
     * for the keys that are still there (see [TableViewModel.mergeUsages]).
     *
     * This is what [TranslationChangeWatcher] runs after every translation file change, the
     * table's own edits included, so dropping the counts here threw away the scan at the first
     * corrected value. The toolbar Refresh button lands here too and keeps them as well, on
     * purpose: it reloads the *translation files*, while a count reflects the *source code*,
     * which only a scan reads. Starting the counts over is the Scan action's job — it recounts
     * every key — so Refresh does not need a second meaning, and the watcher and the button
     * cannot disagree about what the Usage column shows.
     *
     * [load] is the reading shared with the other views when they are reloaded together.
     */
    fun refresh(load: TranslationLoad = TranslationLoad(project, moduleConfig)) {
        setLoading(+1)
        val number = ++startedLoad
        ApplicationManager.getApplication().executeOnPooledThread {
            // A failed or cancelled load must not leave the table painting busy for good.
            try {
                load(number, load)
            } finally {
                ApplicationManager.getApplication().invokeLater { setLoading(-1) }
            }
        }
    }

    /**
     * Counted rather than flagged: the watcher and the toolbar can start a second load before
     * the first ends, and the first to finish must not clear the busy state of the other.
     * Runs on the EDT, where [refresh] is called.
     */
    private fun setLoading(delta: Int) {
        loading += delta
        table.setPaintBusy(loading > 0)
        updateEmptyText()
    }

    private fun load(number: Int, load: TranslationLoad) {
        val rows = viewModel.loadRows(project, moduleConfig, load)
        config = Settings.getInstance(project).config()
        val reference = ReferenceLocale.of(moduleConfig, config, load.locales)
        // The text the others are read against leads, next to the key; the others keep their order.
        val discovered = load.locales.sortedBy { it != reference }
        locales = discovered
        val namespaces = viewModel.namespaceFilters(rows)
        val root = resolveReviewRoot()
        val loadedSources = TranslationDataLoader.findSources(project, moduleConfig)
        val gitStale = GitStaleKeys.cachedStaleByLocale(project, loadedSources)
        val loadedReviews = viewModel.loadReviews(project, root, discovered, config, moduleConfig, gitStale) { rowsByKey[it] }

        ApplicationManager.getApplication().invokeLater {
            // A load started later is already shown: this one read older files.
            if (number < appliedLoad) return@invokeLater
            appliedLoad = number
            gitStaleCells = gitStale
            sources = loadedSources
            referenceLocale = reference
            reviewRoot = root
            reviews = loadedReviews
            filters.updateStatusEntries(reviews)
            // Merged on the EDT, where the in-place edit and the scan also write allRows:
            // reading it from the pooled thread could merge against a stale list.
            allRows = viewModel.mergeUsages(rows, allRows)
            // Restricted to the locales loaded now, for this load only — never written back:
            // a locale missing for one reload (a file being renamed, a branch switch) would
            // lose its hidden state for good. Read from the saved set each time, so it is
            // hidden again the moment it comes back.
            hiddenLocales = viewModel.hiddenAmong(discovered, viewState.hiddenLocales(moduleConfig))
            filters.resetUnavailableStatus()
            filters.updateNamespaces(namespaces)
            if (filters.openFileOnly) openFileKeys.read() else applyFilters()
        }
    }

    /**
     * Applies a text filter to the table without reloading translation data.
     * Pass an empty string to clear the filter.
     */
    fun applyFilter(query: String) {
        currentFilter = query
        applyFilters()
    }

    private fun applyFilters() {
        // A rebuild drops the cell editor and what is typed in it. The rows loaded meanwhile are
        // kept in [allRows], so the rebuild run when the edit ends shows the newest ones.
        rebuildPending = table.isEditing
        if (rebuildPending) return
        val shown = viewModel.visibleLocales(locales, hiddenLocales)
        // The inspection profile is read only for the filter that needs it.
        val same = if (filters.status != StatusFilter.SAME_AS_REFERENCE) SameAsReference()
        else SameAsReference(referenceLocale, UntranslatedValueInspection.ignoredValuesOf(project))
        val filtered = viewModel.visibleRows(
            allRows, currentFilter, filters.namespace, filters.status, shown, reviews, config::parentLocale, same,
            onlyKeys = if (filters.openFileOnly) openFileKeys.keys.orEmpty() else null,
        )
        val withNamespace = viewModel.showsNamespaceColumn(filters.namespace, viewModel.namespaceFilters(allRows))
        rebuildTable(filtered, shown, withNamespace)
        updateEmptyText()
    }

    /**
     * What the table says when it shows no row: that it is loading, that the filters match
     * nothing — naming them, with a link clearing them all — or that there is no key at all.
     * Swing's generic text told none of these apart.
     */
    private fun updateEmptyText() =
        filters.describeEmpty(table.emptyText, currentFilter, loading > 0, allRows.isNotEmpty(), openFileKeys, ::clearFilters)

    /**
     * Back to every namespace, every status and no query; each combo's listener re-applies the
     * filters, and the search field re-applies the query. Internal for the tests: the empty text
     * keeps the link's listener out of reach.
     */
    internal fun clearFilters() {
        filters.clear()
        if (currentFilter.isNotEmpty()) onClearSearch()
    }

    /** The status filters the combo offers right now; for the tests. */
    internal fun statusFilterEntries(): List<StatusFilter> = filters.statusEntries()

    /**
     * Lays [rows] out anew, keeping the user's sort, the selected cells and the scroll position.
     * All three are kept by key and column name: a reload moves rows, and adds or removes locales.
     */
    private fun rebuildTable(rows: List<TranslationRow>, locales: List<String>, withNamespace: Boolean = false) {
        // Read before the new data replaces them. The default sort is not kept: it follows the columns.
        val userSort = table.rowSorter?.sortKeys.orEmpty()
            .takeIf { it != defaultSortKeys(leadingColumns) }.orEmpty()
            .map { tableModel.getColumnName(it.column) to it.sortOrder }
        val selectedKeys = leadLast(table.selectedRows, table.selectionModel.leadSelectionIndex)
            .map { table.getValueAt(it, keyColumn) }
        val selectedColumns = leadLast(table.selectedColumns, table.columnModel.selectionModel.leadSelectionIndex)
            .map { table.getColumnName(it) }
        val position = scrollPane.viewport.viewPosition

        shownLocales = locales
        leadingColumns = if (withNamespace) 2 else 1
        val columnNames = viewModel.columnNames(locales, withNamespace).toTypedArray()
        val data = rows.map { viewModel.rowCells(it, locales, withNamespace, config).toTypedArray() }.toTypedArray()

        tableModel.setDataVector(data, columnNames)

        layOutColumns(table, leadingColumns, locales.size, withNamespace, usageScanned, viewModel, ::cellReview, ::cellInherited,
            namespaceNamed = filters.namespace is NamespaceFilter.Named, fuzzy = ::cellFuzzy)
        // Marked on the header alone: the model's column names are the locales the cells are written to.
        referenceLocale?.takeIf { it in locales }?.let {
            table.columnModel.getColumn(leadingColumns + locales.indexOf(it)).headerValue = PluginBundle.message("toolwindow.stats.column.reference", it)
        }
        table.columnModel.columns.toList().forEach { column ->
            draggedWidths[tableModel.getColumnName(column.modelIndex)]?.let { column.preferredWidth = it }
        }
        stretchLocales()

        val sorter = TableRowSorter(tableModel)
        table.rowSorter = sorter
        if (tableModel.columnCount > 0) {
            // Namespace first, then the full key: the rows of one namespace stay together, and
            // that is what lets the column read as group boundaries rather than as a label.
            if (withNamespace) sorter.setComparator(0, viewModel.namespaceOrder(config))
            sorter.sortKeys = userSort
                .mapNotNull { (name, order) -> columnNames.indexOf(name).takeIf { it >= 0 }?.let { RowSorter.SortKey(it, order) } }
                .ifEmpty { defaultSortKeys(leadingColumns) }
        }

        table.clearSelection()
        val rowByKey = (0 until table.rowCount).associateBy { table.getValueAt(it, keyColumn) }
        selectedKeys.mapNotNull { rowByKey[it] }.forEach { table.addRowSelectionInterval(it, it) }
        selectedColumns.map { columnNames.indexOf(it) }.filter { it >= 0 }.forEach { table.addColumnSelectionInterval(it, it) }
        scrollPane.viewport.viewPosition = position
    }

    private fun defaultSortKeys(leading: Int): List<RowSorter.SortKey> =
        (0 until leading).map { RowSorter.SortKey(it, SortOrder.ASCENDING) }

    /** [indices] with [lead] at the end: the interval added last is the one the keyboard moves from. */
    private fun leadLast(indices: IntArray, lead: Int): List<Int> = indices.sortedBy { it == lead }

    /**
     * The key of the selected row, the first of several; null when none is. Setting it brings its row in
     * sight, on the column already selected; a row selected among others leaves them selected, and a key
     * the filters hide changes nothing.
     */
    internal var selectedKey: String?
        get() = table.selectedRow.takeIf { it >= 0 }?.let { table.getValueAt(it, keyColumn) as? String }
        set(key) {
            val row = (0 until table.rowCount).firstOrNull { table.getValueAt(it, keyColumn) == key } ?: return
            if (table.isRowSelected(row)) table.scrollRectToVisible(table.getCellRect(row, keyColumn, true))
            else table.changeSelection(row, table.selectedColumn.takeIf { it >= 0 } ?: keyColumn, false, false)
        }

    /** The locale [column] displays, or null when it is a leading or the usage column. */
    private fun localeAt(column: Int): String? = shownLocales.getOrNull(column - leadingColumns)

    /** The locale the cell at the view [row] and [column] reads its value from, or null. */
    private fun cellInherited(row: Int, column: Int): String? {
        val locale = localeAt(column) ?: return null
        val key = table.getValueAt(row, keyColumn) as? String ?: return null
        return rowsByKey[key]?.let { viewModel.inheritedFrom(it, locale, config::parentLocale) }
    }

    /** Whether the cell at the view [row] and [column] holds a fuzzy draft. */
    private fun cellFuzzy(row: Int, column: Int): Boolean {
        val locale = localeAt(column) ?: return false
        val key = table.getValueAt(row, keyColumn) as? String ?: return false
        return locale in rowsByKey[key]?.fuzzy.orEmpty()
    }

    // ── Reviews ───────────────────────────────────────────────────────────────

    /** The review of the cell at the view [row] and [column], holding [raw]; none where reviews are off. */
    private fun cellReview(row: Int, column: Int, raw: String): CellReview {
        if (!reviews.enabled) return CellReview.NONE
        val locale = localeAt(column) ?: return CellReview.NONE
        val key = table.getValueAt(row, keyColumn) as? String ?: return CellReview.NONE
        val source = sourceText(key)
        val shown = reviews.shownOf(key, locale, raw, source)
        return if (shown == ShownReview.NONE) CellReview.NONE else CellReview(shown, reviews.reviewOf(key, locale), source)
    }

    /** The text [key] holds now in the reference locale, read from its row: its column may be hidden. */
    private fun sourceText(key: String): String? = reviews.sourceText(rowsByKey[key])

    /** The locale cells of the selection a review decision applies to; see [TableContextMenu.selectedReviewCells]. */
    internal fun selectedReviewCells(): List<ReviewCell> = menus.selectedReviewCells()

    /** The review decisions on the selected cells; see [TableContextMenu.reviewMenuItems]. */
    internal fun reviewMenuItems(): List<JMenuItem> = menus.reviewMenuItems()

    /**
     * Reads the reviews again — the store caches them — after a decision or a change of a review
     * file ([ReviewStore.CHANGED]: a `git pull`, another window). Only a review filter needs the
     * rows filtered again; otherwise a repaint keeps the selection where it is.
     */
    internal fun reloadReviews() {
        if (project.isDisposed) return
        reviews = viewModel.loadReviews(project, reviewRoot, locales, config, moduleConfig, gitStaleCells) { rowsByKey[it] }
        filters.updateStatusEntries(reviews)
        if (filters.status.readsReviews) applyFilters() else table.repaint()
    }

    override fun addNotify() {
        super.addNotify()
        if (reviewConnection != null) return
        // Another file may have been selected while the panel was off screen, listening to nothing.
        if (filters.openFileOnly) openFileKeys.read()
        reviewConnection = project.messageBus.connect().also { connection ->
            connection.subscribe(ReviewStore.CHANGED, ReviewStore.Listener {
                // Published from inside the writer's write action: read once it is over.
                ApplicationManager.getApplication().invokeLater({ reloadReviews() }, project.disposed)
            })
            connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
                override fun selectionChanged(event: FileEditorManagerEvent) {
                    if (filters.openFileOnly) openFileKeys.read()
                }
            })
            // The load reads only what is known and starts a read for the rest; the reload after it
            // finds the result in the cache and starts nothing, so the events stop there.
            connection.subscribe(GitStaleTranslations.READ, GitStaleTranslations.Listener {
                ApplicationManager.getApplication().invokeLater({ refresh() }, project.disposed)
            })
        }
    }

    override fun removeNotify() {
        reviewConnection?.disconnect()
        reviewConnection = null
        super.removeNotify()
    }

    /** *Fill Missing Translations in <locale>…* on [column]; see [TableContextMenu.fillMenuItem]. */
    internal fun fillMenuItem(column: Int): JMenuItem? = menus.fillMenuItem(column)

    /** *Retranslate Stale in <locale>…* on [column]; see [TableContextMenu.retranslateMenuItem]. */
    internal fun retranslateMenuItem(column: Int): JMenuItem? = menus.retranslateMenuItem(column)

    /** Shows [locale] when it is hidden, hides it otherwise, and saves the choice for the module. */
    private fun toggleLocale(locale: String) {
        hiddenLocales = viewModel.toggleLocale(locales, hiddenLocales, locale)
        // Saved locales not loaded right now are kept: the user toggled this one only.
        val absent = viewState.hiddenLocales(moduleConfig).filterNot { it in locales }
        viewState.setHiddenLocales(moduleConfig, hiddenLocales + absent)
        applyFilters()
    }

    // ── Scan Orphans ──────────────────────────────────────────────────────────

    /**
     * Counts the usages of every row in the background, then rebuilds the table on the EDT; see
     * [TableUsageScan].
     *
     * Public because the trigger is [com.ibrahimdans.i18n.plugin.ide.actions.ScanOrphanKeysAction]
     * now, in the tool window toolbar, rather than a button of this panel's own.
     */
    fun scanOrphans() = usageScan.start()
}

package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.DefaultTableModel

/** Unscaled size of the coverage bar at the left of a locale cell; it shrinks in a narrow column. */
private const val BAR_WIDTH = 130
private const val BAR_HEIGHT = 6

/** Unscaled width kept for the percentage at the right of the bar. */
private const val PERCENT_AREA_WIDTH = 48

/** Unscaled inset of a cell's contents, and gap between the bar and the percentage. */
private const val CELL_INSET = 8

/** Unscaled preferred widths of the columns around the locales, which share the rest. */
private const val NAMESPACE_COLUMN_WIDTH = 180
private const val KEYS_COLUMN_WIDTH = 60
private const val TO_DO_COLUMN_WIDTH = 160

private const val ACTION_LIST_MISSING = "i18n.stats.listMissing"
private const val FILL_ACTION_ID = "com.ibrahimdans.i18n.FillMissingTranslations"

// Colors come from the IDE scheme rather than hand-picked RGB values, so the bar follows
// the active theme (and any custom one). The RGB arguments are only fallbacks, taken from
// the default light/dark themes. No `ProgressBar.*` key carries a warning tint, hence
// `Component.warningFocusColor`. Two colors, as in the tree: complete, or not.
// Built lazily: the file also holds plain functions covered by a non-platform unit test,
// and initializing Swing colors just to call one of them would be a needless dependency.
private val COVERAGE_COMPLETE by lazy { JBColor.namedColor("ProgressBar.passedColor", 0x55A76A, 0x57965C) }
private val COVERAGE_INCOMPLETE by lazy { JBColor.namedColor("Component.warningFocusColor", 0xFFAF0F, 0x9E814A) }
private val COVERAGE_TRACK by lazy { JBColor.namedColor("ProgressBar.trackColor", 0xDFE1E5, 0x43454A) }
private val SECONDARY_TEXT by lazy { JBColor.namedColor("Label.infoForeground", JBColor.GRAY) }

/** Whole percents, rounded down as in the tree: 100 is only said of a locale with nothing left to translate. */
internal fun wholePercent(stats: LocaleStats): Int = if (stats.untranslated == 0) 100 else stats.percent.toInt()

/** What is left to translate, in words: `4 missing`, `3 missing, 1 empty`, or `Complete`. */
internal fun toDoText(missing: Int, empty: Int): String = when {
    missing > 0 && empty > 0 -> PluginBundle.message("toolwindow.stats.todo.both", missing, empty)
    missing > 0 -> PluginBundle.message("toolwindow.stats.todo.missing", missing)
    empty > 0 -> PluginBundle.message("toolwindow.stats.todo.empty", empty)
    else -> PluginBundle.message("toolwindow.stats.todo.none")
}

/** [columns] and [rows] as a Markdown table, to paste in a pull request or a message. */
internal fun markdownTable(columns: List<String>, rows: List<List<String>>): String {
    fun line(cells: List<String>) = cells.joinToString(" | ", "| ", " |") { it.replace("|", "\\|") }
    return (listOf(line(columns), line(columns.map { "---" })) + rows.map(::line)).joinToString("\n")
}

/** The answer the tab opens on, as a headline and its detail: which locale lacks something, and how much. */
internal fun summaryOf(total: NamespaceStats, reference: String?): Pair<String, String> {
    val incomplete = total.byLocale.filter { it.untranslated > 0 }
    val headline = when (incomplete.size) {
        0 -> PluginBundle.message("toolwindow.stats.summary.complete", total.byLocale.size)
        1 -> PluginBundle.message("toolwindow.stats.summary.one", incomplete.single().locale, wholePercent(incomplete.single()))
        else -> PluginBundle.message("toolwindow.stats.summary.several", incomplete.size, total.byLocale.size)
    }
    val left = when (incomplete.size) {
        0 -> PluginBundle.message("toolwindow.stats.summary.keys", total.total)
        1 -> PluginBundle.message("toolwindow.stats.summary.left.one", incomplete.single().untranslated, total.total)
        else -> PluginBundle.message("toolwindow.stats.summary.left.several", incomplete.sumOf { it.untranslated })
    }
    return headline to if (reference == null) left else "$left · ${PluginBundle.message("toolwindow.stats.summary.reference", reference)}"
}

internal fun parseTranslationKey(fullKey: String, config: Config = Config()): Pair<String?, List<String>> =
    KeySpelling.namespaceOf(fullKey) to KeySpelling.segmentsOf(fullKey, config)

/**
 * The locale the missing keys are looked up in: the reference locale of [module], then of the project,
 * as in the tree and the table ([ReferenceLocale.of]). When no file is in that locale, the most
 * translated one, so that the keys still show a text.
 */
internal fun selectReferenceLocale(stats: List<LocaleStats>, module: ModuleConfig?, config: Config): String? =
    ReferenceLocale.of(module, config, stats.map { it.locale }) ?: stats.maxByOrNull { it.translated }?.locale

/** What a locale cell says about its reviews: the keys to review there, and how many of them are stale. */
internal data class ReviewCount(val toReview: Int, val sourceChanged: Int)

/**
 * The [ReviewCount] of every cell of [report], by row group (null for the total row) then locale;
 * empty where [reviews] are off, so a module without a reviews folder shows nothing new.
 *
 * A key counts as the table's *To review* and *Source changed* filters keep it with only that
 * locale shown — the filters themselves, so the two tabs cannot disagree on what is left to review.
 * Like them, it counts keys, each plural form its own: a review is kept per form.
 */
internal fun reviewCounts(
    report: CoverageReport,
    reviews: TableReviews,
    viewModel: TableViewModel = TableViewModel(),
): Map<NamespaceFilter?, Map<String, ReviewCount>> {
    if (!reviews.enabled) return emptyMap()
    val rows = report.translations.map { (key, values) -> TranslationRow(key, values) }
    return report.rows.associate { row ->
        val inRow = row.group?.let { viewModel.filterByNamespace(it, rows) } ?: rows
        row.group to report.locales.associateWith { locale ->
            ReviewCount(
                toReview = viewModel.filterByStatus(StatusFilter.TO_REVIEW, inRow, listOf(locale), reviews).size,
                sourceChanged = viewModel.filterByStatus(StatusFilter.SOURCE_CHANGED, inRow, listOf(locale), reviews).size,
            )
        }
    }
}

/** The tooltip line [count] reads as: the keys to review, and the stale ones among them when there are. */
internal fun reviewTooltip(count: ReviewCount): String =
    if (count.sourceChanged > 0) PluginBundle.message("toolwindow.stats.cell.tooltip.review.stale", count.toReview, count.sourceChanged)
    else PluginBundle.message("toolwindow.stats.cell.tooltip.review", count.toReview)

/** A line of the popup asking which locale of a row to list. */
private class IncompleteLocale(val stats: LocaleStats) {
    override fun toString(): String = "${stats.locale} — ${toDoText(stats.missing, stats.empty)}"
}

/** Columns before the locales: the row's namespace, then how many keys it holds. */
private const val LEADING_COLUMNS = 2

/**
 * Panel displaying translation coverage: a sentence saying what is missing, then one row per
 * namespace under a row for all of them — see [CoverageReport].
 * Columns: Namespace | Keys | one per locale, the reference first | To do
 * A locale cell is a bar and its percentage, green when complete and orange otherwise; the last
 * column says in words what is left, so nothing depends on telling the hues apart.
 *
 * A click on a locale cell or on *To do*, or Enter on a row, opens a popup listing the untranslated
 * keys — the ones of that namespace in that locale, so the list stays short. Each key navigates to
 * its position in the reference locale file.
 *
 * Where the module has reviews (a `.i18n-reviews/` folder), a locale cell's tooltip also counts
 * its keys to review, and the stale ones among them — see [reviewCounts].
 *
 * When [moduleConfig] is non-null, only translations from that module are analyzed.
 */
class TranslationStatsPanel(private val project: Project, private val moduleConfig: ModuleConfig? = null) : JPanel(BorderLayout()) {

    private val tableModel = object : DefaultTableModel() {
        override fun isCellEditable(row: Int, column: Int): Boolean = false
        override fun getColumnClass(columnIndex: Int): Class<*> =
            if (columnIndex == 1) Integer::class.java else String::class.java
    }
    private val table = object : JBTable(tableModel) {
        override fun getToolTipText(e: MouseEvent): String? {
            val row = rowAtPoint(e.point)
            val cell = cellAt(row, columnAtPoint(e.point)) ?: return null
            val translated = if (cell.untranslated > 0) PluginBundle.message("toolwindow.stats.cell.tooltip.missing", cell.translated, cell.total, cell.missing, cell.empty)
            else PluginBundle.message("toolwindow.stats.cell.tooltip.complete", cell.total)
            val coverage = if (cell.inherited > 0) "$translated — ${PluginBundle.message("toolwindow.stats.cell.tooltip.inherited", cell.inherited)}" else translated
            val review = report?.rows?.getOrNull(row)?.let { reviewCounts[it.group]?.get(cell.locale) } ?: return coverage
            return "<html>$coverage<br>${reviewTooltip(review)}</html>"
        }
    }
    private val headline = JBLabel(PluginBundle.message("toolwindow.stats.loading")).apply { font = JBFont.label().asBold() }
    private val detail = JBLabel().apply { foreground = SECONDARY_TEXT }
    private val fillButton = JButton().apply {
        isVisible = false
        addActionListener { fillMissing() }
    }
    private val copyLink = ActionLink(PluginBundle.message("diff.translation.copy.markdown")) {
        CopyPasteManager.getInstance().setContents(StringSelection(asMarkdown()))
    }.apply { isVisible = false }
    private var report: CoverageReport? = null

    /** The locales laid out as columns: the reference first, then the others in the report's order. */
    private var columnLocales: List<String> = emptyList()

    /** What [reviewCounts] read for [report]; empty where the module has no reviews. */
    private var reviewCounts: Map<NamespaceFilter?, Map<String, ReviewCount>> = emptyMap()

    /** The configuration the report was computed under; what the default group is called depends on it. */
    private var config: Config = Config()

    /** The sources the report was read from; whether the default group has a namespace to name depends on them. */
    private var sources: List<LocalizationSource> = emptyList()
    private var loadRequested = false

    /** Loads started by [refresh] and not finished yet; the table paints busy while any is. */
    private var loading: Int = 0

    /** Loads are numbered in the order they start: two may run at once and end in the other order. */
    private var startedLoad = 0
    private var appliedLoad = 0

    init {
        table.autoResizeMode = JTable.AUTO_RESIZE_ALL_COLUMNS
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.accessibleContext.accessibleName = PluginBundle.message("toolwindow.stats.table.name")
        registerKeyboard()
        installRenderer()

        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val row = table.rowAtPoint(e.point)
                val column = table.columnAtPoint(e.point)
                if (opensList(row, column)) listMissing(row, column)
            }
        })
        // Hand cursor over drillable cells, so the click affordance is visible.
        table.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                table.cursor = if (opensList(table.rowAtPoint(e.point), table.columnAtPoint(e.point)))
                    Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                else
                    Cursor.getDefaultCursor()
            }
        })

        add(JPanel(BorderLayout(JBUI.scale(CELL_INSET), 0)).apply {
            border = JBUI.Borders.empty(4, CELL_INSET)
            add(headline, BorderLayout.WEST)
            add(detail, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.TRAILING, JBUI.scale(CELL_INSET), 0)).apply {
                add(copyLink)
                add(fillButton)
            }, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(JBScrollPane(table), BorderLayout.CENTER)
    }

    /**
     * Loads the statistics the first time the panel is shown. Refreshing is the tool
     * window toolbar's job, so the panel would otherwise sit empty until the user
     * clicked it. Swing calls this on the EDT, which is what [refresh] expects; the
     * flag keeps the container's own initial [refresh] from being doubled.
     */
    override fun addNotify() {
        super.addNotify()
        if (!loadRequested) refresh()
    }

    /** Reloads the report. [load] as in [TableViewPanel.refresh]. */
    fun refresh(load: TranslationLoad = TranslationLoad(project, moduleConfig)) {
        loadRequested = true
        if (report == null) headline.text = PluginBundle.message("toolwindow.stats.loading")
        setLoading(+1)
        val number = ++startedLoad
        ApplicationManager.getApplication().executeOnPooledThread {
            // A failed or cancelled load must not leave the table painting busy for good.
            try {
                val report = TranslationStatsAnalyzer.report(project, moduleConfig, load)
                val config = Settings.getInstance(project).config()
                val sources = TranslationDataLoader.findSources(project, moduleConfig)
                // Read as the table reads them, against the locales of this report.
                val viewModel = TableViewModel()
                val reviews = viewModel.loadReviews(project, ReviewLocation.rootOf(project, moduleConfig), report.locales, config, moduleConfig)
                val counts = reviewCounts(report, reviews, viewModel)
                ApplicationManager.getApplication().invokeLater {
                    // A load started later is already shown: this one read older files.
                    if (number < appliedLoad) return@invokeLater
                    appliedLoad = number
                    this.config = config
                    this.sources = sources
                    this.reviewCounts = counts
                    rebuildTable(report)
                }
            } finally {
                ApplicationManager.getApplication().invokeLater { setLoading(-1) }
            }
        }
    }

    /** Counted, as in [TableViewPanel]: a second load may start before the first ends. Runs on the EDT. */
    private fun setLoading(delta: Int) {
        loading += delta
        table.setPaintBusy(loading > 0)
    }

    private fun rebuildTable(newReport: CoverageReport) {
        // Kept by namespace and column name: a reload adds or removes rows and locales.
        val selectedRow = report?.rows?.getOrNull(table.selectedRow)
        val selectedColumn = if (table.selectedColumn < 0) null else table.getColumnName(table.selectedColumn)
        report = newReport
        val reference = referenceLocale()
        columnLocales = newReport.locales.sortedBy { it != reference }
        // Locales are spelled as the project spells them, here as in the tree and the table.
        val columns: Array<Any?> = (listOf(
            PluginBundle.message("toolwindow.stats.column.namespace"),
            PluginBundle.message("toolwindow.stats.column.keys"),
        ) + columnLocales.map { if (it == reference) PluginBundle.message("toolwindow.stats.column.reference", it) else it }
            + PluginBundle.message("toolwindow.stats.column.todo")).toTypedArray()
        val rows: Array<Array<Any?>> = newReport.rows.map { row ->
            val cells: List<Any?> = listOf(rowLabel(row), row.total) + columnLocales.map { locale ->
                row.of(locale)?.let { PluginBundle.message("toolwindow.stats.percent", wholePercent(it)) }
            } + toDoText(row.byLocale.sumOf { it.missing }, row.byLocale.sumOf { it.empty })
            cells.toTypedArray()
        }.toTypedArray()
        tableModel.setDataVector(rows, columns)
        sizeColumns()
        val row = newReport.rows.indexOfFirst { selectedRow != null && it.group == selectedRow.group }
        val column = columns.indexOf(selectedColumn)
        if (row >= 0 && column >= 0) {
            table.setRowSelectionInterval(row, row)
            table.setColumnSelectionInterval(column, column)
        }
        showSummary(newReport, reference)
    }

    private fun showSummary(report: CoverageReport, reference: String?) {
        val (title, rest) = if (report.locales.isEmpty()) PluginBundle.message("toolwindow.stats.empty") to ""
            else summaryOf(report.total, reference)
        headline.text = title
        detail.text = rest
        fillButton.text = ActionManager.getInstance().getAction(FILL_ACTION_ID)?.templateText
        copyLink.isVisible = report.locales.isNotEmpty()
        fillButton.isVisible = report.total.byLocale.any { it.untranslated > 0 }
    }

    /** The table as it shows. */
    internal fun asMarkdown(): String = markdownTable(
        (0 until tableModel.columnCount).map(tableModel::getColumnName),
        (0 until tableModel.rowCount).map { row -> (0 until tableModel.columnCount).map { tableModel.getValueAt(row, it)?.toString().orEmpty() } },
    )

    /** Runs *Fill Missing Translations…*, which asks for the locale and shows its own preview. */
    private fun fillMissing() {
        val action = ActionManager.getInstance().getAction(FILL_ACTION_ID) ?: return
        ActionManager.getInstance().tryToExecute(action, null, this, ActionPlaces.TOOLWINDOW_CONTENT, true)
    }

    /**
     * A namespace is a word and a key count two digits: neither deserves the equal share of
     * the viewport `AUTO_RESIZE_ALL_COLUMNS` hands out, which put the count half a screen
     * away from its label. They keep a fixed width, as *To do*; the locale columns take the rest.
     */
    private fun sizeColumns() {
        if (table.columnCount < LEADING_COLUMNS) return
        table.columnModel.getColumn(0).apply {
            preferredWidth = JBUI.scale(NAMESPACE_COLUMN_WIDTH)
            maxWidth = JBUI.scale(NAMESPACE_COLUMN_WIDTH * 2)
        }
        table.columnModel.getColumn(1).apply {
            preferredWidth = JBUI.scale(KEYS_COLUMN_WIDTH)
            maxWidth = JBUI.scale(KEYS_COLUMN_WIDTH)
        }
        table.columnModel.getColumn(table.columnCount - 1).apply {
            preferredWidth = JBUI.scale(TO_DO_COLUMN_WIDTH)
            maxWidth = JBUI.scale(TO_DO_COLUMN_WIDTH * 2)
        }
    }

    /** One renderer for every cell: the key count is a number, and must read in bold on the total row too. */
    private fun installRenderer() {
        val renderer = StatsCellRenderer()
        table.setDefaultRenderer(String::class.java, renderer)
        table.setDefaultRenderer(Integer::class.java, renderer)
    }

    /** The stats behind the cell at ([row], [column]), or null off a locale cell. */
    private fun cellAt(row: Int, column: Int): LocaleStats? {
        val locale = columnLocales.getOrNull(column - LEADING_COLUMNS) ?: return null
        return report?.rows?.getOrNull(row)?.of(locale)
    }

    private fun isToDo(column: Int): Boolean = column == LEADING_COLUMNS + columnLocales.size

    /** The locales a list can be opened for from ([row], [column]): the cell's own, or every incomplete one of the row. */
    private fun incompleteAt(row: Int, column: Int): List<LocaleStats> =
        (cellAt(row, column)?.let(::listOf) ?: report?.rows?.getOrNull(row)?.byLocale.orEmpty()).filter { it.untranslated > 0 }

    /** Whether a click there opens a list: on a locale or *To do*, never on the name of the namespace. */
    private fun opensList(row: Int, column: Int): Boolean =
        (isToDo(column) || cellAt(row, column) != null) && incompleteAt(row, column).isNotEmpty()

    /** Lists what ([row], [column]) lacks; with several incomplete locales, asks for one first. */
    private fun listMissing(row: Int, column: Int) {
        val incomplete = incompleteAt(row, column)
        val rect = table.getCellRect(row, column, true)
        val at = RelativePoint(table, Point(rect.x, rect.y + rect.height))
        when (incomplete.size) {
            0 -> return
            1 -> showMissingKeysPopup(rowLabel(row), incomplete.single(), at)
            else -> JBPopupFactory.getInstance().createPopupChooserBuilder(incomplete.map(::IncompleteLocale))
                .setTitle(rowLabel(row))
                .setItemChosenCallback { showMissingKeysPopup(rowLabel(row), it.stats, at) }
                .createPopup()
                .show(at)
        }
    }

    /** Arrows move in the table, Enter lists what the selected cell lacks, Tab leaves for the next component. */
    private fun registerKeyboard() {
        table.cellSelectionEnabled = true
        table.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null)
        table.setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null)
        // Reached with Tab, the table would otherwise show nothing until an arrow is pressed.
        table.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) {
                if (table.selectedRow < 0 && table.rowCount > 0) table.changeSelection(0, 0, false, false)
            }
        })
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ACTION_LIST_MISSING)
        table.actionMap.put(ACTION_LIST_MISSING, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                if (table.selectedRow >= 0) listMissing(table.selectedRow, table.selectedColumn)
            }
        })
    }

    private fun referenceLocale(): String? =
        selectReferenceLocale(report?.total?.byLocale.orEmpty(), moduleConfig, config)

    private fun rowLabel(row: Int): String = report?.rows?.getOrNull(row)?.let { rowLabel(it) }.orEmpty()

    private fun rowLabel(row: NamespaceStats): String =
        row.group?.label(config, sources) ?: PluginBundle.message("toolwindow.stats.row.total")

    /**
     * Shows, under the clicked cell, the untranslated keys of [cell] — see [MissingKeysPopup] — read
     * against the reference locale, see [selectReferenceLocale].
     */
    private fun showMissingKeysPopup(rowLabel: String, cell: LocaleStats, at: RelativePoint) {
        val referenceLocale = referenceLocale() ?: return
        MissingKeysPopup(report?.translations.orEmpty(), ::editTranslation, ::navigateToKeyInReferenceFile)
            .show(rowLabel, cell, referenceLocale, at)
    }

    /** Opens the translation dialog on [key] and reloads the tab once a value is written. */
    private fun editTranslation(key: String) {
        val fullKey = KeysSynchronizer().buildFullKey(key, Settings.getInstance(project).config())
        if (TranslationDialog(project, fullKey, Mode.EDIT, tabModule = moduleConfig).showAndGet()) refresh()
    }

    /** Opens the file of [referenceLocale] at [fullKey], see [locateInReferenceFile]. */
    private fun navigateToKeyInReferenceFile(fullKey: String, referenceLocale: String) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val (file, offset) = locateInReferenceFile(fullKey, referenceLocale) ?: return@executeOnPooledThread
            ApplicationManager.getApplication().invokeLater {
                OpenFileDescriptor(project, file, offset).navigate(true)
            }
        }
    }

    /** As the table's *Open translation file*: the key's namespace, in this tab's module only. */
    internal fun locateInReferenceFile(fullKey: String, referenceLocale: String): Pair<VirtualFile, Int>? =
        ReadAction.compute<Pair<VirtualFile, Int>?, RuntimeException> {
            TableViewModel().locate(project, fullKey, referenceLocale, moduleConfig)
        }

    /**
     * Renders a locale cell as `[=====    ] 84%`: the bar in a fixed width at the left, its tint
     * saying complete or not, then the percentage, written by the label itself. *To do* reads as a
     * link when it opens something. The row of all the namespaces is in bold.
     */
    private inner class StatsCellRenderer : DefaultTableCellRenderer() {
        private var cell: LocaleStats? = null
        private var barWidth = 0

        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            foreground = null
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
            val allNamespaces = report?.rows?.getOrNull(row)?.let { it.group == null } == true
            font = if (allNamespaces) table.font.deriveFont(Font.BOLD) else table.font
            horizontalAlignment = if (column == 1) RIGHT else LEFT
            cell = cellAt(row, column)
            val inset = JBUI.scale(CELL_INSET)
            var left = inset
            if (cell != null) {
                val available = table.columnModel.getColumn(column).width - JBUI.scale(PERCENT_AREA_WIDTH) - 2 * inset
                barWidth = available.coerceIn(0, JBUI.scale(BAR_WIDTH))
                left += barWidth + inset
            } else if (isToDo(column) && !isSelected) {
                foreground = if (opensList(row, column)) JBUI.CurrentTheme.Link.Foreground.ENABLED else SECONDARY_TEXT
            }
            // The border the table draws around the focused cell, outside the contents.
            border = BorderFactory.createCompoundBorder(border, BorderFactory.createEmptyBorder(0, left, 0, inset))
            return this
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val stats = cell ?: return
            val config = GraphicsUtil.setupAAPainting(g)
            val left = insets.left - barWidth - JBUI.scale(CELL_INSET)
            val barHeight = JBUI.scale(BAR_HEIGHT)
            val top = (height - barHeight) / 2
            g.color = COVERAGE_TRACK
            g.fillRoundRect(left, top, barWidth, barHeight, barHeight, barHeight)
            g.color = if (stats.untranslated == 0) COVERAGE_COMPLETE else COVERAGE_INCOMPLETE
            g.fillRoundRect(left, top, barWidth * wholePercent(stats) / 100, barHeight, barHeight, barHeight)
            config.restore()
        }
    }
}

package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.actions.FillMissingTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.actions.ProofreadTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.review.ShownReview
import com.ibrahimdans.i18n.plugin.review.ui.ReviewActions
import com.ibrahimdans.i18n.plugin.review.ui.ReviewCell
import com.ibrahimdans.i18n.plugin.review.ui.ReviewPrompts
import com.ibrahimdans.i18n.plugin.review.ui.ReviewThreadDialog
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.concurrency.AppExecutorUtil
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JCheckBoxMenuItem
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.JTable

/**
 * What the Table View's menus read from the panel and ask it to do. The panel implements it with
 * its own state, which stays private to it.
 */
internal interface TableMenuHost {
    val table: JTable

    /** The view column holding the full key. */
    val keyColumn: Int

    /** The view column holding the usage count. */
    val usageColumn: Int

    /** Every locale the module owns, whether shown or not. */
    val locales: List<String>

    /** The locales laid out as columns, in their order. */
    val shownLocales: List<String>

    /** The locales hidden from the header menu. */
    val hiddenLocales: Set<String>

    /** Every row loaded, whatever the filters keep. */
    val rows: List<TranslationRow>
    val reviews: TableReviews
    val reviewRoot: VirtualFile?

    /** The locale view column [column] displays, or null when it is a leading or the usage column. */
    fun localeAt(column: Int): String?

    /** The text [key] holds now in the reference locale, read from its row: its column may be hidden. */
    fun sourceText(key: String): String?

    /** Shows [locale] when it is hidden, hides it otherwise. */
    fun toggleLocale(locale: String)
    fun refresh()
    fun reloadReviews()
}

/**
 * The two menus of the Table View and the row actions behind them: right-clicking a row offers
 * editing the key, opening its file — Enter and F4 too, see [TableKeyboard] —, copying, renaming, moving
 * and deleting it, the review decisions on the selected cells, machine translation of the
 * selected cells or of the column's locale and the proofreading of the selection; right-clicking the header picks which locale columns show.
 */
internal class TableContextMenu(
    private val project: Project,
    private val moduleConfig: ModuleConfig?,
    private val viewModel: TableViewModel,
    private val host: TableMenuHost,
) {

    /** The menu of the row under [e]. */
    fun showRowMenu(e: MouseEvent) {
        if (selectCellAt(e.point)) showMenu(host.table.columnAtPoint(e.point), e.x, e.y)
    }

    /**
     * Selects the cell at [point], false when there is none. A click inside the selection keeps it, so that several
     * rows can be deleted at once. The platform selects the row of a right-click before this runs, but not its column:
     * the row alone does not tell that the cell is selected, and the menu would act on the language selected before.
     */
    internal fun selectCellAt(point: Point): Boolean {
        val table = host.table
        val row = table.rowAtPoint(point)
        if (row < 0) return false
        val column = table.columnAtPoint(point)
        if (!table.isRowSelected(row)) table.setRowSelectionInterval(row, row)
        if (column >= 0 && !table.isColumnSelected(column)) table.setColumnSelectionInterval(column, column)
        return true
    }

    /** The same menu under the selected cell, for the keyboard. */
    fun showSelectionMenu() {
        val table = host.table
        if (table.selectedRow < 0) return
        val column = maxOf(table.selectedColumn, 0)
        table.scrollRectToVisible(table.getCellRect(table.selectedRow, column, true))
        val cell = table.getCellRect(table.selectedRow, column, true)
        showMenu(column, cell.x, cell.y + cell.height)
    }

    private fun showMenu(column: Int, x: Int, y: Int) = rowMenu(column).show(host.table, x, y)

    /** The menu of the selected rows, opened on [column]. */
    internal fun rowMenu(column: Int): JPopupMenu {
        val table = host.table
        val selected = table.selectedRows.toList().mapNotNull { selectedRow ->
            val key = table.getValueAt(selectedRow, host.keyColumn) as? String ?: return@mapNotNull null
            key to (table.getValueAt(selectedRow, host.usageColumn) as? Int ?: -1)
        }
        val orphanKeys = OrphanKeyDeleter.orphanKeys(selected, viewModel)
        val keys = selected.map { it.first }

        val menu = JPopupMenu()
        menu.add(menuItemWithKey(PluginBundle.message("toolwindow.table.edit.key"), KeyEvent.VK_ENTER).apply {
            addActionListener { editSelectedRow() }
        })
        menu.add(menuItemWithKey(PluginBundle.message("toolwindow.table.open.file"), KeyEvent.VK_F4).apply {
            addActionListener { openSelectedRowFile() }
        })
        menu.add(showUsagesMenuItem(keys))
        acceptDraftsMenuItem()?.let(menu::add)
        menu.addSeparator()
        keyMenuItems(keys).forEach(menu::add)
        // Non-orphan rows of the selection are left out, and the label counts only what is deleted.
        val deleteLabel = if (orphanKeys.size > 1) {
            PluginBundle.message("toolwindow.table.delete.orphans", orphanKeys.size)
        } else {
            PluginBundle.message("toolwindow.table.delete.orphan")
        }
        // One key is deleted whatever its usages, once the user has seen them; several, only when unused.
        val single = keys.singleOrNull()?.takeIf { orphanKeys.isEmpty() }
        menu.add(JMenuItem(if (single != null) PluginBundle.message("toolwindow.table.delete.key") else deleteLabel).apply {
            isEnabled = single != null || orphanKeys.isNotEmpty()
            if (!isEnabled) toolTipText = PluginBundle.message("toolwindow.table.delete.many.unavailable")
            addActionListener { if (single != null) keyActions.delete(single) else deleteOrphanKeys(orphanKeys) }
        })
        val reviewItems = reviewMenuItems()
        if (reviewItems.isNotEmpty()) {
            menu.addSeparator()
            reviewItems.forEach(menu::add)
        }
        val machineItems = listOfNotNull(
            translateSelectionMenuItem(), fillMenuItem(column), retranslateMenuItem(column), proofreadMenuItem()
        )
        menu.addSeparator()
        machineItems.forEach(menu::add)
        return menu
    }

    /** *Show Usages*, on one selected key: the calls of the code, listed under the selected row. */
    internal fun showUsagesMenuItem(keys: List<String>): JMenuItem {
        val single = keys.singleOrNull()
        return JMenuItem(PluginBundle.message("toolwindow.table.show.usages")).apply {
            name = "toolwindow.table.show.usages"
            isEnabled = single != null
            if (single == null) toolTipText = PluginBundle.message("toolwindow.table.one.key")
            addActionListener {
                val table = host.table
                val cell = table.getCellRect(table.selectedRow, host.keyColumn, true)
                single?.let { keyActions.showUsages(it, RelativePoint(table, Point(cell.x, cell.y + cell.height))) }
            }
        }
    }

    /** *Accept Fuzzy Translation*, the selected PO drafts taken as they are; null when none is selected. */
    internal fun acceptDraftsMenuItem(): JMenuItem? {
        val table = host.table
        val drafts = host.rows.associate { it.key to it.fuzzy }
        val locales = table.selectedColumns.toList().mapNotNull(host::localeAt)
        val cells = table.selectedRows.toList().flatMap { row ->
            val key = table.getValueAt(row, host.keyColumn) as? String ?: return@flatMap emptyList()
            locales.filter { it in drafts[key].orEmpty() }.map { key to it }
        }
        if (cells.isEmpty()) return null
        val label = if (cells.size > 1) PluginBundle.message("toolwindow.table.accept.drafts", cells.size)
        else PluginBundle.message("toolwindow.table.accept.draft")
        return JMenuItem(label).apply {
            name = "toolwindow.table.accept.draft"
            addActionListener { acceptDrafts(cells) }
        }
    }

    private fun acceptDrafts(cells: List<Pair<String, String>>) {
        val left = FuzzyDrafts(viewModel).accept(project, cells, moduleConfig)
        if (left.isNotEmpty()) {
            Messages.showErrorDialog(
                project,
                PluginBundle.message("toolwindow.table.accept.draft.failed", left.joinToString { "${it.first} (${it.second})" }),
                PluginBundle.message("toolwindow.table.accept.draft.command"),
            )
        }
        host.refresh()
    }

    private val keyActions = TableKeyActions(project, moduleConfig, host::refresh)

    /** What the selected [keys] can be asked: the copies take several, *Duplicate*, *Rename* and *Move* one only. */
    internal fun keyMenuItems(keys: List<String>): List<JMenuItem> {
        val single = keys.singleOrNull()
        fun item(label: String, enabled: Boolean, tooltip: String, run: () -> Unit) = JMenuItem(label).apply {
            isEnabled = enabled
            if (!enabled) toolTipText = PluginBundle.message(tooltip)
            addActionListener { run() }
        }
        val copy = if (keys.size > 1) PluginBundle.message("toolwindow.table.copy.keys", keys.size) else PluginBundle.message("toolwindow.table.copy.key")
        return listOf(
            item(copy, keys.isNotEmpty(), "toolwindow.table.one.key") { keyActions.copy(keys) },
            item(PluginBundle.message("toolwindow.table.copy.translations"), keys.isNotEmpty(), "toolwindow.table.one.key") {
                val rows = host.rows.associateBy { it.key }
                keyActions.copyWithTranslations(keys.mapNotNull(rows::get), host.shownLocales)
            },
            item(PluginBundle.message("toolwindow.table.duplicate.key"), single != null, "toolwindow.table.one.key") { single?.let(keyActions::duplicate) },
            item(PluginBundle.message("toolwindow.table.rename.key"), single != null, "toolwindow.table.one.key") { single?.let(keyActions::rename) },
            item(PluginBundle.message("toolwindow.table.move.key"), single != null, "toolwindow.table.one.key") { single?.let(keyActions::move) },
        )
    }

    /**
     * What *Translate … Selected Values…* works on, `locale -> keys`, from [source]: the selected cells of the
     * other locales, whatever they hold; with no such cell selected — the key column alone —, the values the
     * selected keys lack in the locales shown.
     */
    internal fun selectedToTranslate(source: String): Map<String, List<String>> {
        val table = host.table
        val keys = table.selectedRows.toList().mapNotNull { table.getValueAt(it, host.keyColumn) as? String }
        val columns = table.selectedColumns.toList().mapNotNull(host::localeAt).filter { it != source }
        if (columns.isNotEmpty()) return columns.associateWith { keys }
        val rows = host.rows.filter { it.key in keys }
        return host.shownLocales.filter { it != source }
            .associateWith { locale -> rows.filter { it.values[locale].isNullOrBlank() || locale in it.fuzzy }.map { it.key } }
            .filterValues { it.isNotEmpty() }
    }

    /**
     * *Translate … Selected Values…*, once the project opted in to machine translation: the selected cells only,
     * where *Fill Missing* takes the whole column. Disabled when the selection has nothing to translate.
     */
    internal fun translateSelectionMenuItem(): JMenuItem? {
        val provider = FillMissingTranslationsAction.machineTranslator(project) ?: return null
        val source = ReferenceLocale.of(moduleConfig, Settings.getInstance(project).config(), host.locales) ?: return null
        val wanted = selectedToTranslate(source)
        val count = wanted.values.sumOf { it.size }
        return JMenuItem(PluginBundle.message("toolwindow.table.translate.selected", count)).apply {
            name = "toolwindow.table.translate.selected"
            isEnabled = count > 0
            if (count == 0) toolTipText = PluginBundle.message("toolwindow.table.translate.selected.none")
            addActionListener { MachineFill.translateKeys(project, moduleConfig, source, wanted, provider, onWritten = host::refresh) }
        }
    }

    /**
     * What *Proofread Selection…* reads again, `locale -> keys`: the selected keys, in the locales of the selected
     * cells — the locales shown when the selection has none —, the [reference] left out.
     */
    internal fun selectedToProofread(reference: String): Map<String, List<String>> {
        val table = host.table
        val keys = table.selectedRows.toList().mapNotNull { table.getValueAt(it, host.keyColumn) as? String }
        if (keys.isEmpty()) return emptyMap()
        val locales = table.selectedColumns.toList().mapNotNull(host::localeAt).ifEmpty { host.shownLocales }
        return locales.filter { it != reference }.associateWith { keys }
    }

    /**
     * *Proofread Selection…*, the *Proofread Translations* action on the selected keys. Disabled, saying why, without
     * an LLM engine or without a locale to read against the reference.
     */
    internal fun proofreadMenuItem(): JMenuItem {
        val reference = ReferenceLocale.of(moduleConfig, Settings.getInstance(project).config(), host.locales)
        val wanted = reference?.let(::selectedToProofread).orEmpty()
        val reason = when {
            ProofreadTranslationsAction.proofreader(project) == null -> "action.proofread.disabled"
            wanted.isEmpty() -> "toolwindow.table.proofread.selected.none"
            else -> null
        }
        return JMenuItem(PluginBundle.message("toolwindow.table.proofread.selected")).apply {
            name = "toolwindow.table.proofread.selected"
            isEnabled = reason == null
            toolTipText = reason?.let { PluginBundle.message(it) }
            addActionListener { ProofreadTranslationsAction.proofread(project, moduleConfig, wanted) }
        }
    }

    /**
     * Edits the selected row: the in-place editor on a locale column, the translation
     * dialog anywhere else — the key column is read-only, so it has nothing else to offer.
     */
    fun editSelectedRow() {
        val table = host.table
        val row = table.selectedRow
        if (row < 0) return
        val column = table.selectedColumn
        if (host.localeAt(column) != null) {
            table.editCellAt(row, column)
            table.editorComponent?.requestFocusInWindow()
            return
        }
        val key = table.getValueAt(row, host.keyColumn) as? String ?: return
        val dialog = TranslationDialog(project, buildFullKey(key), Mode.EDIT, tabModule = moduleConfig)
        if (dialog.showAndGet()) {
            host.refresh()
        }
    }

    /**
     * Opens the translation file the selected row comes from, at the key itself.
     * The locale is the selected column when one is selected, otherwise the first shown —
     * a row always has a file behind it, and the panel used to give no way to reach it.
     */
    fun openSelectedRowFile() {
        val table = host.table
        val row = table.selectedRow
        if (row < 0) return
        val key = table.getValueAt(row, host.keyColumn) as? String ?: return
        val locale = host.localeAt(table.selectedColumn) ?: host.shownLocales.firstOrNull() ?: return

        ApplicationManager.getApplication().executeOnPooledThread {
            val target = ReadAction.compute<Pair<VirtualFile, Int>?, RuntimeException> {
                viewModel.locate(project, key, locale, moduleConfig)
            }
                ?: return@executeOnPooledThread
            ApplicationManager.getApplication().invokeLater {
                OpenFileDescriptor(project, target.first, target.second).navigate(true)
            }
        }
    }

    /**
     * Deletes the keys from all matching localization sources using CompositeKeyResolver,
     * in one undoable command, then refreshes the table once the deletion has run. The keys held by a
     * file no key can be deleted from are found first, off the EDT: the question names their files and
     * counts the other keys only.
     */
    internal fun deleteOrphanKeys(keyStrings: List<String>) {
        val deleter = OrphanKeyDeleter(project, moduleConfig)
        ReadAction.nonBlocking<Map<String, List<String>>> {
            keyStrings.associateWith { deleter.undeletableFiles(listOf(buildFullKey(it))) }.filterValues { it.isNotEmpty() }
        }
            .inSmartMode(project)
            .expireWith(project)
            .finishOnUiThread(ModalityState.defaultModalityState()) { left -> confirmAndDelete(deleter, keyStrings - left.keys, left.values.flatten().distinct().sorted()) }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** Deletes [keys] once confirmed — a single one without asking —, [undeletable] being the files of the keys left out. */
    private fun confirmAndDelete(deleter: OrphanKeyDeleter, keys: List<String>, undeletable: List<String>) {
        val title = PluginBundle.message("toolwindow.table.delete.orphans.command")
        val note = if (undeletable.isEmpty()) "" else OrphanKeyDeleter.unsupportedMessage(undeletable)
        if (keys.isEmpty()) return Messages.showErrorDialog(project, note, title)
        if (keys.size > 1 || note.isNotEmpty()) {
            val question = listOf(OrphanKeyDeleter.confirmationMessage(keys), note).filter { it.isNotEmpty() }.joinToString("\n\n")
            if (Messages.showYesNoDialog(project, question, title, Messages.getWarningIcon()) != Messages.YES) return
        }
        val fullKeys = keys.map(::buildFullKey)
        // Scoped to this panel's module: without it the key is also deleted from
        // another module's file sharing the same namespace.
        // The deletion completes asynchronously (the source lookup runs off the EDT):
        // refreshing right after the call would reload the rows before the key is gone.
        deleter.delete(fullKeys, onFinished = host::refresh)
    }

    /**
     * Builds a FullKey from a flat key string, handling optional namespace prefix.
     * Delegates to the synchronizer's parser, which the in-place edit already goes
     * through — the panel used to carry a second copy that kept empty segments.
     */
    private fun buildFullKey(keyString: String): FullKey =
        KeysSynchronizer().buildFullKey(keyString, Settings.getInstance(project).config())

    /**
     * The locale cells of the selection holding a value, the cells a review decision applies to,
     * each with the source its key holds now. The selection is a block of rows and columns (cell
     * selection): every locale column of it counts, the key and usage columns do not.
     */
    fun selectedReviewCells(): List<ReviewCell> {
        val table = host.table
        val columns = table.selectedColumns.filter { host.localeAt(it) != null }
        return table.selectedRows.flatMap { row ->
            val key = table.getValueAt(row, host.keyColumn) as? String ?: return@flatMap emptyList()
            columns.mapNotNull { column ->
                val value = table.getValueAt(row, column) as? String ?: ""
                if (value.isEmpty()) null else ReviewCell(key, host.localeAt(column)!!, value, host.sourceText(key))
            }
        }
    }

    /**
     * *Approve*, *Request Changes…*, *Mark for Review* and *Comments…* on the selected cells, or
     * nothing at all where reviews are off: the menu of a module that never asked for reviews is
     * the one it always had. Each decision is one command whatever the number of cells.
     */
    fun reviewMenuItems(): List<JMenuItem> {
        val reviews = host.reviews
        val root = host.reviewRoot?.takeIf { reviews.enabled } ?: return emptyList()
        val cells = selectedReviewCells()
        val unavailable = PluginBundle.message("review.action.unavailable")
        fun item(label: String, enabled: Boolean, tooltip: String = unavailable, run: () -> Unit) = JMenuItem(label).apply {
            isEnabled = enabled
            if (!enabled) toolTipText = tooltip
            addActionListener { run() }
        }
        val approveLabel = if (cells.size > 1) PluginBundle.message("review.action.approve.many", cells.size)
        else PluginBundle.message("review.action.approve")
        val reference = reviews.referenceLocale
        return listOf(
            item(approveLabel, cells.isNotEmpty()) {
                reviewed(ReviewActions.approve(project, root, cells, referenceLocale = reference), cells)
            },
            item(PluginBundle.message("review.action.request.changes"), cells.isNotEmpty()) { requestChanges(root, cells) },
            item(PluginBundle.message("review.action.mark"), cells.isNotEmpty()) {
                reviewed(ReviewActions.markToReview(project, root, cells, referenceLocale = reference), cells)
            },
            item(
                PluginBundle.message("review.action.comments"), cells.size == 1,
                PluginBundle.message("review.action.comments.unavailable")
            ) { ReviewThreadDialog(project, root, cells.single(), referenceLocale = reference).show() },
        )
    }

    private fun requestChanges(root: VirtualFile, cells: List<ReviewCell>) {
        val text = ReviewPrompts.askChangeRequest(project) ?: return
        reviewed(ReviewActions.requestChanges(project, root, cells, text, referenceLocale = host.reviews.referenceLocale), cells)
    }

    /** After a decision: an error when nothing could be written, the reviews read again otherwise. */
    private fun reviewed(written: Boolean, cells: List<ReviewCell>) {
        ReviewPrompts.reportIfUnwritten(project, written, cells)
        host.reloadReviews()
    }

    /**
     * *Fill Missing Translations in <locale>…* on a locale column, once the project opted in to
     * machine translation: the module and the locale are the table's and the column's, so neither
     * is asked again. Null on another column, on the reference locale itself, or without opt-in.
     */
    fun fillMenuItem(column: Int): JMenuItem? {
        val target = host.localeAt(column) ?: return null
        val provider = FillMissingTranslationsAction.machineTranslator(project) ?: return null
        val config = Settings.getInstance(project).config()
        val source = ReferenceLocale.of(moduleConfig, config, host.locales) ?: return null
        if (source == target) return null
        return JMenuItem(PluginBundle.message("toolwindow.table.fill.missing", target)).apply {
            name = "toolwindow.table.fill.missing"
            addActionListener { MachineFill.run(project, moduleConfig, source, target, provider, onWritten = host::refresh) }
        }
    }

    /**
     * *Retranslate Stale in <locale>…* on a locale column where reviews are on and the project opted
     * in to machine translation: the cells of the column shown as *Source changed*, translated again
     * ([MachineFill.retranslate]). Disabled while the column has none; null on another column, on the
     * reference locale, without reviews or without opt-in.
     */
    fun retranslateMenuItem(column: Int): JMenuItem? {
        val target = host.localeAt(column) ?: return null
        val reviews = host.reviews
        val source = reviews.referenceLocale?.takeIf { reviews.enabled && it != target } ?: return null
        val provider = FillMissingTranslationsAction.machineTranslator(project) ?: return null
        val stale = host.rows.count { reviews.shownOf(it, target) == ShownReview.SOURCE_CHANGED }
        return JMenuItem(PluginBundle.message("toolwindow.table.retranslate.stale", target)).apply {
            name = "toolwindow.table.retranslate.stale"
            isEnabled = stale > 0
            if (stale == 0) toolTipText = PluginBundle.message("toolwindow.table.retranslate.none", target)
            addActionListener { MachineFill.retranslate(project, moduleConfig, source, listOf(target), provider, onWritten = host::refresh) }
        }
    }

    /**
     * Header menu picking which locale columns are laid out. Six locales in a docked panel
     * left no column readable; hiding the ones not being worked on is the way out that does
     * not lose any data.
     */
    fun showLocaleMenu(e: MouseEvent) {
        val locales = host.locales
        if (locales.isEmpty()) return
        val menu = JPopupMenu()
        menu.add(JMenuItem(PluginBundle.message("toolwindow.table.columns.title")).apply { isEnabled = false })
        menu.addSeparator()
        for (locale in locales) {
            menu.add(JCheckBoxMenuItem(locale, locale !in host.hiddenLocales).apply {
                addActionListener { host.toggleLocale(locale) }
            })
        }
        menu.show(e.component, e.x, e.y)
    }
}

package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.dialog.contentWidth
import com.ibrahimdans.i18n.plugin.ide.usages.KeyUsageCounts
import com.ibrahimdans.i18n.plugin.review.Review
import com.ibrahimdans.i18n.plugin.review.ReviewEvent
import com.ibrahimdans.i18n.plugin.review.ReviewEventKind
import com.ibrahimdans.i18n.plugin.review.ShownReview
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.displayValue
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.swing.Icon
import javax.swing.JTable
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableColumn

/**
 * The review a locale cell shows: what it means for the value held now, the stored review behind it,
 * and [source], the text the key holds now in the reference locale — null when unknown.
 */
internal data class CellReview(val shown: ShownReview, val review: Review?, val source: String? = null) {
    companion object {
        val NONE = CellReview(ShownReview.NONE, null)
    }
}

/**
 * How a review reads, in a table cell and in the review dialog: an icon and words, never a tint
 * alone — the rule [ValueStatus] follows. Platform icons only: the eye of *to review* (whatever
 * made it so), the check of *approved*, the red balloon of *changes requested*, which carries a
 * comment by definition, the warning sign of *source changed*, which is to review too but asks to
 * translate again rather than to read.
 */
internal object ReviewBadge {

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun icon(shown: ShownReview): Icon? = when (shown) {
        ShownReview.NONE -> null
        ShownReview.TO_REVIEW, ShownReview.CHANGED_SINCE_APPROVAL, ShownReview.FIXED_SINCE_REQUEST -> AllIcons.Actions.Show
        ShownReview.SOURCE_CHANGED -> AllIcons.General.Warning
        ShownReview.APPROVED -> AllIcons.General.InspectionsOK
        ShownReview.CHANGES_REQUESTED -> AllIcons.General.BalloonError
    }

    /** The state in words; empty for [ShownReview.NONE], which shows nothing. */
    fun label(shown: ShownReview): String = when (shown) {
        ShownReview.NONE -> ""
        ShownReview.TO_REVIEW -> PluginBundle.message("review.state.to.review")
        ShownReview.CHANGED_SINCE_APPROVAL -> PluginBundle.message("review.state.changed.since.approval")
        ShownReview.FIXED_SINCE_REQUEST -> PluginBundle.message("review.state.fixed.since.request")
        ShownReview.SOURCE_CHANGED -> PluginBundle.message("review.state.source.changed")
        ShownReview.APPROVED -> PluginBundle.message("review.state.approved")
        ShownReview.CHANGES_REQUESTED -> PluginBundle.message("review.state.changes.requested")
    }

    /** Where the value came from: `manual`, `i18nize`, `machine:<engine>`; an origin of a newer version reads as is. */
    fun origin(origin: String): String = when {
        origin == Review.ORIGIN_MANUAL -> PluginBundle.message("review.origin.manual")
        origin == Review.ORIGIN_I18NIZE -> PluginBundle.message("review.origin.i18nize")
        origin.startsWith(MACHINE_PREFIX) -> PluginBundle.message("review.origin.machine", origin.removePrefix(MACHINE_PREFIX))
        else -> origin
    }

    /** An ISO-8601 instant as a local date and time; a value that is not one reads as is. */
    fun date(at: String): String = try {
        DATE.withZone(ZoneId.systemDefault()).format(Instant.parse(at))
    } catch (_: DateTimeParseException) {
        at
    }

    /** The last entry of the thread that says something: decisions without text are left out. */
    fun lastComment(review: Review): ReviewEvent? = review.thread.lastOrNull { it.text.isNotBlank() }

    /** What a thread entry did, in words: `approved`, `requested changes`… */
    fun eventKind(kind: ReviewEventKind): String = when (kind) {
        ReviewEventKind.COMMENT -> PluginBundle.message("review.event.comment")
        ReviewEventKind.TO_REVIEW -> PluginBundle.message("review.event.to.review")
        ReviewEventKind.APPROVE -> PluginBundle.message("review.event.approve")
        ReviewEventKind.REQUEST_CHANGE -> PluginBundle.message("review.event.request.change")
    }

    /**
     * The lines a tooltip adds for [review]: state, last decision, origin, last comment. Plain text.
     * For [ShownReview.SOURCE_CHANGED], the decision line says the source changed since it, and the
     * text the source holds now, [source], follows when known: what the value is to be checked against.
     */
    fun lines(review: Review, shown: ShownReview, source: String? = null): List<String> {
        val stale = shown == ShownReview.SOURCE_CHANGED
        val decision = if (stale) PluginBundle.message("review.tooltip.source.changed", review.by, date(review.at))
        else PluginBundle.message("review.tooltip.decision", review.by, date(review.at))
        val locale = review.source?.locale
        val current = if (stale && locale != null && !source.isNullOrEmpty()) {
            PluginBundle.message("review.tooltip.source.current", locale, source)
        } else null
        return listOfNotNull(
            label(shown),
            decision,
            current,
            PluginBundle.message("review.tooltip.origin", origin(review.origin)),
            lastComment(review)?.let { PluginBundle.message("review.tooltip.comment", it.by, it.text) },
        )
    }

    /**
     * The tooltip of a reviewed cell: [base] — the value, or what the cell says about it — then the
     * review's [lines], [source] the text the key holds now in the reference locale. HTML, every text
     * escaped: a value, a source or a comment holding `<b>` is shown as typed.
     */
    fun tooltip(base: String?, review: Review, shown: ShownReview, source: String? = null): String {
        val parts = listOfNotNull(base?.takeIf { it.isNotEmpty() }?.let(::html)) +
            lines(review, shown, source).mapIndexed { i, line -> if (i == 0) "<b>${html(line)}</b>" else html(line) }
        return "<html>" + parts.joinToString("<br>") + "</html>"
    }

    private fun html(text: String): String = StringUtil.escapeXmlEntities(text).replace("\n", "<br>")

    private const val MACHINE_PREFIX = "machine:"
}

// Not `const`: these come from the bundle now.
private val NOT_SCANNED_TOOLTIP = PluginBundle.message("toolwindow.table.usage.not.scanned")
private val SHARED_TOOLTIP = PluginBundle.message("toolwindow.table.usage.shared.tooltip")
private val NOT_SCANNED_LABEL = PluginBundle.message("toolwindow.table.usage.pending")
private val ORPHAN_LABEL = PluginBundle.message("toolwindow.table.usage.orphan")
private val ORPHAN_TOOLTIP = PluginBundle.message("toolwindow.table.usage.orphan.tooltip")
private val DYNAMIC_LABEL = PluginBundle.message("toolwindow.table.usage.dynamic")
private val DYNAMIC_TOOLTIP = PluginBundle.message("toolwindow.table.usage.dynamic.tooltip")
private val KEPT_LABEL = PluginBundle.message("toolwindow.table.usage.kept")
private val KEPT_TOOLTIP = PluginBundle.message("toolwindow.table.usage.kept.tooltip")
private val MISSING_LABEL = PluginBundle.message("toolwindow.table.value.missing")
private val MISSING_TOOLTIP = PluginBundle.message("toolwindow.table.value.missing.tooltip")
private val INHERITED_LABEL = PluginBundle.message("toolwindow.table.value.inherited")
private val BLANK_LABEL = PluginBundle.message("toolwindow.table.value.blank")
private val BLANK_TOOLTIP = PluginBundle.message("toolwindow.table.value.blank.tooltip")

// The IDE's own file-colour tints rather than six invented RGB values: they are the palette
// themes already redefine, so the table follows a dark or high-contrast theme instead of
// fighting it. They only ever *reinforce* a state the cell also spells out in words.
//
// Not every theme defines them: classic Darcula has no FileColor key at all. The fallbacks are
// the platform's own values for each side — IntelliJ Light (intellijlaf.theme.json) for the
// light one, the New UI Dark palette (expUI_dark.theme.json: Red2, Yellow1) for the dark one —
// so a dark theme without the key gets a dark tint, not a light pink the text barely shows on.
internal val MISSING_BACKGROUND_FALLBACK = JBColor(Color(0xF2DCDA), Color(0x472B2B))
internal val BLANK_BACKGROUND_FALLBACK = JBColor(Color(0xFFFFE4), Color(0x3D3223))
internal val MISSING_BACKGROUND = JBColor.namedColor("FileColor.Rose", MISSING_BACKGROUND_FALLBACK)
internal val BLANK_BACKGROUND = JBColor.namedColor("FileColor.Yellow", BLANK_BACKGROUND_FALLBACK)
private val ORPHAN_FOREGROUND = JBColor.namedColor("Label.errorForeground", JBColor.RED)
private val NOT_SCANNED_FOREGROUND = JBColor.namedColor("Label.infoForeground", JBColor.GRAY)

// Not the orphan red: the key is reachable, only not by a name written anywhere.
private val DYNAMIC_FOREGROUND = JBColor.namedColor("Label.infoForeground", JBColor.GRAY)

/**
 * Cell renderer for the key and locale columns.
 *
 * A locale cell says what it is — an icon and a word for a missing or an empty value,
 * the value itself otherwise — and the background tint only repeats it. Before, the tint
 * was the whole message: a cell with no entry and a cell holding `"   "` differed by two
 * shades of nothing, and neither was distinguishable from a translated cell in greyscale.
 *
 * The leading columns are the key's: with a Namespace column in front, the namespace cell
 * is set in bold — the tree does the same on its group rows — and the key cell drops the
 * prefix the namespace cell already shows, keeping the full key in its tooltip. It drops it too
 * when [namespaceNamed]: the Namespace filter names the one namespace of the rows.
 *
 * [leading] is the number of columns before the locales (Key alone, or Namespace + Key);
 * [localeCount] the number of locale columns that follow.
 *
 * Where reviews are on, [review] says what the cell's review is — asked with the view row and
 * column and the cell's value — and the cell carries its [ReviewBadge] icon, its tooltip the
 * state, the last decision, the origin and the last comment; for a source changed since the
 * decision, the source text of now. The icon of a missing or blank value
 * stays: that is the first thing to fix.
 *
 * A cell with no entry that [inherited] gives a locale for reads from that locale: it says so
 * rather than *Missing*.
 */
internal class TranslationCellRenderer(
    private val leading: Int,
    private val localeCount: Int,
    private val viewModel: TableViewModel,
    private val review: (row: Int, column: Int, raw: String) -> CellReview = { _, _, _ -> CellReview.NONE },
    private val inherited: (row: Int, column: Int) -> String? = { _, _ -> null },
    private val namespaceNamed: Boolean = false,
    private val fuzzy: (row: Int, column: Int) -> Boolean = { _, _ -> false },
) : DefaultTableCellRenderer() {
    override fun getTableCellRendererComponent(
        table: JTable,
        value: Any?,
        isSelected: Boolean,
        hasFocus: Boolean,
        row: Int,
        column: Int
    ): Component {
        val component = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
        val raw = value?.toString() ?: ""
        // DefaultTableCellRenderer reuses one component for every cell: whatever the
        // previous cell set has to be cleared, not merely overwritten on some branches.
        icon = null
        toolTipText = null
        font = table.font
        if (!isSelected) background = table.background

        if (column < leading) {
            if (leading > 1 && column == 0) font = table.font.deriveFont(Font.BOLD)
            if ((leading > 1 || namespaceNamed) && column == leading - 1) {
                text = viewModel.keyLabel(raw)
                toolTipText = raw
            }
            return component
        }
        if (column >= leading + localeCount) return component

        when (viewModel.valueStatus(raw)) {
            ValueStatus.MISSING -> {
                val parent = inherited(row, column)
                if (parent != null) {
                    text = INHERITED_LABEL
                    icon = AllIcons.General.Information
                    toolTipText = PluginBundle.message("toolwindow.table.value.inherited.tooltip", parent)
                } else {
                    text = MISSING_LABEL
                    icon = AllIcons.General.Error
                    toolTipText = MISSING_TOOLTIP
                    if (!isSelected) background = MISSING_BACKGROUND
                }
            }

            ValueStatus.BLANK -> {
                text = BLANK_LABEL
                icon = AllIcons.General.Warning
                toolTipText = BLANK_TOOLTIP
                if (!isSelected) background = BLANK_BACKGROUND
            }

            // Values arrive verbatim from the translation files (newlines, indentation):
            // render a collapsed single line, keep the full raw value in the tooltip.
            ValueStatus.TRANSLATED -> {
                text = displayValue(raw)
                toolTipText = raw
                if (fuzzy(row, column)) {
                    icon = AllIcons.General.Warning
                    toolTipText = PluginBundle.message("toolwindow.table.value.fuzzy.tooltip", raw)
                    if (!isSelected) background = BLANK_BACKGROUND
                }
            }
        }
        val cellReview = review(row, column, raw)
        if (cellReview.shown != ShownReview.NONE && cellReview.review != null) {
            if (icon == null) icon = ReviewBadge.icon(cellReview.shown)
            toolTipText = ReviewBadge.tooltip(toolTipText, cellReview.review, cellReview.shown, cellReview.source)
        }
        return component
    }
}

/**
 * Cell renderer for the "Usage" column, whose model value is the raw count.
 *
 * Never scanned, unused and used are three states, and the column used to separate them
 * by foreground colour alone — with `—` standing in for the first. Each now carries its
 * own icon and wording; the colour follows.
 */
internal class UsageCellRenderer(private val viewModel: TableViewModel) : DefaultTableCellRenderer() {
    override fun getTableCellRendererComponent(
        table: JTable,
        value: Any?,
        isSelected: Boolean,
        hasFocus: Boolean,
        row: Int,
        column: Int
    ): Component {
        val component = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
        val count = (value as? Int) ?: -1
        icon = null
        toolTipText = null
        if (!isSelected) {
            background = table.background
            foreground = table.foreground
        }

        when (viewModel.usageStatus(count)) {
            UsageStatus.NOT_SCANNED -> {
                text = NOT_SCANNED_LABEL
                icon = AllIcons.General.Information
                toolTipText = if (count == KeyUsageCounts.SHARED_USAGE) SHARED_TOOLTIP else NOT_SCANNED_TOOLTIP
                if (!isSelected) foreground = NOT_SCANNED_FOREGROUND
            }

            UsageStatus.ORPHAN -> {
                text = ORPHAN_LABEL
                icon = AllIcons.General.Warning
                toolTipText = ORPHAN_TOOLTIP
                if (!isSelected) foreground = ORPHAN_FOREGROUND
            }

            UsageStatus.DYNAMIC -> {
                text = DYNAMIC_LABEL
                icon = AllIcons.General.Information
                toolTipText = DYNAMIC_TOOLTIP
                if (!isSelected) foreground = DYNAMIC_FOREGROUND
            }

            UsageStatus.KEPT -> {
                text = KEPT_LABEL
                icon = AllIcons.General.Information
                toolTipText = KEPT_TOOLTIP
                if (!isSelected) foreground = DYNAMIC_FOREGROUND
            }

            UsageStatus.USED -> text = count.toString()
        }
        return component
    }
}

/** Draws nothing: the Usage cells before any scan, whose raw value is a placeholder count. */
private val BLANK_RENDERER = object : DefaultTableCellRenderer() {
    override fun setValue(value: Any?) {
        text = ""
    }
}

/** The width the header of view column [index] of [table] needs to show its text whole, margin included. */
internal fun headerWidth(table: JTable, index: Int): Int {
    val column = table.columnModel.getColumn(index)
    val renderer = column.headerRenderer ?: table.tableHeader.defaultRenderer
    val drawn = renderer.getTableCellRendererComponent(table, column.headerValue, false, false, -1, index)
    return drawn.preferredSize.width + JBUI.scale(8)
}

/** What the arrow of a sorted column takes in its header, drawn after the widths are set. */
private const val SORT_ARROW_WIDTH = 20

/**
 * Gives every column of [table] its renderer and its width, once the model holds [leading]
 * columns, [localeCount] locale columns and the usage column: [TranslationCellRenderer] on all but
 * the last, which takes [UsageCellRenderer] once the keys were [scanned]. Before any scan every
 * usage cell would say "Not scanned": the header says it once instead, its column grown to show it
 * whole. [review] is the review of a locale cell and [inherited] the locale it reads from; see
 * [TranslationCellRenderer].
 */
internal fun layOutColumns(
    table: JTable,
    leading: Int,
    localeCount: Int,
    withNamespace: Boolean,
    scanned: Boolean,
    viewModel: TableViewModel,
    review: (row: Int, column: Int, raw: String) -> CellReview,
    inherited: (row: Int, column: Int) -> String? = { _, _ -> null },
    namespaceNamed: Boolean = false,
    fuzzy: (row: Int, column: Int) -> Boolean = { _, _ -> false },
) {
    val translationRenderer = TranslationCellRenderer(leading, localeCount, viewModel, review, inherited, namespaceNamed, fuzzy)
    val usageRenderer = if (scanned) UsageCellRenderer(viewModel) else BLANK_RENDERER
    val usageColIdx = leading + localeCount
    val widths = viewModel.columnWidths(localeCount, withNamespace)

    for (i in 0 until table.columnCount) {
        val column = table.columnModel.getColumn(i)
        column.cellRenderer = if (i == usageColIdx) usageRenderer else translationRenderer
        widths.getOrNull(i)?.let { column.preferredWidth = JBUI.scale(it) }
        // A namespace name has no reason to fit in a width chosen for "common".
        if (withNamespace && i == 0) column.preferredWidth = maxOf(column.preferredWidth, contentWidth(table, i) + JBUI.scale(SORT_ARROW_WIDTH))
        if (i == usageColIdx && scanned) {
            // Its longest text is a status, not a number: "No reference" was cut at the column's usual width.
            val orphan = usageRenderer.getTableCellRendererComponent(table, 0, false, false, 0, i)
            column.preferredWidth = maxOf(column.preferredWidth, orphan.preferredSize.width + JBUI.scale(12))
        }
        if (i == usageColIdx && !scanned) {
            column.headerValue = PluginBundle.message("toolwindow.table.column.usage.not.scanned")
            // The column's usual width cut the header to "Usage (not c…": it grows to the whole of it.
            column.preferredWidth = maxOf(column.preferredWidth, headerWidth(table, i))
        }
    }
}

/**
 * Gives the [localeCount] locale columns after the [leading] ones of [table] what is left of
 * [viewportWidth], in proportion to the width each has. They never get less than the width they
 * start with: with many locales the table scrolls sideways, as before. A column [kept] holds to
 * the width it has.
 */
internal fun stretchLocaleColumns(
    table: JTable, leading: Int, localeCount: Int, viewportWidth: Int, kept: (TableColumn) -> Boolean = { false },
) {
    if (localeCount == 0 || viewportWidth <= 0 || table.columnCount < leading + localeCount) return
    val columns = table.columnModel.columns.toList()
    val locales = columns.subList(leading, leading + localeCount).filterNot(kept)
    val current = locales.sumOf { it.preferredWidth }
    if (current == 0) return
    val available = viewportWidth - (columns.sumOf { it.preferredWidth } - current)
    val minimum = JBUI.scale(TableViewModel.LOCALE_COLUMN_WIDTH)
    val widths = locales.map { maxOf(minimum, (available.toLong() * it.preferredWidth / current).toInt()) }
    locales.zip(widths).forEach { (column, width) -> column.preferredWidth = width }
}

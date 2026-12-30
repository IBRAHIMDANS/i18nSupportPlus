package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.SECONDARY_TEXT
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.tree.Tree as KeyTree
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Color
import java.awt.FlowLayout
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.SwingConstants
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

// ── Status marks ──────────────────────────────────────────────────────────────
// The status of a key must survive a screenshot printed in black and white, and a
// reader who does not separate red from orange (~8% of men). Every color below is
// therefore doubled: an icon on the node, and words after the key ("missing in fr").
private const val MARK_INHERITED = "↑"

/** Locales named after a key before the rest is counted. */
private const val MAX_LOCALES_NAMED = 4

/** Characters of the reference value shown after its key. */
private const val MAX_VALUE_LENGTH = 80

// ── Status colors ─────────────────────────────────────────────────────────────
// namedColor, never JBColor.RED / JBColor.ORANGE: those are fixed constants that no
// theme and no colorblind-friendly palette can reach. A named key resolves against the
// running theme first and only falls back to the literal pair given here.
private val COLOR_EMPTY = JBColor.namedColor("Label.warningForeground", JBColor(Color(0xA1740B), Color(0xF2C55C)))
private val COLOR_MISSING = JBColor.namedColor("Label.errorForeground", JBColor(Color(0xC7222D), Color(0xFF5261)))

// ICON_EMPTY and ICON_MISSING are shared with the statistics tab's list of untranslated
// keys, so an empty value wears the same mark in both places.
private val ICON_COMPLETE: Icon = IconLoader.getIcon("/icons/gutter_resolved.svg", TreeViewPanel::class.java)
internal val ICON_EMPTY: Icon = IconLoader.getIcon("/icons/gutter_partial.svg", TreeViewPanel::class.java)
internal val ICON_MISSING: Icon = IconLoader.getIcon("/icons/gutter_missing.svg", TreeViewPanel::class.java)

private val LINE_BREAKS = Regex("\\s*\\R\\s*")

/** Groups a search opens at most: past it the query says too little, and opening them all would hold back typing. */
private const val MAX_GROUPS_OPENED = 300

private const val ACTION_EDIT = "i18n.tree.edit"
private const val ACTION_OPEN_FILE = "i18n.tree.openFile"

private val NEUTRAL_STATUS = NodeStatus(KeyStatus.COMPLETE, emptyMap(), NodeCompleteness(0, 0))

/**
 * Panel displaying translations as a hierarchical tree.
 *
 * Each key shows its value in the reference locale, then only what is wrong with it: the locales
 * it is *missing in* or *empty in*, in words. A translated key says nothing more — a badge per
 * locale on every row (`en✓ fr✓ de✓`) hid the few that mattered. The status is carried by an
 * icon, by those words and by a color, so that neither a color-blind reader nor a custom theme
 * can erase it. Branch nodes count their keys (`7 of 9 keys complete`), which is what lets a gap
 * be found without expanding everything. A permanent legend sits at the bottom of the panel.
 *
 * Interaction: double-click or Enter edits the key, F4 opens the translation file at the
 * key, type-to-search jumps to a key, and a right-click menu carries the same actions, plus the
 * table's ones on a key ([TableKeyActions]): copy, rename, move and delete.
 *
 * When [moduleConfig] is non-null, only translations from that module are shown.
 */
class TreeViewPanel(private val project: Project, private val moduleConfig: ModuleConfig? = null) : JPanel(BorderLayout()) {

    private val viewModel = TreeViewModel()
    private val rootTreeNode = DefaultMutableTreeNode(PluginBundle.message("toolwindow.tree.root"))
    private val treeModel = DefaultTreeModel(rootTreeNode)
    private val tree = Tree(treeModel)
    private val scrollPane = JScrollPane(tree)
    private var allLocales: List<String> = emptyList()

    /** Shown only once a locale inherits a key: most projects have no regional locale and never need it. */
    private val inheritedLegend =
        legendItem(AllIcons.General.Information, PluginBundle.message("toolwindow.tree.legend.inherited", MARK_INHERITED))
            .apply { isVisible = false }

    /** Says which locale the values are read in; hidden while none is known. */
    private val referenceCaption = caption("").apply { isVisible = false }

    /** The locale whose value follows each key; null when no file matches the reference locale. */
    private var referenceLocale: String? = null

    /**
     * Status of every node, keyed by full path — computed once per reload by
     * [TreeViewModel.describeTree] rather than per repaint by the renderer.
     */
    private var nodeStatuses: Map<String, NodeStatus> = emptyMap()
    private var lastTranslationRoot: TranslationNode = TranslationNode(key = "root", fullPath = "", values = emptyMap())
    private var currentFilter: String = ""

    /** What was open before the search in progress, given back when it is cleared; null without a search. */
    private var openBeforeSearch: Map<String, Boolean>? = null
    private val keyActions = TableKeyActions(project, moduleConfig, ::refresh)

    /** Loads started by [refresh] and not finished yet; the tree paints busy while any is. */
    private var loading: Int = 0

    /** Loads are numbered in the order they start: two may run at once and end in the other order. */
    private var startedLoad = 0
    private var appliedLoad = 0

    init {
        tree.cellRenderer = TranslationTreeCellRenderer()
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) {
                    selectedNodeData()?.let { editTranslation(it) }
                }
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) showContextMenu(e)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) showContextMenu(e)
            }
        })
        registerShortcuts()
        // Searching inside collapsed nodes: the interesting keys are the ones still folded away.
        TreeSpeedSearch.installOn(tree, true) { path ->
            val node = path.lastPathComponent as? DefaultMutableTreeNode
            (node?.userObject as? TranslationNodeData)?.fullPath ?: node?.userObject?.toString() ?: ""
        }

        add(scrollPane, BorderLayout.CENTER)
        add(buildLegend(), BorderLayout.SOUTH)
    }

    /**
     * Reloads translation data and rebuilds the tree. [load] as in [TableViewPanel.refresh].
     */
    fun refresh(load: TranslationLoad = TranslationLoad(project, moduleConfig)) {
        setLoading(+1)
        val number = ++startedLoad
        ApplicationManager.getApplication().executeOnPooledThread {
            // A failed or cancelled load must not leave the tree painting busy for good.
            try {
                val translationRoot = viewModel.loadTranslations(project, moduleConfig, load)
                val locales = load.locales
                val config = Settings.getInstance(project).config()
                val statuses = viewModel.describeTree(translationRoot, locales, config::parentLocale)
                val reference = ReferenceLocale.of(moduleConfig, config, locales)
                val inherits = statuses.values.any { LocaleState.INHERITED in it.localeStates.values }

                ApplicationManager.getApplication().invokeLater {
                    // A load started later is already shown: this one read older files.
                    if (number < appliedLoad) return@invokeLater
                    appliedLoad = number
                    allLocales = locales
                    nodeStatuses = statuses
                    lastTranslationRoot = translationRoot
                    inheritedLegend.isVisible = inherits
                    referenceLocale = reference
                    referenceCaption.text = reference?.let { PluginBundle.message("toolwindow.tree.legend.reference", it) }.orEmpty()
                    referenceCaption.isVisible = reference != null
                    val position = scrollPane.viewport.viewPosition
                    rebuildTree(viewModel.filter(currentFilter, translationRoot), openGroups())
                    scrollPane.viewport.viewPosition = position
                }
            } finally {
                ApplicationManager.getApplication().invokeLater { setLoading(-1) }
            }
        }
    }

    /** Counted, as in [TableViewPanel]: a second load may start before the first ends. Runs on the EDT. */
    private fun setLoading(delta: Int) {
        loading += delta
        tree.setPaintBusy(loading > 0)
    }

    /**
     * Applies a text filter to the tree without reloading translation data, opening the groups that
     * hold a result. Pass an empty string to clear the filter: the groups are as they were before the
     * search, and the key selected in its results stays selected and in sight.
     */
    fun applyFilter(query: String) {
        if (query == currentFilter) return
        if (query.isNotBlank() && openBeforeSearch == null) openBeforeSearch = openGroups()
        val open = if (query.isBlank()) openBeforeSearch.orEmpty() else emptyMap()
        if (query.isBlank()) openBeforeSearch = null
        currentFilter = query
        rebuildTree(viewModel.filter(query, lastTranslationRoot), open)
        tree.selectionPath?.let(tree::scrollPathToVisible)
    }

    /**
     * Lays [root] out anew, the same nodes selected as before. Each group is open as [open] says by
     * path; one it does not know is open when it is a namespace, a heading over the first level the
     * tree used to show flat rather than one more click, or when it holds the results of a search.
     */
    private fun rebuildTree(root: TranslationNode, open: Map<String, Boolean>) {
        val selected = tree.selectionPaths.orEmpty().mapNotNull { dataOf(it)?.fullPath }.toSet()
        rootTreeNode.removeAllChildren()
        buildTreeNodes(root, rootTreeNode)
        treeModel.reload()
        tree.expandRow(0)

        val groups = nodes().filterNot { it.isLeaf }
        val showResults = currentFilter.isNotBlank() && groups.size <= MAX_GROUPS_OPENED
        for (group in groups) {
            val data = group.userObject as TranslationNodeData
            val path = TreePath(group.path)
            // Opening a group opens the ones around it: one inside a closed group stays closed.
            if (tree.isExpanded(path.parentPath) && open[data.fullPath] ?: (data.namespace != null || showResults)) tree.expandPath(path)
        }
        if (selected.isEmpty()) return
        tree.selectionPaths = nodes().filter { (it.userObject as TranslationNodeData).fullPath in selected }
            .map { TreePath(it.path) }.toTypedArray()
    }

    /** Every node under the root, a group before what it holds. */
    private fun nodes(): List<DefaultMutableTreeNode> =
        rootTreeNode.preorderEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>().drop(1).toList()

    /** Every group of the tree by path, and whether it is open. */
    private fun openGroups(): Map<String, Boolean> = nodes().filterNot { it.isLeaf }
        .associate { (it.userObject as TranslationNodeData).fullPath to tree.isExpanded(TreePath(it.path)) }

    private fun dataOf(path: TreePath): TranslationNodeData? =
        (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? TranslationNodeData

    private fun buildTreeNodes(node: TranslationNode, parent: DefaultMutableTreeNode) {
        for (child in viewModel.orderedChildren(node)) {
            // Statuses are looked up by full path, so a filtered view still reports the
            // completeness of the real key set rather than of what survived the filter.
            val data = TranslationNodeData(
                key = child.key,
                fullPath = child.fullPath,
                isLeaf = child.isLeaf,
                status = nodeStatuses[child.fullPath] ?: NEUTRAL_STATUS,
                namespace = child.namespace,
                value = referenceLocale?.let(child.values::get)?.let(::oneLine).orEmpty(),
            )
            val treeNode = DefaultMutableTreeNode(data)
            parent.add(treeNode)
            if (child.children.isNotEmpty()) {
                buildTreeNodes(child, treeNode)
            }
        }
    }

    // ── Actions ───────────────────────────────────────────────────────────────

    private fun registerShortcuts() {
        val inputMap = tree.getInputMap(JComponent.WHEN_FOCUSED)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ACTION_EDIT)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F4, 0), ACTION_OPEN_FILE)
        tree.actionMap.put(ACTION_EDIT, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                selectedNodeData()?.let { editTranslation(it) }
            }
        })
        tree.actionMap.put(ACTION_OPEN_FILE, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                selectedNodeData()?.let { openTranslationFile(it) }
            }
        })
        installShowMenuShortcut(tree) {
            tree.getPathBounds(tree.selectionPath)?.let { showContextMenu(it.x, it.y + it.height) }
        }
    }

    /**
     * The key selected; null when nothing is, or a group. Setting it brings the key in sight, its groups
     * opened; a key the search hides changes nothing.
     */
    internal var selectedKey: String?
        get() = selectedNodeData()?.takeIf { it.namespace == null && it.isLeaf }?.fullPath
        set(key) {
            val node = nodes().firstOrNull { (it.userObject as TranslationNodeData).fullPath == key } ?: return
            val path = TreePath(node.path)
            tree.selectionPath = path
            tree.scrollPathToVisible(path)
        }

    private fun selectedNodeData(): TranslationNodeData? =
        (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? TranslationNodeData

    private fun showContextMenu(e: MouseEvent) {
        val path = tree.getPathForLocation(e.x, e.y) ?: return
        tree.selectionPath = path
        showContextMenu(e.x, e.y)
    }

    /** Shows the menu of the selected node at ([x], [y]). */
    private fun showContextMenu(x: Int, y: Int) {
        contextMenu()?.show(tree, x, y)
    }

    /**
     * The menu of the selected node; null without one. Built from the node alone: the files are
     * read once an entry is chosen.
     */
    internal fun contextMenu(): JPopupMenu? {
        val data = selectedNodeData() ?: return null

        val menu = JPopupMenu()
        menu.add(menuItemWithKey(PluginBundle.message("toolwindow.tree.menu.edit"), KeyEvent.VK_ENTER).apply {
            isEnabled = data.isLeaf
            addActionListener { editTranslation(data) }
        })
        menu.add(menuItemWithKey(PluginBundle.message("toolwindow.tree.menu.open.file"), KeyEvent.VK_F4).apply {
            addActionListener { openTranslationFile(data) }
        })
        menu.add(JMenuItem(PluginBundle.message("toolwindow.tree.menu.copy.key")).apply {
            // A namespace group has no key: what its row names, and what a call site
            // writes before the `:`, is the namespace itself.
            val text = (data.namespace as? NamespaceFilter.Named)?.name ?: data.fullPath
            isEnabled = data.namespace !is NamespaceFilter.Default
            addActionListener { CopyPasteManager.getInstance().setContents(StringSelection(text)) }
        })
        menu.add(JMenuItem(PluginBundle.message("toolwindow.table.show.usages")).apply {
            isEnabled = data.namespace == null && data.isLeaf
            addActionListener {
                val bounds = tree.getPathBounds(tree.selectionPath) ?: return@addActionListener
                keyActions.showUsages(data.fullPath, RelativePoint(tree, Point(bounds.x, bounds.y + bounds.height)))
            }
        })
        menu.addSeparator()
        keyMenuItems(data).forEach(menu::add)
        return menu
    }

    /**
     * *Rename*, *Move* and *Delete*, the table's own. A group of keys is only renamed, as a level:
     * it is neither moved nor deleted, which would take every key below it. A namespace row holds
     * no key.
     */
    private fun keyMenuItems(data: TranslationNodeData): List<JMenuItem> {
        val isKey = data.namespace == null && data.isLeaf
        val isGroup = data.namespace == null && !data.isLeaf
        fun item(messageKey: String, enabled: Boolean, run: () -> Unit) = JMenuItem(PluginBundle.message(messageKey)).apply {
            isEnabled = enabled
            if (!enabled && isGroup) toolTipText = PluginBundle.message("toolwindow.tree.menu.group.unavailable")
            addActionListener { run() }
        }
        val rename = if (isGroup) item("toolwindow.tree.menu.rename.level", true) { keyActions.renameGroup(data.fullPath) }
            else item("toolwindow.table.rename.key", isKey) { keyActions.rename(data.fullPath) }
        return listOf(
            rename,
            item("toolwindow.table.duplicate.key", isKey) { keyActions.duplicate(data.fullPath) },
            item("toolwindow.table.move.key", isKey) { keyActions.move(data.fullPath) },
            item("toolwindow.table.delete.key", isKey) { keyActions.delete(data.fullPath) },
        )
    }

    private fun editTranslation(data: TranslationNodeData) {
        if (!data.isLeaf) return
        val dialog = TranslationDialog(project, buildFullKey(data.fullPath), Mode.EDIT, tabModule = moduleConfig)
        if (dialog.showAndGet()) {
            refresh()
        }
    }

    /**
     * Opens the first translation file holding [data]'s key, at the key's own offset.
     * Namespaced keys are looked up in the sources of that namespace first, so `common:x`
     * does not land in another file that happens to define `x` too.
     *
     * On a namespace group there is no key to land on: the first file of that namespace
     * opens at its top instead.
     */
    private fun openTranslationFile(data: TranslationNodeData) {
        val keyString = data.fullPath
        ApplicationManager.getApplication().executeOnPooledThread {
            val sources = TranslationDataLoader.findSources(project, moduleConfig)
            val config = Settings.getInstance(project).config()
            if (data.namespace != null) {
                val defaultNamespaces = config.defaultNamespaces()
                val wanted: (String) -> Boolean = when (val group = data.namespace) {
                    is NamespaceFilter.Named -> { namespace -> namespace == group.name }
                    else -> { namespace -> namespace in defaultNamespaces }
                }
                val file = ReadAction.compute<VirtualFile?, RuntimeException> {
                    sources.firstOrNull { wanted(TranslationDataLoader.extractNamespace(it, defaultNamespaces.first())) }
                        ?.tree?.value()?.containingFile?.virtualFile
                } ?: return@executeOnPooledThread
                ApplicationManager.getApplication().invokeLater { OpenFileDescriptor(project, file, 0).navigate(true) }
                return@executeOnPooledThread
            }
            val (namespace, segments) = parseTranslationKey(keyString, config)
            val candidates = if (namespace.isNullOrEmpty()) sources
            else sources.filter { TranslationDataLoader.extractNamespace(it) == namespace }.ifEmpty { sources }

            val target = ReadAction.compute<Pair<VirtualFile, Int>?, RuntimeException> {
                for (source in candidates) {
                    var node: KeyTree<PsiElement>? = source.tree
                    for (segment in segments) {
                        node = node?.findChild(segment)
                    }
                    val psi: PsiElement = node?.value() ?: continue
                    val file = psi.containingFile?.virtualFile ?: continue
                    return@compute file to psi.textOffset
                }
                null
            } ?: return@executeOnPooledThread

            ApplicationManager.getApplication().invokeLater {
                OpenFileDescriptor(project, target.first, target.second).navigate(true)
            }
        }
    }

    /**
     * Builds a FullKey from a flat key string, handling the optional namespace prefix.
     *   "menu.home"        → FullKey(ns=null, compositeKey=[menu, home])
     *   "common:menu.home" → FullKey(ns=Literal(common), compositeKey=[menu, home])
     */
    private fun buildFullKey(keyString: String): FullKey {
        val (namespace, segments) = parseTranslationKey(keyString, Settings.getInstance(project).config())
        return FullKey(
            source = keyString,
            ns = namespace?.takeIf { it.isNotEmpty() }?.let { Literal(it) },
            compositeKey = segments.map { Literal(it) }
        )
    }

    // ── Legend ────────────────────────────────────────────────────────────────

    /**
     * Permanent legend: without it the icons are one more code to guess.
     */
    private fun buildLegend(): JPanel {
        val states = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(12), JBUI.scale(2)))
        states.add(legendItem(ICON_COMPLETE, PluginBundle.message("toolwindow.tree.legend.complete")))
        states.add(legendItem(ICON_EMPTY, PluginBundle.message("toolwindow.tree.legend.empty")))
        states.add(legendItem(ICON_MISSING, PluginBundle.message("toolwindow.tree.legend.missing")))
        states.add(inheritedLegend)
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(2, 0, 2, 12)
            add(states, BorderLayout.CENTER)
            add(referenceCaption, BorderLayout.EAST)
        }
    }

    private fun legendItem(icon: Icon, text: String): JBLabel =
        JBLabel(text, icon, SwingConstants.LEADING).apply { font = JBFont.small() }

    private fun caption(text: String): JBLabel = JBLabel(text).apply {
        font = JBFont.small()
        foreground = SECONDARY_TEXT
    }

    // ── Node model ────────────────────────────────────────────────────────────

    /**
     * Data holder for tree node user objects. [status] is the headless description
     * computed by [TreeViewModel]; the renderer only turns it into pixels.
     * [namespace] is set on a namespace group row, see [TranslationNode.namespace].
     * [value] is the key's text in the reference locale, on one line; empty when it has none.
     */
    private data class TranslationNodeData(
        val key: String,
        val fullPath: String,
        val isLeaf: Boolean,
        val status: NodeStatus,
        val namespace: NamespaceFilter? = null,
        val value: String = "",
    ) {
        override fun toString(): String = key
    }

    // ── Renderer ──────────────────────────────────────────────────────────────

    /**
     * Draws a node as: status icon + key + reference value + what is wrong (leaf), or
     * folder icon + key + completeness (branch). A namespace group gets its own icon and
     * a bold label, so the boundary between two namespaces is read from the shape of the
     * row rather than from a prefix repeated on every key.
     *
     * On a selected row the status colors are dropped in favour of the selection
     * foreground — the words and the icon still carry the status, and readable text
     * beats a color fighting the selection band.
     */
    private inner class TranslationTreeCellRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            val node = value as? DefaultMutableTreeNode ?: return
            val data = node.userObject as? TranslationNodeData
            if (data == null) {
                // The root node holds a plain label, not a translation key.
                append(node.userObject?.toString().orEmpty(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                return
            }

            icon = when {
                data.namespace != null -> AllIcons.Nodes.ModuleGroup
                data.isLeaf -> statusIcon(data.status.status)
                else -> AllIcons.Nodes.Folder
            }
            append(data.key, if (data.namespace != null) SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
            if (data.isLeaf) appendValueAndProblems(data, selected) else appendCompleteness(data, selected)

            toolTipText = if (data.namespace != null) PluginBundle.message("toolwindow.tree.namespace.tooltip", data.key) else data.fullPath
            // Screen readers get the status as words, not as a color.
            setAccessibleStatusText(statusLabel(data.status.status))
        }

        private fun appendValueAndProblems(data: TranslationNodeData, selected: Boolean) {
            if (data.value.isNotEmpty()) append("  ${data.value}", secondary())
            appendLocales(data, LocaleState.MISSING, "toolwindow.tree.problem.missing", COLOR_MISSING, selected)
            appendLocales(data, LocaleState.EMPTY, "toolwindow.tree.problem.empty", COLOR_EMPTY, selected)
            // Not a problem: the locale reads its language's value. Told apart from a value of its own.
            data.status.localeStates.filterValues { it == LocaleState.INHERITED }.keys.forEach {
                append("  $MARK_INHERITED $it", secondary())
            }
        }

        /** The locales of [data] in [state], in the sentence [messageKey]; nothing when there is none. */
        private fun appendLocales(data: TranslationNodeData, state: LocaleState, messageKey: String, color: Color, selected: Boolean) {
            val locales = data.status.localeStates.filterValues { it == state }.keys
            if (locales.isEmpty()) return
            val named = locales.take(MAX_LOCALES_NAMED).joinToString()
            val rest = locales.size - MAX_LOCALES_NAMED
            val list = if (rest > 0) PluginBundle.message("toolwindow.tree.problem.more", named, rest) else named
            append("  " + PluginBundle.message(messageKey, list), problemAttributes(color, selected))
        }

        private fun appendCompleteness(data: TranslationNodeData, selected: Boolean) {
            val completeness = data.status.completeness
            if (completeness.total == 0) return
            if (completeness.isComplete) {
                append("  " + PluginBundle.message("toolwindow.tree.keys", completeness.total), secondary())
            } else {
                // Incomplete is orange, as in the statistics: red is kept for the keys themselves.
                append(
                    "  " + PluginBundle.message("toolwindow.tree.keys.complete", completeness.complete, completeness.total),
                    problemAttributes(COLOR_EMPTY, selected)
                )
            }
        }

        private fun problemAttributes(color: Color, selected: Boolean): SimpleTextAttributes =
            if (selected) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, color)

        /** Texts next to the key, not the key: readable, where the color of a disabled text is not. */
        private fun secondary() = SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, SECONDARY_TEXT)
    }

    private fun oneLine(value: String): String =
        StringUtil.shortenTextWithEllipsis(value.trim().replace(LINE_BREAKS, " "), MAX_VALUE_LENGTH, 0, true)

    // ── Status ↔ presentation ─────────────────────────────────────────────────

    private fun statusIcon(status: KeyStatus): Icon = when (status) {
        KeyStatus.COMPLETE -> ICON_COMPLETE
        KeyStatus.EMPTY -> ICON_EMPTY
        KeyStatus.MISSING -> ICON_MISSING
    }

    private fun statusLabel(status: KeyStatus): String = when (status) {
        KeyStatus.COMPLETE -> PluginBundle.message("toolwindow.tree.status.complete")
        KeyStatus.EMPTY -> PluginBundle.message("toolwindow.tree.status.empty")
        KeyStatus.MISSING -> PluginBundle.message("toolwindow.tree.status.missing")
    }
}

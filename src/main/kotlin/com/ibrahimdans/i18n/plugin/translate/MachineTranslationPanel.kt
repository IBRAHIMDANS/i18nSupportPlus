package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.ide.settings.COMMENT_WIDTH
import com.ibrahimdans.i18n.plugin.ide.settings.FORM_COMMENT_WIDTH
import com.ibrahimdans.i18n.plugin.ide.settings.ItemEditorPanel
import com.ibrahimdans.i18n.plugin.ide.settings.EmptyList
import com.ibrahimdans.i18n.plugin.ide.settings.ListEditorPanel
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JTextArea
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * The *Machine Translation* form: the opt-in, then the engines tried in order, one typed form each,
 * then what every engine of the project shares: the glossary, the form of address, the instructions.
 *
 * It edits [settings], a detached copy the configurable applies, and collects the API keys typed in
 * [keys] — written to the password safe on *Apply* only. [test] translates a sample with the selected
 * engine and key; the configurable runs it off the EDT, as it does [readKey]: the password safe may be
 * a keychain that asks for its password.
 */
internal class MachineTranslationPanel(
    private val settings: MachineTranslationSettings.Settings,
    private val storedKey: (engine: EngineState, report: (KeyAccess) -> Unit) -> Unit,
    private val test: (EngineConfig, String, (String) -> Unit) -> Unit
) : ItemEditorPanel<EngineState>() {

    /** API keys typed in this form, by engine id. */
    val keys = mutableMapOf<String, String>()

    /** The address of each engine when the form opened: the project file's, not one the user typed. */
    private val opened: Map<String, String?> = settings.engines.associate { it.id to originOf(it.url) }

    /** Id of the engine the form shows, and the address its key was asked for. */
    private var shown: Pair<String, String?>? = null

    /** The stored key the engine shown may not use until the user confirms it. */
    private var withheld: KeyAccess.Withheld? = null

    val enabledBox = JCheckBox(PluginBundle.message("settings.translate.enabled"), settings.enabled).apply {
        name = PluginBundle.message("settings.translate.enabled")
        addItemListener { settings.enabled = isSelected; refresh() }
    }

    private val offNote = panel { row { comment(PluginBundle.message("settings.translate.off.comment"), COMMENT_WIDTH) } }

    // The icon carries the alarm, the text the colour of any other: orange on white could not be read.
    private val warning = panel {
        row {
            icon(AllIcons.General.Warning).align(AlignY.TOP).gap(RightGap.SMALL)
            text(PluginBundle.message("settings.translate.warning"), COMMENT_WIDTH)
        }
    }

    private val localNote = JLabel(PluginBundle.message("settings.translate.local")).apply { foreground = UIUtil.getContextHelpForeground(); isVisible = false }

    private val presetCombo = JComboBox(DefaultComboBoxModel(TranslationEngines.presets.map { it.id }.toTypedArray())).apply {
        name = PluginBundle.message("settings.translate.preset")
        // The longest name would set the width of the page; the combo takes the one it is given.
        prototypeDisplayValue = TranslationEngines.presets.minBy { it.name.length }.id
        renderer = javax.swing.DefaultListCellRenderer().let { base ->
            // `value` is null while no engine is selected: rendered blank, a cast would fail every repaint
            javax.swing.ListCellRenderer { list, value, index, selected, focus ->
                val label = (value as? String)?.let { TranslationEngines.preset(it)?.name ?: it }
                base.getListCellRendererComponent(list, label, index, selected, focus)
            }
        }
        addActionListener { applyPreset(selectedItem as? String) }
    }

    private val nameField = boundTextField(PluginBundle.message("settings.translate.name"), 28) { e, v -> e.copy(name = v) }
    private val urlField = boundTextField(PluginBundle.message("settings.translate.url"), 28) { e, v -> e.copy(url = v) }
    private val pathField = boundTextField(PluginBundle.message("settings.translate.responsePath"), 28) { e, v -> e.copy(responsePath = v) }
    private val headersArea = boundTextArea(PluginBundle.message("settings.translate.headers"), 3) { e, v -> e.copy(headers = v) }
    private val bodyArea = boundTextArea(PluginBundle.message("settings.translate.body"), 6) { e, v -> e.copy(body = v) }
    private val unescapeBox = boundCheckBox(PluginBundle.message("settings.translate.unescapeHtml")) { e, v -> e.copy(unescapeHtml = v) }

    val keyField = JPasswordField(28).apply {
        name = PluginBundle.message("settings.translate.apiKey")
        document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = keyTyped()
            override fun removeUpdate(e: DocumentEvent?) = keyTyped()
            override fun changedUpdate(e: DocumentEvent?) = keyTyped()
        })
    }

    private val keyNoteLabel = JLabel().apply { name = "translate.key.note"; icon = AllIcons.General.Warning }

    private val confirmKeyButton = JButton(PluginBundle.message("settings.translate.key.confirm")).apply {
        name = "translate.key.confirm"
        // Written as if typed: saved for the engine's address on Apply. An empty key leaves the field silent, hence the call.
        addActionListener {
            withheld?.let {
                keyField.text = it.key
                keyTyped()
            }
        }
    }

    private val keyNote = panel {
        row { cell(keyNoteLabel) }
        row { cell(confirmKeyButton) }
    }.apply { isVisible = false }

    private val testButton = JButton(PluginBundle.message("settings.translate.test")).apply {
        name = "translate.test"
        addActionListener { runTest() }
    }

    val testResult = JLabel(" ").apply { name = "translate.test.result" }

    // In the form rather than under the list: ListEditorPanel is shared with the module settings.
    private val upButton = JButton(PluginBundle.message("settings.translate.moveUp")).apply {
        name = "translate.moveUp"
        addActionListener { moveSelected(-1) }
    }

    private val downButton = JButton(PluginBundle.message("settings.translate.moveDown")).apply {
        name = "translate.moveDown"
        addActionListener { moveSelected(1) }
    }

    /** The glossary, one term per line ([GlossaryTerm.parse]); the copy follows as it is typed. */
    val glossaryArea = JTextArea(GlossaryTerm.format(settings.glossary), 4, AREA_COLUMNS).apply {
        name = PluginBundle.message("settings.translate.glossary")
        document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = glossaryTyped()
            override fun removeUpdate(e: DocumentEvent?) = glossaryTyped()
            override fun changedUpdate(e: DocumentEvent?) = glossaryTyped()
        })
    }

    /** The form of address by locale ([FormalitySetting.parse]); the copy follows as it is typed. */
    val formalityField = JBTextField(FormalitySetting.format(settings.formality), AREA_COLUMNS).apply {
        name = PluginBundle.message("settings.translate.formality")
        emptyText.text = "de: informal; fr: formal"
        document.addDocumentListener(typed { settings.formality = FormalitySetting.parse(text) })
    }

    /** The project's instructions, kept as typed: blank lines are skipped when sent. */
    val instructionArea = JTextArea(settings.instruction, 3, AREA_COLUMNS).apply {
        name = PluginBundle.message("settings.translate.instruction")
        lineWrap = true
        document.addDocumentListener(typed { settings.instruction = text })
    }

    private val glossaryForm = panel {
        row(PluginBundle.message("settings.translate.glossary")) {
            scrollCell(glossaryArea).align(AlignX.FILL).comment(PluginBundle.message("settings.translate.glossary.comment"), maxLineLength = COMMENT_WIDTH)
        }
        row(PluginBundle.message("settings.translate.formality")) {
            cell(formalityField).align(AlignX.FILL).comment(PluginBundle.message("settings.translate.formality.comment"), maxLineLength = COMMENT_WIDTH)
        }
        row(PluginBundle.message("settings.translate.instruction")) {
            scrollCell(instructionArea).align(AlignX.FILL).comment(PluginBundle.message("settings.translate.instruction.comment"), maxLineLength = COMMENT_WIDTH)
        }
    }

    private fun typed(onChange: () -> Unit) = object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent?) = onChange()
        override fun removeUpdate(e: DocumentEvent?) = onChange()
        override fun changedUpdate(e: DocumentEvent?) = onChange()
    }

    init {
        editor = ListEditorPanel(
            items = settings.engines,
            detailForm = detailForm(),
            newItem = { EngineState.of(TranslationEngines.presets.first()) },
            labelOf = { it.name.ifBlank { it.url } },
            listName = "translate.engines",
            addLabel = PluginBundle.message("settings.translate.add"),
            addName = "translate.add",
            removeLabel = PluginBundle.message("settings.translate.remove"),
            removeName = "translate.remove",
            onSelectionChanged = ::bind,
            listLabel = PluginBundle.message("settings.translate.engines"),
            empty = EmptyList(PluginBundle.message("settings.translate.empty.title"), PluginBundle.message("settings.translate.empty.text")),
        )
        // Not on every keystroke: the keychain is asked once the address is written.
        urlField.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent?) = readKeyOfAddress()
        })
        val top = JPanel(BorderLayout()).apply {
            add(enabledBox, BorderLayout.NORTH)
            add(warning, BorderLayout.CENTER)
            add(offNote, BorderLayout.SOUTH)
        }
        add(top, BorderLayout.NORTH)
        add(editor, BorderLayout.CENTER)
        add(glossaryForm, BorderLayout.SOUTH)
        bind(null)
        editor.selectFirst()
        refresh()
    }

    private fun detailForm(): JPanel = panel {
        row(PluginBundle.message("settings.translate.order")) { cell(upButton); cell(downButton) }
        row(PluginBundle.message("settings.translate.preset")) { cell(presetCombo).align(AlignX.FILL) }
        row(PluginBundle.message("settings.translate.name")) { cell(nameField) }
        row(PluginBundle.message("settings.translate.url")) { cell(urlField) }
        row("") { cell(localNote) }
        row(PluginBundle.message("settings.translate.apiKey")) { cell(keyField) }
        row("") { cell(keyNote) }
        row(PluginBundle.message("settings.translate.headers")) { scrollCell(headersArea).align(AlignX.FILL) }
        row(PluginBundle.message("settings.translate.body")) {
            // On its own, the area asks for the width of its longest line, and the page grows past its window.
            scrollCell(bodyArea).align(AlignX.FILL).comment(PluginBundle.message("settings.translate.body.glossaryComment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        row(PluginBundle.message("settings.translate.responsePath")) { cell(pathField) }
        row("") { cell(unescapeBox) }
        row("") { cell(testButton); cell(testResult) }
    }

    private fun boundTextArea(label: String, rows: Int, apply: (EngineState, String) -> EngineState) =
        JTextArea(rows, AREA_COLUMNS).apply {
            name = label
            lineWrap = true
            document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) = mutate { apply(it, text) }
                override fun removeUpdate(e: DocumentEvent?) = mutate { apply(it, text) }
                override fun changedUpdate(e: DocumentEvent?) = mutate { apply(it, text) }
            })
        }

    /** Fills the selected engine from [presetId]; the form is written, so the engine follows. */
    private fun applyPreset(presetId: String?) {
        if (loading) return
        val selected = editor.selected() ?: return
        val preset = presetId?.let(TranslationEngines::preset) ?: return
        if (selected.preset == preset.id) return
        val filled = EngineState.of(preset).copy(id = selected.id)
        mutate { filled }
        bind(filled)
    }

    private fun glossaryTyped() {
        // The list is replaced in place: the configurable compares the copy it handed over.
        val terms = GlossaryTerm.parse(glossaryArea.text)
        settings.glossary.clear()
        settings.glossary.addAll(terms)
    }

    private fun keyTyped() {
        if (loading) return
        editor.selected()?.let { keys[it.id] = String(keyField.password) }
        showWithheld(null)
    }

    private fun bind(engine: EngineState?) {
        shown = engine?.let(::target)
        fill(engine)
        showWithheld(null)
        if (engine != null && engine.id !in keys) readKey(engine) { showStoredKey(target(engine), it) }
    }

    /** Whether the address of [engine] was typed in this form, or comes with an engine added here. */
    fun entered(engine: EngineState): Boolean = originOf(engine.url).let { it != null && it != opened[engine.id] }

    /** The stored key of [engine]; an address typed in this form needs no confirmation, a key kept for another one does. */
    private fun readKey(engine: EngineState, report: (KeyAccess) -> Unit) = storedKey(engine) { access ->
        report(if (access is KeyAccess.Withheld && access.key.isEmpty() && entered(engine)) KeyAccess.Granted("") else access)
    }

    private fun target(engine: EngineState) = engine.id to originOf(engine.url)

    /** Asks for the key again when the engine shown now points to another address. */
    private fun readKeyOfAddress() {
        val engine = editor.selected() ?: return
        val current = target(engine)
        if (current == shown || engine.id in keys) return
        shown = current
        readKey(engine) { showStoredKey(current, it) }
    }

    /** The key may come after another engine was selected, or after one was typed: neither is written over. */
    private fun showStoredKey(target: Pair<String, String?>, access: KeyAccess) {
        if (target.first in keys || shown != target) return
        loading = true
        try {
            keyField.text = (access as? KeyAccess.Granted)?.key.orEmpty()
        } finally {
            loading = false
        }
        showWithheld(access as? KeyAccess.Withheld)
    }

    private fun showWithheld(access: KeyAccess.Withheld?) {
        withheld = access
        keyNote.isVisible = access != null
        if (access == null) return
        val note = when {
            !access.confirmable -> "settings.translate.address.noHost"
            access.key.isEmpty() -> "settings.translate.address.withheld"
            else -> "settings.translate.key.withheld"
        }
        val confirm = if (access.key.isEmpty()) "settings.translate.address.confirm" else "settings.translate.key.confirm"
        confirmKeyButton.text = PluginBundle.message(confirm)
        keyNoteLabel.text = "<html><body width='${JBUI.scale(NOTE_WIDTH)}'>" +
            StringUtil.escapeXmlEntities(PluginBundle.message(note, access.address)) + "</body></html>"
        // Without a readable address there is nothing to save the key for.
        confirmKeyButton.isVisible = access.confirmable
    }

    private fun fill(engine: EngineState?) = load(engine) { selected ->
        presetCombo.selectedItem = selected?.preset
        nameField.text = selected?.name.orEmpty()
        // Shown from its start: the caret left at the end of a long name hides which engine it is.
        nameField.caretPosition = 0
        urlField.text = selected?.url.orEmpty()
        headersArea.text = selected?.headers.orEmpty()
        bodyArea.text = selected?.body.orEmpty()
        pathField.text = selected?.responsePath.orEmpty()
        unescapeBox.isSelected = selected?.unescapeHtml == true
        keyField.text = selected?.let { keys[it.id] }.orEmpty()
        testResult.text = " "
        localNote.isVisible = selected?.runsHere() == true
        listOf(presetCombo, nameField, urlField, headersArea, bodyArea, pathField, unescapeBox, keyField, testButton)
            .forEach { it.isEnabled = selected != null }
        val index = selected?.let { settings.engines.indexOf(it) } ?: -1
        upButton.isEnabled = index > 0
        downButton.isEnabled = index >= 0 && index < settings.engines.size - 1
        // They tell the engines how to translate: without one they are of use only to who wrote them.
        glossaryForm.isVisible = settings.engines.isNotEmpty() ||
            settings.glossary.isNotEmpty() || settings.formality.isNotEmpty() || settings.instruction.isNotBlank()
    }

    /**
     * Moves the selected engine [offset] places in the fallback order. The engines are swapped, not
     * edited, in the copy the configurable compares; the list shows the same model, found by name.
     */
    private fun moveSelected(offset: Int) {
        val engine = editor.selected() ?: return
        val from = settings.engines.indexOf(engine)
        val to = from + offset
        if (from < 0 || to !in settings.engines.indices) return
        settings.engines[from] = settings.engines[to].also { settings.engines[to] = engine }
        @Suppress("UNCHECKED_CAST")
        val list = find(editor, "translate.engines") as? JList<EngineState> ?: return
        (list.model as? DefaultListModel<EngineState>)?.let { model ->
            model.set(from, settings.engines[from])
            model.set(to, engine)
        }
        list.selectedIndex = to
        bind(engine)
    }

    private fun find(root: Component, name: String): Component? {
        if (root.name == name) return root
        return (root as? Container)?.components?.firstNotNullOfOrNull { find(it, name) }
    }

    private fun runTest() {
        val engine = editor.selected() ?: return
        testResult.foreground = JBColor.foreground()
        testResult.text = PluginBundle.message("settings.translate.test.running")
        val config = engine.toConfig(GlossaryTerm.glossary(settings.glossary), settings.style())
        val report = { message: String -> testResult.text = message }
        val typed = keys[engine.id]
        if (typed != null) return test(config, typed, report)
        // Asked again rather than taken from the field: the URL may have changed since it was filled.
        readKey(engine) { access ->
            when (access) {
                is KeyAccess.Granted -> test(config, access.key, report)
                is KeyAccess.Withheld -> if (shown?.first == engine.id) {
                    testResult.text = " "
                    shown = target(engine)
                    showStoredKey(target(engine), access)
                }
            }
        }
    }

    private fun refresh() {
        warning.isVisible = enabledBox.isSelected
        offNote.isVisible = !enabledBox.isSelected
        editor.isEnabled = enabledBox.isSelected
        glossaryArea.isEnabled = enabledBox.isSelected
        formalityField.isEnabled = enabledBox.isSelected
        instructionArea.isEnabled = enabledBox.isSelected
    }

    override fun onItemChanged() {
        localNote.isVisible = editor.selected()?.runsHere() == true
    }

    private companion object {
        /** Narrow on purpose: the fields fill the page, and the page must fit a small settings window. */
        const val AREA_COLUMNS = 30

        /** The width the note about the key wraps at. */
        const val NOTE_WIDTH = 260
    }
}

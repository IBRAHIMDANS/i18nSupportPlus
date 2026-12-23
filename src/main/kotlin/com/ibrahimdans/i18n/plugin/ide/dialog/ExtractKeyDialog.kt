package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.actions.ExtractAnswer
import com.ibrahimdans.i18n.plugin.ide.actions.ExtractKeyModel
import com.ibrahimdans.i18n.plugin.tree.PluralCategories
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.psi.PsiElement
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Font
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

/**
 * *Extract i18n key* in one window: reuse a key already holding the text, or pick a namespace,
 * name the key and fill the locales — the reference one starts with the text — while the call
 * the code will receive is previewed underneath. Laid out as *Create Translation*, see [LabelColumn].
 *
 * It replaces a chain of up to five prompts: *Text Already Translated*, *Input i18n key*, a bare
 * *Translation Value*, a popup listing every translation file of the project, then *Fill
 * Remaining Locales*. The file picked in the popup never reached the code, and the last prompt
 * wrote the key into every namespace.
 *
 * Reads nothing itself: [ExtractKeyModel] was loaded outside the EDT. Writes nothing either —
 * [answer] says what was decided, and the action applies it in one command with the code.
 */
internal class ExtractKeyDialog(
    private val project: Project,
    private val model: ExtractKeyModel,
    private val caller: PsiElement,
) : DialogWrapper(project) {

    /** What OK decided; null until then, and after Cancel. */
    var answer: ExtractAnswer? = null
        private set

    private val offered = model.existingKeys.take(MAX_OFFERED_KEYS)
    internal val reuseButtons = offered.map { JBRadioButton(PluginBundle.message("action.intention.extract.key.reuse.option", it)) }
    internal val createButton = JBRadioButton(PluginBundle.message("action.intention.extract.key.reuse.create"))

    internal val namespaceCombo = ComboBox(model.namespaces.toTypedArray())
    private val addNamespaceButton = squareAddButton(namespaceCombo)

    /** The group the key goes under, completed from the groups of the selected namespace. */
    internal val parentField = GroupField(project, model.parents(model.initialNamespace), model.initialParent(model.initialNamespace))
    internal val keyField = JBTextField(model.proposedName(model.initialNamespace))
    private val keyStatus = keyStatusLabel()
    private val localesHost = JPanel(BorderLayout())
    private val fields = LinkedHashMap<LocalizationSource, JBTextArea>()

    /** Unchecked, the locales left empty hold the key with an empty value. */
    internal val copyReferenceBox = JBCheckBox(PluginBundle.message("dialog.key.copy", model.referenceLocale.orEmpty()))
    internal val note = KeyNoteFields()
    private val labels = LabelColumn()
    internal val previewLabel = JBLabel()

    /** The variables as currently named; their placeholders are the ones standing in the fields. */
    private val variables = model.variables.toMutableList()
    internal val variableFields = model.variables.map { JBTextField(it.name, VARIABLE_COLUMNS) }

    /** Writes `key_one`, `key_other`… — offered while a `{{count}}` is passed. */
    internal val pluralBox = JBCheckBox(PluginBundle.message("dialog.extract.plural.label"))
    private val pluralFields = LinkedHashMap<LocalizationSource, LinkedHashMap<String, JBTextArea>>()
    private var pluralRow: Row? = null
    private var pluralOffered = model.canPluralise(model.variables)

    init {
        title = PluginBundle.message("dialog.extract.title")
        setOKButtonText(PluginBundle.message("dialog.extract.ok"))
        // One key holding the text is the obvious intent; with several, choosing is the user's call.
        (if (offered.size == 1) reuseButtons.first() else createButton).isSelected = true
        model.initialNamespace?.let { namespaceCombo.selectedItem = it }
        init()
    }

    override fun createCenterPanel(): JComponent {
        (reuseButtons + createButton).forEach { it.addActionListener { refresh() } }
        var proposed = keyField.text
        var proposedParent = parentField.text
        namespaceCombo.addActionListener {
            parentField.setVariants(model.parents(namespace()))
            if (parentField.text == proposedParent) parentField.text = model.initialParent(namespace()).also { proposedParent = it }
            // A name the user has not touched follows the style of the namespace selected.
            if (keyField.text == proposed) keyField.text = model.proposedName(namespace()).also { proposed = it }
            rebuildLocales()
            refresh()
        }
        parentField.addDocumentListener(object : com.intellij.openapi.editor.event.DocumentListener {
            override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) = refresh()
        })
        parentField.setPlaceholder(PluginBundle.message("dialog.extract.parent.placeholder"))
        // One label for the two: neither says which half of the key it is.
        parentField.accessibleContext.accessibleName = PluginBundle.message("dialog.extract.parent.name")
        keyField.accessibleContext.accessibleName = PluginBundle.message("dialog.translation.key.label")
        addNamespaceButton.addActionListener { addNamespace() }
        keyField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = refresh()
        })
        pluralBox.addActionListener { rebuildLocales(); refresh() }
        variableFields.forEachIndexed { index, field ->
            field.document.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = renameVariable(index, field.text.trim())
            })
        }
        previewLabel.font = Font(Font.MONOSPACED, Font.PLAIN, UIUtil.getLabelFont().size)
        val content = createContent()
        rebuildLocales()
        refresh()
        return dialogBody(content)
    }

    private fun createContent(): JComponent = panel {
        row(labels.label(PluginBundle.message("dialog.extract.text.label"))) {
            label("“${model.text.ellipsised()}”").bold()
        }
        if (offered.isNotEmpty()) {
            // The UI DSL only takes radio buttons inside a buttonsGroup, which groups them.
            buttonsGroup(PluginBundle.message("dialog.extract.existing.label")) {
                reuseButtons.forEach { button -> row { cell(button) } }
                val hidden = model.existingKeys.size - offered.size
                if (hidden > 0) row { comment(PluginBundle.message("action.intention.extract.key.reuse.more", hidden)) }
                row { cell(createButton) }
            }
        }
        row(labels.label(PluginBundle.message("dialog.translation.namespace.label"))) {
            cell(namespaceCombo).gap(RightGap.SMALL)
            cell(addNamespaceButton)
        }
        row(labels.label(PluginBundle.message("dialog.translation.key.label"))) {
            // Flat keys have no levels, hence no group.
            cell(if (model.keySeparator.isEmpty()) keyField else groupAndName(parentField, model.keySeparator, keyField)).align(AlignX.FILL)
        }
        row("") { cell(keyStatus).align(AlignX.FILL) }
        if (variables.isNotEmpty()) {
            group(PluginBundle.message("dialog.extract.variables.label"), indent = false) {
                model.variables.forEachIndexed { index, variable ->
                    row(labels.label(variable.expression)) {
                        cell(variableFields[index]).comment(PluginBundle.message("dialog.extract.variables.comment"))
                    }
                }
                pluralRow = row(labels.label("")) { cell(underFields(pluralBox)).comment(PluginBundle.message("dialog.extract.plural.comment"), COMMENT_LENGTH) }
                    .visible(pluralOffered)
            }
        }
        row { cell(localesHost).align(AlignX.FILL) }
        if (model.referenceLocale != null) row(labels.label("")) { cell(underFields(copyReferenceBox)) }
        note.addTo(this, labels)
        row { cell(TitledSeparator(PluginBundle.message("dialog.extract.code.label"))).align(AlignX.FILL) }
        row { cell(codeBox()).align(AlignX.FILL) }
    }

    /** [previewLabel] on the editor's background: what it shows is code. */
    private fun codeBox(): JComponent = JPanel(BorderLayout()).apply {
        val scheme = EditorColorsManager.getInstance().globalScheme
        background = scheme.defaultBackground
        previewLabel.foreground = scheme.defaultForeground
        border = JBUI.Borders.empty(8, 10)
        // Its padding is part of the box, not room to spill over.
        putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps.EMPTY)
        add(previewLabel, BorderLayout.CENTER)
    }

    private fun namespace(): String? = namespaceCombo.selectedItem as? String

    private fun reused(): String? = offered.getOrNull(reuseButtons.indexOfFirst { it.isSelected })

    /**
     * The key as typed — parent and name — without the namespace prefix, in case it was typed too.
     * Empty without a name: the parent alone names a group, not the key to create.
     */
    private fun keyText(): String =
        if (keyField.text.isBlank()) ""
        else model.join(parentField.text.trim().removePrefix(model.prefix(namespace())), keyField.text)

    /**
     * One field per file of the selected namespace, the reference locale first and holding the
     * text. Values already typed are kept, by locale, across namespace changes.
     */
    private fun rebuildLocales() {
        val typed = fields.entries.associate { (source, field) -> source.localeLabel() to field.text }
        val typedForms = pluralFields.entries.associate { (source, forms) -> source.localeLabel() to forms.mapValues { it.value.text } }
        fields.clear()
        pluralFields.clear()
        val plural = pluralBox.isSelected && pluralOffered
        labels.startOver()
        localesHost.removeAll()
        localesHost.add(panel {
            val sources = model.sources(namespace())
            val path = LocalePaths.common(sources.map { it.displayPath to it.localeLabel() })
            if (sources.isNotEmpty()) row { cell(translationsTitle(path)).align(AlignX.FILL) }
            sources.forEach { source ->
                val locale = source.localeLabel()
                val reference = locale == model.referenceLocale || (fields.isEmpty() && pluralFields.isEmpty())
                if (plural) {
                    val forms = LinkedHashMap<String, JBTextArea>()
                    pluralFields[source] = forms
                    model.pluralForms(locale).forEach { category ->
                        val initial = typedForms[locale]?.get(category) ?: typed[locale] ?: if (reference) currentText() else ""
                        val title = "$locale · $category"
                        val field = growingValueField(initial, title).also { forms[category] = it }
                        row(labels.rebuiltLabel(localeTitle(title, locale == model.referenceLocale))) { cell(fieldPane(field)).align(AlignX.FILL) }
                    }
                    if (path == null) row("") { comment(source.displayPath) }
                } else {
                    val initial = typed[locale] ?: typedForms[locale]?.get(PluralCategories.OTHER) ?: if (reference) currentText() else ""
                    val field = growingValueField(initial, locale)
                    fields[source] = field
                    row(labels.rebuiltLabel(localeTitle(locale, locale == model.referenceLocale))) {
                        val area = cell(fieldPane(field)).align(AlignX.FILL)
                        if (path == null) area.comment(source.displayPath)
                    }
                }
            }
        }, BorderLayout.CENTER)
        localesHost.revalidate()
        localesHost.repaint()
    }

    /** Every value field, plural forms included. */
    private fun valueFields(): List<JBTextArea> = fields.values + pluralFields.values.flatMap { it.values }

    /** The text with its placeholders as the variables are currently named. */
    private fun currentText(): String = model.textFor(variables)

    /**
     * Follows a variable renamed in its field: its placeholder is renamed in every locale's
     * value — `{{name}}` becomes `{{userName}}` — and in the call previewed.
     */
    private fun renameVariable(index: Int, newName: String) {
        if (newName.isEmpty()) return refresh()
        val old = variables[index]
        val renamed = model.variables[index].renamed(newName)
        valueFields().forEach { field -> field.text = field.text.replace(old.placeholder, renamed.placeholder) }
        variables[index] = renamed
        refresh()
    }

    /** Enables what the choice needs, and says what the key and the code will be. */
    private fun refresh() {
        val reused = reused()
        (listOf(namespaceCombo, addNamespaceButton, parentField, keyField, copyReferenceBox, note.descriptionField, note.maxLengthField) + variableFields)
            .forEach { it.isEnabled = reused == null }
        valueFields().forEach { it.isEnabled = reused == null }
        // i18next picks the form on `count`: renamed, the variable no longer selects any.
        val pluralisable = model.canPluralise(variables)
        if (pluralOffered != pluralisable) {
            pluralOffered = pluralisable
            pluralRow?.visible(pluralisable)
            if (pluralBox.isSelected) rebuildLocales()
        }
        pluralBox.isVisible = pluralisable
        pluralBox.isEnabled = reused == null
        val check = if (reused == null) model.checkKey(namespace(), keyText()) else KeyCheck.AVAILABLE
        val conflict = if (reused == null) model.conflict(namespace(), keyText())?.let(::message) else null
        when {
            reused != null || check == KeyCheck.EMPTY -> keyStatus.showKeyStatus(null, "")
            conflict != null -> keyStatus.showKeyStatus(AllIcons.General.Error, conflict)
            check == KeyCheck.INVALID_SEGMENT ->
                keyStatus.showKeyStatus(AllIcons.General.Error, PluginBundle.message("dialog.translation.key.status.invalid"))
            check == KeyCheck.TAKEN ->
                keyStatus.showKeyStatus(AllIcons.General.Warning, PluginBundle.message("dialog.translation.key.status.taken"))
            else -> model.codeKey(namespace(), keyText()).let { key ->
                keyStatus.showKeyStatus(AllIcons.General.InspectionsOK, PluginBundle.message("dialog.translation.key.status.available", key), key)
            }
        }
        previewLabel.text = when {
            reused != null -> model.reusePreview(reused)
            keyText().isEmpty() -> ""
            else -> model.preview(namespace(), keyText(), variables)
        }
    }

    /**
     * Creates a namespace without leaving the dialog. The prompt is anchored to the button: a
     * project-anchored one would open under this modal dialog.
     */
    private fun addNamespace() {
        val name = Messages.showInputDialog(
            addNamespaceButton,
            PluginBundle.message("toolwindow.action.add.namespace.prompt"),
            PluginBundle.message("toolwindow.action.add.namespace"),
            null,
            null,
            object : InputValidator {
                override fun checkInput(inputString: String?) = TranslationDialog.isValidNamespace(inputString)
                override fun canClose(inputString: String?) = TranslationDialog.isValidNamespace(inputString)
            }
        )?.trim()
        if (name.isNullOrBlank()) return
        val viewModel = DialogViewModel(project)
        viewModel.createNamespace(name)
        model.addNamespace(name, viewModel.sourcesFor(listOf(name), caller))
        if ((0 until namespaceCombo.itemCount).none { namespaceCombo.getItemAt(it) == name }) namespaceCombo.addItem(name)
        // Selecting the item fires the listener, which rebuilds the fields.
        namespaceCombo.selectedItem = name
    }

    override fun doValidate(): ValidationInfo? {
        if (reused() != null) return null
        when (model.checkKey(namespace(), keyText())) {
            KeyCheck.EMPTY -> return ValidationInfo(PluginBundle.message("dialog.translation.error.key.empty"), keyField)
            KeyCheck.INVALID_SEGMENT -> return ValidationInfo(PluginBundle.message("dialog.translation.key.status.invalid"), keyField)
            KeyCheck.TAKEN, KeyCheck.AVAILABLE -> Unit
        }
        model.conflict(namespace(), keyText())?.let { return ValidationInfo(message(it), keyField) }
        model.variableProblem(variables)?.let { name ->
            val field = variableFields.getOrNull(variables.indexOfFirst { it.name == name })
            return ValidationInfo(PluginBundle.message("dialog.extract.variables.invalid", name), field)
        }
        if (valueFields().none { it.text.isNotBlank() }) {
            return ValidationInfo(PluginBundle.message("dialog.translation.error.value.required"), valueFields().firstOrNull())
        }
        return note.validate()
    }

    override fun doOKAction() {
        answer = reused()?.let { ExtractAnswer.Reuse(it) } ?: ExtractAnswer.Create(
            namespace(),
            keyText(),
            fields.mapValues { it.value.text },
            copyReference = copyReferenceBox.isSelected,
            variables = variables.toList(),
            plurals = pluralFields.mapValues { (_, forms) -> forms.mapValues { it.value.text } },
            note = note.shown,
        )
        super.doOKAction()
    }

    // ── For ExtractKeyDialogTest: a test container builds the dialog but never shows it ──

    /** The values typed, by locale — `en` — or by locale and plural form — `en.one`. */
    internal fun typedValues(): Map<String, String> =
        fields.entries.associate { (source, field) -> source.localeLabel() to field.text } +
            pluralFields.entries.flatMap { (source, forms) -> forms.map { (form, field) -> "${source.localeLabel()}.$form" to field.text } }

    /** What OK would refuse, or null. */
    internal fun validationError(): String? = doValidate()?.message

    /** Presses OK: [answer] is set. */
    internal fun confirm() = doOKAction()

    override fun getPreferredFocusedComponent(): JComponent = keyField.also { it.selectAll() }

    private fun message(conflict: ExtractKeyModel.Conflict): String = when (conflict) {
        is ExtractKeyModel.Conflict.LeafAsParent -> PluginBundle.message("dialog.extract.conflict.leaf", conflict.path)
        is ExtractKeyModel.Conflict.GroupAsLeaf -> PluginBundle.message("dialog.extract.conflict.group", conflict.path)
    }

    private fun String.ellipsised(): String = if (length <= MAX_TEXT_SHOWN) this else take(MAX_TEXT_SHOWN - 1) + "…"

    private companion object {
        /** Existing keys offered as choices; the rest are counted. */
        const val MAX_OFFERED_KEYS = 5
        const val MAX_TEXT_SHOWN = 80
        const val VARIABLE_COLUMNS = 16
    }
}

package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.readTranslationFiles
import com.intellij.icons.AllIcons
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.TextFieldWithAutoCompletion
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

/**
 * The translation dialog's key: the group it goes under and its name, the live status under them and,
 * in CREATE mode, the Namespace combo and its "+" button.
 *
 * The key is checked while it is typed rather than at OK time: available, already taken (which stays
 * confirmable — correcting a value is what the dialog is for) or malformed. [onNamespaceSelected] is
 * told of every namespace the combo or the "+" button selects: the dialog rebuilds its rows for it,
 * then calls [scopeTo] with the files it shows.
 */
internal class DialogKeyField(
    private val project: Project,
    private val fullKey: FullKey,
    private val mode: Mode,
    private val viewModel: DialogViewModel,
    private val onNamespaceSelected: (String) -> Unit,
) {

    /**
     * Empty when the project stores flat keys: the parser never splits such a key, so a namespace
     * prepended to it was written as part of the key itself (`translation:menu.home`). The combo
     * still picks the files the key goes to; the key only names itself.
     */
    private val nsSeparator: String =
        Settings.getInstance(project).config().let { if (it.usesFlatKeys()) "" else it.nsSeparator }

    /**
     * Empty when the project stores flat keys: there is then nothing to split, and a dot inside
     * a key is a character like any other rather than a level change.
     */
    private val keySeparator: String =
        Settings.getInstance(project).config().let { if (it.usesFlatKeys()) "" else it.keySeparator }

    /**
     * What a CREATE dialog opens on — see [DialogViewModel.initialCreateState]. In EDIT mode
     * the field shows the key whole and the namespace is the key's own.
     */
    private val initialState: Pair<String?, String>? =
        if (mode == Mode.CREATE) DialogViewModel.initialCreateState(fullKey, nsSeparator, Settings.getInstance(project).config().keySeparator) else null

    /** The namespace a CREATE dialog opened on; null in EDIT mode. */
    val initialNamespace: String? = initialState?.first

    /**
     * The group a new key goes under, completed from those of the selected namespace; null where a key
     * is not split into levels: in EDIT mode, which shows it whole, and in a project of flat keys.
     */
    val groupField: TextFieldWithAutoCompletion<String>? = initialState?.second?.takeIf { keySeparator.isNotEmpty() }?.let { text ->
        GroupField(project, emptyList(), text.substringBeforeLast(keySeparator, "")).apply {
            setPlaceholder(PluginBundle.message("dialog.extract.parent.placeholder"))
            accessibleContext.accessibleName = PluginBundle.message("dialog.extract.parent.name")
        }
    }

    /** The name of the key, or the whole key where there is no [groupField]. */
    val field = JBTextField(initialState?.second?.let { if (groupField == null) it else it.substringAfterLast(keySeparator) } ?: fullKey.source).apply {
        accessibleContext.accessibleName = PluginBundle.message("dialog.translation.key.label")
    }
    val statusLabel: JBLabel = keyStatusLabel()

    /** What the *Key* row holds: the group and the name, or the one field. */
    val control: JComponent = groupField?.let { groupAndName(it, keySeparator, field) } ?: field

    private var namespaceCombo: JComboBox<String>? = null

    /** The namespace the key was written with when no file holds it yet: selected all the same, for "+" to create. */
    private var missingNamespace: String? = null

    /** Keys already defined under the selected namespace; refreshed together with the sources. */
    private var keysInNamespace: Set<String> = emptySet()

    /** Keys of the selected namespace that only other modules define, with their names; refreshed with the sources. */
    private var keysInOtherModules: Map<String, List<String>> = emptyMap()

    /** Makes the field live: [onChange] runs after the status on each keystroke. */
    fun install(onChange: () -> Unit) {
        field.isEditable = (mode == Mode.CREATE)
        val changed = { refreshStatus(); onChange() }
        field.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = changed()
        })
        groupField?.addDocumentListener(object : com.intellij.openapi.editor.event.DocumentListener {
            override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) = changed()
        })
    }

    /**
     * The namespace combo, which owns the namespace the key will be written under.
     * A [JComboBox] built over a non-empty array selects its first item, so the initial
     * selection is the one the sources are first built for.
     */
    fun namespaceComboBox(): JComboBox<String> {
        val existing = viewModel.loadNamespaces()
        missingNamespace = initialNamespace?.takeIf { it.isNotBlank() && it !in existing && lacksFile(it) }
        val namespaces = (existing + listOfNotNull(missingNamespace)).sorted()
        val combo = JComboBox(namespaces.toTypedArray())
        combo.accessibleContext.accessibleName = PluginBundle.message("dialog.translation.namespace.label")
        namespaceCombo = combo
        // Selected before the listener is attached: the initial rows are built once, below.
        if (initialNamespace in namespaces) combo.selectedItem = initialNamespace
        combo.addActionListener {
            val selected = combo.selectedItem as? String ?: return@addActionListener
            onNamespaceSelected(selected)
        }
        return combo
    }

    /** Whether [namespace] has no file but could have one: a project of one file per locale has no place for it. */
    private fun lacksFile(namespace: String): Boolean {
        if (viewModel.sourcesFor(listOf(namespace)).isNotEmpty()) return false
        val sources = project.service<LocalizationSourceService>().findAllSources(project)
        val plan = DialogViewModel.planNamespace(namespace, sources, Settings.getInstance(project).config(), project.basePath ?: return false)
        return plan is DialogViewModel.NamespacePlan.Create
    }

    private fun isMissingSelected(): Boolean = missingNamespace != null && selectedNamespace() == missingNamespace

    private fun missingMessage(): String = PluginBundle.message("dialog.translation.namespace.missing", missingNamespace.orEmpty())

    /**
     * The "+" button creating a namespace without leaving the dialog, next to [combo]. It asks for no
     * name while the selected namespace is the one lacking its file.
     */
    fun addNamespaceButton(combo: JComponent): JButton {
        val addButton = squareAddButton(combo)
        addButton.addActionListener {
            missingNamespace?.takeIf { isMissingSelected() && it.matches(FILE_NAME_REGEX) }?.let {
                createNamespace(it)
                return@addActionListener
            }
            // Parented on the button, not on the project: this prompt is opened from inside
            // a modal dialog, so it has to be anchored to that dialog's window. A
            // project-parented one is anchored to the IDE frame instead, which the modal
            // dialog sits above.
            val input = Messages.showInputDialog(
                addButton,
                PluginBundle.message("toolwindow.action.add.namespace.prompt"),
                PluginBundle.message("toolwindow.action.add.namespace"),
                null,
                null,
                namespaceValidator()
            )?.trim()
            if (input.isNullOrBlank()) return@addActionListener
            createNamespace(input)
        }
        return addButton
    }

    private fun createNamespace(name: String) {
        val combo = namespaceCombo ?: return
        viewModel.createNamespace(name)
        // Refresh combo with new namespaces and select the newly created one
        val updated = readTranslationFiles(project) { viewModel.loadNamespaces() }
        if (missingNamespace in updated) missingNamespace = null
        combo.removeAllItems()
        (updated + listOfNotNull(missingNamespace)).sorted().forEach { combo.addItem(it) }
        combo.selectedItem = name
        // Selecting an item the combo already held fires no event, so the refresh the
        // listener would have done is asked for explicitly.
        onNamespaceSelected(name)
    }

    /**
     * Re-reads what [namespace] already defines among [sources], so the key check answers about the
     * namespace actually selected, and offers its groups. Only CREATE mode asks whether a
     * key is free; EDIT mode is looking at one that exists, so it never pays for these reads.
     * [otherModules] when the rows are a module's: without a caller or a tab's module they are the
     * project's, and no other module's file is left out to point to.
     */
    fun scopeTo(namespace: String?, sources: Set<LocalizationSource>, otherModules: Boolean) {
        keysInNamespace = if (mode == Mode.CREATE) viewModel.existingKeys(namespace, sources) else emptySet()
        keysInOtherModules = if (mode == Mode.CREATE && otherModules) viewModel.keysInOtherModules(namespace, sources) else emptyMap()
        groupField?.setVariants(DialogViewModel.groupsOf(keysInNamespace, keySeparator).map { it.joinToString(keySeparator) })
    }

    /**
     * The key as the two fields spell it, empty without a name: the group alone names no key. A name
     * carrying its namespace (`cart:promo.applied`, pasted whole) is the whole key.
     */
    fun typed(): String {
        val name = field.text.orEmpty().trim()
        val group = groupField?.text.orEmpty().trim().removeSuffix(keySeparator)
        val whole = nsSeparator.isNotEmpty() && name.contains(nsSeparator)
        return if (name.isEmpty() || group.isEmpty() || whole) name else "$group$keySeparator$name"
    }

    /** Types [key] into the two fields, for tests. */
    fun type(key: String) {
        groupField?.text = key.substringBeforeLast(keySeparator, "")
        field.text = if (groupField == null) key else key.substringAfterLast(keySeparator)
    }

    /**
     * The key as typed, without the namespace the combo contributes: the check and the set of
     * existing keys both speak in keys relative to their namespace.
     */
    private fun keyText(): String {
        val typed = typed()
        val namespace = selectedNamespace()
        return if (mode == Mode.CREATE && !namespace.isNullOrBlank() && nsSeparator.isNotEmpty()) {
            typed.removePrefix("$namespace$nsSeparator")
        } else {
            typed
        }
    }

    fun selectedNamespace(): String? =
        if (mode == Mode.CREATE) namespaceCombo?.selectedItem as? String else fullKey.ns?.text

    /**
     * Says under the field what the typed key will do, while it is being typed. An empty field
     * says nothing: the dialog opens empty, and shouting at a user who has not typed yet is
     * noise — OK-time validation still refuses it.
     */
    fun refreshStatus() {
        if (mode != Mode.CREATE) return statusLabel.showKeyStatus(null, "")
        if (isMissingSelected()) return statusLabel.showKeyStatus(AllIcons.General.Warning, missingMessage())
        when (DialogViewModel.checkKey(keyText(), keySeparator, keysInNamespace)) {
            KeyCheck.EMPTY -> statusLabel.showKeyStatus(null, "")
            KeyCheck.INVALID_SEGMENT ->
                statusLabel.showKeyStatus(AllIcons.General.Error, PluginBundle.message("dialog.translation.key.status.invalid"))
            KeyCheck.TAKEN ->
                statusLabel.showKeyStatus(AllIcons.General.Warning, PluginBundle.message("dialog.translation.key.status.taken"))
            KeyCheck.AVAILABLE -> {
                val elsewhere = keysInOtherModules[keyText()]
                if (elsewhere == null) {
                    val key = qualified(keyText())
                    statusLabel.showKeyStatus(
                        AllIcons.General.InspectionsOK, PluginBundle.message("dialog.translation.key.status.available", key), key
                    )
                } else {
                    val message = PluginBundle.message("dialog.translation.key.status.other.module", elsewhere.joinToString { "'$it'" })
                    statusLabel.showKeyStatus(AllIcons.General.Information, message)
                }
            }
        }
    }

    /** [key] under the selected namespace, unless it already carries one of its own. */
    private fun qualified(key: String): String {
        val namespace = selectedNamespace()
        // The separator comes from the settings rather than being a hard-coded ':', so a project
        // that separates namespaces differently is written the way it reads.
        return if (namespace.isNullOrBlank() || nsSeparator.isEmpty() || key.contains(nsSeparator)) key else "$namespace$nsSeparator$key"
    }

    /**
     * The key *OK* writes: the one opened in EDIT mode; in CREATE mode the one typed, under the selected
     * namespace — null when it does not parse.
     */
    fun effectiveKey(): FullKey? {
        if (mode != Mode.CREATE) return fullKey
        return viewModel.parseKey(qualified(keyText()))
    }

    /** Why *OK* cannot take the key typed, or null when it can. EDIT mode never refuses its key. */
    fun validate(): ValidationInfo? {
        if (mode != Mode.CREATE) return null
        if (isMissingSelected()) return ValidationInfo(missingMessage(), namespaceCombo)
        return when (DialogViewModel.checkKey(keyText(), keySeparator, keysInNamespace)) {
            KeyCheck.EMPTY -> ValidationInfo(PluginBundle.message("dialog.translation.error.key.empty"), field)
            KeyCheck.INVALID_SEGMENT -> ValidationInfo(PluginBundle.message("dialog.translation.key.status.invalid"), field)
            // An existing key is not an error: correcting a translation is what this dialog
            // is for. The warning under the field is the whole of what is owed here.
            KeyCheck.TAKEN, KeyCheck.AVAILABLE -> null
        }
    }

    /**
     * Rejects an invalid namespace while the user types, so the input dialog cannot be
     * confirmed with a name we would have to reject afterwards in a second dialog.
     * The input is trimmed first, as the caller trims the accepted value too.
     */
    private fun namespaceValidator() = object : InputValidator {
        override fun checkInput(inputString: String?): Boolean = isValidNamespace(inputString)

        override fun canClose(inputString: String?): Boolean = isValidNamespace(inputString)
    }

    companion object {
        private val NAMESPACE_REGEX = Regex("[a-zA-Z0-9-]+")

        /** A namespace read in the code may hold an underscore too; never a path. */
        private val FILE_NAME_REGEX = Regex("[a-zA-Z0-9_-]+")

        /**
         * A namespace names a translation file, so it is restricted to letters, digits and
         * hyphens. The rule is named and reachable rather than inlined in the validator: the
         * validator is a widget listener and cannot be exercised headlessly, and this rule
         * used to live in an after-the-fact error dialog with nothing pinning it.
         */
        fun isValidNamespace(name: String?): Boolean =
            name?.trim()?.matches(NAMESPACE_REGEX) == true
    }
}

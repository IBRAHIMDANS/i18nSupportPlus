package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.factory.CallTemplate
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleTemplateResolver.IssueKind
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleTemplateResolver.RootStatus
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleTemplateResolver.TemplateIssue
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleTemplateResolver.TemplateResolution
import com.ibrahimdans.i18n.plugin.ide.whatsnew.PluginVersion
import com.ibrahimdans.i18n.plugin.parser.KeyTemplate
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.HyperlinkLabel
import com.intellij.ui.JBColor
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.event.HyperlinkEvent
import javax.swing.text.DefaultCaret

/**
 * Modules editor: the configured modules on the left, one typed form on the right.
 *
 * It replaces a six-column table of free text where a framework name, a directory and three
 * path templates were all typed blind. Here the framework is picked from a list, the root
 * directory has a folder chooser, and the templates are shown resolving to the file they
 * actually produce — so a typo is visible where it is made rather than at runtime.
 *
 * When `i18n-check.json` lists the modules ([configFile]), the list shows the file's and only their
 * *Active* box stays editable: the file is where the team changes them, while putting a module
 * aside is each developer's choice, stored with their own settings.
 */
internal class ModulesEditorPanel(
    private val settings: Settings,
    private val project: Project,
    /** What `i18n-check.json` holds; its modules, when it lists them, are shown greyed out. */
    private val configFile: ConfigFileView = ConfigFileView(),
    /** Asked before a preset overwrites templates typed by hand; a test answers it without a dialog. */
    private val confirmOverwrite: (Component, String) -> Boolean = { parent, label ->
        Messages.showYesNoDialog(
            parent,
            PluginBundle.message("settings.modules.preset.overwrite.message", label),
            PluginBundle.message("settings.modules.preset.overwrite.title"),
            null
        ) == Messages.YES
    }
) : ItemEditorPanel<ModuleConfig>() {

    private val nameField = boundTextField(PluginBundle.message("settings.modules.name"), 20) { module, value ->
        module.copy(name = value)
    }

    private val rootField = boundTextField(PluginBundle.message("settings.modules.rootDirectory"), 24) { module, value ->
        module.copy(rootDirectory = value)
    }

    private val codeRootsField = boundTextField(PluginBundle.message("settings.modules.codeRoots"), 24) { module, value ->
        module.copy(codeRoots = value)
    }

    private val pathField = boundTextField(PluginBundle.message("settings.modules.pathTemplate"), 24) { module, value ->
        module.copy(pathTemplate = value)
    }

    private val fileField = boundTextField(PluginBundle.message("settings.modules.fileTemplate"), 24) { module, value ->
        module.copy(fileTemplate = value)
    }

    private val keyField = boundTextField(PluginBundle.message("settings.modules.keyTemplate"), 24) { module, value ->
        module.copy(keyTemplate = value)
    }

    private val keyTemplateProblem = JLabel().apply {
        name = PluginBundle.message("settings.modules.keyTemplate.invalid")
        foreground = JBColor.RED
        isVisible = false
    }

    private val referenceLocaleField =
        boundTextField(PluginBundle.message("settings.modules.referenceLocale"), 8) { module, value ->
            module.copy(referenceLocale = value)
        }

    private val referenceLocaleCombo = LocaleChoice.combo(referenceLocaleField)

    private val callTemplateField =
        boundTextField(PluginBundle.message("settings.modules.callTemplate"), 24) { module, value ->
            module.copy(callTemplate = value)
        }

    private val callTemplateProblem = JLabel().apply {
        name = PluginBundle.message("settings.modules.callTemplate.invalid")
        foreground = JBColor.RED
        isVisible = false
    }

    private val enabledBox = boundCheckBox(PluginBundle.message("settings.modules.enabled")) { module, value ->
        module.copy(enabled = value)
    }

    private val writeDefaultValueBox =
        boundCheckBox(PluginBundle.message("settings.modules.writeDefaultValue")) { module, value ->
            module.copy(writeDefaultValue = value)
        }

    private val presetCombo = createPresetCombo()

    private val suggestLink = createSuggestLink()

    private val browseButton = createBrowseButton()

    private val resolutionArea = createResolutionArea()

    /** True when `i18n-check.json` lists the modules: the page then edits their *Active* box only. */
    private val heldByFile = ProjectConfigFile.MODULES in configFile.held

    /**
     * The modules listed: the stored ones, edited in place, or — when the file lists them — the
     * file's as they apply, whose *Active* box is written back through [Settings.setConfig].
     */
    private val modules: MutableList<ModuleConfig> =
        if (heldByFile) settings.config().modules.toMutableList() else settings.modules

    init {
        editor = ListEditorPanel(
            items = modules,
            detailForm = detailForm(),
            newItem = ::newModule,
            labelOf = ::label,
            listName = "modules.list",
            addLabel = PluginBundle.message("settings.modules.add"),
            addName = "modules.add",
            removeLabel = PluginBundle.message("settings.modules.remove"),
            removeName = "modules.remove",
            onSelectionChanged = ::bind,
            listLabel = PluginBundle.message("settings.modules.label"),
            empty = EmptyList(PluginBundle.message("settings.modules.empty.title"), PluginBundle.message("settings.modules.empty.text")),
        )
        add(editor, BorderLayout.CENTER)
        if (heldByFile) {
            add(heldBanner(), BorderLayout.NORTH)
            // Adding or removing a module is a change to the file, not to this page.
            editor.freeze(PluginBundle.message("settings.config.file.held.tooltip", ProjectConfigFile.PATH))
        }

        bind(null)
        editor.selectFirst()

        // The height is a deliberate choice: how many rows of the list to show before it
        // scrolls. The width is not ours to pick — it is whatever the detail form inside needs.
        // Pinning it narrower does not scroll the overflow, it cuts it off the right edge, which
        // is how the field comments reached the screen mid-sentence.
        //
        // Measured last, and not next to the `add` above: the preset combo is built empty and
        // only receives its items in `bind`, so a width read before that misses them.
        preferredSize = Dimension(maxOf(JBUI.scale(EDITOR_MIN_WIDTH), editor.preferredSize.width), JBUI.scale(EDITOR_HEIGHT))
    }

    // --- form ---

    private fun detailForm(): JPanel = panel {
        row(PluginBundle.message("settings.modules.name")) { cell(nameField) }
        row("") { cell(enabledBox).comment(PluginBundle.message("settings.modules.enabled.comment"), maxLineLength = FORM_COMMENT_WIDTH) }
        row(PluginBundle.message("settings.modules.preset")) { cell(presetCombo) }
        row("") { cell(suggestLink) }
        row(PluginBundle.message("settings.modules.rootDirectory")) {
            cell(rootField)
            cell(browseButton)
        }
        row(PluginBundle.message("settings.modules.codeRoots")) {
            cell(codeRootsField).comment(PluginBundle.message("settings.modules.codeRoots.comment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        row(PluginBundle.message("settings.modules.pathTemplate")) {
            cell(pathField).comment(PluginBundle.message("settings.modules.pathTemplate.comment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        row(PluginBundle.message("settings.modules.fileTemplate")) { cell(fileField) }
        row(PluginBundle.message("settings.modules.keyTemplate")) {
            cell(keyField).comment(PluginBundle.message("settings.modules.keyTemplate.comment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        row("") { cell(keyTemplateProblem) }
        row(PluginBundle.message("settings.modules.referenceLocale")) {
            cell(referenceLocaleCombo).comment(PluginBundle.message("settings.modules.referenceLocale.comment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        row(PluginBundle.message("settings.modules.callTemplate")) {
            cell(callTemplateField).comment(PluginBundle.message("settings.modules.callTemplate.comment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        row("") { cell(callTemplateProblem) }
        row("") {
            cell(writeDefaultValueBox).comment(PluginBundle.message("settings.modules.writeDefaultValue.comment"), maxLineLength = FORM_COMMENT_WIDTH)
        }
        group(PluginBundle.message("settings.modules.resolution")) {
            row { cell(resolutionArea).align(AlignX.FILL) }
        }
    }

    private fun createResolutionArea(): JTextArea {
        val area = JTextArea(4, 30)
        area.name = PluginBundle.message("settings.modules.resolution")
        area.isEditable = false
        area.isOpaque = false
        area.lineWrap = true
        area.wrapStyleWord = true
        // A caret following the report scrolls the page down to it, past the name of the module.
        (area.caret as? DefaultCaret)?.updatePolicy = DefaultCaret.NEVER_UPDATE
        return area
    }

    private fun createPresetCombo(): JComboBox<String> {
        val combo = JComboBox<String>()
        combo.name = PluginBundle.message("settings.modules.preset")
        combo.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean
            ): Component {
                val component = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val preset = value as? String ?: ""
                // index -1 is the closed combo, showing the selected module's preset.
                val custom = index == -1 && editor.selected()?.let(LayoutPresets::isCustom) == true
                (component as JLabel).text =
                    if (custom) PluginBundle.message("settings.modules.preset.custom", presetLabel(preset)) else presetLabel(preset)
                return component
            }
        }
        combo.addActionListener { choosePreset(combo.selectedItem as? String ?: "") }
        return combo
    }

    /**
     * Stores [preset] and fills the templates with its layout: at once when they hold nothing typed
     * by hand, after confirmation otherwise. Written through the fields, so the resolution report
     * follows as it does for a manual edit.
     */
    private fun choosePreset(preset: String) {
        if (loading) return
        val module = editor.selected() ?: return
        if (module.preset == preset) return
        mutate { it.copy(preset = preset) }
        val layout = LayoutPresets.of(preset) ?: return
        if (LayoutPresets.matches(module, layout)) return
        if (!LayoutPresets.isReplaceable(module) && !confirmOverwrite(this, presetLabel(preset))) return
        pathField.text = layout.pathTemplate
        fileField.text = layout.fileTemplate
        keyField.text = layout.keyTemplate
    }

    /** Offers a module's own layout as a new preset, through a pre-filled GitHub issue. */
    private fun createSuggestLink(): HyperlinkLabel = HyperlinkLabel(PluginBundle.message("settings.modules.preset.suggest")).apply {
        name = PluginBundle.message("settings.modules.preset.suggest")
        isVisible = false
        addHyperlinkListener { event ->
            if (event.eventType != HyperlinkEvent.EventType.ACTIVATED) return@addHyperlinkListener
            editor.selected()?.let { PresetSuggestion.url(it, PluginVersion.current) }?.let(BrowserUtil::browse)
        }
    }

    private fun createBrowseButton(): JButton {
        val button = JButton(PluginBundle.message("settings.modules.browse"))
        button.name = "modules.root.browse"
        button.addActionListener { chooseRootDirectory() }
        return button
    }

    private fun chooseRootDirectory() {
        val chosen = FileChooser.chooseFile(
            FileChooserDescriptorFactory.createSingleFolderDescriptor(),
            project,
            null
        ) ?: return
        // The field is the single source of truth: writing to it runs the usual binding.
        rootField.text = relativeToProject(chosen.path, basePath())
    }

    // --- selection ---

    private fun bind(module: ModuleConfig?) = load(module) { selected ->
        nameField.text = selected?.name ?: ""
        rootField.text = selected?.rootDirectory ?: ""
        codeRootsField.text = selected?.codeRoots ?: ""
        pathField.text = selected?.pathTemplate ?: ""
        fileField.text = selected?.fileTemplate ?: ""
        keyField.text = selected?.keyTemplate ?: ""
        referenceLocaleField.text = selected?.referenceLocale ?: ""
        callTemplateField.text = selected?.callTemplate ?: ""
        writeDefaultValueBox.isSelected = selected?.writeDefaultValue ?: false
        enabledBox.isSelected = selected?.enabled ?: true
        presetCombo.model = DefaultComboBoxModel(presetItems(selected?.preset ?: ""))
        presetCombo.selectedItem = selected?.preset ?: ""
        setFormEnabled(selected != null)
    }

    /** Lists the project's locales in the reference locale field, once [LocaleChoice.discover] found them. */
    fun offerLocales(locales: List<String>) = LocaleChoice.offer(referenceLocaleCombo, locales)

    private fun setFormEnabled(enabled: Boolean) {
        // A module the file lists is changed in the file: only its *Active* box stays here.
        val editable = enabled && !heldByFile
        listOf(
            nameField, rootField, codeRootsField, pathField, fileField, keyField, referenceLocaleField, referenceLocaleCombo,
            callTemplateField, writeDefaultValueBox, presetCombo, browseButton,
        ).forEach { control ->
            control.isEnabled = editable
            if (heldByFile) control.toolTipText = PluginBundle.message("settings.config.file.held.tooltip", ProjectConfigFile.PATH)
        }
        enabledBox.isEnabled = enabled
    }

    /**
     * The banner over a list the file holds: where the modules come from, and *Edit* to change
     * them there.
     */
    private fun heldBanner(): JPanel = panel {
        row {
            comment(PluginBundle.message("settings.modules.config.file.held", ProjectConfigFile.PATH), maxLineLength = FORM_COMMENT_WIDTH)
        }
        configFile.edit?.let { edit -> row { cell(configFileEditButton(edit)) } }
    }

    override fun onItemChanged() {
        // The file's modules are a copy: their *Active* box reaches the settings through
        // setConfig, which keeps it per developer. Only on a change: selecting a module calls this
        // too, and must not copy the file's modules into the settings stored on this machine.
        if (heldByFile) {
            val current = settings.config()
            if (current.modules != modules) settings.setConfig(current.copy(modules = modules.toList()))
        }
        val template = editor.selected()?.keyTemplate.orEmpty()
        keyTemplateProblem.isVisible = template.isNotBlank() && KeyTemplate.parse(template) == null
        keyTemplateProblem.text = if (keyTemplateProblem.isVisible) PluginBundle.message("settings.modules.keyTemplate.invalid") else ""
        val callTemplate = editor.selected()?.callTemplate.orEmpty().trim()
        callTemplateProblem.isVisible = callTemplate.isNotEmpty() && !CallTemplate.isValid(callTemplate)
        callTemplateProblem.text = if (callTemplateProblem.isVisible) PluginBundle.message("settings.modules.callTemplate.invalid") else ""
        resolutionArea.text = report(editor.selected())
        // The closed combo shows *Custom* once the templates leave the preset's layout.
        presetCombo.repaint()
        suggestLink.isVisible = editor.selected()?.let(PresetSuggestion::canSuggest) == true
    }

    // --- list rendering ---

    /** A module whose root directory has disappeared is flagged in the list itself. */
    private fun label(module: ModuleConfig): String {
        val named = module.name.ifBlank { PluginBundle.message("settings.modules.unnamed") }
        val name = if (module.enabled) named else PluginBundle.message("settings.modules.disabled.marker", named)
        return if (ModuleTemplateResolver.rootStatus(module, basePath()) == RootStatus.MISSING) {
            PluginBundle.message("settings.modules.root.missing.marker", name)
        } else {
            name
        }
    }

    private fun newModule(): ModuleConfig {
        val taken = settings.modules.map { it.name }.toSet()
        var index = settings.modules.size + 1
        while (taken.contains(PluginBundle.message("settings.modules.default.name", index))) index++
        // Pre-filled with the shape a module is expected to have: an empty row taught nothing.
        return ModuleConfig(
            name = PluginBundle.message("settings.modules.default.name", index),
            pathTemplate = LayoutPresets.NEW_MODULE_PATH_TEMPLATE
        )
    }

    // --- resolution report ---

    private fun report(module: ModuleConfig?): String {
        if (module == null) return PluginBundle.message("settings.modules.resolution.noSelection")

        val resolution = ModuleTemplateResolver.describe(module, sampleLocale(module), sampleNamespace(), basePath())
        val lines = mutableListOf<String>()
        if (resolution.template.isBlank()) {
            lines.add(PluginBundle.message("settings.modules.resolution.empty"))
        } else {
            lines.add(
                PluginBundle.message(
                    "settings.modules.resolution.mapping",
                    resolution.template,
                    resolution.resolvedPath
                )
            )
            lines.add(lookupLine(resolution))
        }
        resolution.issues
            .filter { it.kind != IssueKind.BLANK }
            .forEach { lines.add(issueMessage(it)) }
        return lines.joinToString("\n")
    }

    private fun lookupLine(resolution: TemplateResolution): String {
        val absolutePath = resolution.absolutePath
            ?: return PluginBundle.message("settings.modules.resolution.unknownBase")
        // Shown as the root and the templates are written: a full path wraps and says nothing more.
        val path = relativeToProject(absolutePath, basePath())
        return when {
            resolution.exists -> PluginBundle.message("settings.modules.resolution.found", path)
            resolution.neighbours.isNotEmpty() -> PluginBundle.message(
                "settings.modules.resolution.notFoundNearby",
                path,
                resolution.neighbours.joinToString(", ")
            )
            else -> PluginBundle.message("settings.modules.resolution.notFound", path)
        }
    }

    private fun issueMessage(issue: TemplateIssue): String = when (issue.kind) {
        IssueKind.BLANK -> PluginBundle.message("settings.modules.resolution.empty")
        IssueKind.UNBALANCED_BRACES -> PluginBundle.message("settings.modules.issue.unbalanced")
        IssueKind.UNKNOWN_PLACEHOLDER -> PluginBundle.message(
            "settings.modules.issue.unknownPlaceholder",
            issue.argument,
            ModuleTemplateResolver.SUPPORTED_PLACEHOLDERS.joinToString(", ")
        )
        IssueKind.NO_LANGUAGE_PLACEHOLDER -> PluginBundle.message("settings.modules.issue.noLanguage")
    }

    /** The locale the preview resolves with: the module's own, else the global preview one. */
    private fun sampleLocale(module: ModuleConfig): String =
        module.referenceLocale
            .ifBlank { settings.previewLocale }
            .ifBlank { settings.foldingPreferredLanguage }
            .ifBlank { "en" }

    private fun sampleNamespace(): String =
        settings.defaultNs
            .split(',', ';', ' ')
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: "common"

    // --- presets ---

    private fun presetLabel(preset: String): String =
        if (preset.isEmpty()) PluginBundle.message("settings.modules.preset.none")
        else (FrameworkDetector.LABELS[preset] ?: preset)

    /** The known presets, plus the stored one when it comes from a newer or hand-written config. */
    private fun presetItems(current: String): Array<String> {
        val known = listOf("") + FrameworkDetector.LABELS.keys
        val items = if (current.isBlank() || known.contains(current)) known else known + current
        return items.toTypedArray()
    }

    /**
     * Read lazily on purpose: the settings panel is built in tests with a mock project, and
     * only a configured module ever asks where the project lives.
     */
    private fun basePath(): String? = project.basePath

    private companion object {
        /** Width the editor asks for when the form inside it needs no more. */
        const val EDITOR_MIN_WIDTH = 700

        /** How much of the item list is visible before it scrolls. */
        const val EDITOR_HEIGHT = 260
    }
}

/**
 * [path] relative to the project directory [base] when it sits under it, else unchanged: a root
 * picked with *Browse…* is stored this way, and a resolved file shown this way.
 */
internal fun relativeToProject(path: String, base: String?): String {
    if (base.isNullOrBlank()) return path
    val normalized = path.replace('\\', '/')
    val prefix = base.replace('\\', '/').trimEnd('/') + "/"
    return if (normalized.startsWith(prefix)) normalized.removePrefix(prefix) else path
}

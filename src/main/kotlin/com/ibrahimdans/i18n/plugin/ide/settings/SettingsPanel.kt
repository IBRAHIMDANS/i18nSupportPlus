package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.ide.actions.BundleReportPreferences
import com.ibrahimdans.i18n.plugin.ide.whatsnew.WhatsNewPreferences
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.ide.DataManager
import com.intellij.openapi.options.ex.Settings as SettingsDialog
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.UIUtil
import kotlin.reflect.KMutableProperty0
import kotlin.reflect.KProperty
import java.awt.Component
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.event.HyperlinkEvent
import javax.swing.text.JTextComponent

private fun addLimitationsAndHandlers(component: JTextComponent, maxLength: Int, onChange: (newText: String) -> Unit = {}, isValid: (e: Char) -> Boolean = { true }) {
    component.addKeyListener(object: KeyAdapter() {
        override fun keyTyped(e: KeyEvent) {
            if (component.text.length - (if (component.selectedText==null) 0 else component.selectedText.length) >= maxLength || !isValid(e.keyChar)) {
                e.consume()
                // A refused key used to vanish without a trace.
                UIManager.getLookAndFeel().provideErrorFeedback(component)
            }
        }
    })
    component.getDocument().addDocumentListener(object : DocumentListener {
        override fun changedUpdate(e: DocumentEvent?) = onChange(component.text)
        override fun insertUpdate(e: DocumentEvent?) = onChange(component.text)
        override fun removeUpdate(e: DocumentEvent?) = onChange(component.text)
    })
}

/**
 * What the settings page shows of `i18n-check.json` ([ProjectConfigFile]): the settings it [held],
 * as it sets them, and the buttons to [edit] the file and to [export] the settings to it — none when
 * null, as in the UI test that builds the page with no application behind it.
 */
class ConfigFileView(
    val held: Map<String, String> = emptyMap(),
    val edit: (() -> Unit)? = null,
    val export: (() -> Unit)? = null,
)

/**
 * *Edit i18n-check.json*, on the main page and the *Modules* page. The file opens once the settings
 * dialog is closed — opened while it shows, it would land behind it — which the tooltip says.
 */
internal fun configFileEditButton(action: () -> Unit): JButton =
    JButton(PluginBundle.message("settings.config.file.edit", ProjectConfigFile.PATH)).apply {
        name = PluginBundle.message("settings.config.file.edit", ProjectConfigFile.PATH)
        toolTipText = PluginBundle.message("settings.config.file.edit.tooltip", ProjectConfigFile.PATH)
        addActionListener { action() }
    }

/**
 * Settings configuration panel.
 *
 * Layout is built with the Kotlin UI DSL, but the components keep two contracts
 * the UI tests rely on: every control's `name` is its bundle label, and every
 * edit writes to [Settings] immediately (Configurable diffs against a snapshot).
 *
 * Modules and rules have pages of their own, [ModulesConfigurable] and [RulesConfigurable]: below
 * eight groups of project settings, the modules a monorepo is described with came two or three
 * screens down. Everything here stays plain Swing on purpose: the settings UI test builds this
 * panel in a bare JFrame, with no running Application behind it — which is also why the locales
 * listed by the locale fields are handed in by [offerLocales] rather than looked up here.
 */
class SettingsPanel(val settings: Settings, val project: Project, private val configFile: ConfigFileView = ConfigFileView(),
    /** *Let the running application open keys*, kept outside [settings]; the page does without it when none is given. */
    private val openKeyFromBrowser: KMutableProperty0<Boolean>? = null,
    /** *… and edit translations*, of use only with the one above. */
    private val editFromBrowser: KMutableProperty0<Boolean>? = null) {

    private val diagnosticsPanel: ConfigDiagnosticsPanel = ConfigDiagnosticsPanel(
        project,
        onUseDefaultNamespace = { namespace ->
            defaultNamespace.text = namespace
            diagnosticsPanel.refresh(settings.config())
        },
        facts = settings::namespaceFacts
    )

    private val defaultNamespace: JTextField by lazy {
        textField(PluginBundle.message("settings.default.namespace"), settings::defaultNs, maxLength = 1000, columns = 20)
    }

    private val referenceLocale = LocaleChoice.combo(
        textField(PluginBundle.message("settings.folding.preferredLanguage"), settings::foldingPreferredLanguage, columns = 6)
    ).heldBy(settings::foldingPreferredLanguage)

    private val previewLocale = LocaleChoice.combo(
        textField(PluginBundle.message("settings.preview.locale"), settings::previewLocale, columns = 6)
    )

    /**
     * Refreshes the panel state from the current settings (e.g. after a reset).
     * Also triggers diagnostic checks so the warning banner stays up to date.
     */
    fun reset() {
        diagnosticsPanel.refresh(settings.config())
    }

    /**
     * Returns Settings main panel
     */
    fun getRootPanel(): JPanel {
        diagnosticsPanel.refresh(settings.config())
        return panel {
            row { cell(diagnosticsPanel).align(AlignX.FILL) }

            if (configFile.held.isNotEmpty()) {
                row {
                    comment(PluginBundle.message("settings.config.file.held.comment", ProjectConfigFile.PATH, configFile.held.keys.joinToString(", ")), maxLineLength = COMMENT_WIDTH)
                }
            }
            // Next to what the file holds: it is where those settings change.
            configFile.edit?.let { edit -> row { cell(configFileEditButton(edit)) } }

            // From what a project sets first to what few ever change.
            group(PluginBundle.message("settings.group.essentials")) {
                row(PluginBundle.message("settings.folding.preferredLanguage")) {
                    cell(referenceLocale)
                }
                row(PluginBundle.message("settings.translations.root")) {
                    cell(textField(PluginBundle.message("settings.translations.root"), settings::translationsRoot, columns = 25))
                        .comment(
                            PluginBundle.message("settings.translations.root.comment") + "<br>" +
                                PluginBundle.message("settings.translations.root.modules.comment"),
                            maxLineLength = COMMENT_WIDTH
                        )
                }
                row(PluginBundle.message("settings.default.namespace")) {
                    cell(defaultNamespace)
                        .comment(PluginBundle.message("settings.default.namespace.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row {
                    comment(PluginBundle.message("settings.other.pages.comment"), maxLineLength = COMMENT_WIDTH) { event -> openPage(event) }
                }
            }

            group(PluginBundle.message("settings.group.editor")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.gutter.icons.enabled"), settings::gutterIconsEnabled))
                }
                row {
                    cell(checkbox(PluginBundle.message("settings.folding.enabled"), settings::foldingEnabled))
                }
                row(PluginBundle.message("settings.folding.maxLength")) {
                    cell(numberField(PluginBundle.message("settings.folding.maxLength"), settings::foldingMaxLength))
                }
                row(PluginBundle.message("settings.preview.locale")) {
                    cell(previewLocale).comment(PluginBundle.message("settings.preview.locale.comment"), maxLineLength = COMMENT_WIDTH)
                }
            }

            // What the checks report, and what they leave out, side by side — the partially
            // translated warning used to sit alone in an *Inspections* group of its own.
            group(PluginBundle.message("settings.group.checks")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.annotations.partially.translated.enabled"), settings::partialTranslationInspectionEnabled))
                }
                row(PluginBundle.message("settings.ignored.locales")) {
                    cell(textField(PluginBundle.message("settings.ignored.locales"), settings::ignoredLocales, columns = 25))
                        .comment(PluginBundle.message("settings.ignored.locales.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row {
                    cell(checkbox(PluginBundle.message("settings.regional.fallback"), settings::regionalFallback))
                        .comment(PluginBundle.message("settings.regional.fallback.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row(PluginBundle.message("settings.kept.keys")) {
                    cell(textField(PluginBundle.message("settings.kept.keys"), settings::keptKeys, maxLength = 2000, columns = 25))
                        .comment(PluginBundle.message("settings.kept.keys.comment"), maxLineLength = COMMENT_WIDTH)
                }
            }

            group(PluginBundle.message("settings.group.extraction")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.extraction.sorted"), settings::extractSorted))
                }
                row {
                    cell(checkbox(PluginBundle.message("settings.sort.keys.alphabetically"), settings::sortKeysAlphabetically))
                }
                row(PluginBundle.message("settings.key.order")) {
                    cell(keyOrderField(PluginBundle.message("settings.key.order"), settings::keyOrder))
                        .comment(PluginBundle.message("settings.key.order.comment"), maxLineLength = COMMENT_WIDTH)
                }
            }

            group(PluginBundle.message("settings.group.namespaces")) {
                row(PluginBundle.message("settings.namespace.separator")) {
                    separatorCells(PluginBundle.message("settings.namespace.separator"), settings::nsSeparator, SeparatorRules.Separator.NAMESPACE)
                }
                row(PluginBundle.message("settings.key.separator")) {
                    separatorCells(
                        PluginBundle.message("settings.key.separator"), settings::keySeparator, SeparatorRules.Separator.KEY,
                        comment = PluginBundle.message("settings.separator.refused.comment")
                    )
                }
                row {
                    cell(checkbox(PluginBundle.message("settings.first.component.ns"), settings::firstComponentNs))
                        .comment(PluginBundle.message("settings.first.component.ns.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row {
                    cell(checkbox(PluginBundle.message("settings.flat.keys"), settings::flatKeys))
                        .comment(PluginBundle.message("settings.flat.keys.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row(PluginBundle.message("settings.plural.separator")) {
                    separatorCells(PluginBundle.message("settings.plural.separator"), settings::pluralSeparator, SeparatorRules.Separator.PLURAL)
                }
                row(PluginBundle.message("settings.fallback.namespace")) {
                    cell(textField(PluginBundle.message("settings.fallback.namespace"), settings::fallbackNs, maxLength = 1000, columns = 20))
                        .comment(PluginBundle.message("settings.fallback.namespace.comment"), maxLineLength = COMMENT_WIDTH)
                }
            }

            group(PluginBundle.message("settings.group.scope")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.search.in.project.files.only"), settings::searchInProjectOnly))
                        .comment(PluginBundle.message("settings.search.in.project.files.only.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row(PluginBundle.message("settings.js.configuration")) {
                    cell(textField(PluginBundle.message("settings.js.configuration"), settings::jsConfiguration, maxLength = 500, columns = 25))
                        .comment(PluginBundle.message("settings.js.configuration.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row(PluginBundle.message("settings.excluded.directories")) {
                    cell(textField(PluginBundle.message("settings.excluded.directories"), settings::excludedDirectories, columns = 25))
                        .comment(PluginBundle.message("settings.excluded.directories.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row(PluginBundle.message("settings.excluded.file.extensions")) {
                    cell(textField(PluginBundle.message("settings.excluded.file.extensions"), settings::excludedFileExtensions, columns = 25))
                        .comment(PluginBundle.message("settings.excluded.file.extensions.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row(PluginBundle.message("settings.locale.aliases")) {
                    cell(textField(PluginBundle.message("settings.locale.aliases"), settings::localeAliases, columns = 25))
                        .comment(PluginBundle.message("settings.locale.aliases.comment"), maxLineLength = COMMENT_WIDTH)
                }
            }

            group(PluginBundle.message("settings.group.gettext")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.gettext.enabled"), settings::gettext))
                }
                row(PluginBundle.message("settings.gettext.aliases")) {
                    cell(textField(PluginBundle.message("settings.gettext.aliases"), settings::gettextAliases, columns = 20))
                }
            }

            LocalizationSettingsPanel(settings).build()?.let { formats ->
                group(PluginBundle.message("settings.group.localization")) {
                    row { cell(formats) }
                }
            }

            openKeyFromBrowser?.let { property ->
                group(PluginBundle.message("settings.group.browser")) {
                    val open = checkbox(PluginBundle.message("settings.browser.open.key"), property)
                    row {
                        cell(open).comment(PluginBundle.message("settings.browser.open.key.comment"), maxLineLength = COMMENT_WIDTH)
                    }
                    editFromBrowser?.let { editing ->
                        indent {
                            row {
                                val edit = checkbox(PluginBundle.message("settings.browser.edit"), editing)
                                edit.isEnabled = open.isSelected
                                open.addItemListener { edit.isEnabled = open.isSelected }
                                cell(edit).comment(PluginBundle.message("settings.browser.edit.comment"), maxLineLength = COMMENT_WIDTH)
                            }
                        }
                    }
                }
            }

            group(PluginBundle.message("settings.group.setup")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.setup.wizard.enabled"), settings::setupWizardEnabled))
                }
                configFile.export?.let { export ->
                    row {
                        cell(button(PluginBundle.message("settings.config.file.export"), export))
                            .comment(PluginBundle.message("settings.config.file.export.comment", ProjectConfigFile.PATH), maxLineLength = COMMENT_WIDTH)
                    }
                }
            }

            // Last, under their own title: the only settings of the page that are not this project's.
            group(PluginBundle.message("settings.group.all.projects")) {
                row {
                    cell(checkbox(PluginBundle.message("settings.announce.updates"), WhatsNewPreferences::announceUpdates))
                        .comment(PluginBundle.message("settings.announce.updates.comment"), maxLineLength = COMMENT_WIDTH)
                }
                row {
                    cell(checkbox(PluginBundle.message("settings.bundle.report.window"), BundleReportPreferences::openInWindow))
                        .comment(PluginBundle.message("settings.bundle.report.window.comment"), maxLineLength = COMMENT_WIDTH)
                }
            }
        }
    }

    /** Shows the page below this one a link names, in the settings dialog the link is in. */
    private fun openPage(event: HyperlinkEvent) {
        val source = event.source as? Component ?: return
        val dialog = SettingsDialog.KEY.getData(DataManager.getInstance().getDataContext(source)) ?: return
        dialog.find(event.description)?.let(dialog::select)
    }

    /** Lists the project's locales in the two locale fields, once [LocaleChoice.discover] found them. */
    fun offerLocales(locales: List<String>) {
        LocaleChoice.offer(referenceLocale, locales)
        LocaleChoice.offer(previewLocale, locales)
    }

    /**
     * Greys out a control [property] is shown in when `i18n-check.json` sets it: the file is where it
     * changes, and the value the control shows is the file's ([initial]).
     */
    private fun <T : JComponent> T.heldBy(property: KProperty<*>): T {
        if (property.name in configFile.held) {
            isEnabled = false
            toolTipText = PluginBundle.message("settings.config.file.held.tooltip", ProjectConfigFile.PATH)
        }
        return this
    }

    /** What a control shows of [property] first: the value `i18n-check.json` sets, else the stored one. */
    private fun initial(property: KMutableProperty0<String>): String = configFile.held[property.name] ?: property.get()

    private fun button(label: String, action: () -> Unit): JButton =
        JButton(label).apply {
            name = label
            addActionListener { action() }
        }

    private fun checkbox(label: String, property: KMutableProperty0<Boolean>): JCheckBox {
        val checkbox = JCheckBox(label, configFile.held[property.name]?.toBoolean() ?: property.get())
        checkbox.name = label
        checkbox.addItemListener { _ -> property.set(checkbox.isSelected) }
        return checkbox.heldBy(property)
    }

    private fun keyOrderField(label: String, property: KMutableProperty0<KeyOrder>): JComboBox<KeyOrder> {
        val control = JComboBox(KeyOrder.entries.toTypedArray())
        control.name = label
        control.selectedItem = configFile.held[property.name]?.let { held -> KeyOrder.entries.firstOrNull { it.name == held } } ?: property.get()
        control.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(list: JList<*>?, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean): Component {
                val text = when (value as? KeyOrder) {
                    KeyOrder.IGNORE_CASE -> PluginBundle.message("settings.key.order.ignore_case")
                    KeyOrder.CHARACTER_CODE -> PluginBundle.message("settings.key.order.character_code")
                    KeyOrder.NATURAL -> PluginBundle.message("settings.key.order.natural")
                    null -> null
                }
                return super.getListCellRendererComponent(list, text, index, isSelected, cellHasFocus)
            }
        }
        control.addItemListener { _ -> (control.selectedItem as? KeyOrder)?.let(property::set) }
        return control.heldBy(property)
    }

    /** A separator field and, beside it, why its last value was refused: blank while the value passes. */
    private fun Row.separatorCells(label: String, property: KMutableProperty0<String>, separator: SeparatorRules.Separator, comment: String? = null) {
        val fault = JBLabel().apply { foreground = UIUtil.getErrorForeground() }
        val field = cell(separatorField(label, property, separator, fault))
        comment?.let { field.comment(it, maxLineLength = COMMENT_WIDTH) }
        cell(fault)
    }

    /**
     * A separator field: a value [SeparatorRules] refuses never reaches the settings, where the key
     * pipeline would read it character by character. Typing stays capped at one character and
     * filtered; what the cap cannot stop — a paste, a value equal to the other separator — is put
     * back to the last accepted value, with the rule's sentence in [fault] saying why. An empty field
     * is not refused here: it is the state of every value being retyped, and the diagnostics banner
     * reports an empty separator once it is stored.
     */
    private fun separatorField(label: String, property: KMutableProperty0<String>, separator: SeparatorRules.Separator, fault: JLabel): JTextField {
        val control = JTextField(initial(property), 2)
        control.name = label
        var accepted = control.text
        // A value stored before the rule existed, or read from i18n-check.json, is shown with its fault.
        fault.text = problemOf(separator, accepted)?.text().orEmpty()
        addLimitationsAndHandlers(control, 1, onChange = { text ->
            val problem = problemOf(separator, text)
            if (problem == null) {
                accepted = text
                property.set(text)
                fault.text = ""
            } else {
                fault.text = problem.text()
                UIManager.getLookAndFeel().provideErrorFeedback(control)
                // A document cannot be changed from its own listener: revert once the notification is over.
                SwingUtilities.invokeLater { if (control.text != accepted) control.text = accepted }
            }
        }, isValid = { it !in SeparatorRules.REFUSED_CHARACTERS })
        return control.heldBy(property)
    }

    /**
     * The problem [value] would bring to [separator], the two others standing as they are; null when
     * it passes. Emptiness is left to the diagnostics, see [separatorField].
     */
    private fun problemOf(separator: SeparatorRules.Separator, value: String): SeparatorRules.Problem? {
        fun current(own: SeparatorRules.Separator, property: KMutableProperty0<String>) = if (separator == own) value else initial(property)
        return SeparatorRules.check(
            current(SeparatorRules.Separator.NAMESPACE, settings::nsSeparator),
            current(SeparatorRules.Separator.KEY, settings::keySeparator),
            current(SeparatorRules.Separator.PLURAL, settings::pluralSeparator)
        ).firstOrNull { it.fault != SeparatorRules.Fault.EMPTY && (it.separator == separator || it.other == separator) }
    }

    private fun textField(label: String, property: KMutableProperty0<String>, maxLength: Int = 100, columns: Int = 10): JTextField {
        val control = JTextField(initial(property), columns)
        control.name = label
        addLimitationsAndHandlers(control, maxLength, property::set)
        return control.heldBy(property)
    }

    private fun numberField(label: String, property: KMutableProperty0<Int>): JTextField {
        val control = JTextField(property.get().toString(), 4)
        control.name = label
        // The key filter only covers typing: a paste can still bring non-digits, which must not throw.
        addLimitationsAndHandlers(control, 2, { text -> text.trim().toIntOrNull()?.let(property::set) }, {('0'..'9').contains(it)})
        return control
    }
}

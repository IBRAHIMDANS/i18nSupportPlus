package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.ide.wizard.AbstractWizard
import com.intellij.ide.wizard.CommitStepException
import com.intellij.ide.wizard.Step
import com.intellij.ide.wizard.StepAdapter
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.InlineBanner
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.io.File
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Setup wizard shown on first launch when no i18n configuration is detected.
 *
 * Three steps: the frameworks in use, the translation files found, and a summary that is a
 * **form** rather than a paragraph — a root or a separator is corrected where it is read.
 *
 * Navigation comes from [AbstractWizard]. It used to be hand-rolled: three same-weight buttons
 * with the platform's own OK and Cancel hidden behind `createActions() = emptyArray()`, so
 * nothing said which one validated, Enter and Escape did not behave as they do in every other
 * IntelliJ wizard, and "Skip" was at once a navigation button and the cancel button. The SDK
 * gives all of that for free: one accented default button, a Previous that greys out on the
 * first step, and a Cancel that stays a cancel — relabelled here to say plainly that it leaves
 * without configuring anything.
 */
class SetupWizardDialog(private val project: Project) : AbstractWizard<Step>(
    PluginBundle.message("wizard.title"),
    project
) {

    // -- Step 1: Framework
    private val frameworkCheckboxes: Map<String, JCheckBox> =
        FrameworkDetector.FRAMEWORK_KEYS.keys.associateWith { id ->
            JCheckBox(FrameworkDetector.LABELS[id] ?: id)
        }

    // -- Step 2: Translation files
    private val foundFiles = mutableListOf<String>()

    /** The manifests of the applications holding the catalogues, by project-relative folder; see [manifestsAbove]. */
    private val appManifests = mutableMapOf<String, String>()
    /** The project's i18next, Lingui or Transloco configuration, when it has one; see [readCliConfig]. */
    private var cliConfig: I18nextCliConfig? = null
    /** The project's Nuxt or vue-i18n configuration; see [readVueConfig]. */
    private var vueConfig: VueI18nConfig? = null
    /** The local Nuxt layers of the project, and their catalogues' folders; see [readNuxtLayers]. */
    private var nuxtLayers: List<WizardPlan.Layer> = emptyList()
    /** The workspace packages' manifests, by project-relative folder; see [workspacePackagesIn]. */
    private var workspacePackages: Map<String, String> = emptyMap()
    private val fileListModel = DefaultListModel<String>()
    private val fileList = JBList(fileListModel)

    private val rail = StepRail(
        listOf(
            PluginBundle.message("wizard.rail.frameworks"),
            PluginBundle.message("wizard.rail.files"),
            PluginBundle.message("wizard.rail.summary")
        )
    )

    private val summaryStep = SummaryStep()

    init {
        isResizable = true
        addStep(FrameworkStep())
        addStep(FilesStep())
        addStep(summaryStep)
        init()
        // "Skip" named the same button that also moved between steps. The cancel button says
        // what leaving actually means, and stops competing with the accented default one.
        cancelButton.text = PluginBundle.message("wizard.button.later")
        detectFrameworks()
        scanTranslationFiles()
        readCliConfig()
        readVueConfig()
        workspacePackages = project.basePath?.let { ManifestDetection.workspacePackagesIn(File(it)) }.orEmpty()
    }

    /** The wizard's own panel, with the step rail above it. */
    override fun createCenterPanel(): JComponent {
        val root = JPanel(BorderLayout())
        root.preferredSize = Dimension(620, 460)
        root.add(rail, BorderLayout.NORTH)
        root.add(super.createCenterPanel(), BorderLayout.CENTER)
        return root
    }

    override fun updateStep() {
        super.updateStep()
        rail.select(currentStep)
    }

    /**
     * No help page. Kept although the platform deprecates it — the Plugin Verifier reports it as
     * *scheduled for removal* from 2026.1 — because it is **abstract** in 2025.2
     * (`sinceBuild` 252): without it, the wizard's help button would throw AbstractMethodError
     * there. 2025.3 gives it a default and adds `getHelpId()` in its place. In an IDE that removes
     * it, this method merely stays unused; remove it once `sinceBuild` reaches 253.
     */
    override fun getHelpID(): String? = null

    // -- Steps

    private inner class FrameworkStep : StepAdapter() {
        private val component = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(16)
            add(JBLabel(PluginBundle.message("wizard.step1.title")).apply { font = font.deriveFont(font.style or 1) })
            add(Box.createVerticalStrut(12))
            add(JBLabel(PluginBundle.message("wizard.step1.hint")))
            add(Box.createVerticalStrut(8))
            for (checkBox in frameworkCheckboxes.values) {
                add(checkBox)
                add(Box.createVerticalStrut(4))
            }
        }

        override fun getComponent(): JComponent = component
        override fun getPreferredFocusedComponent(): JComponent? = frameworkCheckboxes.values.firstOrNull()
    }

    private inner class FilesStep : StepAdapter() {
        private val component = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(16)
            val header = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                add(JBLabel(PluginBundle.message("wizard.step2.title")).apply { font = font.deriveFont(font.style or 1) })
                add(Box.createVerticalStrut(8))
                add(JBLabel(PluginBundle.message("wizard.step2.hint")))
                add(Box.createVerticalStrut(8))
            }
            add(header, BorderLayout.NORTH)
            add(JBScrollPane(fileList), BorderLayout.CENTER)
        }

        override fun getComponent(): JComponent = component
        override fun getPreferredFocusedComponent(): JComponent = fileList
    }

    /**
     * The summary, as editable components.
     *
     * It used to be one concatenated HTML string: every value was readable and none was
     * correctable, so fixing a root meant walking back through steps that do not hold it in the
     * first place — the root is derived, not typed anywhere. Each value now sits in the field
     * that will be stored, next to the evidence it was read from.
     */
    private inner class SummaryStep : StepAdapter() {

        private val body = JPanel(BorderLayout())
        private val rootField = JBTextField(28)
        private val splitIntoModules = JBCheckBox().apply {
            // Registered once: the form is rebuilt whenever the plan changes, and a listener
            // added there would pile up a copy per rebuild.
            addActionListener { syncSplit() }
        }

        /**
         * One box per module the split creates, ticked: an unticked one is created put aside
         * ([ModuleConfig.enabled]), so its files stay out instead of joining the others' pool.
         */
        private val moduleBoxes = mutableListOf<Pair<ModuleConfig, JBCheckBox>>()

        /** The code directories suggested for a module box, editable: see [WizardPlan.codeRootsOf]. */
        private val codeRootFields = mutableMapOf<JBCheckBox, JBTextField>()

        /** The template module of [WizardPlan.Plan.template], ticked: unticked, the settings stay as they were. */
        private val templateBox = JBCheckBox()

        /** One box per module of [WizardPlan.Plan.layers], ticked, in the plan's order. */
        private val layerBoxes = mutableListOf<JBCheckBox>()
        private val keySeparatorField = JBTextField(6)
        private val nsSeparatorField = JBTextField(6)
        private val applyBoxes = mutableMapOf<WizardPlan.Field, JBCheckBox>()
        private val valueFields = mutableMapOf<WizardPlan.Field, JBTextField>()

        // Unticked: the checks stay off unless asked for, as their defaults have them.
        private val unusedKeysBox = JBCheckBox(PluginBundle.message("wizard.summary.check.unused"))
        private val hardcodedTextBox = JBCheckBox(PluginBundle.message("wizard.summary.check.hardcoded"))

        // Unticked: writing a file into the project, for the team to commit, is asked for.
        private val shareBox = JBCheckBox(PluginBundle.message("wizard.summary.share", ProjectConfigFile.PATH))

        /** The plan the form currently shows; a rebuild would discard what the user typed. */
        private var shownPlan: WizardPlan.Plan? = null

        /** What [shownPlan] offers, given the settings in effect and those `i18n-check.json` holds. */
        private var shownForm: WizardPlan.Form? = null

        /** The plural separator in effect, read with the rest of the form for [_commit]. */
        private var pluralSeparator = Config().pluralSeparator

        override fun getComponent(): JComponent = body
        override fun getPreferredFocusedComponent(): JComponent = rootField

        override fun _init() {
            val plan = WizardPlan.of(foundFiles, selectedFrameworks(), cliConfig, vueConfig, nuxtLayers)
            if (plan == shownPlan) return
            shownPlan = plan
            rebuild(plan)
        }

        /**
         * Blocks *Apply* on a separator the key pipeline cannot read as meant.
         *
         * The two fields obey [SeparatorRules], the rule the settings page applies: one character,
         * the key separator never blank nor equal to the namespace one. The old check only refused
         * a blank value, so `::` typed here went through and split keys character by character;
         * it also refused a blank namespace separator, which the settings page accepts. Saying so
         * here — where the field is — is what the old wizard could not do, since it validated
         * nothing at all. The plural separator is not shown here, so its problems are not raised.
         */
        override fun _commit(finishChosen: Boolean) {
            val shown = setOf(SeparatorRules.Separator.NAMESPACE, SeparatorRules.Separator.KEY)
            SeparatorRules.check(nsSeparatorField.text, keySeparatorField.text, pluralSeparator)
                .firstOrNull { it.separator in shown }
                ?.let { throw CommitStepException(it.text()) }
        }

        /**
         * The settings in effect, `i18n-check.json` included, are read once per rebuild: the stored
         * ones alone made the wizard propose, and *Apply* drop without a word, what the file sets.
         */
        private fun rebuild(plan: WizardPlan.Plan) {
            val settings = Settings.getInstance(project)
            val current = settings.config()
            pluralSeparator = current.pluralSeparator
            val form = WizardPlan.formOf(
                plan,
                current,
                held = settings.configFileSettings().keys,
                autoPickedLocalization = Extensions.LOCALIZATION.extensionList.firstOrNull()?.config()?.id(),
            )
            shownForm = form

            fill(rootField, form.root)
            fill(keySeparatorField, form.keySeparator)
            fill(nsSeparatorField, form.nsSeparator)
            // Several catalogue roots are several applications: a module each is the answer that
            // keeps their keys apart, the widened root the one that pools them.
            splitIntoModules.isSelected = plan.root.widened
            splitIntoModules.text = PluginBundle.message("wizard.summary.root.split", plan.root.candidates.size)
            moduleBoxes.clear()
            codeRootFields.clear()
            if (plan.root.widened) {
                WizardPlan.modulesFor(plan.root, foundFiles, selectedFrameworks(), appManifests, workspacePackages)
                    .mapTo(moduleBoxes) { module ->
                        val box = JBCheckBox(PluginBundle.message("wizard.summary.module", module.name, module.rootDirectory), true)
                        if (module.codeRoots.isNotEmpty()) codeRootFields[box] = JBTextField(module.codeRoots, 24)
                        module to box
                    }
            }
            plan.template?.let { template ->
                templateBox.text = PluginBundle.message("wizard.summary.template", template.module.pathTemplate)
                templateBox.isSelected = true
            }
            layerBoxes.clear()
            plan.layers.mapTo(layerBoxes) { layer ->
                JBCheckBox(PluginBundle.message("wizard.summary.layer", layer.module.name, layer.module.pathTemplate), true)
            }
            // A previous plan may have left the root field disabled behind a split that no longer
            // applies; the two must be reset together or the root becomes uneditable.
            syncSplit()

            applyBoxes.clear()
            valueFields.clear()
            for (deduction in plan.deductions) {
                val offer = form.offers[deduction.field]
                applyBoxes[deduction.field] = JBCheckBox(labelOf(deduction.field)).apply {
                    isSelected = offer == WizardPlan.Offer.TICKED
                    isEnabled = offer != WizardPlan.Offer.HELD
                }
                if (deduction.value.isNotEmpty()) {
                    valueFields[deduction.field] = JBTextField(deduction.value, 16).apply {
                        isEnabled = offer != WizardPlan.Offer.HELD
                    }
                }
            }

            body.removeAll()
            body.add(form(plan), BorderLayout.CENTER)
            body.revalidate()
            body.repaint()
        }

        private fun form(plan: WizardPlan.Plan): JComponent = panel {
            if (plan.root.widened) {
                row {
                    // The root is a guess here, not a reading: TranslationRootDetector widened to
                    // the longest common prefix because the catalogues disagreed. Announcing it
                    // like a fact is what made "Translations root: apps" look configured.
                    cell(
                        InlineBanner(
                            PluginBundle.message(
                                "wizard.summary.root.widened",
                                plan.root.detected.orEmpty(),
                                plan.root.candidates.joinToString(", ")
                            ),
                            EditorNotificationPanel.Status.Warning
                        )
                    ).align(AlignX.FILL)
                }
            }

            row(PluginBundle.message("wizard.summary.field.frameworks")) {
                label(
                    selectedFrameworks().joinToString(", ") { FrameworkDetector.LABELS[it] ?: it }
                        .ifEmpty { PluginBundle.message("wizard.summary.frameworks.none") }
                )
            }
            row(PluginBundle.message("wizard.summary.field.files")) {
                val count = label(PluginBundle.message("wizard.summary.files.count", foundFiles.size))
                if (foundFiles.isNotEmpty()) {
                    count.comment(foundFiles.take(SAMPLE_SIZE).joinToString(", "))
                }
            }

            row(PluginBundle.message("wizard.summary.field.root")) {
                val configFile = plan.root.origin
                cell(rootField).comment(
                    when {
                        shownForm?.root?.held == true -> heldComment()
                        plan.root.detected == null -> PluginBundle.message("wizard.summary.root.missing")
                        configFile != null -> PluginBundle.message("wizard.summary.origin.file", configFile)
                        else -> PluginBundle.message(
                            "wizard.summary.origin.files",
                            plan.root.candidates.joinToString(", ")
                        )
                    }
                )
            }
            if (plan.root.widened) {
                row("") { cell(splitIntoModules) }
                for ((module, box) in moduleBoxes) {
                    row("") { cell(box) }
                    codeRootFields[box]?.let { field ->
                        row("") {
                            label(PluginBundle.message("settings.modules.codeRoots"))
                            cell(field).comment(
                                PluginBundle.message(
                                    "wizard.summary.codeRoots.origin",
                                    workspacePackages[module.rootDirectory]?.let(WizardPlan::packageNameOf).orEmpty()
                                )
                            )
                        }
                    }
                }
            }
            plan.template?.let { template ->
                row("") {
                    cell(templateBox).comment(
                        template.origin?.let { PluginBundle.message("wizard.summary.origin.file", it) }
                            ?: PluginBundle.message("wizard.summary.template.deduced")
                    )
                }
            }
            plan.layers.zip(layerBoxes).forEach { (layer, box) ->
                row("") { cell(box).comment(PluginBundle.message("wizard.summary.layer.origin", layer.origin.orEmpty())) }
            }

            for (deduction in plan.deductions) {
                // Under its field, as the translations root's: a row comment starts at the empty label's margin.
                row("") {
                    val box = cell(applyBoxes.getValue(deduction.field))
                    val origin = if (shownForm?.offers?.get(deduction.field) == WizardPlan.Offer.HELD) heldComment()
                    else originOf(deduction)
                    valueFields[deduction.field]?.let { cell(it).comment(origin) } ?: box.comment(origin)
                }
            }

            row(PluginBundle.message("wizard.summary.field.keySeparator")) {
                cell(keySeparatorField).comment(
                    if (shownForm?.keySeparator?.held == true) heldComment()
                    else separatorOrigin(plan.separators?.key, keySeparatorField)
                )
            }
            row(PluginBundle.message("wizard.summary.field.nsSeparator")) {
                cell(nsSeparatorField).comment(
                    if (shownForm?.nsSeparator?.held == true) heldComment()
                    else separatorOrigin(plan.separators?.ns, nsSeparatorField)
                )
            }

            if (RecommendedInspections.canEnable(project)) {
                row(PluginBundle.message("wizard.summary.field.checks")) { cell(unusedKeysBox) }
                row("") { cell(hardcodedTextBox) }
                    .rowComment(PluginBundle.message("wizard.summary.checks.comment"))
            }

            row(PluginBundle.message("wizard.summary.field.share")) { cell(shareBox) }
                .rowComment(PluginBundle.message("settings.config.file.export.comment", ProjectConfigFile.PATH))

            if (foundFiles.any { it.endsWith(".po") || it.endsWith(".pot") }) {
                row {
                    cell(
                        InlineBanner(
                            PluginBundle.message("wizard.summary.gettext.warning"),
                            EditorNotificationPanel.Status.Info
                        )
                    ).align(AlignX.FILL)
                }
            }
        }.apply { border = JBUI.Borders.empty(16) }

        /** Said under a value `i18n-check.json` sets: *Apply* keeps the file's value. */
        private fun heldComment(): String = PluginBundle.message("wizard.summary.held", ProjectConfigFile.PATH)

        /** Shows [prefill] in [field], greyed when the file holds it. */
        private fun fill(field: JBTextField, prefill: WizardPlan.Prefill) {
            field.text = prefill.value
            field.isEnabled = !prefill.held
        }

        /** The configuration file, when the [field] shows the separator [stated] there. */
        private fun separatorOrigin(stated: String?, field: JBTextField): String? =
            shownPlan?.separators?.origin
                ?.takeIf { stated != null && field.text == stated }
                ?.let { PluginBundle.message("wizard.summary.origin.file", it) }

        /** Where a value was read from, said in the user's own terms rather than as a rule. */
        private fun originOf(deduction: WizardPlan.Deduction): String = when {
            deduction.origin.isEmpty() -> ""
            deduction.field == WizardPlan.Field.FLAT_KEYS ->
                PluginBundle.message("wizard.summary.origin.framework", deduction.origin)
            else -> PluginBundle.message("wizard.summary.origin.file", deduction.origin)
        }

        private fun labelOf(field: WizardPlan.Field): String = when (field) {
            WizardPlan.Field.DEFAULT_NS -> PluginBundle.message("wizard.summary.field.defaultNs")
            WizardPlan.Field.GETTEXT -> PluginBundle.message("wizard.summary.field.gettext")
            WizardPlan.Field.FLAT_KEYS -> PluginBundle.message("wizard.summary.field.flatKeys")
            WizardPlan.Field.PREFERRED_LOCALIZATION -> PluginBundle.message("wizard.summary.field.preferredLocalization")
            WizardPlan.Field.REFERENCE_LOCALE -> PluginBundle.message("wizard.summary.field.referenceLocale")
        }

        /** The root field and the module boxes follow the split: one or the other is stored. */
        private fun syncSplit() {
            rootField.isEnabled = !splitIntoModules.isSelected && shownForm?.root?.held != true
            moduleBoxes.forEach { (_, box) -> box.isEnabled = splitIntoModules.isSelected }
            codeRootFields.values.forEach { it.isEnabled = splitIntoModules.isSelected }
        }

        /** What the form says should be stored — nothing is re-derived at this point. */
        fun choices(): WizardChoices {
            val plan = shownPlan ?: return WizardChoices()
            val modules = moduleBoxes.map { (module, box) ->
                module.copy(
                    enabled = box.isSelected,
                    codeRoots = codeRootFields[box]?.text?.trim() ?: module.codeRoots
                )
            }
            val splitting = plan.root.widened && splitIntoModules.isSelected && modules.any { it.enabled }
            val form = shownForm
            // A value the file holds is not written at all: *Apply* would keep the file's anyway.
            return WizardChoices(
                translationsRoot = rootField.text.trim().takeUnless { splitting || form?.root?.held == true },
                modules = if (splitting) modules else emptyList(),
                defaultNs = chosenValue(WizardPlan.Field.DEFAULT_NS),
                gettext = true.takeIf { isTicked(WizardPlan.Field.GETTEXT) },
                flatKeys = true.takeIf { isTicked(WizardPlan.Field.FLAT_KEYS) },
                preferredLocalization = chosenValue(WizardPlan.Field.PREFERRED_LOCALIZATION),
                referenceLocale = chosenValue(WizardPlan.Field.REFERENCE_LOCALE),
                keySeparator = keySeparatorField.text.takeUnless { form?.keySeparator?.held == true },
                nsSeparator = nsSeparatorField.text.takeUnless { form?.nsSeparator?.held == true },
                templateModule = plan.template?.module?.takeIf { templateBox.isSelected },
                layerModules = plan.layers.zip(layerBoxes).filter { (_, box) -> box.isSelected }.map { (layer, _) -> layer.module },
            )
        }

        /** The short names of the inspections ticked on this step. */
        fun checks(): List<String> = buildList {
            if (unusedKeysBox.isSelected) add(RecommendedInspections.UNUSED_KEY)
            if (hardcodedTextBox.isSelected) addAll(RecommendedInspections.HARDCODED_TEXT)
        }

        /** True when the settings are to be written to `i18n-check.json` as well. */
        fun share(): Boolean = shareBox.isSelected

        private fun isTicked(field: WizardPlan.Field): Boolean = applyBoxes[field]?.isSelected == true

        private fun chosenValue(field: WizardPlan.Field): String? =
            valueFields[field]?.text?.trim()?.takeIf { isTicked(field) }
    }

    // -- Detection logic

    /** Reads the manifests at the project root ([ManifestDetection]) and pre-checks the framework checkboxes. */
    private fun detectFrameworks() {
        for (key in ManifestDetection.detectFrameworksIn(File(project.basePath ?: return))) {
            frameworkCheckboxes[key]?.isSelected = true
        }
    }

    /**
     * Scans the project for translation files inside the known folder names, through
     * [TranslationFileScanner] so the shipped tables are the ones under test.
     */
    private fun scanTranslationFiles() {
        val base = File(project.basePath ?: return)
        foundFiles.clear()
        fileListModel.clear()
        for (relative in scanOffEdt(base)) {
            foundFiles.add(relative)
            fileListModel.addElement(relative)
        }
        appManifests.clear()
        appManifests.putAll(ManifestDetection.manifestsAbove(base, TranslationRootDetector.candidates(foundFiles)))
        // A monorepo's root manifest seldom declares the applications' libraries: theirs do.
        for (key in appManifests.values.flatMap { FrameworkDetector.detect(it) }) {
            frameworkCheckboxes[key]?.isSelected = true
        }
    }

    /**
     * Reads the first configuration the project holds of [I18nextCliConfig.WIZARD_FILE_NAMES]: its
     * catalogues' folder, default namespace, reference locale and separators are what the project
     * already wrote down.
     *
     * Near the project root only: a monorepo holds one per application, and a single one taken for
     * the whole project would override the per-application modules the scan proposes. When none of
     * them states anything, the project's one i18next initialisation found elsewhere, by what it calls
     * ([CodeSettingsReader.wizardCliConfigOf]): `src/lib/setup/i18n.ts`, `app/i18n/client.ts`…
     */
    private fun readCliConfig() {
        val base = File(project.basePath ?: return)
        val isDirectory = { path: String -> File(base, path).isDirectory }
        val files = I18nextCliConfig.WIZARD_FILE_NAMES
            .filter { File(base, it).isFile }
            .mapNotNull { name -> LocalFileSystem.getInstance().findFileByIoFile(File(base, name))?.let { name to it } }
        cliConfig = runReadAction {
            files.firstNotNullOfOrNull { (name, file) ->
                PsiManager.getInstance(project).findFile(file)?.let { psi ->
                    CodeSettingsReader.all().firstNotNullOfOrNull { reader -> reader.wizardCliConfig(psi, name, isDirectory) }
                }
            }
        } ?: LocalFileSystem.getInstance().findFileByIoFile(base)?.let { root ->
            CodeSettingsReader.wizardCliConfigOf(project, root, initFilesOffEdt(), isDirectory)
        }
    }

    /** [CodeSettingsReader.wizardInitFiles], searched in the indexes behind a cancellable progress, off the EDT. */
    private fun initFilesOffEdt(): List<VirtualFile> = try {
        ProgressManager.getInstance().runProcessWithProgressSynchronously<List<VirtualFile>, RuntimeException>(
            { CodeSettingsReader.wizardInitFiles(project) },
            PluginBundle.message("wizard.scan.progress.title"),
            true,
            project
        ) ?: emptyList()
    } catch (_: ProcessCanceledException) {
        emptyList()
    }

    /**
     * Reads the project's Nuxt configuration (`i18n` options of `nuxt.config`) or, failing one, the
     * `createI18n` call of a plain Vue project, through the technology reading them ([CodeSettingsReader.wizardVueConfig]).
     */
    private fun readVueConfig() {
        val base = File(project.basePath ?: return)
        // Every candidate is tried: `src/main.ts` exists in most Vue projects, `createI18n` or not.
        val files = (VueI18nConfig.NUXT_FILE_NAMES + VueI18nConfig.VUE_I18N_FILE_NAMES)
            .filter { File(base, it).isFile }
            .mapNotNull { name -> LocalFileSystem.getInstance().findFileByIoFile(File(base, name))?.let { name to it } }
        vueConfig = runReadAction {
            files.firstNotNullOfOrNull { (name, file) -> readVueFile(base, name, file) }
        }
        if (files.any { (name, _) -> name in VueI18nConfig.NUXT_FILE_NAMES }) readNuxtLayers(base)
    }

    private fun readVueFile(base: File, name: String, file: VirtualFile): VueI18nConfig? =
        PsiManager.getInstance(project).findFile(file)?.let { psi ->
            CodeSettingsReader.all().firstNotNullOfOrNull { reader -> reader.wizardVueConfig(psi, name) { File(base, it).isDirectory } }
        }

    /**
     * The layers of a Nuxt project: the local ones `extends` names, the folders under `layers/`,
     * which Nuxt registers without being named, and the layers those extend in turn, every level
     * down ([VueI18nConfig.layerFolders]). Each layer's own `nuxt.config`, when it has one, gives
     * its catalogues' folder; the module's default folder otherwise ([VueI18nConfig.layerTranslationsRoot]).
     */
    private fun readNuxtLayers(base: File) {
        val auto = File(base, VueI18nConfig.AUTO_LAYERS_DIR).listFiles { file -> file.isDirectory }.orEmpty()
            .map { "${VueI18nConfig.AUTO_LAYERS_DIR}/${it.name}" }.sorted()
        nuxtLayers = runReadAction {
            // Each layer's configuration is read once: for the layers it extends, then for its catalogues.
            val configs = mutableMapOf<String, Pair<String, VueI18nConfig?>?>()
            fun configOf(folder: String) = configs.getOrPut(folder) {
                VueI18nConfig.NUXT_FILE_NAMES.map { "$folder/$it" }.firstOrNull { File(base, it).isFile }?.let { name ->
                    name to LocalFileSystem.getInstance().findFileByIoFile(File(base, name))?.let { readVueFile(base, name, it) }
                }
            }
            val folders = VueI18nConfig.layerFolders(vueConfig?.layers.orEmpty() + auto) { configOf(it)?.second?.layers.orEmpty() }
            folders.mapNotNull { folder ->
                val (configName, stated) = configOf(folder) ?: (null to null)
                VueI18nConfig.layerTranslationsRoot(folder, stated) { File(base, it).isDirectory }
                    ?.let { WizardPlan.Layer(it, configName ?: folder) }
            }
        }
    }

    /**
     * Walks the project on a background thread, behind a cancellable progress.
     *
     * The walk used to run straight from `init`, on the EDT: on a large repository the window
     * froze before it ever appeared. `runProcessWithProgressSynchronously` is the form that
     * fits — the wizard needs the list before step 2 can be shown — and it keeps the walk off
     * the EDT while the modal progress stays responsive.
     *
     * Cancelling is a deliberate answer, not a failure: the dialog then opens on an empty list,
     * which is why the cancellation is caught here rather than propagated.
     */
    private fun scanOffEdt(base: File): List<String> {
        // Read on the EDT: the checkboxes are Swing state, and `messages/` is only a catalogue folder for some libraries.
        val extraFolders = TranslationFileScanner.folderNamesFor(selectedFrameworks())
        return try {
            ProgressManager.getInstance().runProcessWithProgressSynchronously<List<String>, RuntimeException>(
                { TranslationFileScanner.scan(base, extraFolders) { ProgressManager.checkCanceled() } },
                PluginBundle.message("wizard.scan.progress.title"),
                true,
                project
            ) ?: emptyList()
        } catch (canceled: ProcessCanceledException) {
            emptyList()
        }
    }

    /**
     * Stores what the summary form holds — not what the scan implies.
     *
     * The deduction still decides what is *offered*; the user decides what is *kept*. Writing
     * the deduction again here would quietly undo every correction made on the last step.
     */
    override fun doOKAction() {
        summaryStep.choices().applyTo(Settings.getInstance(project))
        RecommendedInspections.enable(project, summaryStep.checks())
        val share = summaryStep.share()
        super.doOKAction()
        // Once the wizard is closed: export may ask before replacing a file, and its notification
        // opens the file, both of which a modal wizard would hide.
        if (share) ApplicationManager.getApplication().invokeLater(
            { if (!project.isDisposed) ProjectConfigFileExport.exportSettings(project) },
            ModalityState.nonModal()
        )
    }

    private fun selectedFrameworks(): Set<String> =
        frameworkCheckboxes.filterValues { it.isSelected }.keys

    // No doCancelAction override: skipping the wizard says nothing about wanting it gone. Only
    // "Don't show again", and the settings checkbox behind it, switch the suggestion off.

    companion object {
        /** How many of the found files the summary names before falling back to the count. */
        private const val SAMPLE_SIZE = 5
    }
}

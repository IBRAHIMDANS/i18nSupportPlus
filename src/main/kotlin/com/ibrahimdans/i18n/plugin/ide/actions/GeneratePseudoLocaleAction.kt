package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.extensions.localization.json.JsonElementTree
import com.ibrahimdans.i18n.extensions.localization.properties.PropertiesTranslationPsi
import com.ibrahimdans.i18n.extensions.localization.yaml.PseudoYaml
import com.ibrahimdans.i18n.plugin.format.PropertiesBundle
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.readableFile
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.PseudoLocalizer
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.hasRecognizedLocale
import com.ibrahimdans.i18n.plugin.utils.isLocaleNamedFile
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.json.psi.JsonValue
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.PathUtil
import javax.swing.JComponent

/**
 * Writes a pseudo-locale next to the reference locale: every translation of it run through
 * [PseudoLocalizer], so that the application, switched to that locale, shows what was never
 * extracted (plain text) and what overflows (text 30 % longer).
 *
 * A file rather than a virtual locale of the preview: the file works in the running application
 * too, and every editor feature already reads it. `locales/en/common.json` gives
 * `locales/en-XA/common.json`, `locales/en.json` gives `locales/en-XA.json`; the structure is kept,
 * arrays included, only string values change. Regenerating the two pseudo-locales the dialog offers overwrites their
 * files; any other name the project already has files for is refused, since they would be lost.
 *
 * `ar-XB`, the other name proposed, is mirrored instead of accented: with `dir="rtl"` set by the
 * application, it shows a layout that does not follow a right-to-left language. Any name of such a
 * language is ([PseudoLocalizer.styleOf]).
 *
 * The default name, `en-XA`, is the pseudo-locale Android and Chrome use. Its region is no ISO
 * country, so the plugin does not take it for a locale: it stays out of the table, the tree and
 * the statistics. A name the plugin does recognise (`qps`, say, is not; `fr-CA` is) would show up
 * there as an ordinary locale — the dialog says so.
 *
 * JSON, YAML, `.properties` and PHP array files of the reference locale are read; any other format is
 * skipped. The last two keep their layout and comments: only their texts are replaced.
 */
class GeneratePseudoLocaleAction : AnAction() {

    /** A file to write: its [name] in [directory] (created when missing), with [text]. */
    internal data class PseudoFile(val directory: List<String>, val anchor: VirtualFile, val name: String, val text: String) {
        val path: String get() = (listOf(anchor.path) + directory + name).joinToString("/")
    }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val dialog = PseudoLocaleDialog(project)
        if (dialog.showAndGet()) generate(project, dialog.locale)
    }

    /** Writes the files of the pseudo-locale [locale] and says which; none when the project already has that locale. */
    internal fun generate(project: Project, locale: String) {
        // Off the EDT: the index is read and the translation files are parsed.
        val (taken, files) = ProgressManager.getInstance().runProcessWithProgressSynchronously<Pair<String?, List<PseudoFile>>, RuntimeException>(
            {
                ReadAction.compute<Pair<String?, List<PseudoFile>>, RuntimeException> {
                    val planned = plan(project, locale)
                    takenLocale(project, locale, planned) to planned
                }
            },
            PluginBundle.message("action.add.language.progress"), false, project
        )
        if (taken != null) {
            PluginNotifications.notify(
                project,
                PluginBundle.message("action.generate.pseudo.locale.present", taken),
                NotificationType.WARNING,
                PluginBundle.message("action.generate.pseudo.locale.title")
            )
            return
        }
        val written = write(project, files)
        val content = if (written.isEmpty()) PluginBundle.message("action.generate.pseudo.locale.none")
        else PluginBundle.message("action.generate.pseudo.locale.done", written.joinToString("<br/>") { it.removePrefix("${project.basePath}/") })
        PluginNotifications.notify(
            project,
            content,
            if (written.isEmpty()) NotificationType.WARNING else NotificationType.INFORMATION,
            PluginBundle.message("action.generate.pseudo.locale.title")
        )
    }

    @Suppress("UNCHECKED_CAST")
    internal companion object {

        const val DEFAULT_LOCALE = "en-XA"

        /** The right-to-left pseudo-locale of Android and Chrome: its region is no ISO country either. */
        const val RIGHT_TO_LEFT_LOCALE = "ar-XB"

        /**
         * The pseudo-locale files [locale] gets: one per file of each module's reference
         * locale in a format read here (the project's when no module is configured). Needs a read action.
         */
        fun plan(project: Project, locale: String): List<PseudoFile> {
            val config = Settings.getInstance(project).config()
            val modules: List<ModuleConfig?> = config.modules.filter { it.rootDirectory.isNotBlank() }.ifEmpty { listOf(null) }
            return modules.flatMap { module ->
                val sources = ModuleSources.sourcesOf(project, module).filter { it.hasRecognizedLocale() }
                val reference = ReferenceLocale.of(module, config, sources.map { it.localeLabel() }.distinct())
                    ?: return@flatMap emptyList()
                sources.filter { LocaleSpellings.same(it.localeLabel(), reference) }.mapNotNull { pseudoFileOf(it, it.localeLabel(), locale) }
            }.distinctBy { it.path }
        }

        /**
         * What writing [files] for [locale] would destroy: the locale as the project spells it, or [locale]
         * when a file is in the way under a name the plugin takes for no locale. Null for a new name, and for
         * the pseudo-locales the dialog offers, meant to be regenerated. Needs a read action.
         */
        private fun takenLocale(project: Project, locale: String, files: List<PseudoFile>): String? {
            if (listOf(DEFAULT_LOCALE, RIGHT_TO_LEFT_LOCALE).any { LocaleSpellings.same(it, locale) }) return null
            return ModuleSources.sourcesOf(project, null)
                .filter { it.hasRecognizedLocale() }
                .map { it.localeLabel() }
                .firstOrNull { LocaleSpellings.same(it, locale) }
                ?: locale.takeIf {
                    files.any { file ->
                        file.directory.fold(file.anchor as VirtualFile?) { directory, name -> directory?.findChild(name) }
                            ?.findChild(file.name) != null
                    }
                }
        }

        /**
         * Empty files for [locale], a language [module] does not have yet, laid out as its reference locale's: what
         * an import then fills. A file that exists already is left as it is. Needs a read action.
         */
        fun emptyLocaleFiles(project: Project, module: ModuleConfig?, locale: String): List<PseudoFile> {
            val config = Settings.getInstance(project).config()
            val sources = ModuleSources.sourcesOf(project, module).filter { it.hasRecognizedLocale() }
            val reference = ReferenceLocale.of(module, config, sources.map { it.localeLabel() }.distinct()) ?: return emptyList()
            return sources.filter { LocaleSpellings.same(it.localeLabel(), reference) }
                .mapNotNull { pseudoFileOf(it, it.localeLabel(), locale, empty = true) }
                .distinctBy { it.path }
        }

        /** Writes [files] in a single command; the paths written. [keepExisting] leaves a file already there untouched. */
        fun write(project: Project, files: List<PseudoFile>, command: String = PluginBundle.message("action.generate.pseudo.locale.title"), keepExisting: Boolean = false): List<String> {
            val written = mutableListOf<String>()
            if (files.isEmpty()) return written
            WriteCommandAction.runWriteCommandAction(project, command, null, {
                for (file in files) {
                    var directory = file.anchor
                    for (segment in file.directory) {
                        directory = directory.findChild(segment) ?: directory.createChildDirectory(this, segment)
                    }
                    if (keepExisting && directory.findChild(file.name) != null) continue
                    val target = directory.findChild(file.name) ?: directory.createChildData(this, file.name)
                    VfsUtil.saveText(target, file.text)
                    written += target.path
                }
            })
            return written
        }

        /**
         * Where [source], a file of [reference], is mirrored for [locale], and what it holds; null for a path
         * in which no part names the locale, and for a format whose files are not read here ([inPlace] and
         * JSON or YAML) or, [empty], not created ([com.ibrahimdans.i18n.FormatWrites.emptyFile]).
         */
        private fun pseudoFileOf(source: LocalizationSource, reference: String, locale: String, empty: Boolean = false): PseudoFile? {
            val readable = ModuleSources.readableFile(source)
            val psiFile = readable ?: source.tree?.value()?.containingFile ?: return null
            val file = psiFile.virtualFile ?: return null
            val yaml = file.extension?.lowercase() in YAML_EXTENSIONS
            // An empty mapping, `{}`, is read the same in JSON and in YAML.
            val text = if (empty) { if (readable != null) "{}\n" else source.localization.writes().emptyFile ?: return null } else {
                val style = PseudoLocalizer.styleOf(locale)
                val localize = { value: String -> PseudoLocalizer.localize(value, style) }
                if (readable == null) inPlace(psiFile, source.tree, localize) ?: return null else {
                val root = when (val element = TranslationPsi.rootOf(psiFile)) {
                    null -> null
                    is JsonObject -> jsonNode(element, localize)
                    else -> PseudoYaml.node(element, localize)
                } as? Map<String, Any> ?: emptyMap()
                if (yaml) toYaml(root) else toJson(root)
                }
            }
            // A resource bundle's language ends its name, spelled as Java does: `messages_pt_BR.properties`.
            if (file.extension == PropertiesBundle.EXTENSION) {
                val name = "${PropertiesBundle.nameOf(file.nameWithoutExtension).base}_${locale.replace('-', '_')}.${file.extension}"
                return PseudoFile(emptyList(), file.parent ?: return null, name, text)
            }
            if (source.isLocaleNamedFile()) {
                val parent = file.parent ?: return null
                return PseudoFile(emptyList(), parent, "$locale.${file.extension}", text)
            }
            // `locales/en/common.json`, or deeper (`en/LC_MESSAGES/…`): the folder named after the locale.
            val below = mutableListOf<String>()
            var directory = file.parent
            while (directory != null && directory.name != reference) {
                below.add(0, directory.name)
                directory = directory.parent
            }
            val anchor = directory?.parent ?: return null
            return PseudoFile(listOf(locale) + below, anchor, file.name, text)
        }

        /** [file], a `.properties` or PHP array file read as [tree], with its texts through [localize]; null for another format. */
        private fun inPlace(file: PsiFile, tree: Tree<PsiElement>?, localize: (String) -> String): String? {
            val texts = when {
                TranslationPsi.isProperties(file) ->
                    PropertiesTranslationPsi.valuesOf(file).map { (value, text) -> value to PropertiesTranslationPsi.spelledValue(localize(text)) }
                TranslationPsi.isPhp(file) -> leavesOf(tree ?: return null).filter(TranslationPsi::isText).distinct()
                    .map { it to phpString(localize(TranslationPsi.readValue(it).orEmpty())) }
                else -> return null
            }
            val text = StringBuilder(file.text)
            texts.sortedByDescending { (value, _) -> value.textRange.startOffset }
                .forEach { (value, new) -> text.replace(value.textRange.startOffset, value.textRange.endOffset, new) }
            return text.toString()
        }

        private fun leavesOf(tree: Tree<PsiElement>): List<PsiElement> =
            if (tree.isTree()) tree.entries().orEmpty().flatMap { leavesOf(it.second) } else listOf(tree.value())

        private fun phpString(text: String): String = "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"

        private val BIDI_MARKS = ('\u200E'..'\u200F') + ('\u202A'..'\u202E')

        private val YAML_EXTENSIONS = setOf("yml", "yaml")

        /**
         * [value] as the tree to write: objects as maps, arrays as lists, strings through [localize],
         * anything else [Verbatim].
         */
        private fun jsonNode(value: JsonValue, localize: (String) -> String): Any = when (value) {
            is JsonObject -> objectOf(
                value.propertyList
                    .filterNot { JsonElementTree.isRootMetadata(it) }
                    .mapNotNull { property -> property.value?.let { property.name to jsonNode(it, localize) } }
            )
            is JsonArray -> value.valueList.map { jsonNode(it, localize) }
            is JsonStringLiteral -> localize(value.value)
            else -> Verbatim(value.text)
        }

        /**
         * [entries] as one object, in their order.
         *
         * A name that is both a value and a parent — `"a": "Save", "a": {"b": …}` — becomes the object:
         * the file cannot hold both, and the object keeps every key below it where the value kept one.
         */
        fun objectOf(entries: List<Pair<String, Any>>): Map<String, Any> {
            val result = linkedMapOf<String, Any>()
            for ((key, value) in entries) {
                val old = result[key]
                result[key] = when {
                    old !is Map<*, *> -> value
                    value !is Map<*, *> -> old
                    else -> objectOf((old.entries + value.entries).map { it.key as String to it.value as Any })
                }
            }
            return result
        }

        private fun toJson(root: Map<String, Any>): String = spell(root, "") + "\n"

        private fun toYaml(root: Map<String, Any>): String {
            val out = StringBuilder()
            fun write(node: Map<String, Any>, indent: String) {
                for ((key, value) in node) {
                    out.append(indent).append(jsonString(key)).append(':')
                    if (value is Map<*, *> && value.isNotEmpty()) {
                        out.append('\n')
                        write(value as Map<String, Any>, "$indent  ")
                    } else {
                        // Arrays in flow style: the JSON spelling, which YAML reads as it is.
                        out.append(' ').append(spell(value, null)).append('\n')
                    }
                }
            }
            write(root, "")
            return out.toString()
        }

        /** [node] spelled over several lines from [indent], or on one line when it is null. */
        private fun spell(node: Any, indent: String?): String {
            val inner = indent?.let { "$it  " }
            val (open, close, items) = when (node) {
                is Verbatim -> return node.text
                is Map<*, *> -> Triple("{", "}", node.entries.map { "${jsonString(it.key as String)}: ${spell(it.value as Any, inner)}" })
                is List<*> -> Triple("[", "]", node.map { spell(it as Any, inner) })
                else -> return jsonString(node as String)
            }
            return if (indent == null || items.isEmpty()) items.joinToString(", ", open, close)
            else items.joinToString(",\n$inner", "$open\n$inner", "\n$indent$close")
        }

        /** [text] as a double-quoted string, valid in JSON and in YAML alike. */
        private fun jsonString(text: String): String {
            val out = StringBuilder("\"")
            for (char in text) {
                when {
                    char == '"' -> out.append("\\\"")
                    char == '\\' -> out.append("\\\\")
                    char == '\n' -> out.append("\\n")
                    char == '\t' -> out.append("\\t")
                    char == '\r' -> out.append("\\r")
                    // The bidi marks too: written raw, they would turn the line around in every editor.
                    char < ' ' || char in BIDI_MARKS -> out.append("\\u%04x".format(char.code))
                    else -> out.append(char)
                }
            }
            return out.append('"').toString()
        }
    }
}

/** A value the pseudo-locale does not translate — number, boolean, null — as the reference file writes it. */
internal class Verbatim(val text: String)

/**
 * Asks for the pseudo-locale to write: one of the two proposed, or another name, checked while it is typed since it
 * names a file or a folder.
 */
internal class PseudoLocaleDialog(project: Project) : DialogWrapper(project, true) {

    internal val combo = ComboBox(arrayOf(GeneratePseudoLocaleAction.DEFAULT_LOCALE, GeneratePseudoLocaleAction.RIGHT_TO_LEFT_LOCALE))
        .apply { isEditable = true }

    val locale: String get() = combo.editor.item.toString().trim()

    init {
        title = PluginBundle.message("action.generate.pseudo.locale.title")
        init()
    }

    override fun getPreferredFocusedComponent(): JComponent = combo

    // Checked while the name is typed: by default, a dialog made of a UI DSL panel waits for a first OK.
    override fun postponeValidation(): Boolean = false

    override fun continuousValidation(): Boolean = true

    /** Says nothing of an empty name, still to be typed: only the button waits for it. */
    public override fun doValidate(): ValidationInfo? = when {
        locale.isEmpty() -> ValidationInfo("", combo)
        !PathUtil.isValidFileName(locale) -> ValidationInfo(PluginBundle.message("action.generate.pseudo.locale.invalid", locale), combo)
        else -> null
    }

    override fun createCenterPanel(): JComponent = panel {
        row {
            cell(combo).label(PluginBundle.message("action.generate.pseudo.locale.prompt"), LabelPosition.TOP)
                .align(AlignX.FILL).resizableColumn().comment(PluginBundle.message("action.generate.pseudo.locale.comment"))
        }
    }
}

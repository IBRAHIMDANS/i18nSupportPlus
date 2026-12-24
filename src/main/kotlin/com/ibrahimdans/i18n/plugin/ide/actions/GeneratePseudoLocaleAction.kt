package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.readableFile
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.PseudoLocalizer
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.ibrahimdans.i18n.plugin.utils.hasRecognizedLocale
import com.ibrahimdans.i18n.plugin.utils.isLocaleNamedFile
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.PathUtil

/**
 * Writes a pseudo-locale next to the reference locale: every translation of it run through
 * [PseudoLocalizer], so that the application, switched to that locale, shows what was never
 * extracted (plain text) and what overflows (text 30 % longer).
 *
 * A file rather than a virtual locale of the preview: the file works in the running application
 * too, and every editor feature already reads it. `locales/en/common.json` gives
 * `locales/en-XA/common.json`, `locales/en.json` gives `locales/en-XA.json`; the structure is kept,
 * only string values change. Regenerating the two pseudo-locales the dialog offers overwrites their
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
 * JSON and YAML files of the reference locale are read; any other format is skipped.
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
        val locale = Messages.showEditableChooseDialog(
            PluginBundle.message("action.generate.pseudo.locale.prompt"),
            PluginBundle.message("action.generate.pseudo.locale.title"),
            null,
            arrayOf(DEFAULT_LOCALE, RIGHT_TO_LEFT_LOCALE),
            DEFAULT_LOCALE,
            null
        )?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (!PathUtil.isValidFileName(locale)) {
            PluginNotifications.notify(
                project,
                PluginBundle.message("action.generate.pseudo.locale.invalid", locale),
                NotificationType.WARNING,
                PluginBundle.message("action.generate.pseudo.locale.title")
            )
            return
        }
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
         * The pseudo-locale files [locale] gets: one per JSON or YAML file of each module's
         * reference locale (the project's when no module is configured). Needs a read action.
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
         * Where [source], a file of [reference], is mirrored for [locale], and what it holds; null
         * for a format other than JSON or YAML, or a path in which no part names the locale.
         */
        private fun pseudoFileOf(source: LocalizationSource, reference: String, locale: String, empty: Boolean = false): PseudoFile? {
            val psiFile = ModuleSources.readableFile(source) ?: return null
            val file = psiFile.virtualFile ?: return null
            val yaml = file.extension?.lowercase() in YAML_EXTENSIONS
            val leaves = if (empty) emptyMap() else TranslationFileKeys.translationLeaves(psiFile).mapValues { (_, value) -> PseudoLocalizer.localize(value, PseudoLocalizer.styleOf(locale)) }
            // An empty mapping, `{}`, is read the same in JSON and in YAML.
            val text = if (empty) "{}\n" else if (yaml) toYaml(leaves) else toJson(leaves)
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

        private val BIDI_MARKS = ('\u200E'..'\u200F') + ('\u202A'..'\u202E')

        private val YAML_EXTENSIONS = setOf("yml", "yaml")

        /**
         * [leaves] nested back into objects, in their order.
         *
         * A key that is both a value and a parent — `a` and `a.b`, two properties of one name in the
         * reference file — becomes the object: a nested file cannot hold both, and the object keeps
         * every key below it where the value kept one. Stopping at the value instead wrote `b` one
         * level up, at the root.
         */
        private fun tree(leaves: Map<List<String>, String>): Map<String, Any> {
            val root = linkedMapOf<String, Any>()
            for ((path, value) in leaves) {
                var node = root
                for (segment in path.dropLast(1)) {
                    node = node[segment] as? LinkedHashMap<String, Any> ?: linkedMapOf<String, Any>().also { node[segment] = it }
                }
                if (node[path.last()] !is Map<*, *>) node[path.last()] = value
            }
            return root
        }

        internal fun toJson(leaves: Map<List<String>, String>): String {
            val out = StringBuilder()
            fun write(node: Map<String, Any>, indent: String) {
                out.append("{\n")
                node.entries.forEachIndexed { index, (key, value) ->
                    out.append(indent).append("  ").append(jsonString(key)).append(": ")
                    if (value is Map<*, *>) write(value as Map<String, Any>, "$indent  ") else out.append(jsonString(value as String))
                    out.append(if (index < node.size - 1) ",\n" else "\n")
                }
                out.append(indent).append("}")
            }
            write(tree(leaves), "")
            return out.append("\n").toString()
        }

        internal fun toYaml(leaves: Map<List<String>, String>): String {
            val out = StringBuilder()
            fun write(node: Map<String, Any>, indent: String) {
                for ((key, value) in node) {
                    out.append(indent).append(jsonString(key)).append(':')
                    if (value is Map<*, *>) {
                        out.append('\n')
                        write(value as Map<String, Any>, "$indent  ")
                    } else {
                        out.append(' ').append(jsonString(value as String)).append('\n')
                    }
                }
            }
            write(tree(leaves), "")
            return out.toString()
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

package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.dialog.RenameValidator
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.project.Project

/**
 * Copies a key with its text in every language under another name of its namespace: a new screen often starts
 * from the texts of another one. A plural is copied with all its forms.
 *
 * Keys are spelled as the table spells them (`common:menu.home`). Made off the EDT, in a read action.
 */
internal class KeyDuplication(private val project: Project, private val module: ModuleConfig?, private val key: String) {

    /** One text to write: [value], under [key] in [source]. */
    class Copy(val source: LocalizationSource, val key: FullKey, val value: String)

    private val config: Config = Settings.getInstance(project).config()
    private val prefix = KeySpelling.namespaceOf(key)?.let { it + KeySpelling.NAMESPACE_SEPARATOR }.orEmpty()

    /** The name copied, without its namespace: a plural's own, `item` for `item_one`. */
    val name: String = PluralKey.stripSuffix(KeySpelling.pathOf(key), config.pluralSeparator)

    /** Read at once: the instance is made off the EDT, where [refusal] then runs on every character typed. */
    private val existing: Set<String> = TranslationDataLoader.loadAllTranslations(project, module).keys

    /** The keys copied: [key], or every form of the plural it is one of. */
    private fun forms(): List<String> =
        if (key == prefix + name) listOf(key)
        else existing.filter { it != prefix + name && PluralKey.stripSuffix(it, config.pluralSeparator) == prefix + name }

    /** Refuses a name taken, by a key or by a group of keys, and one no file can hold. */
    fun validator() = RenameValidator(::refusal)

    fun refusal(name: String): String? {
        val levels = KeySpelling.segmentsOf(prefix + name, config)
        return when {
            levels.any(String::isBlank) || KeyLevelRename.unwritableChar(name, emptyList()) != null || !staysInNamespace(name) ->
                PluginBundle.message("action.duplicate.key.invalid", name)
            existing.any { clashes(it, levels) } -> PluginBundle.message("action.duplicate.key.taken", name)
            else -> null
        }
    }

    private fun staysInNamespace(name: String) = KeySpelling.pathOf(prefix + name) == name

    /** Whether [other] is the key at [levels], one of its plural forms, a key under it or a key it would lie under. */
    private fun clashes(other: String, levels: List<String>): Boolean {
        if (KeySpelling.namespaceOf(other).orEmpty() != prefix.removeSuffix(KeySpelling.NAMESPACE_SEPARATOR)) return false
        val taken = KeySpelling.segmentsOf(PluralKey.stripSuffix(other, config.pluralSeparator), config)
        val shared = minOf(taken.size, levels.size)
        return taken.take(shared) == levels.take(shared)
    }

    /** What copying the key as [name] writes. Needs a read action. */
    fun copiesAs(name: String): List<Copy> {
        val sources = ModuleSources.sourcesOf(project, module)
        return forms().flatMap { form ->
            val target = KeysSynchronizer().buildFullKey(prefix + name + form.removePrefix(prefix + this.name), config)
            TranslationKeyDeletion.valuesOf(sources, form, config).mapNotNull { value ->
                val source = value.containingFile?.let(TranslationFileScope::sourceOf) ?: return@mapNotNull null
                Copy(source, target, TranslationPsi.readValue(value) ?: return@mapNotNull null)
            }
        }
    }

    /** Writes [copies] in one command, one Ctrl+Z away, and tells the files that refused one. On the EDT. */
    fun write(copies: List<Copy>) {
        val model = DialogViewModel(project)
        CommandProcessor.getInstance().executeCommand(project, {
            PluginNotifications.notifyRefused(project, copies.map { copy ->
                copy.source.displayPath to model.saveTranslation(copy.source, copy.key, copy.value, overwrite = false)
            })
        }, PluginBundle.message("action.duplicate.key.title"), null)
    }
}

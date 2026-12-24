package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.factory.CallTemplate
import com.ibrahimdans.i18n.plugin.factory.MessageVariable
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.dialog.KeyCheck
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.tree.PluralCategories
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.distance
import com.ibrahimdans.i18n.plugin.utils.hasRecognizedLocale
import com.ibrahimdans.i18n.plugin.utils.hostVirtualFile
import com.ibrahimdans.i18n.plugin.utils.isLocaleNamedFile
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.ibrahimdans.i18n.plugin.utils.of
import com.ibrahimdans.i18n.plugin.utils.pathToRoot
import com.intellij.lang.Language
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import java.text.Normalizer

/**
 * What the user decided in the extraction dialog.
 */
sealed interface ExtractAnswer {
    /** Point the code at [key], which already holds the text: nothing is written to the translations. */
    data class Reuse(val key: String) : ExtractAnswer

    /**
     * Create [key] under [namespace] with the [values] typed, one per file, blank ones included:
     * see [ExtractKeyModel.writes] for what a blank one receives. A file absent from [values] is
     * left untouched.
     */
    data class Create(
        val namespace: String?,
        val key: String,
        val values: Map<LocalizationSource, String>,
        val copyReference: Boolean = false,
        /** The variables the call passes, as renamed in the dialog; their placeholders stand in [values]. */
        val variables: List<MessageVariable> = emptyList(),
        /**
         * The plural forms typed per file, by CLDR category (`one`, `other`…), written as
         * `key_one`, `key_other`… in place of [values]; empty for a key without plural forms.
         */
        val plurals: Map<LocalizationSource, Map<String, String>> = emptyMap(),
        /** What whoever translates the key should know of it, kept with the key. */
        val note: KeyNote = KeyNote(),
    ) : ExtractAnswer
}

/**
 * Everything the extraction dialog shows, read once outside the EDT: the namespaces, their files
 * and keys, the keys already holding the text — so that the dialog itself never walks the index.
 *
 * The rules are plain functions of that snapshot, exercised by tests without a dialog: the key
 * the code gets ([codeKey]), the call inserted ([preview]), the key check, the files written.
 */
internal class ExtractKeyModel(
    /** The text extracted, as it will be stored. */
    val text: String,
    /** Keys whose reference-locale value already is [text], spelled as the code writes them. */
    val existingKeys: List<String>,
    /** The namespaces offered, in display order; empty when the project has no translation file. */
    val namespaces: List<String>,
    private val sourcesByNamespace: Map<String, List<LocalizationSource>>,
    private val keysByNamespace: Map<String, Set<String>>,
    /** The locale whose field is filled with [text]: the declared reference, else the most complete. */
    val referenceLocale: String?,
    private val config: Config,
    /** The call replacing the text, given the key argument and the variables it passes. */
    private val call: (argument: String, variables: List<MessageVariable>) -> String,
    /** The values the text interpolates, as the extractor named them. */
    val variables: List<MessageVariable> = emptyList(),
    /**
     * What an unqualified key resolves against where the text stands, the first by default:
     * the namespaces of the `useTranslation` whose `t` the [call] calls. Empty for the
     * project's default namespaces.
     */
    private val scopeNamespaces: List<String> = emptyList(),
    /** Where the keys around the text suggest the new one goes: a namespace and a group in it. */
    private val placement: Pair<String, List<String>>? = null,
    /**
     * Whether the call carries the text as i18next's default value — `t('key', 'Text')` — as the
     * module holding the text asks: see [writesDefaultValue].
     */
    private val writesDefaultValue: Boolean = false,
) {
    private val sourceCache = sourcesByNamespace.toMutableMap()
    private val keyCache = keysByNamespace.toMutableMap()

    /** Empty when keys are flat: a dot is then part of the key, not a level. */
    val keySeparator: String = if (config.usesFlatKeys()) "" else config.keySeparator

    /**
     * The namespace selected first: the one the `t` in scope reads by default, else the one the
     * keys around the text use, else a default namespace of the project, when it has files —
     * else the first.
     */
    val initialNamespace: String? =
        (scopeNamespaces.take(1) + listOfNotNull(placement?.first) + config.defaultNamespaces())
            .firstOrNull { it in namespaces } ?: namespaces.firstOrNull()

    /** The group the parent field starts on in [namespace]: where the keys around the text sit. */
    fun initialParent(namespace: String?): String =
        placement?.takeIf { it.first == namespace && keySeparator.isNotEmpty() }?.second?.joinToString(keySeparator).orEmpty()

    /**
     * The name field's starting point: the text in the naming style the keys of [namespace]
     * follow, or those of the whole project when its own tell nothing — `Save changes` →
     * `saveChanges` where keys read `noTrustee`, `save_changes` where they read `no_trustee`.
     */
    fun proposedName(namespace: String?): String {
        val style = keyStyle(keyCache[namespace].orEmpty()) ?: keyStyle(keyCache.values.flatten()) ?: KeyStyle.SNAKE
        val name = proposeName(text, style)
        val parent = initialParent(namespace)
        // Already a group, or another text's key: refused as soon as the dialog opened.
        return (sequenceOf(name) + generateSequence(1) { it + 1 }.map { withSuffix(name, if (it == 1) "label" else "$it", style) })
            .take(MAX_PROPOSALS)
            .firstOrNull { join(parent, it).let { key -> conflict(namespace, key) == null && checkKey(namespace, key) != KeyCheck.TAKEN } }
            ?: name
    }

    /**
     * The groups of [namespace] a key can go under, as typed in the parent field: `myAccount`,
     * `myAccount.myTrustees`… None when keys are flat.
     */
    fun parents(namespace: String?): List<String> {
        if (keySeparator.isEmpty()) return emptyList()
        return DialogViewModel.groupsOf(keyCache[namespace].orEmpty(), LOADER_SEPARATOR).map { it.joinToString(keySeparator) }
    }

    /** [name] under [parent]: `myAccount.myTrustees` and `title` give `myAccount.myTrustees.title`. */
    fun join(parent: String, name: String): String =
        listOf(parent.trim().removeSuffix(keySeparator), name.trim())
            .filter { it.isNotEmpty() }
            .joinToString(keySeparator)

    /**
     * Why [key] cannot be written in [namespace] — a level of it already is a translation, which
     * cannot hold keys, or the key already holds keys, which a value would wipe out — or null.
     */
    fun conflict(namespace: String?, key: String): Conflict? {
        if (keySeparator.isEmpty() || key.isBlank()) return null
        val existing = keyCache[namespace].orEmpty().map { it.replace(LOADER_SEPARATOR, keySeparator) }.toSet()
        return conflict(existing, key.trim(), keySeparator)
    }

    /** See [conflict]. */
    sealed interface Conflict {
        fun message(): String = when (this) {
            is LeafAsParent -> PluginBundle.message("dialog.extract.conflict.leaf", path)
            is GroupAsLeaf -> PluginBundle.message("dialog.extract.conflict.group", path)
        }

        /** [path] is a translation: nothing can go under it. */
        data class LeafAsParent(val path: String) : Conflict

        /** [path] already holds keys: a value there would replace them all. */
        data class GroupAsLeaf(val path: String) : Conflict
    }

    /** How the keys of a project name their levels. */
    enum class KeyStyle { CAMEL, SNAKE, KEBAB }

    /**
     * The prefix the key field shows before the key, as the code will read it: empty for a
     * default namespace, or when the project's keys carry no namespace.
     */
    fun prefix(namespace: String?): String = codeKey(namespace, PROBE).removeSuffix(PROBE)

    /** The files of [namespace], the reference locale first, then by locale. */
    fun sources(namespace: String?): List<LocalizationSource> =
        sourceCache[namespace].orEmpty().sortedWith(compareBy({ it.localeLabel() != referenceLocale }, { it.localeLabel() }))

    /** Records the files of a namespace created while the dialog is open. */
    fun addNamespace(namespace: String, sources: List<LocalizationSource>) {
        sourceCache[namespace] = sources
        keyCache[namespace] = emptySet()
    }

    fun checkKey(namespace: String?, key: String): KeyCheck =
        DialogViewModel.checkKey(key, keySeparator, keyCache[namespace].orEmpty())

    /**
     * [key] in [namespace] as the code writes it, exactly as [ExistingKeyFinder] spells the keys
     * it finds: a default namespace is left out, and so is any namespace when keys are flat.
     *
     * The intention used to insert the key as typed, whatever file the popup then wrote it to:
     * `'ddd'` written to `deposit-box.json` resolved nowhere.
     */
    fun codeKey(namespace: String?, key: String): String {
        val resolved = namespace ?: config.defaultNamespaces().first()
        if (scopeNamespaces.isEmpty() || !qualifies()) return ExistingKeyFinder.spell(resolved, path(key), config)
        // Under `useTranslation('account')`, an unqualified key reads `account`, not the defaults:
        // every other namespace, a default one included, is written out.
        val joined = path(key).joinToString(config.keySeparator)
        return if (resolved == scopeNamespaces.first()) joined else qualify(resolved, joined)
    }

    /**
     * The call pointing at [key], a key that already exists, spelled as [ExistingKeyFinder] found
     * it: without its namespace when that is a default one — which the `t` of a
     * `useTranslation('account')` would look up in `account`. Such a key is qualified then.
     */
    fun reusePreview(key: String): String {
        return callWith("'${reusedKey(key, scopeNamespaces, config)}'", variables)
    }

    /** True when the code writes namespaces with the namespace separator, which [qualify] adds. */
    private fun qualifies(): Boolean = qualifies(config)

    private fun qualify(namespace: String, key: String): String = namespace + config.nsSeparator + key

    /** The call replacing the text, with [variables] as named: `{t('account:greeting', { name: user.name })}`. */
    fun preview(namespace: String?, key: String, variables: List<MessageVariable> = this.variables): String =
        callWith("'${codeKey(namespace, key)}'", variables)

    /** The text with its placeholders as [variables] name them: `Hello {{name}}` → `Hello {{userName}}`. */
    fun textFor(variables: List<MessageVariable>): String =
        this.variables.zip(variables).fold(text) { text, (original, current) -> text.replace(original.placeholder, current.placeholder) }

    /**
     * The [call] for [argument], with the text as default value when [writesDefaultValue]: a
     * second argument without variables, `t('key', 'Text')`; i18next's `defaultValue` option
     * otherwise, `t('key', { defaultValue: 'Hello {{name}}', name })` — the form every i18next
     * version reads, where a string followed by options depends on the version's overloads.
     */
    private fun callWith(argument: String, variables: List<MessageVariable>): String {
        if (!writesDefaultValue) return call(argument, variables)
        val value = quote(textFor(variables))
        if (variables.isEmpty()) return call("$argument, $value", variables)
        return call(argument, listOf(MessageVariable(DEFAULT_VALUE, value, "")) + variables)
    }

    /**
     * Why the [variables] as named cannot be written — a name that is not an identifier, or two
     * alike — or null.
     */
    fun variableProblem(variables: List<MessageVariable>): String? =
        variables.firstOrNull { !IDENTIFIER.matches(it.name) }?.name
            ?: variables.groupBy { it.name }.entries.firstOrNull { it.value.size > 1 }?.key

    /**
     * A value to write into [source], under the key followed by [suffix] — `_one` for a plural
     * form; when not [overwrite], only where that key is missing.
     */
    data class Write(val source: LocalizationSource, val value: String, val overwrite: Boolean, val suffix: String = "")

    /**
     * What [answer] writes. A value typed is written as is; a field left blank receives the
     * reference locale's value when [ExtractAnswer.Create.copyReference], an empty string
     * otherwise — the key then exists in every locale, and *Empty translation value* points at
     * the ones left to translate. A blank field never overwrites a translation the key already has.
     */
    fun writes(answer: ExtractAnswer.Create): List<Write> {
        if (answer.plurals.isNotEmpty()) return pluralWrites(answer)
        val reference = answer.values.entries.firstOrNull { it.key.localeLabel() == referenceLocale && it.value.isNotBlank() }?.value
            ?: answer.values.values.firstOrNull { it.isNotBlank() }
            ?: text
        return answer.values.map { (source, value) ->
            if (value.isNotBlank()) Write(source, value, overwrite = true)
            else Write(source, if (answer.copyReference) reference else "", overwrite = false)
        }
    }

    /**
     * [writes] for plural forms, one per category of each file: a blank form receives the same
     * form of the reference locale — or its `other` — when [ExtractAnswer.Create.copyReference].
     */
    private fun pluralWrites(answer: ExtractAnswer.Create): List<Write> {
        val reference = answer.plurals.entries.firstOrNull { it.key.localeLabel() == referenceLocale }?.value
            ?: answer.plurals.values.firstOrNull().orEmpty()
        return answer.plurals.flatMap { (source, forms) ->
            forms.map { (category, value) ->
                val suffix = PLURAL_SEPARATOR + category
                if (value.isNotBlank()) Write(source, value, overwrite = true, suffix = suffix)
                else {
                    val copied = reference[category]?.takeIf { it.isNotBlank() } ?: reference[PluralCategories.OTHER].orEmpty()
                    Write(source, if (answer.copyReference) copied else "", overwrite = false, suffix = suffix)
                }
            }
        }
    }

    /**
     * True when [variables] carry an i18next `{{count}}`: i18next then picks `key_one`,
     * `key_other`… from the count passed. Other technologies write plurals inside the message
     * (ICU, vue-i18n's `|`): offering suffixed keys there would write keys nothing reads.
     */
    fun canPluralise(variables: List<MessageVariable>): Boolean =
        !config.usesFlatKeys() && variables.any { it.name == COUNT && it.placeholder == "{{$COUNT}}" }

    /** The plural forms [locale] needs for an integer count, CLDR order. */
    fun pluralForms(locale: String): List<String> = PluralCategories.ALL.filter { it in PluralCategories.of(locale) }

    /**
     * The key [answer]'s note is kept for: the key itself, or its `other` form, which the other forms
     * of a plural read theirs from.
     */
    fun noteKey(answer: ExtractAnswer.Create): FullKey =
        fullKey(answer.namespace, if (answer.plurals.isEmpty()) answer.key else answer.key + PLURAL_SEPARATOR + PluralCategories.OTHER)

    /** The key the files are written under. Built rather than parsed: the files are already chosen. */
    fun fullKey(namespace: String?, key: String): FullKey =
        FullKey(codeKey(namespace, key), namespace?.let { Literal(it) }, path(key).map { Literal(it) })

    private fun path(key: String): List<String> =
        if (keySeparator.isEmpty()) listOf(key.trim()) else key.trim().split(keySeparator)

    companion object {
        /** True when the code writes namespaces with the namespace separator. */
        internal fun qualifies(config: Config): Boolean =
            !config.usesFlatKeys() && !config.firstComponentNs && config.nsSeparator.isNotEmpty()

        /** [key], as [ExistingKeyFinder] spells it, as a `t` reading [scopeNamespaces] must write it: see [reusePreview]. */
        internal fun reusedKey(key: String, scopeNamespaces: List<String>, config: Config): String {
            val default = config.defaultNamespaces().first()
            val unqualified = qualifies(config) && !key.contains(config.nsSeparator)
            return if (unqualified && scopeNamespaces.isNotEmpty() && scopeNamespaces.first() != default) default + config.nsSeparator + key else key
        }

        /** Why [key] cannot be written beside the [existing] ones, all spelled alike: see the member function. */
        internal fun conflict(existing: Set<String>, key: String, keySeparator: String): Conflict? {
            if (keySeparator.isEmpty()) return null
            val parts = key.split(keySeparator)
            (1 until parts.size).map { parts.take(it).joinToString(keySeparator) }.firstOrNull { it in existing }
                ?.let { return Conflict.LeafAsParent(it) }
            return if (existing.any { it.startsWith(key + keySeparator) }) Conflict.GroupAsLeaf(key) else null
        }

        /** i18next's option holding the value shown while the key has no translation. */
        private const val DEFAULT_VALUE = "defaultValue"

        /** The presets whose call reads a default value the i18next way; none set counts as i18next. */
        private val DEFAULT_VALUE_PRESETS = setOf("", "i18next")

        /** [text] as a single-quoted JavaScript string. */
        internal fun quote(text: String): String = CallTemplate.quote(text)

        /**
         * Whether an extraction at [caller] writes the default value: the module holding its file
         * asks for it, follows i18next — another framework reads a second argument otherwise
         * (vue-i18n a locale, Laravel replacements) — and the code is JavaScript.
         */
        internal fun writesDefaultValue(project: Project, caller: PsiElement, config: Config): Boolean {
            if (config.modules.none { it.writeDefaultValue }) return false
            // A call template placing the text itself already writes it.
            if (CallTemplate.writesText(caller)) return false
            val file = caller.hostVirtualFile() ?: return false
            val module = ModuleSources.owner(config.modules, ModuleSources.FilePath.of(file, project.basePath ?: "")) ?: return false
            val javaScript = Language.findLanguageByID(JAVASCRIPT) ?: return false
            // The file's language: a JSX text is an XML token of a JavaScript file.
            val language = caller.containingFile?.language ?: return false
            return module.writeDefaultValue && module.preset.trim() in DEFAULT_VALUE_PRESETS && language.isKindOf(javaScript)
        }

        private const val JAVASCRIPT = "JavaScript"

        private val IDENTIFIER = Regex("[A-Za-z_$][A-Za-z0-9_$]*")

        /** The variable i18next chooses plural forms on, and how it suffixes them: `item_one`. */
        private const val COUNT = "count"
        private const val PLURAL_SEPARATOR = "_"

        /** A one-segment key whose spelling leaves the namespace prefix around it. */
        private const val PROBE = "k"

        /** How [TranslationDataLoader] joins levels in the keys [keysByNamespace] holds, whatever the settings. */
        private const val LOADER_SEPARATOR = "."

        private val PLURAL_SUFFIX = Regex("_(zero|one|two|few|many|other)$")

        /** Words kept in a proposed name: a sentence makes a poor key. */
        private const val MAX_NAME_WORDS = 5

        /**
         * The style most levels of [keys] follow, groups included — a last level is often a
         * single word (`title`) that tells nothing; null when no level tells. i18next's plural
         * suffixes (`item_one`, `item_other`) are not a style, and are left out.
         */
        internal fun keyStyle(keys: Collection<String>): KeyStyle? {
            val names = keys.flatMap { it.split(LOADER_SEPARATOR) }.map { it.replace(PLURAL_SUFFIX, "") }.distinct()
            val counts = mapOf(
                KeyStyle.CAMEL to names.count { name -> name.any { it.isUpperCase() } && '_' !in name && '-' !in name },
                KeyStyle.SNAKE to names.count { '_' in it },
                KeyStyle.KEBAB to names.count { '-' in it },
            )
            return counts.entries.filter { it.value > 0 }.maxByOrNull { it.value }?.key
        }

        /** Names tried before giving up: a parent that is itself a translation refuses them all. */
        private const val MAX_PROPOSALS = 50

        /** `status` and `label` → `statusLabel`, `status_label` or `status-label`, as [style] joins words. */
        private fun withSuffix(name: String, suffix: String, style: KeyStyle): String = when (style) {
            KeyStyle.CAMEL -> name + suffix.replaceFirstChar(Char::uppercaseChar)
            KeyStyle.SNAKE -> "${name}_$suffix"
            KeyStyle.KEBAB -> "$name-$suffix"
        }

        /** The first words of [text] as a name in [style]: `Créer un compte` → `creerUnCompte`. */
        internal fun proposeName(text: String, style: KeyStyle): String {
            val words = proposeKey(text).split('_').filter { it.isNotEmpty() }.take(MAX_NAME_WORDS)
            return when (style) {
                KeyStyle.CAMEL -> words.mapIndexed { i, word -> if (i == 0) word else word.replaceFirstChar(Char::uppercaseChar) }.joinToString("")
                KeyStyle.SNAKE -> words.joinToString("_")
                KeyStyle.KEBAB -> words.joinToString("-")
            }
        }

        /**
         * Reads the snapshot. Walks the file-type index and every translation file: never on the
         * EDT, always in a read action.
         */
        fun load(
            project: Project,
            caller: PsiElement,
            text: String,
            existingKeys: List<String>,
            call: (String, List<MessageVariable>) -> String,
            variables: List<MessageVariable> = emptyList(),
            scopeNamespaces: List<String> = emptyList(),
        ): ExtractKeyModel {
            val viewModel = DialogViewModel(project)
            val callerPath = caller.hostVirtualFile()?.let { pathToRoot(project.basePath ?: "", it.path) }.orEmpty()
            val sources = viewModel.loadNamespaces()
                .associateWith { offered(viewModel.sourcesFor(listOf(it), caller), callerPath) }
                .filterValues { it.isNotEmpty() }
            val namespaces = sources.keys.toList()
            val config = Settings.getInstance(project).config()
            val around = caller.containingFile?.let { ContextKeys.around(it, config.defaultNamespaces().first()) }.orEmpty()
            return ExtractKeyModel(
                text = text,
                existingKeys = existingKeys,
                namespaces = namespaces,
                sourcesByNamespace = sources,
                keysByNamespace = namespaces.associateWith { viewModel.existingKeys(it, sources.getValue(it)) },
                referenceLocale = viewModel.localeToCopyFrom(sources.values.flatten()),
                config = config,
                call = call,
                variables = variables,
                scopeNamespaces = scopeNamespaces,
                placement = ContextKeys.placement(around, namespaces),
                writesDefaultValue = writesDefaultValue(project, caller, config),
            )
        }

        /**
         * The files of a namespace the dialog offers: those of a recognised locale — all of them
         * when none is, in a project with a single, unnamed language — under the translation root
         * nearest [callerPath], the code file's project-relative path.
         *
         * Without a module configuration, a namespace is looked up project-wide: a `common.json`
         * lying in another folder of the repository was offered as a locale called `common`.
         */
        internal fun offered(sources: List<LocalizationSource>, callerPath: String): List<LocalizationSource> {
            val located = sources.filter { it.hasRecognizedLocale() }.ifEmpty { sources }
            if (located.isEmpty()) return emptyList()
            val byRoot = located.groupBy { rootOf(it) }
            val callerDir = callerPath.trim('/').substringBeforeLast('/', "")
            val nearest = byRoot.keys.minBy { distance(it, callerDir) }
            return byRoot.getValue(nearest)
        }

        /** `public/locales` for `public/locales/en/common.json` as for `public/locales/en.json`. */
        private fun rootOf(source: LocalizationSource): String {
            val directory = source.displayPath.trim('/').substringBeforeLast('/', "")
            return if (source.isLocaleNamedFile()) directory else directory.substringBeforeLast('/', "")
        }

        /**
         * `Créer un compte !` → `creer_un_compte`: accents dropped, lower case, runs of anything
         * but letters and digits as `_`, at most 50 characters.
         */
        internal fun proposeKey(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(DIACRITICS, "")
                .lowercase().trim()
                .replace(NOT_KEY_CHARS, "_")
                .take(MAX_KEY_LENGTH)
                .trim('_')

        private val DIACRITICS = Regex("\\p{Mn}+")
        private val NOT_KEY_CHARS = Regex("[^a-z0-9]+")
        private const val MAX_KEY_LENGTH = 50
    }
}

package com.ibrahimdans.i18n.plugin.utils

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.TranslationValues
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.extensions.localization.plain.`object`.PlainObjectTextTree
import com.ibrahimdans.i18n.extensions.localization.plain.`object`.PoTranslationPsi
import com.ibrahimdans.i18n.extensions.localization.properties.PropertiesTranslationPsi
import com.ibrahimdans.i18n.extensions.localization.xliff.XliffDocument
import com.ibrahimdans.i18n.extensions.localization.xliff.XliffTranslationPsi
import com.ibrahimdans.i18n.extensions.localization.yaml.YamlTranslationPsi
import com.intellij.json.psi.JsonElementGenerator
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonLiteral
import com.intellij.json.psi.JsonNullLiteral
import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonProperty
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.json.psi.JsonValue
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil

/**
 * A key-value of a translation file, whatever its format: a JSON property or a YAML key-value.
 *
 * [literal] and [text] are the value when it is a string — a JSON string literal, a YAML scalar —
 * and null for an object, a number, an array.
 */
class TranslationEntry(
    val property: PsiElement,
    val name: String,
    val keyElement: PsiElement,
    val literal: PsiElement?,
    val text: String?,
)

/**
 * The PSI of a JSON or YAML translation file, read and written the same way by the code that
 * `plugin.xml` loads.
 *
 * YAML is an optional dependency (`ymlConfig.xml`): without the YAML plugin, its classes cannot be
 * loaded, and a single reference to one — an `is YAMLKeyValue`, a `YAMLKeyValue::class.java`, or a
 * `when` on types, which Kotlin compiles to a `typeSwitch` resolving **every** class it names on
 * its first call — throws NoClassDefFoundError, on JSON files as well. So nothing here names a
 * YAML class: an element is told YAML by its language id, which loads nothing, and only then
 * handed to [YamlTranslationPsi], which holds every YAML access and is never loaded otherwise.
 *
 * PHP goes one step further: the Marketplace verifier reads the bytecode, not the guard, and
 * reports every PHP class reachable from here as missing on the IDEs where the PHP plugin is not
 * resolved (a release candidate before its PHP plugin ships) — a Critical that blocks the release.
 * So PHP is not named at all, not even by a class this object would never load: its reader is
 * found through [Localization.translationValues], declared by `phpConfig.xml` alone.
 */
object TranslationPsi {

    /** The id of the YAML language — registered by the YAML plugin only. */
    private const val YAML_LANGUAGE = "yaml"

    /** The id of the PHP language — registered by the PHP plugin only. */
    private const val PHP_LANGUAGE = "PHP"

    fun isYaml(element: PsiElement): Boolean = element.language.id == YAML_LANGUAGE

    fun isPhp(element: PsiElement): Boolean = element.language.id == PHP_LANGUAGE

    /** The reader of [element]'s format when a format of an optional plugin declares one, else null. */
    private fun valuesOf(element: PsiElement): TranslationValues? =
        Extensions.LOCALIZATION.extensionList.firstNotNullOfOrNull { it.translationValues()?.takeIf { values -> values.handles(element) } }

    /** Whether [element] belongs to a `.properties` file, told by its language id: the Properties plugin is optional. */
    fun isProperties(element: PsiElement): Boolean = element.language.id == PropertiesTranslationPsi.LANGUAGE

    /**
     * [element] read as a key-value of a translation file, or null when it is none.
     *
     * A JSON property inside an array is no key: it is the structure of a value — the
     * `declarations` / `selectors` / `match` of a Paraglide message with variants, whose
     * `"countPlural=one"` the inspections reported as unused keys.
     */
    fun entryOf(element: PsiElement): TranslationEntry? = when {
        element is JsonProperty && PsiTreeUtil.getParentOfType(element, JsonArray::class.java) != null -> null
        element is JsonProperty -> {
            val literal = element.value as? JsonStringLiteral
            TranslationEntry(element, element.name, element.nameElement, literal, literal?.value)
        }
        isYaml(element) -> YamlTranslationPsi.entryOf(element)
        isProperties(element) -> PropertiesTranslationPsi.entryOf(element)
        else -> null
    }

    /**
     * The key-value holding [element] — itself too unless [strict] — or null. Null for every format but
     * JSON and YAML, whose keys are nested properties: see [deletableOf] for what a deletion takes.
     */
    fun propertyOf(element: PsiElement, strict: Boolean = true): PsiElement? =
        if (isYaml(element)) YamlTranslationPsi.keyValueOf(element, strict)
        else PsiTreeUtil.getParentOfType(element, JsonProperty::class.java, strict)

    /**
     * The key-value deleting the key of [value], the value of a translation, takes out of its file; null for a
     * format without deletion ([com.ibrahimdans.i18n.FormatWrites.deletion]), and for a level of a `.properties`
     * file, which is no key of it.
     */
    fun deletableOf(value: PsiElement): PsiElement? {
        if (isProperties(value)) return PropertiesTranslationPsi.propertyWithValue(value)
        valuesOf(value)?.let { return it.entryOf(value) }
        return propertyOf(value)
    }

    /**
     * Deletes [entry], given by [deletableOf], when its format deletes its own keys; false for JSON and YAML,
     * which [deletePropertyAndSeparator] deletes. Inside a write action.
     */
    fun deleteOwn(entry: PsiElement): Boolean {
        if (isProperties(entry)) PropertiesTranslationPsi.delete(entry) else (valuesOf(entry) ?: return false).delete(entry)
        return true
    }

    /**
     * The keys of [entries], about to be deleted, that the default file of their resource bundle still holds, by
     * file: none in the other formats, nor when that file is one of a locale, whose own entry is deleted with them.
     */
    fun fallbacksLeft(entries: Collection<PsiElement>): Map<String, List<String>> {
        val deleted = entries.toSet()
        return entries.filter { isProperties(it) }.mapNotNull { PropertiesTranslationPsi.fallbackOf(it) }.filterNot { it in deleted }.distinct()
            .groupBy({ fileNames(listOf(it)).joinToString() }, { PropertiesTranslationPsi.keyOf(it).orEmpty() })
    }

    /** The names of the keys down to the one [element] belongs to, in a format that reads its own values; null in the others. */
    fun ownPathOf(element: PsiElement): List<String>? = valuesOf(element)?.pathOf(element)

    /** Whether [value] is what a key holds as one text, or a number, rather than a group of keys or a list. */
    fun isSingleValue(value: PsiElement): Boolean = value is JsonLiteral || isText(value) || isExpression(value)

    /** Whether [value] is code computing a text, which cannot be written elsewhere as one: PHP's `"Hello $name"`. */
    fun isExpression(value: PsiElement): Boolean = valuesOf(value)?.let { !it.isGroup(value) && !it.isText(value) } ?: false

    /** Whether [value] is the text of a key-value, which [replaceValue] can write over. */
    fun isText(value: PsiElement): Boolean {
        if (isProperties(value)) return deletableOf(value) != null
        valuesOf(value)?.let { return it.isText(value) }
        return propertyOf(value)?.let(::entryOf)?.literal != null
    }

    /** The files of [elements] as a message names them, `fr/common.json`, each once. */
    fun fileNames(elements: Collection<PsiElement>): List<String> =
        elements.mapNotNull { it.containingFile?.originalFile?.virtualFile }.map { file ->
            listOfNotNull(file.parent?.name, file.name).joinToString("/")
        }.distinct().sorted()

    /**
     * The name element of the key-value whose value is [value] — a JSON property name, a YAML key, a
     * Laravel array key — or null: what renaming the key rewrites in a translation file.
     *
     * Apart from [entryOf] for PHP: the inspections of translation files read every PHP array
     * through it, and a Laravel array key is renamed, never checked like a JSON one.
     */
    fun keyElementOf(value: PsiElement): PsiElement? {
        valuesOf(value)?.let { return it.keyOf(value) }
        if (isProperties(value)) return deletableOf(value)?.let(::entryOf)?.keyElement
        val property = propertyOf(value, strict = false) ?: value.parent ?: return null
        return entryOf(property)?.keyElement
    }

    /**
     * The elements naming the key whose value is [value], which renaming it rewrites: [keyElementOf], the msgid of a
     * PO entry, or both names of a Symfony XLIFF unit. None in a format whose keys are not renamed. For a
     * `.properties` file, whose keys are written whole, see [PropertiesTranslationPsi.namesOf].
     */
    fun nameElementsOf(value: PsiElement): List<PsiElement> =
        (keyElementOf(value) ?: PlainObjectTextTree.msgidOf(value))?.let(::listOf) ?: XliffDocument.symfonyKeyElementsOf(value)

    /**
     * The key whose value is [value] in a format writing each key whole, apart from the others — a PO entry, a
     * Symfony XLIFF unit —, as the tool window spells it; null in the others.
     */
    fun wholeKeyOf(value: PsiElement): String? = PlainObjectTextTree.keyOf(value) ?: XliffDocument.symfonyKeyOf(value)

    /** The name of [element] when it is a key-value, else null. */
    fun nameOf(element: PsiElement): String? = when {
        element is JsonProperty -> element.name
        isYaml(element) -> YamlTranslationPsi.keyTextOf(element)
        else -> null
    }

    /** The names of the key-values next to [property], itself included, in order; null at the root. */
    fun siblingNames(property: PsiElement): List<String>? = when {
        property is JsonProperty -> (property.parent as? JsonObject)?.propertyList?.map { it.name }
        isYaml(property) -> YamlTranslationPsi.siblingKeys(property)
        else -> null
    }

    /** The key-values of the whole file, at every depth, in document order. */
    fun allEntries(file: PsiFile): List<TranslationEntry> = when {
        file is JsonFile -> PsiTreeUtil.findChildrenOfType(file, JsonProperty::class.java).mapNotNull(::entryOf)
        isYaml(file) -> YamlTranslationPsi.allEntries(file)
        else -> emptyList()
    }

    /** The top-level object of [file]: a JSON object, or the mapping of a YAML file's first document. */
    fun rootOf(file: PsiFile): PsiElement? = when {
        file is JsonFile -> file.topLevelValue as? JsonObject
        isYaml(file) -> YamlTranslationPsi.rootMapping(file)
        else -> null
    }

    /** Whether [element] is an object that can hold keys: a JSON object, a YAML mapping. */
    fun isContainer(element: PsiElement?): Boolean = when {
        element == null -> false
        element is JsonObject -> true
        isYaml(element) -> YamlTranslationPsi.isMapping(element)
        else -> false
    }

    /** The key-value named [name] directly inside [container], or null. */
    fun childOf(container: PsiElement, name: String): TranslationEntry? = when {
        container is JsonObject -> container.findProperty(name)?.let(::entryOf)
        isYaml(container) -> YamlTranslationPsi.childOf(container, name)
        else -> null
    }

    /** Whether some keys of [file] are read under other keys too: a YAML anchor an alias or a merge refers to. */
    fun sharesValues(file: PsiFile): Boolean = isYaml(file) && YamlTranslationPsi.sharesValues(file)

    /**
     * Whether the key-value [property] is, or is under, such an anchor ([sharesValues]): the code may use it
     * through the keys sharing it, so that no usage of its own does not make it unused.
     */
    fun isShared(property: PsiElement): Boolean = isYaml(property) && YamlTranslationPsi.isShared(property)

    /**
     * Those of the key-values [properties] that cannot be deleted, all of them together: another key of their file
     * refers to a YAML anchor they hold, and the file could no longer be read.
     */
    fun anchoring(properties: Collection<PsiElement>): Set<PsiElement> {
        val yaml = properties.filter(::isYaml)
        return if (yaml.isEmpty()) emptySet() else YamlTranslationPsi.anchoring(yaml)
    }

    /** The value element of [property]: what [childOf] descends into. */
    fun valueOf(property: PsiElement): PsiElement? = when {
        property is JsonProperty -> property.value
        isYaml(property) -> YamlTranslationPsi.valueOf(property)
        else -> null
    }

    /** Whether [value] is a JSON or YAML `null`: a key not translated yet, shown and exported as empty. */
    fun isNull(value: PsiElement): Boolean = value is JsonNullLiteral || isYaml(value) && YamlTranslationPsi.isNull(value)

    /** [value] as the editor shows it: its spelling, and nothing for a `null`. */
    fun spelled(value: PsiElement): String = if (isNull(value)) "" else value.text

    /**
     * The text of a value element — a JSON string literal, a YAML scalar or key-value — or the
     * element's raw text for anything else.
     */
    fun readValue(element: PsiElement): String? {
        if (element is JsonStringLiteral) return element.value
        if (element is JsonNullLiteral) return ""
        if (isYaml(element)) return YamlTranslationPsi.readValue(element) ?: element.text
        // A Laravel translation file's value, through the PHP format's own reader.
        valuesOf(element)?.let { return it.readValue(element) ?: element.text }
        // A key's value, its `\uXXXX` escapes and line continuations read.
        if (isProperties(element)) return PropertiesTranslationPsi.readValue(element) ?: element.text
        // A PO entry's translation, its escapes and continuation lines read.
        if (PoTranslationPsi.isPo(element)) return PoTranslationPsi.readValue(element) ?: element.text
        // An XLIFF unit's text, its entities decoded.
        return XliffTranslationPsi.readValue(element) ?: element.text
    }

    /**
     * Replaces the value [element] stands for with [newValue], and says whether it did. A group of keys and a
     * list are left, which the text would erase, and so is a number or a boolean: turned into a text, it can
     * break the application. A `null` is not translated yet, and is written over.
     */
    fun replaceValue(element: PsiElement, newValue: String, project: Project): WriteResult {
        if (element is JsonStringLiteral || element is JsonNullLiteral) {
            element.replace(JsonElementGenerator(project).createStringLiteral(newValue))
            return WriteResult.WRITTEN
        }
        if (element is JsonObject || element is JsonArray) return WriteResult.CONFLICT
        if (element is JsonValue) return WriteResult.NOT_A_TEXT
        if (isYaml(element)) return YamlTranslationPsi.replaceValue(element, newValue, project)
        // A Laravel translation file's value: edited from the tool window like any other.
        valuesOf(element)?.let { return it.replaceValue(element, newValue, project) }
        if (isProperties(element)) return PropertiesTranslationPsi.replaceValue(element, newValue)
        // A PO value written from the plugin is reviewed: its `fuzzy` flag goes.
        if (PoTranslationPsi.isPo(element)) return PoTranslationPsi.replaceValue(element, newValue)
        return if (XliffTranslationPsi.replaceValue(element, newValue)) WriteResult.WRITTEN else WriteResult.UNSUPPORTED
    }
}

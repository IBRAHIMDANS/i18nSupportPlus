package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.extensions.lang.js.extractors.XmlAttributeKeyExtractor
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSEmbeddedContent
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSSpreadExpression
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlTag

/**
 * Compares the tags of a value with what react-i18next's `<Trans>` can map them to: with
 * `<Trans i18nKey="k">Hello <strong>{{name}}</strong></Trans>` and `k = "Hello <1>{{name}}</1>"`,
 * `<1>` is the child at index 1 (text nodes and elements each take an index); with
 * `components={{ bold: <b /> }}` or `components={[<b />]}`, `<bold>` / `<0>` is that entry. A tag
 * with nothing to map to renders as text, and an entry never used is a link or emphasis lost.
 * [com.ibrahimdans.i18n.plugin.ide.inspection.MarkupConsistencyInspection] compares the locales
 * with each other; nothing compared the value with the component until now.
 *
 * The value is the key's text in the reference locale, resolved as [InterpolationArgumentsInspection]
 * does. Reported:
 *  - a numeric tag `<N>` of the value when the `<Trans>` has no `components`, and fewer than N + 1
 *    children (none included);
 *  - a tag of the value absent from `components` (a name missing from the object, an index beyond the
 *    array), except the basic HTML tags `br`, `strong`, `i` and `p`, which react-i18next keeps by
 *    default;
 *  - an entry of `components` no tag of the value uses.
 *
 * Silence wins over a guess: nothing is reported when the key does not resolve, is dynamic or has
 * no `i18nKey`; when the value is not a text (plural group, object); when the tag spreads props;
 * when `components` is not an inline object or array literal without spread; when the children
 * hold an expression other than an object (`{{name}}`) or a literal, since a `{list}` may expand
 * to several children.
 */
class TransTagIndicesInspection : LocalInspectionTool(), CompositeKeyResolver<PsiElement> {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nTransTagIndices"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element is XmlTag && element.name == TRANS) check(element, holder)
            }
        }
    }

    private fun check(tag: XmlTag, holder: ProblemsHolder) {
        if (spreadsProps(tag)) return
        val key = tag.getAttribute(I18N_KEY)?.valueElement ?: return
        if (key.children.any { it is JSEmbeddedContent }) return
        val value = referenceValue(key) ?: return
        val used = tagsOf(value)
        val components = tag.getAttribute(COMPONENTS)
        if (components == null) {
            val childCount = childCount(tag) ?: return
            val missing = used.filter { it.toIntOrNull()?.let { index -> index >= childCount } == true }
            report(key, missing, "inspection.trans.tag.indices.missing", holder)
            return
        }
        val entries = componentEntries(components.valueElement ?: return) ?: return
        val missing = if (entries.isObject) used.filter { it.toIntOrNull() == null && it !in entries.keys && it !in BASIC_HTML }
        else used.filter { it.toIntOrNull() != null && it !in entries.keys }
        report(key, missing, "inspection.trans.tag.indices.missing", holder)
        report(components.valueElement ?: return, entries.keys.filter { it !in used }, "inspection.trans.tag.indices.unused", holder)
    }

    private fun report(anchor: PsiElement, names: List<String>, messageKey: String, holder: ProblemsHolder) {
        if (names.isEmpty()) return
        holder.registerProblem(anchor, PluginBundle.message(messageKey, names.distinct().joinToString(", ") { "<$it>" }))
    }

    /** The tag names of [value], `<1>…</1>`, `<bold>…</bold>` and `<br/>` alike, in order. */
    private fun tagsOf(value: String): List<String> =
        VALUE_TAG.findAll(value).filter { it.groupValues[1].isEmpty() }.map { it.groupValues[2] }.toList()

    /** Keys the `components` of a tag provides: names of an object, indexes of an array. */
    private class Entries(val keys: Set<String>, val isObject: Boolean)

    private fun componentEntries(attributeValue: PsiElement): Entries? {
        val embedded = attributeValue.children.firstOrNull { it is JSEmbeddedContent } ?: return null
        return when (val expression = PsiTreeUtil.getChildOfType(embedded, JSExpression::class.java)) {
            is JSObjectLiteralExpression -> {
                if (expression.children.any { it is JSSpreadExpression } ||
                    expression.properties.any { it.name == null || it.computedPropertyName != null }
                ) return null
                Entries(expression.properties.mapNotNull { it.name }.toSet(), isObject = true)
            }
            is JSArrayLiteralExpression -> {
                if (expression.expressions.any { it is JSSpreadExpression }) return null
                Entries(expression.expressions.indices.map { it.toString() }.toSet(), isObject = false)
            }
            else -> null
        }
    }

    /** A `{...props}` between the attributes: the props of the tag are not all written out. */
    private fun spreadsProps(tag: XmlTag): Boolean =
        tag.attributes.any { it.name.startsWith("{...") || it.name.startsWith("...") } ||
            tag.children.any { it !is XmlAttribute && it.text.startsWith("{...") }

    /**
     * How many children react-i18next sees in [tag]: each element, each `{{name}}` or literal, and
     * each run of text takes an index; a run of whitespace spanning lines is dropped. Null when an
     * expression may expand to several children.
     */
    private fun childCount(tag: XmlTag): Int? {
        var count = 0
        val text = StringBuilder()
        fun flushText() {
            val content = text.toString()
            if (content.isNotEmpty() && !(content.isBlank() && content.contains('\n'))) count++
            text.clear()
        }
        for (child in tag.value.children) {
            when {
                child is XmlTag -> { flushText(); count++ }
                child is JSEmbeddedContent -> {
                    flushText()
                    val expression = PsiTreeUtil.getChildOfType(child, JSExpression::class.java) ?: continue
                    if (expression !is JSObjectLiteralExpression && expression !is JSLiteralExpression) return null
                    count++
                }
                // A nested element: a JSX literal wrapping the tag.
                child is JSExpression -> { flushText(); count++ }
                else -> text.append(child.text)
            }
        }
        flushText()
        return count
    }

    /** The text of the key written in [key] in the reference locale, or null when it is not a plain text. */
    private fun referenceValue(key: PsiElement): String? {
        val project = key.project
        val rawKey = XmlAttributeKeyExtractor().extract(key) ?: return null
        val fullKey = RawKeyParser(project).parse(rawKey, key) ?: return null
        if (fullKey.isDynamic) return null
        val sources = project.service<LocalizationSourceService>().findReadSources(fullKey, key)
        if (sources.isEmpty()) return null
        val referenceLocale = TranslationFileScope.referenceLocaleFor(key.containingFile, sources.first())
        val locale = LocaleMatching.pick(referenceLocale, sources.map { it.localeLabel() }) ?: return null
        val pluralSeparator = Settings.getInstance(project).config().pluralSeparator
        val resolved = sources
            .filter { LocaleSpellings.same(it.localeLabel(), locale) }
            .flatMap { resolve(fullKey, it, pluralSeparator) }
            .filter { it.unresolved.isEmpty() }
        val node = resolved.singleOrNull()?.element ?: return null
        if (!node.isLeaf()) return null
        return node.value().text?.unQuote()
    }

    private companion object {
        const val TRANS = "Trans"
        const val I18N_KEY = "i18nKey"
        const val COMPONENTS = "components"

        /** The tags react-i18next keeps as HTML when `components` does not name them (`transKeepBasicHtmlNodesFor`). */
        val BASIC_HTML = setOf("br", "strong", "i", "p")

        val VALUE_TAG = Regex("""<(/?)([A-Za-z0-9_-]+)\s*/?>""")
    }
}

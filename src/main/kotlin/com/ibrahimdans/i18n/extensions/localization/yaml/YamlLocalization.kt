package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.*
import com.ibrahimdans.i18n.plugin.ConfigurationProperty
import com.ibrahimdans.i18n.plugin.PrimitiveType
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.references.translation.TranslationToCodeReferenceProvider
import com.ibrahimdans.i18n.plugin.ide.settings.LocalizationSettingsPanel
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ancestors
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.intellij.icons.AllIcons
import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.patterns.ElementPattern
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.PostprocessReformattingAspect
import com.intellij.psi.util.PsiTreeUtil
import javax.swing.Icon
import org.jetbrains.yaml.YAMLElementGenerator
import org.jetbrains.yaml.YAMLFileType
import org.jetbrains.yaml.YAMLLanguage
import org.jetbrains.yaml.YAMLUtil
import org.jetbrains.yaml.psi.YAMLDocument
import org.jetbrains.yaml.psi.YAMLFile
import org.jetbrains.yaml.psi.YAMLKeyValue
import org.jetbrains.yaml.psi.YAMLMapping

class YamlLocalization : Localization<YAMLKeyValue> {
    override fun types(): List<LocalizationFileType> = listOf(LocalizationFileType(YAMLFileType.YML, listOf("yaml")))
    override fun contentGenerator(): ContentGenerator = YamlContentGenerator()
    override fun writes() = FormatWrites(values = true, deletion = true, renaming = true, emptyFile = "")
    override fun referenceAssistant(): TranslationReferenceAssistant<YAMLKeyValue> = YamlReferenceAssistant()
    override fun elementsTree(file: PsiElement): Tree<PsiElement>? = YamlElementTree.create(file)
    override fun matches(localizationFileType: LocalizationFileType, file: WorkspaceFile?, fileNames: List<String>): Boolean =
        fileNames.any {
            fileName -> localizationFileType.extensions().any { ext -> "$fileName.$ext"==file?.name}
        }
    override fun icon(): Icon = AllIcons.FileTypes.Yaml
    override fun config(): LocalizationConfig = LocalizationConfigImpl("yaml", listOf(indentProperty()))
}

/** Indentation of the keys generated in YAML files, which no code style reformats afterwards. */
private fun indentProperty(): ConfigurationProperty = ConfigurationProperty(
    PluginBundle.message("settings.localization.indent"),
    PrimitiveType.NUMBER,
    "2",
    false,
    LocalizationSettingsPanel.INDENT
)

private class YamlContentGenerator: ContentGenerator {

    /** Default indentation, for content generated with no project at hand (a new file's body). */
    private val defaultIndent = "  "

    override fun generateContent(compositeKey: List<Literal>, value: String): String =
        generateContent(compositeKey, value, defaultIndent)

    /**
     * The keys are spelled like the values ([spellKey]): plain when a plain scalar reads back as
     * the key, quoted otherwise. Written as typed, a segment holding `: ` or ` #` split into
     * another key or a comment, one starting with `'`, `"` or `- ` did not parse.
     */
    private fun generateContent(compositeKey: List<Literal>, value: String, tabChar: String): String =
        compositeKey.foldRightIndexed(YamlScalars.spell(value), { i, key, acc ->
            val caret = if (i == 0) "" else "\n"
            val tab = tabChar.repeat(i)
            val valuePart = if (acc.startsWith("\n")) acc else " $acc"
            "$caret$tab${spellKey(key.text)}:$valuePart"
        })

    /**
     * [key] spelled as YAML needs ([YamlScalars.spell]), double-quoted when it holds an apostrophe:
     * single-quoted, the apostrophe is doubled (`'it''s'`), and the IDE's key reader like the
     * plugin's [unQuote] strip the outer quotes without undoubling it, so the key was never found.
     */
    private fun spellKey(key: String): String =
        YamlScalars.spell(key, if ('\'' in key) YamlScalars.Style.DOUBLE else YamlScalars.Style.PLAIN)

    override fun getType(): FileType = YAMLFileType.YML
    override fun getLanguage(): Language = YAMLLanguage.INSTANCE
    override fun getDescription(): String = PluginBundle.getMessage("quickfix.create.yaml.translation.files")
    override fun isSuitable(element: PsiElement): Boolean = (element is YAMLMapping) || (element is YAMLDocument)
    /**
     * Adds `key: value` to [item], at the column of the keys already there.
     *
     * [value] is YAML source: a spelled scalar, or the nested keys [generateContent] writes. The
     * entry is built at its final column and inserted with the IDE's reformatting off: left to the
     * YAML code style, the insertion re-indented the mapping's existing lines to two spaces, a diff
     * on lines nobody touched.
     */
    override fun generateTranslationEntry(item: PsiElement, key: String, value: String): WriteResult = addEntry(item, key, value, null)

    /** See [generateTranslationEntry]; [position] places the key in a file not kept sorted, last without one. */
    private fun addEntry(item: PsiElement, key: String, value: String, position: ((List<String>) -> Int)?): WriteResult {
        val project = item.project
        val generator = YAMLElementGenerator.getInstance(project)
        if (item is YAMLDocument) {
            // Empty when it was read, it may have received a first key since: the next ones join it.
            PsiTreeUtil.getChildOfType(item, YAMLMapping::class.java)?.let { return addEntry(it, key, value, position) }
            item.add(entryAt(project, key, value, 0))
            return WriteResult.WRITTEN
        }
        val obj = (item as YAMLMapping)
        val props = obj.keyValues
        if (props.isEmpty()) {
            // An empty flow mapping, `{}`: no key to take the column of, left to the code style.
            obj.addAfter(generator.createYamlKeyValue(spellKey(key), value), obj.addAfter(generator.createEol(), item.node.firstChildNode.psi))
            return WriteResult.WRITTEN
        }
        val column = YAMLUtil.getIndentToThisElement(props.first())
        val keyValue = entryAt(project, key, value, column)
        // A key written without a value (`title:`) is missing to the reader, but adding it again would duplicate it.
        val empty = obj.getKeyValueByKey(key)
        if (empty != null && empty.value == null) {
            PostprocessReformattingAspect.getInstance(project).disablePostprocessFormattingInside { empty.replace(keyValue) }
            return WriteResult.WRITTEN
        }
        val config = Settings.getInstance(project).config()
        val before = when {
            config.extractSorted -> props.takeWhile { config.keyOrder.comparator.compare(it.name ?: "", key) < 0 }
            position != null -> props.take(position(props.map { it.name ?: "" }))
            else -> props
        }
        PostprocessReformattingAspect.getInstance(project).disablePostprocessFormattingInside {
            if (before.isEmpty()) {
                // The first key's indentation sits before the mapping: it now indents the new key.
                val inserted = obj.addBefore(keyValue, props.first())
                val eol = obj.addAfter(generator.createEol(), inserted)
                if (column > 0) obj.addAfter(generator.createIndent(column), eol)
            } else {
                var anchor = obj.addAfter(generator.createEol(), before.last())
                if (column > 0) anchor = obj.addAfter(generator.createIndent(column), anchor)
                obj.addAfter(keyValue, anchor)
            }
        }
        return WriteResult.WRITTEN
    }

    /** `key: value` as it reads at [column], the key spelled as YAML needs: the lines of a nested [value] shifted under the key. */
    private fun entryAt(project: Project, key: String, value: String, column: Int): YAMLKeyValue {
        val generator = YAMLElementGenerator.getInstance(project)
        val nested = generator.createDummyYamlWithText(value).documents.firstOrNull()?.topLevelValue is YAMLMapping
        val spelledKey = spellKey(key)
        val text = if (nested) {
            val indent = " ".repeat(column) + LocalizationSettingsPanel.indent(project, "yaml")
            "$spelledKey:" + value.lines().joinToString("") { "\n$indent$it" }
        } else {
            "$spelledKey: $value"
        }
        return PsiTreeUtil.findChildOfType(generator.createDummyYamlWithText(text), YAMLKeyValue::class.java)!!
    }

    override fun generate(element: PsiElement, fullKey: FullKey, unresolved: List<Literal>, translationValue: String?): WriteResult =
        addChain(element, fullKey, unresolved, translationValue, null)

    override fun generate(
        element: PsiElement, fullKey: FullKey, unresolved: List<Literal>, translationValue: String?, position: (List<String>) -> Int,
    ): WriteResult = addChain(element, fullKey, unresolved, translationValue, position)

    private fun addChain(
        element: PsiElement, fullKey: FullKey, unresolved: List<Literal>, translationValue: String?, position: ((List<String>) -> Int)?,
    ): WriteResult {
        val first = unresolved.firstOrNull() ?: return WriteResult.KEPT
        val indent = LocalizationSettingsPanel.indent(element.project, "yaml")
        return addEntry(element, first.text, generateContent(unresolved.drop(1), translationValue ?: fullKey.source, indent), position)
    }
}

class YamlReferenceAssistant : TranslationReferenceAssistant<YAMLKeyValue> {

    private val provider = TranslationToCodeReferenceProvider()

    override fun pattern(): ElementPattern<out YAMLKeyValue> = PlatformPatterns.psiElement(YAMLKeyValue::class.java)

    private fun parents(element: YAMLKeyValue): List<String>? {
        val result = mutableListOf<String>()
        for (psi in element.ancestors(true)) {
            when {
                psi is YAMLKeyValue -> result.add(psi.key?.text?.unQuote() ?: return null)
                // A Symfony catalogue, `messages.fr.yaml`, holds the domain its technology states.
                psi is YAMLFile -> result.add(TranslationFileScope.statedNamespaceOf(psi) ?: psi.name.substringBeforeLast("."))
            }
        }
        return result.reversed()
    }

    private fun textRange(element: YAMLKeyValue): TextRange {
        val text = element.key?.text ?: return TextRange.EMPTY_RANGE
        return TextRange(if (text.startsWith("\"")) 1 else 0, text.length - (if (text.endsWith("\"")) 1 else 0))
    }

    override fun references(element: YAMLKeyValue): List<PsiReference> {
        val path = parents(element) ?: return emptyList()
        return provider.getReferences(element, textRange(element), path)
    }
}
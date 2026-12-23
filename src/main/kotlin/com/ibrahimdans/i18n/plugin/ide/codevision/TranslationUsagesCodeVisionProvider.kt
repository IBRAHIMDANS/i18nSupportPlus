package com.ibrahimdans.i18n.plugin.ide.codevision

import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationKeyUsages
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind
import com.intellij.codeInsight.codeVision.CodeVisionEntry
import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.codeVision.ui.model.ClickableTextCodeVisionEntry
import com.intellij.codeInsight.hints.codeVision.DaemonBoundCodeVisionProvider
import com.intellij.find.actions.ShowUsagesAction
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonProperty
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.util.PsiTreeUtil

/**
 * "3 usages" above each key of a JSON translation file, as Java shows above a method: the Usage
 * column of the table counted them, but in the file nothing said that a key served three times or
 * never. A click opens the usages, as *Find Usages* on the key does.
 *
 * Counted the way *Unused translation key* decides ([TranslationKeyUsages.indirectCount]): the
 * call sites naming the key, with its namespace or under a hook declaring it, through a constant,
 * under a key prefix or an `ns` option, then — for a key nothing names — whether a key the code
 * builds at runtime (`t(`menu.${'$'}{id}`)`) may reach it, shown as "dynamic usage" rather than
 * "no usages", or whether the project's keep list declares it used, shown as "kept".
 *
 * Read from the index of the code's usages, asked once for the whole file: the count is exact and
 * shown on every key, whatever the size of the file. Nothing shows while the index is being built. JSON only — YAML is an optional dependency,
 * kept out of the code `plugin.xml` loads.
 */
class TranslationUsagesCodeVisionProvider : DaemonBoundCodeVisionProvider {

    override val id: String = ID
    override val name: String get() = PluginBundle.message("codevision.usages.name")
    override val defaultAnchor: CodeVisionAnchorKind = CodeVisionAnchorKind.Top
    override val relativeOrderings: List<CodeVisionRelativeOrdering> = emptyList()

    override fun computeForEditor(editor: Editor, file: PsiFile): List<Pair<TextRange, CodeVisionEntry>> {
        if (file !is JsonFile || TranslationFileScope.sourceOf(file) == null) return emptyList()
        if (!TranslationKeyUsages.readyForHighlighting(file.project)) return emptyList()
        val leaves = PsiTreeUtil.findChildrenOfType(file, JsonProperty::class.java).filter { it.value is JsonStringLiteral }
        val names = leaves.map { it.nameElement }
        val counts = TranslationKeyUsages.indirectCounts(names)
        val unnamed = names.filter { counts[it] == 0 && !TranslationKeyUsages.kept(it) }
        val reached = TranslationKeyUsages.reachedDynamically(unnamed)
        return leaves.map { property ->
            val named = property.nameElement
            val count = counts.getValue(named)
            val text = when {
                count > 0 -> PluginBundle.message("codevision.usages.count", count)
                named !in unnamed -> PluginBundle.message("codevision.usages.kept")
                named in reached -> PluginBundle.message("codevision.usages.dynamic")
                else -> PluginBundle.message("codevision.usages.none")
            }
            val pointer = SmartPointerManager.createPointer(property)
            property.textRange to ClickableTextCodeVisionEntry(text, id, { _, clicked ->
                pointer.element?.let { showUsages(it, clicked) }
            })
        }
    }

    /**
     * What `GotoDeclarationAction.startFindUsages` does, that class being Java in the oldest IDE supported and
     * Kotlin in the one compiled against: called from here, it would need a `Companion` older IDEs lack.
     */
    private fun showUsages(property: PsiElement, editor: Editor) {
        if (!TranslationKeyUsages.readyForHighlighting(property.project)) return
        ShowUsagesAction.startFindUsages(property, JBPopupFactory.getInstance().guessBestPopupLocation(editor), editor)
    }

    internal companion object {
        const val ID = "com.ibrahimdans.i18n.translationUsages"
    }
}

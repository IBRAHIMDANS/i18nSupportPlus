package com.ibrahimdans.i18n.plugin.ide.codevision

import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationKeyUsages
import com.ibrahimdans.i18n.plugin.ide.references.translation.TranslationToCodeReference
import com.ibrahimdans.i18n.plugin.ide.usages.usagePresentation
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind
import com.intellij.codeInsight.codeVision.CodeVisionEntry
import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.codeVision.ui.model.ClickableTextCodeVisionEntry
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.hints.codeVision.DaemonBoundCodeVisionProvider
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.find.actions.ShowUsagesAction
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonProperty
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.TextRange
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.util.PsiTreeUtil
import java.util.function.Supplier

/**
 * "3 usages" above each key of a JSON translation file, as Java shows above a method: the Usage
 * column of the table counted them, but in the file nothing said that a key served three times or
 * never. A click opens the usages.
 *
 * Counted the way *Unused translation key* decides ([TranslationKeyUsages.indirectCount]): the
 * call sites naming the key, with its namespace or under a hook declaring it, through a constant,
 * under a key prefix or an `ns` option, then — for a key nothing names — whether a key the code
 * builds at runtime (`t(`menu.${'$'}{id}`)`) may reach it, shown as "dynamic usage" rather than
 * "no usages", or whether the project's keep list declares it used, shown as "kept".
 *
 * Read from the index of the code's usages, asked once for the whole file: the count is exact and
 * shown on every key, up to [MAX_KEYS] of them. Nothing shows while the index is being built. JSON only —
 * YAML is an optional dependency, kept out of the code `plugin.xml` loads.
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
        if (leaves.size > MAX_KEYS) return emptyList()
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
                pointer.element?.let { showUsages(it, count, text, clicked) }
            })
        }
    }

    /**
     * Opens the place using [property]'s key, or lists them: those the count is made of. The platform's
     * *Show Usages* listed the same-named properties of the other JSON files instead, and no call — it is
     * left the keys only its own search finds ([TranslationKeyUsages.indirectCounts]). A key without a
     * [count] has nothing to list: its [label] says why.
     */
    private fun showUsages(property: JsonProperty, count: Int, label: String, editor: Editor) {
        if (count == 0) return HintManager.getInstance().showInformationHint(editor, label)
        val shown = PsiTargetNavigator(Supplier { usagesOf(property) })
            .presentationProvider { presentationOf(it) }
            .navigate(editor, PluginBundle.message("codevision.usages.popup", property.name))
        if (!shown) ShowUsagesAction.startFindUsages(property, JBPopupFactory.getInstance().guessBestPopupLocation(editor), editor)
    }

    /** The places of the code, and of the translation values linking to it, that use [property]'s key. */
    internal fun usagesOf(property: JsonProperty): Collection<PsiElement> =
        property.nameElement.references.filterIsInstance<TranslationToCodeReference>().flatMap { it.findRefs() }

    internal fun presentationOf(usage: PsiElement): TargetPresentation = usagePresentation(usage)

    internal companion object {
        const val ID = "com.ibrahimdans.i18n.translationUsages"

        /**
         * Above this many keys, a file shows no count: the platform adds the lenses one by one on the event thread
         * when the file opens, going through those already there each time. In WebStorm 2026.3, 2,000 keys froze it
         * for 3 s and 5,000 for 16 s. The table of the tool window still counts them.
         */
        const val MAX_KEYS = 1_000
    }
}

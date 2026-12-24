package com.ibrahimdans.i18n.extensions.localization.plain.`object`

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.format.PoEntry
import com.ibrahimdans.i18n.plugin.format.PoTranslationTree
import com.ibrahimdans.i18n.plugin.utils.TextSpan
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager

/**
 * The values of a PO catalogue read and written as text, by the entry holding the element: what the
 * PSI does not say (an escape, a continuation line, a `fuzzy` flag) is in the text. Names no class
 * of the GetText plugin, which is optional.
 */
object PoTranslationPsi {

    val EXTENSIONS = setOf("po", "pot")

    fun isPo(element: PsiElement): Boolean =
        element.containingFile?.originalFile?.virtualFile?.extension?.lowercase() in EXTENSIONS

    /** The translation of [element]'s entry; null outside one, or for a plural entry. */
    fun readValue(element: PsiElement): String? = entryOf(element)?.takeUnless { it.plural }?.value

    /** Whether [element]'s entry holds a fuzzy draft: a translation gettext does not use until reviewed. */
    fun isFuzzyDraft(element: PsiElement): Boolean = entryOf(element)?.let { it.fuzzy && it.value.isNotBlank() } == true

    /** Writes [newValue] as the translation of [element]'s entry, no longer fuzzy ([PoEntry.rewrite]); a plural entry is left. */
    fun replaceValue(element: PsiElement, newValue: String): WriteResult = when {
        entryOf(element)?.plural == true -> WriteResult.PLURAL
        edit(element) { entry, text -> entry.rewrite(text, newValue) } -> WriteResult.WRITTEN
        else -> WriteResult.UNSUPPORTED
    }

    /** Takes the draft of [element]'s entry as it is ([PoEntry.accept]); false when there was none to take. */
    fun acceptDraft(element: PsiElement): Boolean = edit(element) { entry, text -> entry.accept(text) }

    /** Applies what [replacements] asks of [element]'s entry; false when that is nothing. */
    private fun edit(element: PsiElement, replacements: (PoEntry, String) -> List<Pair<TextSpan, String>>): Boolean {
        val file = element.containingFile ?: return false
        val entry = entryOf(element) ?: return false
        val manager = PsiDocumentManager.getInstance(element.project)
        val document = manager.getDocument(file) ?: return false
        manager.doPostponedOperationsAndUnblockDocument(document)
        val edits = replacements(entry, document.text)
        for ((span, replacement) in edits) {
            document.replaceString(span.start, span.end, replacement)
        }
        manager.commitDocument(document)
        return edits.isNotEmpty()
    }

    private fun entryOf(element: PsiElement): PoEntry? {
        val file = element.containingFile ?: return null
        // Parsed once per version of the file: the loader asks for every value of a catalogue.
        val entries = CachedValuesManager.getCachedValue(file) {
            CachedValueProvider.Result.create(PoTranslationTree.editableEntries(file.text), file)
        }
        val offset = element.textOffset
        val found = entries.binarySearch { entry ->
            when {
                entry.span.end < offset -> -1
                entry.span.start > offset -> 1
                else -> 0
            }
        }
        return entries.getOrNull(found)
    }
}

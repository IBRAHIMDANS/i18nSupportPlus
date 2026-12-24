package com.ibrahimdans.i18n.extensions.localization.plain.`object`

import com.ibrahimdans.i18n.plugin.format.PoEntry
import com.ibrahimdans.i18n.plugin.format.PoTranslationTree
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

    /** Writes [newValue] as the translation of [element]'s entry, no longer fuzzy ([PoEntry.rewrite]). */
    fun replaceValue(element: PsiElement, newValue: String) {
        val file = element.containingFile ?: return
        val entry = entryOf(element) ?: return
        val manager = PsiDocumentManager.getInstance(element.project)
        val document = manager.getDocument(file) ?: return
        manager.doPostponedOperationsAndUnblockDocument(document)
        for ((span, replacement) in entry.rewrite(document.text, newValue)) {
            document.replaceString(span.start, span.end, replacement)
        }
        manager.commitDocument(document)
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

package com.ibrahimdans.i18n.plugin.ide

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.actions.EditTranslationAtCaretAction
import com.ibrahimdans.i18n.plugin.ide.inspection.MissingTranslationKeyInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.IconLoader
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil

/**
 * Marks, in a JSON or YAML translation file, the keys another locale lacks or leaves empty (#1174): the
 * tooltip names the locales, a click opens *Edit Translation* on the key.
 *
 * [MissingTranslationKeyInspection] says it in the file that lacks the key; whoever writes the reference
 * locale's file saw nothing there. Its rules apply here too: plural forms compared as a group, locales not
 * checked left out, a regional locale completed by its language's.
 *
 * A complete key has no icon: one on every line would hide the gaps. Slow markers: the other files are read
 * once per change, not once per key. Measured up to 10,000 keys in 10 locales: the event thread is not held.
 */
class TranslationGapGutterProvider : LineMarkerProvider {

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    override fun collectSlowLineMarkers(elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>) {
        val file = elements.firstOrNull()?.containingFile ?: return
        if (DumbService.isDumb(file.project) || !Settings.getInstance(file.project).config().gutterIconsEnabled) return
        val gaps = gapsOf(file).ifEmpty { return }
        for (element in elements) {
            ProgressManager.checkCanceled()
            if (element.firstChild != null) continue
            val entry = TranslationPsi.propertyOf(element)?.let(TranslationPsi::entryOf) ?: continue
            // One marker per key, on the first leaf of its name, as the platform asks of a line marker.
            if (entry.literal == null || PsiTreeUtil.getDeepestFirst(entry.keyElement) !== element) continue
            gaps[TranslationFileKeys.pathOf(element)]?.let { result.add(markerOf(element, it)) }
        }
    }

    private fun markerOf(leaf: PsiElement, locales: List<String>): LineMarkerInfo<PsiElement> {
        val tooltip = PluginBundle.message("gutter.translation.gap", locales.joinToString())
        return LineMarkerInfo(
            leaf, leaf.textRange, ICON, { tooltip },
            { _, clicked -> EditTranslationAtCaretAction.edit(clicked.project, clicked) },
            GutterIconRenderer.Alignment.LEFT, { tooltip },
        )
    }

    /** What a file holds: the paths of its [filled] and [empty] texts, and of what is neither a text nor `null`. */
    private class Held(val filled: Set<List<String>>, val empty: Set<List<String>>, val others: Set<List<String>>)

    internal companion object {

        private val ICON = IconLoader.getIcon("/icons/gutter_partial.svg", TranslationGapGutterProvider::class.java)

        /** The keys of [file] another locale lacks or leaves empty, by path, with these locales. Needs a read action. */
        fun gapsOf(file: PsiFile): Map<List<String>, List<String>> {
            val source = TranslationFileScope.sourceOf(file) ?: return emptyMap()
            val config = Settings.getInstance(file.project).config()
            val own = heldBy(file)
            val keys = own.filled + own.empty
            val counterparts = TranslationFileScope.counterpartsOf(file, source)
            val gaps = linkedMapOf<List<String>, MutableList<String>>()
            // A locale spelled two ways (`zh_CN`, `zh-CN`) is one: its files complete each other.
            for ((locale, sources) in counterparts.groupBy { LocaleSpellings.normalize(it.localeLabel()) }.toSortedMap()) {
                ProgressManager.checkCanceled()
                val label = sources.first().localeLabel()
                if (LocaleSpellings.same(locale, source.localeLabel()) || config.ignoresLocale(label)) continue
                val held = sources.mapNotNull(::fileOf).map(::heldBy)
                val inherited = config.parentLocale(label)
                    ?.let { parent -> (counterparts + source).filter { it.localeLabel() == parent } }
                    .orEmpty().mapNotNull(::fileOf).map(::heldBy)
                val filled = held.flatMapTo(HashSet()) { it.filled }
                val present = filled + held.flatMap { it.others } + inherited.flatMap { it.filled }
                val empty = held.flatMapTo(HashSet()) { it.empty } - filled
                val missing = MissingTranslationKeyInspection.missingPaths(keys, present).toSet()
                keys.filter { it in empty || isMissing(it, missing, present) }
                    .forEach { gaps.getOrPut(it) { mutableListOf() } += label }
            }
            return gaps
        }

        /** Whether [key], or the plural group it is a form of, is among the paths [missing] from a file holding [present]. */
        private fun isMissing(key: List<String>, missing: Set<List<String>>, present: Set<List<String>>): Boolean {
            val parent = key.dropLast(1)
            val group = PluralKey.groupBase(key.last())
            if (key !in missing && (group == null || parent + PluralKey.defaultForm(group) !in missing)) return false
            // The bare key stands for any form; `steps.few` is no gap in a language whose `steps.other` is there.
            if (group != null && parent + group in present) return false
            return PluralKey.nestedOtherForm(key.last(), "")?.let { parent + it in present } != true
        }

        private fun fileOf(source: LocalizationSource): PsiFile? = source.tree?.value()?.containingFile

        private fun heldBy(file: PsiFile): Held = CachedValuesManager.getCachedValue(file) {
            val (filled, empty) = TranslationFileKeys.translationLeaves(file).entries.partition { it.value.isNotEmpty() }
            val others = TranslationPsi.allEntries(file)
                .filter { entry -> entry.literal == null && TranslationPsi.valueOf(entry.property)?.let { !TranslationPsi.isNull(it) } == true }
                .mapTo(HashSet()) { TranslationFileKeys.pathOf(it.property) }
            CachedValueProvider.Result.create(Held(filled.mapTo(LinkedHashSet()) { it.key }, empty.mapTo(LinkedHashSet()) { it.key }, others), file)
        }
    }
}

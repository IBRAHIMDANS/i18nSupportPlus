package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.plugin.KeyUsage
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.search.searches.ReferencesSearch

/**
 * The calls using a key, rewritten to use another key of the same namespace. All or nothing: a call
 * that cannot be rewritten — a key built at runtime, an i18next context, a value linking to the key —
 * is [Rewritten.blocked], and the caller refuses rather than leave it reading a key that is gone.
 */
internal object KeyCallSites {

    /** The [edits] making every call of a key name the other one, and where the calls are that none can rewrite, as `File.js:12`. */
    class Rewritten(val edits: List<KeyEdits.Edit>, val blocked: List<String>)

    /**
     * The calls of [from] in [module]'s code, naming [to] instead; both are spelled as the table spells
     * them. Asks the index of the code's usages: from a background thread, outside any read action.
     */
    fun rewrite(project: Project, module: ModuleConfig?, from: String, to: String): Rewritten {
        val index = CodeUsageIndexService.getInstance(project)
        val usages = index.usages(listOf(from), module).getValue(from).all.distinct()
        return ReadAction.compute<Rewritten, RuntimeException> {
            val config = Settings.getInstance(project).config()
            val edits = mutableListOf<KeyEdits.Edit>()
            val blocked = mutableListOf<String>()
            for (usage in usages) {
                val element = index.elementsOf(listOf(usage)).firstOrNull()
                val edit = element?.let { editOf(it, usage, KeySpelling.segmentsOf(from, config), KeySpelling.segmentsOf(to, config), config) }
                if (edit != null) edits += edit else blocked += locationOf(element, usage)
            }
            Rewritten(edits, blocked)
        }
    }

    private fun editOf(element: PsiElement, usage: KeyUsage, from: List<String>, to: List<String>, config: Config): KeyEdits.Edit? {
        val document = hostDocumentOf(element) ?: return null
        val range = TextRange(usage.span.start, usage.span.end)
        // An injected fragment whose host escapes its text is not written the same there: left alone.
        if (range.endOffset > document.textLength || document.getText(range) != element.text) return null
        val text = memberText(element, from, to, config) ?: literalText(element, from, to, config) ?: return null
        return KeyEdits.Edit(document, range, text)
    }

    /** Paraglide's `m.button_save`, naming its key as a member. */
    private fun memberText(element: PsiElement, from: List<String>, to: List<String>, config: Config): String? {
        val sites = Extensions.LANG.extensionList.mapNotNull { it.renameSites() }
        val member = sites.firstNotNullOfOrNull { it.messageMemberAt(element) } ?: return null
        val key = sites.firstNotNullOfOrNull { it.messageKeyOf(member) } ?: return null
        if (key != from.joinToString(config.keySeparator)) return null
        val rewrite = sites.firstNotNullOfOrNull { it.messageMemberRewrite(member, to.joinToString(config.keySeparator)) } ?: return null
        return rewrite.text.takeIf { rewrite.element.textRange == element.textRange }
    }

    /**
     * The literal's text once its key is [to], quotes and written namespace kept; what its hook's key prefix
     * holds stays out of it. Null when the literal does not write exactly [from], or [to] is not under that prefix.
     */
    private fun literalText(element: PsiElement, from: List<String>, to: List<String>, config: Config): String? {
        val rawKey = Extensions.LANG.extensionList.firstNotNullOfOrNull { it.extractRawKey(element) } ?: return null
        val fullKey = RawKeyParser(element.project).parse(rawKey, element) ?: return null
        val text = element.text
        val quote = text.firstOrNull()?.takeIf { it in QUOTES && text.length > 1 && text.last() == it }?.toString().orEmpty()
        val key = text.removeSurrounding(quote)
        val prefix = fullKey.keyPrefix.map { it.text }
        fun written(path: List<String>): String? =
            if (path.size > prefix.size && path.take(prefix.size) == prefix) path.drop(prefix.size).joinToString(config.keySeparator) else null
        if (fullKey.context != null) return null
        // Laravel joins the file's name with the key separator: `messages.title`.
        val namespaces = fullKey.ns?.text?.let { ns -> listOf(config.nsSeparator, config.keySeparator).filter { it.isNotEmpty() }.map { ns + it } }.orEmpty()
        val path = written(from) ?: return null
        val namespace = (listOf("") + namespaces).firstOrNull { key == it + path } ?: return null
        val renamed = written(to) ?: return null
        if (KeyLevelRename.unwritableChar(renamed, listOf(text)) != null) return null
        return quote + namespace + renamed + quote
    }

    private fun hostDocumentOf(element: PsiElement): Document? {
        val file = InjectedLanguageManager.getInstance(element.project).getTopLevelFile(element) ?: return null
        return PsiDocumentManager.getInstance(element.project).getDocument(file)
    }

    /**
     * Where the code reads one of [properties], keys of `.properties` files, by a call the plugin neither counts
     * nor rewrites — `getString("key")`, Thymeleaf's `#{key}` —, as `File.java:12`: the platform refers them to
     * the key. None for the other formats. In a read action, from a background thread.
     */
    fun platformCallsOf(properties: Collection<PsiElement>): List<String> =
        properties.filter(TranslationPsi::isProperties)
            .flatMap { ReferencesSearch.search(it).findAll() }.map { it.element }.distinct()
            .filter { call -> Extensions.LANG.extensionList.none { it.extractRawKey(call) != null } }
            .map { call ->
                val name = call.containingFile.name
                hostDocumentOf(call)?.takeIf { call.textRange.startOffset <= it.textLength }
                    ?.let { "$name:${it.getLineNumber(call.textRange.startOffset) + 1}" } ?: name
            }.distinct().sorted()

    /** Where [usage] is, as `File.js:12`. Needs a read action. */
    fun locationOf(element: PsiElement?, usage: KeyUsage): String {
        val name = usage.path.substringAfterLast('/')
        val document = element?.let(::hostDocumentOf)?.takeIf { usage.span.start <= it.textLength } ?: return name
        return "$name:${document.getLineNumber(usage.span.start) + 1}"
    }

    private val QUOTES = setOf('"', '\'', '`')
}

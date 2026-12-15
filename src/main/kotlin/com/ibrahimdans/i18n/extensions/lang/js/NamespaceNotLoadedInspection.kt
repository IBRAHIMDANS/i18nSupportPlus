package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.extensions.technology.i18next.I18nextInitOptions
import com.ibrahimdans.i18n.extensions.technology.i18next.I18nextInitReader
import com.ibrahimdans.i18n.extensions.technology.i18next.I18nextJsReader
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTag

/**
 * Flags `t('admin:title')` in a component whose `useTranslation(...)` does not name `admin`, when the
 * project loads namespaces on demand: the namespace is then never fetched, and the raw key shows.
 *
 * On-demand loading is read from the i18next initialisation ([I18nextInitReader]): it imports
 * `i18next-http-backend`, `i18next-fs-backend` or `i18next-resources-to-backend`, and states no
 * `resources` (bundled translations load everything). The namespace counts as loaded when the init's
 * `ns`, `defaultNS` or `fallbackNS` lists it.
 *
 * Silence wins over a guess. Nothing is reported without such an initialisation, when the hook's
 * argument or the init's `ns` is not made of string literals, when the call passes its own `ns`
 * option, when the hook has a `keyPrefix`, or when the namespace separator is not a literal.
 *
 * A namespace the project loads elsewhere is not reported: `i18n.loadNamespaces('admin')`,
 * `withTranslation('admin')(Component)` or `<Translation ns="admin">`. One of them with a computed
 * argument may load any namespace, so the inspection then says nothing at all.
 */
class NamespaceNotLoadedInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nNamespaceNotLoaded"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element is JSCallExpression) check(element, holder)
            }
        }
    }

    private fun check(call: JSCallExpression, holder: ProblemsHolder) {
        if ((call.methodExpression as? JSReferenceExpression)?.text != "t") return
        val key = call.arguments.firstOrNull() as? JSLiteralExpression ?: return
        if (!key.isQuotedLiteral) return
        if ((call.arguments.drop(1).lastOrNull() as? JSObjectLiteralExpression)?.findProperty("ns") != null) return
        val hook = TranslationHookInScope.find(call)?.call?.takeIf { it.methodExpression?.text == USE_TRANSLATION } ?: return
        val loadedByHook = hookNamespaces(hook) ?: return
        val init = onDemandInit(call.project) ?: return
        val separator = separatorOf(init) ?: return
        val text = key.stringValue ?: return
        if (separator !in text) return
        val namespace = text.substringBefore(separator).ifEmpty { return }
        val options = I18nextInitReader.readOptions(init)
        // A property written but not read (`ns: NAMESPACES`) may well list the namespace.
        if (INIT_LISTS.any { (name, read) -> init.findProperty(name) != null && read(options).isEmpty() }) return
        val loadedElsewhere = ProjectLoads.of(call.project) ?: return
        if (namespace in loadedElsewhere) return
        if (namespace in loadedByHook || namespace in options.ns + options.defaultNs + options.fallbackNs) return
        // A hook without argument loads the default namespace alone: no argument to extend.
        val fix = if (hook.arguments.isNotEmpty()) AddNamespaceToHookFix(namespace) else null
        holder.registerProblem(
            key,
            PluginBundle.message("inspection.namespace.not.loaded.message", namespace),
            *listOfNotNull(fix).toTypedArray()
        )
    }

    /** The literal namespaces of the hook's first argument: none for no argument, null when unreadable. */
    private fun hookNamespaces(hook: JSCallExpression): List<String>? = when (val argument = hook.arguments.firstOrNull()) {
        null -> emptyList()
        is JSLiteralExpression -> listOfNotNull(argument.takeIf { it.isQuotedLiteral }?.stringValue)
        is JSArrayLiteralExpression -> argument.expressions
            .map { (it as? JSLiteralExpression)?.takeIf { literal -> literal.isQuotedLiteral }?.stringValue }
            .takeIf { null !in it }?.filterNotNull()
        else -> null
    }

    /** The init's options object when it loads on demand, else null. */
    private fun onDemandInit(project: Project): JSObjectLiteralExpression? {
        val manager = PsiManager.getInstance(project)
        val (file, options) = I18nextJsReader().discoveredFiles(project)
            .firstNotNullOfOrNull { vf -> manager.findFile(vf)?.let { f -> I18nextInitReader.optionsObject(f)?.let { f to it } } } ?: return null
        if (options.findProperty("resources") != null || !importsBackend(file)) return null
        return options
    }

    private fun importsBackend(file: PsiFile): Boolean = BACKENDS.any { file.text.contains("'$it'") || file.text.contains("\"$it\"") }

    /** `:` unless the init writes `nsSeparator`, which must then be a literal string. */
    private fun separatorOf(init: JSObjectLiteralExpression): String? {
        val property = init.findProperty("nsSeparator") ?: return ":"
        return ((property.value as? JSLiteralExpression)?.takeIf { it.isQuotedLiteral })?.stringValue?.takeIf { it.isNotEmpty() }
    }

    /** The namespaces `loadNamespaces`, `withTranslation` and `<Translation ns>` name in the project. */
    private object ProjectLoads {
        private val LOADERS = listOf("loadNamespaces", "withTranslation", "Translation")
        private val QUOTED = Regex("""(['"`])([^'"`]*)\1""")

        /** The literal namespaces, or null when one of those loads has an argument that is not a literal. */
        fun of(project: Project): Set<String>? = CachedValuesManager.getManager(project).getCachedValue(project) {
            CachedValueProvider.Result.create(collect(project), PsiModificationTracker.getInstance(project))
        }.takeIf { it.known }?.names

        private class Loads(val names: Set<String>, val known: Boolean)

        private fun collect(project: Project): Loads {
            val names = mutableSetOf<String>()
            var known = true
            val helper = PsiSearchHelper.getInstance(project)
            for (word in LOADERS) {
                helper.processElementsWithWord({ leaf, _ ->
                    val argument = argumentOf(leaf, word)
                    if (argument != null) {
                        val text = argument.trim()
                        val literal = text.startsWith("'") || text.startsWith("\"") || text.startsWith("`") || text.startsWith("[")
                        val found = QUOTED.findAll(text).map { it.groupValues[2] }.toList()
                        // `['a', b]` or `ns` alone: something besides literals may be named.
                        if (!literal || text.removePrefix("[").removeSuffix("]").split(',').any { part -> QUOTED.matchEntire(part.trim()) == null && part.isNotBlank() }) known = false
                        names += found
                    }
                    true
                }, GlobalSearchScope.projectScope(project), word, UsageSearchContext.IN_CODE, true)
            }
            return Loads(names, known)
        }

        /** The text of the namespaces [leaf] names for [word], or null when [leaf] is not such a call or tag. */
        private fun argumentOf(leaf: PsiElement, word: String): String? {
            if (word == "Translation") {
                val tag = PsiTreeUtil.getParentOfType(leaf, XmlTag::class.java, false)?.takeIf { it.name == word } ?: return null
                val ns = tag.getAttribute("ns") ?: return null
                return ns.value?.let { "'$it'" } ?: ns.text.substringAfter('=', "").trim().removePrefix("{").removeSuffix("}")
            }
            val reference = leaf.parent as? JSReferenceExpression ?: return null
            if (reference.referenceName != word) return null
            val call = reference.parent as? JSCallExpression ?: return null
            if (call.methodExpression != reference) return null
            return call.arguments.firstOrNull()?.text
        }
    }

    private companion object {
        const val USE_TRANSLATION = "useTranslation"
        val INIT_LISTS = listOf<Pair<String, (I18nextInitOptions) -> List<String>>>(
            "ns" to { it.ns }, "defaultNS" to { it.defaultNs }, "fallbackNS" to { it.fallbackNs },
        )
        val BACKENDS = listOf("i18next-http-backend", "i18next-fs-backend", "i18next-resources-to-backend")
    }
}

/** Adds [namespace] to the `useTranslation(...)` of the function holding the key: a string becomes an array. */
class AddNamespaceToHookFix(private val namespace: String) : LocalQuickFix {

    override fun getFamilyName(): String = PluginBundle.message("quickfix.namespace.not.loaded.family")

    override fun getName(): String = PluginBundle.message("quickfix.namespace.not.loaded.add", namespace)

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val element = descriptor.psiElement ?: return
        val argument = TranslationHookInScope.find(element)?.call?.arguments?.firstOrNull() ?: return
        val document = PsiDocumentManager.getInstance(project).getDocument(element.containingFile) ?: return
        val quote = argument.text.firstOrNull { it == '\'' || it == '"' || it == '`' } ?: '\''
        val entry = "$quote$namespace$quote"
        when (argument) {
            is JSLiteralExpression -> document.replaceString(argument.textRange.startOffset, argument.textRange.endOffset, "[${argument.text}, $entry]")
            is JSArrayLiteralExpression -> {
                val last = argument.expressions.lastOrNull()
                if (last != null) document.insertString(last.textRange.endOffset, ", $entry")
                else document.replaceString(argument.textRange.startOffset, argument.textRange.endOffset, "[$entry]")
            }
            else -> return
        }
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }
}

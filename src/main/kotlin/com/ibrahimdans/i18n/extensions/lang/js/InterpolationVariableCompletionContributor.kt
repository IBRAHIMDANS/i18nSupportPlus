package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.openapi.project.DumbService
import com.intellij.psi.util.PsiTreeUtil

/**
 * Completes, in the options object of `t('greeting', { | })`, the variables the key's value uses
 * (`{{name}}` → `name: `), those already passed left out. Also under i18next's `replace: { | }`.
 * The variables are read as [InterpolationArgumentsInspection] reads them, in every locale.
 */
class InterpolationVariableCompletionContributor : CompletionContributor() {

    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType != CompletionType.BASIC || DumbService.isDumb(parameters.position.project)) return
        val property = PsiTreeUtil.getParentOfType(parameters.position, JSProperty::class.java) ?: return
        // A property name, not its value: nothing before the caret in the property is a `:`.
        if (':' in property.text.substring(0, parameters.position.textRange.startOffset - property.textRange.startOffset)) return
        val objectLiteral = property.parent as? JSObjectLiteralExpression ?: return
        val options = (objectLiteral.parent as? JSProperty)
            ?.takeIf { it.name == "replace" }?.parent as? JSObjectLiteralExpression ?: objectLiteral
        val call = (options.parent as? JSArgumentList)?.parent as? JSCallExpression ?: return
        val variables = InterpolationArgumentsInspection().variablesFor(call) ?: return
        val passed = objectLiteral.properties.filter { it !== property }.mapNotNull { it.name }.toSet()
        (variables - passed).sorted().forEach { name ->
            result.addElement(
                LookupElementBuilder.create(name)
                    .withIcon(AllIcons.Nodes.Variable)
                    .withTypeText(PluginBundle.message("completion.interpolation.variable"))
                    .withInsertHandler { context, _ ->
                        context.document.insertString(context.tailOffset, ": ")
                        context.editor.caretModel.moveToOffset(context.tailOffset)
                    }
            )
        }
    }
}

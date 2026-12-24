package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.plugin.ide.actions.GeneratePseudoLocaleAction
import com.ibrahimdans.i18n.plugin.ide.actions.Verbatim
import com.intellij.psi.PsiElement
import org.jetbrains.yaml.psi.YAMLMapping
import org.jetbrains.yaml.psi.YAMLScalar
import org.jetbrains.yaml.psi.YAMLSequence

/**
 * The YAML half of the tree [GeneratePseudoLocaleAction] writes, apart so that its classes are loaded for a YAML
 * file only: the YAML plugin is optional.
 */
internal object PseudoYaml {

    /** [element], a YAML value or null for an empty one, as a node; null for an alias, whose anchor is not written. */
    fun node(element: PsiElement?, localize: (String) -> String): Any? = when (element) {
        null -> Verbatim("null")
        is YAMLMapping -> GeneratePseudoLocaleAction.objectOf(
            element.keyValues.mapNotNull { keyValue -> node(keyValue.value, localize)?.let { keyValue.keyText to it } }
        )
        is YAMLSequence -> element.items.mapNotNull { node(it.value, localize) }
        // Only a plain scalar is written as a number or a boolean: quotes and block markers never match.
        is YAMLScalar -> if (YamlScalars.isImplicitlyTyped(element.text)) Verbatim(element.text) else localize(element.textValue)
        else -> null
    }
}

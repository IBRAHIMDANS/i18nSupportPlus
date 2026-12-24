package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.plugin.ide.actions.GeneratePseudoLocaleAction
import com.ibrahimdans.i18n.plugin.ide.actions.Verbatim
import com.intellij.psi.PsiElement
import org.jetbrains.yaml.psi.YAMLAlias
import org.jetbrains.yaml.psi.YAMLMapping
import org.jetbrains.yaml.psi.YAMLScalar
import org.jetbrains.yaml.psi.YAMLSequence

/**
 * The YAML half of the tree [GeneratePseudoLocaleAction] writes, apart so that its classes are loaded for a YAML
 * file only: the YAML plugin is optional.
 */
internal object PseudoYaml {

    /**
     * [element], a YAML value or null for an empty one, as a node; null for an alias to nothing. What a mapping
     * inherits and what an alias stands for are written out: the generated file holds no anchor.
     */
    fun node(element: PsiElement?, localize: (String) -> String): Any? = when (element) {
        null -> Verbatim("null")
        is YAMLAlias -> YamlInheritance.resolve(element)?.let { node(it, localize) }
        is YAMLMapping -> GeneratePseudoLocaleAction.objectOf(
            YamlInheritance.entriesOf(element).map { it.keyValue }
                .mapNotNull { keyValue -> node(keyValue.value, localize)?.let { keyValue.keyText to it } }
        )
        is YAMLSequence -> element.items.mapNotNull { node(it.value, localize) }
        // Only a plain scalar is written as a number or a boolean: quotes and block markers never match.
        is YAMLScalar -> YamlTranslationPsi.spellingOf(element).let { spelling ->
            if (YamlScalars.isImplicitlyTyped(spelling)) Verbatim(spelling) else localize(YamlTranslationPsi.textOf(element))
        }
        else -> null
    }
}

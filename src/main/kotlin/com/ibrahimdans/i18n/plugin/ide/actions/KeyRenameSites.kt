package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.psi.PsiElement

/**
 * Where a language writes a key, or part of one, outside the literal a translation call resolves —
 * react-i18next's `keyPrefix`, Paraglide's `m.key` member — and how it is rewritten when a level of
 * the key is renamed. Given by [com.ibrahimdans.i18n.Lang.renameSites]: [KeyLevelRename] asks every
 * language and keeps no PSI of its own.
 */
interface KeyRenameSites {

    /** [element]'s whole text replaced by [text]. */
    data class Rewrite(val element: PsiElement, val text: String)

    /** A key prefix going through a renamed level: its [rewrite], and the [namespace] its hook names, null for the default ones. */
    data class KeyPrefix(val rewrite: Rewrite, val namespace: String?)

    /**
     * The key prefix [element] writes — a hook's `keyPrefix` — when it goes through [path], whose last
     * segment becomes [newName]. Null when [element] writes no such prefix. Whether the level it reads
     * is the renamed one is the caller's to tell, from the hook's namespace.
     */
    fun keyPrefixAt(element: PsiElement, path: List<String>, newName: String, config: Config): KeyPrefix?

    /** The member at or just above [element] naming a message directly, in a module allowing it; null otherwise. */
    fun messageMemberAt(element: PsiElement): PsiElement?

    /** The key [member] names, as written: `m.button.save`'s is `button.save`. Null when it holds none. */
    fun messageKeyOf(member: PsiElement): String?

    /** The rewrite of [member] for its key renamed to [renamedKey]: the form the language spells it in. */
    fun messageMemberRewrite(member: PsiElement, renamedKey: String): Rewrite?
}

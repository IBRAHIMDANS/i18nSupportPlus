@file:Suppress("FunctionName")

package com.ibrahimdans.i18n.plugin.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The plugin's tools on the IDE's MCP server, for an agent — Codex or Claude in AI Assistant (with
 * *Pass IntelliJ MCP server* checked), Codex CLI, Claude Code — to translate through the plugin
 * rather than by rewriting files. [TranslationAgentTools], [KeyMaintenanceTools], [KeyMove] and [KeyDescription] do the work; this
 * class only adapts the protocol. With `McpCalls.kt`, it is all that names the MCP server's classes.
 *
 * Built against 2025.3, whose API 2025.2.6 already has: in the first 2025.2 builds the server keeps the
 * calling project elsewhere and its error has another constructor, so a tool there answers that the IDE
 * needs an update instead of failing.
 */
class I18nMcpToolset : McpToolset {

    @McpTool(name = "i18n_list_modules")
    @McpDescription(
        description = "Lists the project's translation modules: name, reference locale (translated from), locales, " +
            "and whether translation reviews are on. Call it first to know the module and locale names. 'notChecked' " +
            "lists the locales the project leaves out of its missing-key checks (in progress or abandoned): do not " +
            "fill them unless asked to."
    )
    suspend fun i18n_list_modules(): String = call { tools, _ -> readAction { tools.modules() } }

    @McpTool(name = "i18n_missing_translations")
    @McpDescription(
        description = "Use this instead of reading the translation files to find what a locale lacks. " +
            "Lists the keys a locale lacks, with the reference text to translate, sorted by key. Plural forms " +
            "the locale needs are listed one by one; 'pluralFromOther' means the source has no form of that category " +
            "and gives its 'other'. 'draft' is a fuzzy draft the file already holds: not a translation yet, check it " +
            "against the source and write it back as it is or corrected. An ICU message ({count, plural, …}, select, selectordinal) is listed whole: write it " +
            "with the branches the locale needs. Items with 'skipped' (an ICU form the plugin does not handle) cannot " +
            "be written by i18n_write_translations. 'glossary' (term → translation, a term mapped to itself stays as " +
            "it is) and 'examples' (reference text → translation already in the locale) give the terminology in " +
            "place: translate with the same words."
    )
    suspend fun i18n_missing_translations(
        @McpDescription(description = "Locale to fill, as listed by i18n_list_modules, e.g. 'de'") locale: String,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
        @McpDescription(description = "At most this many keys; 'total' tells how many are missing in all") limit: Int = 100,
    ): String = call { tools, _ -> readAction { tools.missing(module, locale, limit) } }

    @McpTool(name = "i18n_stale_translations")
    @McpDescription(
        description = "Lists the stale translations of a locale, sorted by key: values still the ones reviewed while the " +
            "reference text of their key changed since, and values whose reference text changed in a git commit made " +
            "after the value was last changed. Each item gives 'source', the reference text as it reads now, " +
            "to translate again, and 'current', the value it would replace; when git says it, 'previousSource' is the " +
            "text the value was translated from and 'commit' the commit that changed it. Write the new values with " +
            "i18n_write_translations. Refused when the module has no reviews (see i18n_list_modules) and git history " +
            "shows nothing stale. Items with 'skipped' (an ICU form the plugin does not handle) cannot be written."
    )
    suspend fun i18n_stale_translations(
        @McpDescription(description = "Locale to check, as listed by i18n_list_modules, e.g. 'de'") locale: String,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
        @McpDescription(description = "At most this many keys; 'total' tells how many are stale in all") limit: Int = 100,
    ): String = call { tools, _ ->
        val gitStale = tools.gitStaleFor(module)
        readAction { tools.stale(module, locale, limit, gitStale) }
    }

    @McpTool(name = "i18n_write_translations")
    @McpDescription(
        description = "Use this instead of editing the translation files to add or update translations. " +
            "Writes translations into a locale, in one command the user can undo. A value is written where the " +
            "key is missing, or replaces the existing one only while it is stale when written (see " +
            "i18n_stale_translations); any other existing value is never replaced, and a stale one fixed since it was " +
            "listed is refused. Each value must keep exactly the placeholders and tags of its reference text ({{name}}, " +
            "{name}, %s, <0>…</0>), which may move. An ICU plural must carry the plural categories of the locale's " +
            "language (ru: one, few, many, other; ja: other) and is refused otherwise. Not written, and listed as " +
            "'skipped': a selectordinal that keeps the source's branches, an ICU message nested more than one level, an " +
            "ICU message inside an i18next plural group. Refused keys come back with the reason; fix and send them again. " +
            "Values are marked to review when the module keeps reviews, with the reference text they were translated from."
    )
    suspend fun i18n_write_translations(
        @McpDescription(description = "Locale to write, as listed by i18n_list_modules") locale: String,
        @McpDescription(description = "Key to translated text, keys as returned by i18n_missing_translations or i18n_stale_translations") values: Map<String, String>,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
    ): String = call { tools, client ->
        val gitStale = tools.gitStaleFor(module)
        val plan = readAction { tools.planWrite(module, locale, values, client, gitStale) }
        withContext(Dispatchers.EDT) { tools.applyWrite(plan) }
    }

    @McpTool(name = "i18n_check")
    @McpDescription(
        description = "Checks the translations of every module, or of one: per locale, the keys it lacks ('missing'), " +
            "the keys the reference locale does not hold ('orphans') and the blank values ('empty'), plural forms " +
            "compared with what each language needs; per locale, what is wrong with the placeholders, tags and ICU of " +
            "its values ('values'); and, with unused=true, the keys of the reference locale no code " +
            "uses ('unused'), keys kept by the project's keep list or possibly built at runtime left out. The check " +
            "of the i18n-check command line, plus the lost variables written without braces (:name, %name%, %.2f), " +
            "which it does not report. Locales the project does not check are left out."
    )
    suspend fun i18n_check(
        @McpDescription(description = "Module name from i18n_list_modules; omit to check every module") module: String? = null,
        @McpDescription(description = "Also search the code for the keys no code uses; slower on a large project") unused: Boolean = true,
    ): String = maintain(readsCode = unused) { tools, _ ->
        val checks = readAction { tools.check(module) }
        tools.report(if (unused) withContext(Dispatchers.Default) { checks.map(tools::withUnused) } else checks)
    }

    @McpTool(name = "i18n_find_keys")
    @McpDescription(
        description = "Finds existing keys, to reuse one instead of creating its twin. 'query' is read as a key pattern " +
            "with * or ? ('common:actions.*'), else as a key prefix ('common:actions'); when no key matches, as a text " +
            "searched in the values of 'locale' (the reference locale by default), case ignored: equal values first, then " +
            "whole words, then the rest, then values whose variables stand for a part of it ('Hello {{name}}' for " +
            "'Hello Mary'). 'match' tells which way it matched. Each key comes with its value in every " +
            "locale and 'usages', how often the code uses it ('usageNote' when no search can count it; both absent " +
            "while the IDE indexes). Call it before i18n_create_key."
    )
    suspend fun i18n_find_keys(
        @McpDescription(description = "Key pattern, key prefix or text, e.g. 'common:actions.*' or 'Save'") query: String,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
        @McpDescription(description = "Locale whose values are searched; omit for the reference locale") locale: String? = null,
        @McpDescription(description = "At most this many keys; 'total' tells how many match") limit: Int = 20,
    ): String = maintain(readsCode = true) { tools, _ ->
        val found = readAction { tools.find(module, query, locale, limit) }
        withContext(Dispatchers.Default) { tools.withUsages(found) }
    }

    @McpTool(name = "i18n_key_usages")
    @McpDescription(
        description = "Lists where the code uses a key: file relative to the project, 1-based line and the line of code, " +
            "the key written whole or under a hook's namespace or key prefix. 'dynamic' says a key built at runtime " +
            "(t(`status.\${kind}`)) may also reach it, which no search lists. 'defined' says whether a translation holds it."
    )
    suspend fun i18n_key_usages(
        @McpDescription(description = "Key as i18n_check or i18n_missing_translations spell it, e.g. 'common:actions.save'") key: String,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
        @McpDescription(description = "At most this many usages; 'total' tells how many there are") limit: Int = 50,
    ): String = maintain(readsCode = true) { tools, _ -> withContext(Dispatchers.Default) { tools.usages(module, key, limit) } }

    @McpTool(name = "i18n_rename_key")
    @McpDescription(
        description = "Renames a key in every locale and at every call site, in one command the user can undo, as Shift+F6 " +
            "does: only its last segment changes ('common:button.save' to 'common:button.store'); a level holding other " +
            "keys ('common:button') or a plural group ('common:item' for item_one, item_other) moves whole. Refused when " +
            "the new key exists. 'dynamicUsages' lists keys built at runtime that may spell the old key: they are not " +
            "rewritten, fix them by hand. 'splitPrefixes' lists hooks' key prefixes whose calls read the old key from " +
            "several namespaces: check those calls, some no longer find their key. 'notRewritten' lists the calls of a " +
            "resource bundle's key left as they were: fix them by hand. 'leftInFallback' lists the default files of a " +
            "resource bundle (messages.properties) still holding the old key."
    )
    suspend fun i18n_rename_key(
        @McpDescription(description = "Key to rename, e.g. 'common:button.save'") key: String,
        @McpDescription(description = "The same key with its last segment renamed, e.g. 'common:button.store'") newKey: String,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
    ): String = maintain(readsCode = true) { tools, _ ->
        val plan = readAction { tools.planRename(module, key, newKey) }
        withContext(Dispatchers.EDT) { tools.applyRename(plan) }
    }

    @McpTool(name = "i18n_move_key")
    @McpDescription(
        description = "Moves one key, with the forms of its plural, to another existing namespace, in every locale and call " +
            "site, in one command the user can undo. Refused when the namespace already holds the key. 'notRewritten' " +
            "lists the calls that could not name the new namespace (key prefix, key built at runtime): they no longer " +
            "find the key, fix them by hand. 'leftInFallback' lists the default files of a resource bundle " +
            "(messages.properties) still holding it."
    )
    suspend fun i18n_move_key(
        @McpDescription(description = "Key to move, e.g. 'common:button.save'") key: String,
        @McpDescription(description = "Namespace to move it to, e.g. 'checkout'") namespace: String,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
    ): String = respond(readsCode = true) { project, _ ->
        val move = KeyMove(project)
        val plan = withContext(Dispatchers.Default) { move.plan(module, key, namespace) }
        withContext(Dispatchers.EDT) { move.apply(plan) }
    }

    @McpTool(name = "i18n_create_key")
    @McpDescription(
        description = "Creates a key with its values, in one command the user can undo. Refused when a translation already " +
            "holds the key, when it would sit under a key holding a value or replace a level holding keys, or without a " +
            "value in the module's reference locale. A value of another locale must keep the placeholders and tags of " +
            "the reference value; refused values come back with the reason. When other keys already hold the same " +
            "reference value, nothing is created: 'existing' lists them and 'refused' says so; reuse one of them, or call " +
            "again with allowDuplicate=true when the same text needs its own key."
    )
    suspend fun i18n_create_key(
        @McpDescription(description = "Key to create, e.g. 'common:actions.archive'") key: String,
        @McpDescription(description = "Locale to text, the reference locale's included, e.g. {\"en\": \"Archive\", \"fr\": \"Archiver\"}") values: Map<String, String>,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
        @McpDescription(description = "Create the key even when another key holds the same reference value") allowDuplicate: Boolean = false,
    ): String = maintain { tools, _ ->
        val plan = readAction { tools.planCreate(module, key, values, allowDuplicate) }
        plan.done ?: run {
            val refused = withContext(Dispatchers.EDT) { tools.applyCreate(plan) }
            readAction { tools.created(plan, refused) }
        }
    }

    @McpTool(name = "i18n_describe_key")
    @McpDescription(
        description = "Says what a key is for and how long its text may be, for whoever translates it: kept in " +
            ".i18n-context.json, given back by i18n_missing_translations. What is omitted stays as it is."
    )
    suspend fun i18n_describe_key(
        @McpDescription(description = "Existing key, e.g. 'common:cart.checkout'") key: String,
        @McpDescription(description = "What the text is for, e.g. 'Button at the end of the cart'; empty to remove it") description: String? = null,
        @McpDescription(description = "Maximum number of characters; 0 to remove it") maxLength: Int? = null,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
    ): String = respond { project, _ ->
        val notes = KeyDescription(project)
        val plan = readAction { notes.plan(module, key, description, maxLength) }
        withContext(Dispatchers.EDT) { notes.apply(plan) }
    }

    @McpTool(name = "i18n_delete_unused_keys")
    @McpDescription(
        description = "Deletes keys from every locale, their reviews included, in one command the user can undo. Only a key " +
            "no code uses is deleted: one still used, possibly built at runtime, or kept by the project's keep list is " +
            "refused with the reason. Pass the keys i18n_check lists as 'unused'. 'leftInFallback' lists the default " +
            "files of a resource bundle (messages.properties) still holding a deleted key."
    )
    suspend fun i18n_delete_unused_keys(
        @McpDescription(description = "Keys to delete, as i18n_check spells them") keys: List<String>,
        @McpDescription(description = "Module name from i18n_list_modules; omit when there is only one") module: String? = null,
    ): String = maintain(readsCode = true) { tools, _ ->
        val plan = withContext(Dispatchers.Default) { tools.planDelete(module, keys) }
        withContext(Dispatchers.EDT) { tools.applyDelete(plan) }
    }

    /** [respond] for the translation tools. */
    private suspend fun call(block: suspend (TranslationAgentTools, String) -> Any): String =
        respond { project, client -> block(TranslationAgentTools(project), client) }

    /** [call] for the key maintenance tools; [readsCode] for those counting or rewriting call sites. */
    private suspend fun maintain(readsCode: Boolean = false, block: suspend (KeyMaintenanceTools, String) -> Any): String =
        respond(readsCode) { project, client -> block(KeyMaintenanceTools(project), client) }
}

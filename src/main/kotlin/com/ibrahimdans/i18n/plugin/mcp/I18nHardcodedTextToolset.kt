@file:Suppress("FunctionName")

package com.ibrahimdans.i18n.plugin.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.openapi.application.readAction

/**
 * The tool reading the hard-coded texts of the code. Apart from [I18nMcpToolset]: it needs the JavaScript
 * plugin, so it is declared in `mcpJsConfig.xml`, loaded only when both plugins are there.
 */
class I18nHardcodedTextToolset : McpToolset {

    @McpTool(name = "i18n_hardcoded_texts")
    @McpDescription(
        description = "Lists the hard-coded texts of JS/TS, JSX, Vue, Svelte and Angular code, with file, line and a " +
            "proposed 'key': 'reused' when a translation already holds the text, else to create with i18n_create_key " +
            "(as 'createAs' when given) before writing the call. 'refused' says why a text cannot be extracted; " +
            "'notText' counts the strings left out (URLs, identifiers…). Changes nothing."
    )
    suspend fun i18n_hardcoded_texts(
        @McpDescription(description = "File or folder in the project, e.g. 'src/pages'; omit for the whole project") path: String? = null,
        @McpDescription(description = "At most this many texts; 'total' tells how many there are") limit: Int = 50,
        @McpDescription(description = "How many texts to skip, for the next page") offset: Int = 0,
    ): String = respond(readsCode = true) { project, _ -> readAction { HardcodedTexts(project).list(path, limit, offset) } }
}

package com.ibrahimdans.i18n.plugin.mcp

import com.google.gson.GsonBuilder
import com.intellij.mcpserver.McpExpectedError
import com.intellij.mcpserver.mcpCallInfoOrNull
import com.intellij.mcpserver.project
import com.intellij.openapi.project.Project
import kotlinx.coroutines.currentCoroutineContext

private val GSON = GsonBuilder().disableHtmlEscaping().create()
private const val REQUIRES_UPDATE = "The i18n Support Plus tools need a more recent IDE: 2025.2.6 or later."

/**
 * [block] run for the calling project and MCP client, its result as JSON; a refusal as the MCP error the
 * agent reads. The files are read from disk first, the code too when [readsCode].
 */
internal suspend fun respond(readsCode: Boolean = false, block: suspend (Project, String) -> Any): String {
    val (project, client) = caller() ?: return REQUIRES_UPDATE
    TranslationFilesRefresh.refresh(project)
    if (readsCode) TranslationFilesRefresh.refreshCode(project)
    val result = try {
        block(project, client)
    } catch (refused: TranslationAgentTools.Refused) {
        throw McpExpectedError(refused.message.orEmpty())
    }
    return GSON.toJson(result)
}

/** The calling project and client name; null in the first 2025.2 builds, where neither is found where this was built to look. */
private suspend fun caller(): Pair<Project, String>? {
    val context = currentCoroutineContext()
    return try {
        context.project to context.mcpCallInfoOrNull?.clientInfo?.name.orEmpty()
    } catch (_: LinkageError) {
        null
    }
}

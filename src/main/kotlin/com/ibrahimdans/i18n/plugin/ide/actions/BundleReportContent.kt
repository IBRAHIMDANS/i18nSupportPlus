package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import java.nio.file.Path

/**
 * Opens a [BundleReportPanel] as a closable tab of the I18n tool window, named after the export, like the
 * results of *Find Usages*: two exports can be compared side by side, and no window of its own is mapped.
 * The tool window's own content, unnamed while alone, is named while a report sits beside it.
 */
internal object BundleReportContent {

    private const val TOOL_WINDOW_ID = "I18n"

    fun show(project: Project, path: Path, checked: CheckedBundle, scope: ModuleScope) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        val manager = toolWindow.contentManager
        val name = PluginBundle.message("action.bundle.content.title", path.fileName, checked.report.problems.size)
        lateinit var content: Content
        val panel = BundleReportPanel(project, checked, scope, onImported = { manager.removeContent(content, true) })
        content = ContentFactory.getInstance().createContent(panel, name, false)
        content.isCloseable = true
        content.description = path.toString()
        content.setPreferredFocusedComponent { panel.focusTarget }

        nameTheTranslations(manager)
        manager.addContent(content)
        toolWindow.activate { manager.setSelectedContent(content, true) }
    }

    /** Names the tool window's own tab while a report sits beside it, and unnames it once the last one closes. */
    private fun nameTheTranslations(manager: ContentManager) {
        val translations = manager.contents.firstOrNull { it.component !is BundleReportPanel } ?: return
        if (translations.displayName.isNullOrEmpty()) {
            translations.displayName = PluginBundle.message("toolwindow.content.translations")
            manager.addContentManagerListener(object : ContentManagerListener {
                override fun contentRemoved(event: ContentManagerEvent) {
                    if (manager.contents.none { it.component is BundleReportPanel }) {
                        translations.displayName = ""
                        manager.removeContentManagerListener(this)
                    }
                }
            })
        }
    }
}

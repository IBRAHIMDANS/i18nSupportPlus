package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.CommonBundle
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.JBUI
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import java.nio.file.Path
import javax.swing.Action
import javax.swing.JComponent

/**
 * Opens a [BundleReportPanel] as a closable tab of the I18n tool window, named after the export, like the
 * results of *Find Usages*: two exports can be compared side by side, and no window of its own is mapped.
 * The tool window's own content, unnamed while alone, is named while a report sits beside it. The report's
 * *Open in Window* moves it into a [BundleReportWindow], *Dock in I18n Tool Window* brings it back; the next reports
 * open where the last one was moved.
 */
internal object BundleReportContent {

    private const val TOOL_WINDOW_ID = "I18n"

    /** Where the user last moved a report: the next ones open there. */
    private const val IN_WINDOW = "com.ibrahimdans.i18n.bundleReport.inWindow"

    fun show(project: Project, path: Path, checked: CheckedBundle, scope: ModuleScope) {
        val name = PluginBundle.message("action.bundle.content.title", path.fileName, checked.report.problems.size)
        val panel = BundleReportPanel(project, checked, scope)
        if (PropertiesComponent.getInstance().getBoolean(IN_WINDOW)) inWindow(project, panel, name, path)
        else inToolWindow(project, panel, name, path)
    }

    private fun inToolWindow(project: Project, panel: BundleReportPanel, name: String, path: Path) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
            ?: return inWindow(project, panel, name, path)
        val manager = toolWindow.contentManager
        val content = ContentFactory.getInstance().createContent(panel, name, false)
        content.isCloseable = true
        content.description = path.toString()
        content.setPreferredFocusedComponent { panel.focusTarget }
        panel.onImported = { manager.removeContent(content, true) }
        panel.moveTo(PluginBundle.message("action.bundle.detach"), AllIcons.Actions.MoveToWindow) {
            PropertiesComponent.getInstance().setValue(IN_WINDOW, true)
            // Not disposed: the panel moves on, with its filters and selection.
            manager.removeContent(content, false)
            inWindow(project, panel, name, path)
        }

        nameTheTranslations(manager)
        manager.addContent(content)
        toolWindow.activate { manager.setSelectedContent(content, true) }
    }

    private fun inWindow(project: Project, panel: BundleReportPanel, name: String, path: Path) {
        val window = BundleReportWindow(project, panel, name)
        panel.onImported = { window.close(DialogWrapper.OK_EXIT_CODE) }
        panel.moveTo(PluginBundle.message("action.bundle.dock"), AllIcons.Actions.MoveToBottomLeft) {
            PropertiesComponent.getInstance().setValue(IN_WINDOW, false)
            window.close(DialogWrapper.CANCEL_EXIT_CODE)
            inToolWindow(project, panel, name, path)
        }
        window.show()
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

/** A report in a window of its own: not modal, so the files it opens can be edited beside it. */
private class BundleReportWindow(project: Project, private val panel: BundleReportPanel, name: String) :
    DialogWrapper(project, true, IdeModalityType.MODELESS) {

    init {
        title = name
        setCancelButtonText(CommonBundle.getCloseButtonText())
        init()
    }

    // The panel outlives the window when it goes back to the tool window: it is not disposed with it.
    override fun createCenterPanel(): JComponent = panel.apply { preferredSize = JBUI.size(1100, 620) }

    override fun createActions(): Array<Action> = arrayOf(cancelAction)

    override fun getPreferredFocusedComponent(): JComponent = panel.focusTarget

    override fun getDimensionServiceKey() = "com.ibrahimdans.i18n.BundleReport"
}

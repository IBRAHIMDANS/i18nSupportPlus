package com.ibrahimdans.i18n.plugin.ide.actions

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager

/**
 * Where an export's report opens: a tab of the I18n tool window, or a window of its own. Set from the settings,
 * and by the report's own button that moves it. Stored at application level: it is about the screen, not the project.
 */
object BundleReportPreferences {

    private const val IN_WINDOW = "com.ibrahimdans.i18n.bundleReport.inWindow"

    /** Without a running application (the settings panel's UI test), reads as docked and a change is dropped. */
    var openInWindow: Boolean
        get() = properties()?.getBoolean(IN_WINDOW) == true
        set(value) {
            properties()?.setValue(IN_WINDOW, value)
        }

    private fun properties(): PropertiesComponent? =
        if (ApplicationManager.getApplication() == null) null else PropertiesComponent.getInstance()
}

package com.ibrahimdans.i18n.plugin

import com.intellij.testFramework.TestApplicationManager
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext

/**
 * Starts the IDE's application for a test that opens no project but builds a form: since 2026.3 the
 * platform's `panel {}` asks the application for a service. Without this, such a test passes or fails
 * by whether another class of the same JVM started it first.
 */
class IdeApplication : BeforeAllCallback {
    override fun beforeAll(context: ExtensionContext) {
        TestApplicationManager.getInstance()
    }
}

package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** An extracted message writes its variables as the project's library reads them: `{$name}` for universe:i18n. */
class UniverseMessageVariablesTest : PlatformBaseTest() {

    private fun written(): String = MessageVariables.placeholderSyntax(myFixture.configureByText("App.tsx", "const a = 1;"))("name")

    @Test
    fun `a universe project writes a dollar in its braces`() = myFixture.runWithConfig(Config()) {
        addFileToProject(".meteor/packages", "universe:i18n@2.0.0\n")
        Assertions.assertEquals("{\$name}", written())
    }

    @Test
    fun `another project keeps double braces`() = myFixture.runWithConfig(Config()) {
        Assertions.assertEquals("{{name}}", written())
    }
}

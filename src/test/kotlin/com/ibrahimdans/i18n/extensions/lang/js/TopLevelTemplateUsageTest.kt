package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * A template string alone on its line, as while a call is being typed: its third parent is the
 * folder of the file, which has no text range. Reading it stopped the whole count of usages (#1176).
 */
class TopLevelTemplateUsageTest : PlatformBaseTest() {

    @Test
    fun `a template string at the top of a file is read as no key`() = myFixture.runWithConfig(Config()) {
        for (code in listOf("`status.\${kind}`", "'status.' + kind", "export default `status.\${kind}`", "export default 'status.' + kind")) {
            val file = myFixture.configureByText("App.ts", code)
            val literal = PsiTreeUtil.findChildOfType(file, JSLiteralExpression::class.java)!!
            Assertions.assertNull(JsLang().computedKeyOf(literal), code)
        }
    }
}

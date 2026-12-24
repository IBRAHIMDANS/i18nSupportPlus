package com.ibrahimdans.i18n.extensions.localization.js

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.util.PsiTreeUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test

class TsContentGeneratorTest : PlatformBaseTest() {

    private val generator = TsContentGenerator()

    @Test
    fun testGenerateWithEmptyUnresolved_doesNotThrow() {
        myFixture.configureByText("test.ts", "export const x = {}")
        val element = myFixture.file
        val fullKey = FullKey("key", null, listOf(Literal("key")))
        assertDoesNotThrow {
            generator.generate(element, fullKey, emptyList(), null)
        }
    }

    private fun resultIn(content: String): WriteResult {
        val file = myFixture.configureByText("test.ts", content)
        val target = PsiTreeUtil.findChildOfType(file, JSObjectLiteralExpression::class.java)!!
        val key = listOf(Literal("title"))
        var result: WriteResult? = null
        WriteCommandAction.runWriteCommandAction(project) {
            result = generator.generate(target, FullKey("title", null, key), key, "Title")
        }
        return result!!
    }

    @Test
    fun aKeyAddedToAnObjectIsToldAsWritten() {
        Assertions.assertEquals(WriteResult.WRITTEN, resultIn("export const x = { other: 'Other' }"))
        Assertions.assertTrue("title: 'Title'" in myFixture.file.text, myFixture.file.text)
    }

    @Test
    fun aKeyOfAnObjectBuiltInCodeIsRefused() {
        val content = "export const x = { ...common, other: 'Other' }"

        Assertions.assertEquals(WriteResult.BUILT_IN_CODE, resultIn(content))
        Assertions.assertEquals(content, myFixture.file.text)
    }
}

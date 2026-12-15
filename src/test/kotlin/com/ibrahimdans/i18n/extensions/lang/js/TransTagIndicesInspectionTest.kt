package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.codeInspection.InspectionEngine
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A value's tags must map to the children or `components` of the `<Trans>`; silent when those are unknown. */
class TransTagIndicesInspectionTest : PlatformBaseTest() {

    private var fileIndex = 0

    private val translations = """
        {
          "indexed": "Hello <1>{{name}}</1>",
          "far": "Hello <3>{{name}}</3>",
          "named": "Read <bold>this</bold> and <link>that</link>",
          "list": "Go <0>there</0>",
          "plain": "No tags"
        }
    """.trimIndent()

    private fun warningsFor(trans: String): List<String> {
        var warnings = emptyList<String>()
        myFixture.runWithConfig(Config(defaultNs = "translation")) {
            if (fileIndex == 0) {
                myFixture.addFileToProject("en/translation.json", translations)
            }
            myFixture.configureByText(
                "App${fileIndex++}.tsx",
                """
                import { Trans } from 'react-i18next';
                export default function App({ name, rest, items }: any) {
                    return $trans;
                }
                """.trimIndent()
            )
            // Run on its own: the highlighting pass hides it under the unresolved-key error of a `<Trans>` with children.
            val context = InspectionManager.getInstance(project).createNewGlobalContext()
            warnings = InspectionEngine
                .runInspectionOnFile(myFixture.file, LocalInspectionToolWrapper(TransTagIndicesInspection()), context)
                .map { it.descriptionTemplate }
        }
        return warnings
    }

    @Test
    fun anUnknownIndexIsReported() {
        val warnings = warningsFor("""<Trans i18nKey="far">Hello <strong>bold</strong></Trans>""")
        Assertions.assertEquals(1, warnings.size, "$warnings")
        assertTrue(warnings.single().endsWith("<3>"), "$warnings")
    }

    @Test
    fun aMatchingChildIsNotReported() {
        assertTrue(warningsFor("""<Trans i18nKey="indexed">Hello <strong>bold</strong></Trans>""").isEmpty())
        assertTrue(warningsFor("""<Trans i18nKey="plain">No tags</Trans>""").isEmpty())
    }

    @Test
    fun namedComponentsAreCompared() {
        assertTrue(warningsFor("""<Trans i18nKey="named" components={{ bold: <b />, link: <a href="/x" /> }} />""").isEmpty())
        val missing = warningsFor("""<Trans i18nKey="named" components={{ bold: <b /> }} />""")
        assertTrue(missing.single().endsWith("<link>"), "$missing")
        val unused = warningsFor("""<Trans i18nKey="named" components={{ bold: <b />, link: <a />, extra: <i /> }} />""")
        assertTrue(unused.single().endsWith("<extra>"), "$unused")
    }

    @Test
    fun arrayComponentsAreCompared() {
        assertTrue(warningsFor("""<Trans i18nKey="list" components={[<a href="/x" />]} />""").isEmpty())
        val warnings = warningsFor("""<Trans i18nKey="far" components={[<a />]} />""")
        assertTrue(warnings.any { it.endsWith("<3>") }, "$warnings")
    }

    @Test
    fun unknownShapesStaySilent() {
        assertTrue(warningsFor("""<Trans i18nKey="far">Hello {items}</Trans>""").isEmpty())
        assertTrue(warningsFor("""<Trans i18nKey="far" {...rest}>Hello</Trans>""").isEmpty())
        assertTrue(warningsFor("""<Trans i18nKey="named" components={rest} />""").isEmpty())
        assertTrue(warningsFor("""<Trans i18nKey="named" components={{ ...rest }} />""").isEmpty())
        assertTrue(warningsFor("""<Trans i18nKey="missing.key">Hello</Trans>""").isEmpty())
        assertTrue(warningsFor("""<Trans i18nKey={name}>Hello</Trans>""").isEmpty())
        assertTrue(warningsFor("""<Trans>Hello</Trans>""").isEmpty())
    }
}

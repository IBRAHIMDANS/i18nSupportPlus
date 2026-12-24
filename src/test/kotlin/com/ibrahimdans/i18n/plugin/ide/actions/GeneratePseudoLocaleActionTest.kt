package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.PseudoLocalizer
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.testFramework.TestActionEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeneratePseudoLocaleActionTest : PlatformBaseTest() {

    private fun generate(locale: String = GeneratePseudoLocaleAction.DEFAULT_LOCALE): List<String> {
        val files = ReadAction.compute<List<GeneratePseudoLocaleAction.PseudoFile>, RuntimeException> {
            GeneratePseudoLocaleAction.plan(project, locale)
        }
        return GeneratePseudoLocaleAction.write(project, files)
    }

    private fun textAt(path: String): String = ReadAction.compute<String, RuntimeException> {
        String(myFixture.findFileInTempDir(path)!!.contentsToByteArray(), Charsets.UTF_8)
    }

    @Test
    fun aNamespaceFolderGetsItsPseudoLocaleFolder() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}, "hi": "Hi {{name}}"}""")
        myFixture.addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil"}, "hi": "Salut {{name}}"}""")

        val written = generate()

        assertEquals(1, written.size, "$written")
        assertTrue(written.single().endsWith("locales/en-XA/common.json"), "$written")
        assertEquals(
            "{\n  \"menu\": {\n    \"home\": \"[Ĥöɱé ··]\"\n  },\n  \"hi\": \"[Ĥî {{name}} ·]\"\n}\n",
            textAt("locales/en-XA/common.json")
        )
    }

    @Test
    fun aFileNamedAfterItsLocaleGetsASibling() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("i18n/en.json", """{"save": "Save"}""")

        generate()

        assertEquals("{\n  \"save\": \"[Šáṽé ··]\"\n}\n", textAt("i18n/en-XA.json"))
    }

    @Test
    fun aYamlFileStaysYaml() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.yaml", "menu:\n  home: Home\n")

        generate()

        assertEquals("\"menu\":\n  \"home\": \"[Ĥöɱé ··]\"\n", textAt("locales/en-XA/common.yaml"))
    }

    @Test
    fun aResourceBundleKeepsItsLayout() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("src/main/resources/messages_en.properties", "# Menu\nmenu.home = Home\nhi=Hi {0}\nempty=\n")
        myFixture.addFileToProject("src/main/resources/messages_fr.properties", "menu.home=Accueil\n")

        generate()

        val text = textAt("src/main/resources/messages_en_XA.properties")
        assertTrue(text.all { it.code < 0x7F }, text)
        assertEquals(listOf("# Menu", "hi=[\\u0124\\u00ee {0} \\u00b7]", "empty="), text.lines().filterIndexed { i, _ -> i in setOf(0, 2, 3) })
        val read = java.util.Properties().apply { load(text.reader()) }
        assertEquals("[Ĥöɱé ··]", read["menu.home"])
    }

    @Test
    fun aPhpArrayKeepsItsLayoutAndItsCode() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        myFixture.addFileToProject(
            "lang/en/messages.php", "<?php\n// Menu\nreturn [\n    'menu' => ['home' => 'Home'],\n    'own' => \"It's :name\",\n    'max' => 3,\n];\n"
        )

        generate()

        assertEquals(
            "<?php\n// Menu\nreturn [\n    'menu' => ['home' => '[Ĥöɱé ··]'],\n    'own' => '[Îţ\\'š :name ·]',\n    'max' => 3,\n];\n",
            textAt("lang/en-XA/messages.php")
        )
    }

    /**
     * `a` holding a value and `a.b` below it, whichever comes first: the nested file cannot hold
     * both, so `a` becomes the object. It used to write `b` at the root, or lose it.
     */
    @Test
    fun aKeyThatIsBothAValueAndAParentBecomesTheParent() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/first.json", """{"a": "Save", "a": {"b": "Home"}}""")
        myFixture.addFileToProject("locales/en/second.json", """{"a": {"b": "Home"}, "a": "Save"}""")

        generate()

        val expected = "{\n  \"a\": {\n    \"b\": \"[Ĥöɱé ··]\"\n  }\n}\n"
        assertEquals(expected, textAt("locales/en-XA/first.json"))
        assertEquals(expected, textAt("locales/en-XA/second.json"))
    }

    @Test
    fun regeneratingGivesTheSameFile() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        generate()
        val first = textAt("locales/en-XA/common.json")

        val second = generate()

        assertEquals(1, second.size, "the pseudo-locale itself is never taken for a reference: $second")
        assertEquals(first, textAt("locales/en-XA/common.json"))
    }

    /** The marks written as escapes: raw, they would turn the line around in every editor. */
    @Test
    fun theRightToLeftLocaleIsWrittenWithEscapedMarks() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"hi": "Hi {{name}}"}""")

        generate(GeneratePseudoLocaleAction.RIGHT_TO_LEFT_LOCALE)

        assertEquals("{\n  \"hi\": \"\\u200f\\u202eHi\\u202c\\u200f {{name}}\"\n}\n", textAt("locales/ar-XB/common.json"))
    }

    /** The name typed in the dialog, through the action itself. */
    private fun perform(typed: String) {
        TestDialogManager.setTestInputDialog { typed }
        try {
            val action = GeneratePseudoLocaleAction()
            action.actionPerformed(TestActionEvent.createTestEvent(action) { if (CommonDataKeys.PROJECT.`is`(it)) project else null })
        } finally {
            TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
        }
    }

    @Test
    fun aLocaleTheProjectHasIsLeftAlone() = myFixture.runWithConfig(Config()) {
        val french = """{"days": ["lundi"], "count": 3}"""
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        myFixture.addFileToProject("locales/fr/common.json", french)
        myFixture.addFileToProject("locales/pt-BR/common.json", french)

        // The reference locale too, and any spelling of one.
        listOf("fr", "FR", "pt_BR", "en").forEach(::perform)

        assertEquals(french, textAt("locales/fr/common.json"))
        assertEquals(french, textAt("locales/pt-BR/common.json"))
        assertEquals("""{"save": "Save"}""", textAt("locales/en/common.json"))
        assertNull(myFixture.findFileInTempDir("locales/FR"))
        assertNull(myFixture.findFileInTempDir("locales/pt_BR"))
    }

    /** `qps` is taken for no locale by the plugin: its files are in the way all the same. */
    @Test
    fun filesUnderANameThatIsNoLocaleAreLeftAlone() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en.json", """{"save": "Save"}""")
        myFixture.addFileToProject("locales/qps.json", """{"save": "mine"}""")

        perform("qps")

        assertEquals("""{"save": "mine"}""", textAt("locales/qps.json"))
    }

    @Test
    fun thePseudoLocaleIsRegenerated() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        myFixture.addFileToProject("locales/en-XA/common.json", """{"save": "old"}""")

        perform(GeneratePseudoLocaleAction.DEFAULT_LOCALE)

        assertEquals("{\n  \"save\": \"[Šáṽé ··]\"\n}\n", textAt("locales/en-XA/common.json"))
    }

    /** A separator would be refused by the file system, as an exception out of the write command. */
    @Test
    fun aNameThatIsNoFileNameWritesNothing() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")

        listOf("en/XA", "..").forEach(::perform)

        assertNull(myFixture.findFileInTempDir("locales/en/XA"))
        assertNull(myFixture.findFileInTempDir("common.json"))
    }

    @Test
    fun arraysAndOtherValuesOfAJsonFileAreKept() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject(
            "locales/en/common.json",
            """{"days": ["Hi", {"name": "Hi", "n": 1}, []], "count": 3, "on": true, "none": null, "empty": {}}"""
        )

        generate()

        val hi = "\"[Ĥî ·]\""
        assertEquals(
            "{\n  \"days\": [\n    $hi,\n    {\n      \"name\": $hi,\n      \"n\": 1\n    },\n    []\n  ],\n" +
                "  \"count\": 3,\n  \"on\": true,\n  \"none\": null,\n  \"empty\": {}\n}\n",
            textAt("locales/en-XA/common.json")
        )
    }

    /** Written out as plain values: the application reads the same keys, and the file holds no anchor. */
    @Test
    fun mergedAndAliasedKeysOfAYamlFileAreWrittenOut() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject(
            "locales/en/common.yaml",
            "defaults: &defaults\n  hi: Hi\n  save: Save\nhome: &home Home\nmax: &max 3\n" +
                "menu:\n  <<: *defaults\n  save: Hi\n  home: *home\ncopy: *defaults\nlist:\n  - *home\nlimit: *max\n"
        )

        generate()

        val hi = "\"[Ĥî ·]\""
        val save = "\"[Šáṽé ··]\""
        val home = "\"[Ĥöɱé ··]\""
        assertEquals(
            "\"defaults\":\n  \"hi\": $hi\n  \"save\": $save\n\"home\": $home\n\"max\": 3\n" +
                "\"menu\":\n  \"hi\": $hi\n  \"save\": $hi\n  \"home\": $home\n" +
                "\"copy\":\n  \"hi\": $hi\n  \"save\": $save\n\"list\": [$home]\n\"limit\": 3\n",
            textAt("locales/en-XA/common.yaml")
        )
    }

    @Test
    fun arraysAndOtherValuesOfAYamlFileAreKept() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject(
            "locales/en/common.yaml",
            "days:\n  - Hi\n  - name: Hi\n    n: 1\n  - []\ncount: 3\non: true\nnone:\ntilde: ~\nquoted: '3'\nempty: {}\n"
        )

        generate()

        val hi = "\"[Ĥî ·]\""
        assertEquals(
            "\"days\": [$hi, {\"name\": $hi, \"n\": 1}, []]\n\"count\": 3\n\"on\": true\n\"none\": null\n\"tilde\": ~\n" +
                "\"quoted\": \"${PseudoLocalizer.localize("3", PseudoLocalizer.styleOf("en-XA"))}\"\n\"empty\": {}\n",
            textAt("locales/en-XA/common.yaml")
        )
    }
}

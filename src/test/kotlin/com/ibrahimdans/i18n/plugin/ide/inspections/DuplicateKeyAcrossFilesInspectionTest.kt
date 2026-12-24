package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.DuplicateKeyAcrossFilesInspection
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DuplicateKeyAcrossFilesInspectionTest : PlatformBaseTest() {

    private val prefix = "Key also defined in "

    /** The warnings of the inspection on [path], after [files] (path to text) are added. */
    private fun warnings(path: String, vararg files: Pair<String, String>): List<String> {
        myFixture.enableInspections(DuplicateKeyAcrossFilesInspection())
        files.forEach { (p, text) -> myFixture.addFileToProject(p, text) }
        myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir(path))
        return myFixture.doHighlighting().mapNotNull { it.description }.filter { it.startsWith(prefix) }
    }

    @Test
    fun aKeyOfTwoLocaleNamedFilesIsReportedWithTheOtherFile() {
        val warnings = warnings(
            "src/a/locales/en.json",
            "src/a/locales/en.json" to """{"title": "From A", "save": "Save"}""",
            "src/b/locales/en.json" to """{"title": "From B", "cancel": "Cancel"}""",
        )
        assertEquals(1, warnings.size, "$warnings")
        assertTrue(warnings.single().contains("b/locales/en.json"), warnings.single())
    }

    @Test
    fun theMessageNamesTheFileWhoseValueTheToolWindowShows() {
        val inA = warnings(
            "src/a/locales/en.json",
            "src/a/locales/en.json" to """{"title": "From A"}""",
            "src/b/locales/en.json" to """{"title": "From B"}""",
        ).single()
        assertTrue(Regex("""shows the value of \S*b/locales/en\.json;""").containsMatchIn(inA), inA)

        val inB = warnings("src/b/locales/en.json").single()
        assertTrue(inB.contains("shows the value of this file"), inB)
    }

    @Test
    fun aNestedKeyIsComparedByItsWholePath() {
        val warnings = warnings(
            "src/a/locales/en.json",
            "src/a/locales/en.json" to """{"user": {"name": "Name", "age": "Age"}}""",
            "src/b/locales/en.json" to """{"user": {"name": "Full name"}}""",
        )
        assertEquals(1, warnings.size, "$warnings")
    }

    @Test
    fun theSameNamespaceInTwoFoldersIsReported() {
        val warnings = warnings(
            "src/a/locales/en/translation.json",
            "src/a/locales/en/translation.json" to """{"title": "From A"}""",
            "src/b/locales/en/translation.json" to """{"title": "From B"}""",
        )
        assertEquals(1, warnings.size, "$warnings")
    }

    @Test
    fun aYamlFileBesideAJsonFileOfTheLocaleIsReported() {
        val warnings = warnings(
            "locales/en.yaml",
            "locales/en.json" to """{"title": "From JSON"}""",
            "locales/en.yaml" to "title: From YAML\n",
        )
        assertEquals(1, warnings.size, "$warnings")
        assertTrue(warnings.single().contains("en.json"), warnings.single())
    }

    @Test
    fun distinctNamespacesAreNotReported() {
        val warnings = warnings(
            "locales/en/common.json",
            "locales/en/common.json" to """{"title": "Common"}""",
            "locales/en/admin.json" to """{"title": "Admin"}""",
        )
        assertTrue(warnings.isEmpty(), "$warnings")
    }

    @Test
    fun distinctLocalesAreNotReported() {
        val warnings = warnings(
            "locales/en.json",
            "locales/en.json" to """{"title": "Title"}""",
            "locales/fr.json" to """{"title": "Titre"}""",
        )
        assertTrue(warnings.isEmpty(), "$warnings")
    }

    /** Two applications each owning an `en.json`: each module's file is read on its own. */
    @Test
    fun filesOfTwoModulesAreNotReported() {
        val modules = Config(
            modules = listOf(
                ModuleConfig(name = "web", rootDirectory = "src/apps/web"),
                ModuleConfig(name = "admin", rootDirectory = "src/apps/admin"),
            )
        )
        myFixture.runWithConfig(modules) {
            val warnings = warnings(
                "apps/web/locales/en.json",
                "apps/web/locales/en.json" to """{"title": "Web"}""",
                "apps/admin/locales/en.json" to """{"title": "Admin"}""",
            )
            assertTrue(warnings.isEmpty(), "$warnings")
        }
    }

    @Test
    fun theFixRemovesTheKeyFromThisFileOnly() {
        val own = """{"title": "From A", "save": "Save"}"""
        val other = """{"title": "From B", "cancel": "Cancel"}"""
        warnings("src/a/locales/en.json", "src/a/locales/en.json" to own, "src/b/locales/en.json" to other)
        myFixture.editor.caretModel.moveToOffset(own.indexOf("title") + 1)
        myFixture.launchAction(myFixture.findSingleIntention("Remove this key from this file"))
        assertEquals("""{"save": "Save"}""", myFixture.file.text.replace(Regex("\\{\\s+"), "{"))
        assertEquals(other, myFixture.findFileInTempDir("src/b/locales/en.json").let { String(it.contentsToByteArray()) })
    }

    @Test
    fun theFixRemovesAKeyOfAYamlFile() {
        val own = "title: From A\nsave: Save\n"
        warnings("src/a/locales/en.yaml", "src/a/locales/en.yaml" to own, "src/b/locales/en.json" to """{"title": "From B"}""")
        myFixture.editor.caretModel.moveToOffset(own.indexOf("title") + 1)
        myFixture.launchAction(myFixture.findSingleIntention("Remove this key from this file"))
        assertEquals("save: Save\n", myFixture.file.text)
    }

    @Test
    fun theFixIsNotOfferedOnAKeyWhoseAnchorAnotherKeyRefersTo() {
        val own = "title: &title From A\nheading: *title\n"
        val warnings = warnings("src/a/locales/en.yaml", "src/a/locales/en.yaml" to own, "src/b/locales/en.json" to """{"title": "From B"}""")
        assertEquals(1, warnings.size, "$warnings")
        myFixture.editor.caretModel.moveToOffset(own.indexOf("title") + 1)
        assertTrue(myFixture.filterAvailableIntentions("Remove this key from this file").isEmpty())
    }

    /** Each key can go alone, not both: the second would take the anchored mapping with it. */
    @Test
    fun theFixKeepsTheLastKeyOfAnAnchoredMapping() {
        val own = "base: &base\n  one: One\n  two: Two\nmenu: *base\n"
        warnings("src/a/locales/en.yaml", "src/a/locales/en.yaml" to own, "src/b/locales/en.json" to """{"base": {"one": "1", "two": "2"}}""")
        val fixes = listOf("one", "two").map {
            myFixture.editor.caretModel.moveToOffset(own.indexOf(it) + 1)
            myFixture.findSingleIntention("Remove this key from this file")
        }
        fixes.forEach { myFixture.launchAction(it) }
        assertEquals("base:&basetwo:Twomenu:*base", myFixture.file.text.filterNot { it.isWhitespace() })
    }
}

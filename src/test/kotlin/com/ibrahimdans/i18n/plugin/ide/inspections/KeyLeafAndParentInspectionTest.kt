package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.KeyLeafAndParentInspection
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class KeyLeafAndParentInspectionTest : PlatformBaseTest() {

    private fun warnings(path: String, content: String): List<String> {
        myFixture.enableInspections(KeyLeafAndParentInspection::class.java)
        val file = myFixture.addFileToProject(path, content)
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        return myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it.startsWith("Key ") }
            .sorted()
    }

    @Test
    fun aFlatKeyUnderAValueIsReportedOnBothKeys() {
        val warnings = warnings("locales/en/common.json", """{"user": "User", "user.name": "Name", "title": "Title"}""")
        Assertions.assertEquals(
            listOf(
                "Key 'user' is a value, but 'user.name' lies under it",
                "Key 'user.name' lies under 'user', which is a value",
            ),
            warnings,
        )
    }

    @Test
    fun aNestedKeyUnderAFlatValueIsReported() {
        val warnings = warnings("locales/en/common.json", """{"user.name": "Name", "user": {"name": {"first": "First"}}}""")
        Assertions.assertEquals(2, warnings.size, "$warnings")
    }

    @Test
    fun aValueHereThatIsAParentInTheReferenceIsReported() {
        myFixture.addFileToProject("locales/en/common.json", """{"user": {"name": "Name"}, "title": "Title"}""")
        val warnings = warnings("locales/fr/common.json", """{"user": "Utilisateur", "title": "Titre"}""")
        Assertions.assertEquals(listOf("Key 'user' is a value here, but a parent in reference locale 'en' ('user.name')"), warnings)
    }

    @Test
    fun aKeyHereUnderAValueOfTheReferenceIsReported() {
        myFixture.addFileToProject("locales/en/common.json", """{"user": "User"}""")
        val warnings = warnings("locales/fr/common.json", """{"user": {"name": "Nom"}}""")
        Assertions.assertEquals(listOf("Key 'user.name' lies under 'user', a value in reference locale 'en'"), warnings)
    }

    @Test
    fun sameShapeEverywhereIsNotReported() {
        myFixture.addFileToProject("locales/en/common.json", """{"user": {"name": "Name"}, "username": "Login"}""")
        val warnings = warnings("locales/fr/common.json", """{"user": {"name": "Nom"}, "username": "Identifiant"}""")
        Assertions.assertTrue(warnings.isEmpty(), "$warnings")
    }

    @Test
    fun aYamlFileIsInspected() {
        val warnings = warnings("locales/en/common.yaml", "user: User\nuser.name: Name\n")
        Assertions.assertEquals(2, warnings.size, "$warnings")
    }

    @Test
    fun aJsonFileThatIsNoTranslationIsIgnored() {
        val warnings = warnings("package.json", """{"scripts": "x", "scripts.build": "y"}""")
        Assertions.assertTrue(warnings.isEmpty(), "$warnings")
    }

    @Test
    fun aKeyWrittenNestedAndFlatIsReportedOnBothSpellings() {
        val warnings = warnings("locales/en/common.json", """{"user": {"name": "Name"}, "user.name": "Login", "title": "Title"}""")
        val message = "Key 'user.name' is written twice in this file (user → name, user.name): only one of them is read"
        Assertions.assertEquals(listOf(message, message), warnings)
    }

    @Test
    fun aYamlKeyWrittenNestedAndFlatIsReported() {
        val warnings = warnings("locales/en/common.yaml", "user:\n  name: Name\nuser.name: Login\n")
        Assertions.assertEquals(2, warnings.size, "$warnings")
    }

    private fun applyRemoveFix(path: String, content: String, at: String): String {
        warnings(path, content)
        myFixture.editor.caretModel.moveToOffset(content.indexOf(at) + 1)
        myFixture.launchAction(myFixture.findSingleIntention("Remove this spelling of the key"))
        return myFixture.file.text.lines().filter { it.isNotBlank() }.joinToString("\n").replace(Regex("\\{\\s+"), "{") + "\n"
    }

    @Test
    fun theFlatSpellingIsRemovedAndNothingElseTouched() {
        val text = applyRemoveFix(
            "locales/en/common.json", """{"user": {"name": "Name"}, "user.name": "Login", "title": "Title"}""", "\"user.name\"",
        )
        Assertions.assertEquals("""{"user": {"name": "Name"}, "title": "Title"}""" + "\n", text)
    }

    @Test
    fun theFlatSpellingWrittenFirstIsRemovedToo() {
        val text = applyRemoveFix(
            "locales/en/common.json", """{"user.name": "Login", "user": {"name": "Name"}}""", "\"user.name\"",
        )
        Assertions.assertEquals("""{"user": {"name": "Name"}}""" + "\n", text)
    }

    @Test
    fun theNestedSpellingOffersNoRemoval() {
        warnings("locales/en/common.json", """{"user": {"name": "Name"}, "user.name": "Login"}""")
        myFixture.editor.caretModel.moveToOffset("""{"user": {"name": "Name"}""".length - 10)
        Assertions.assertTrue(myFixture.filterAvailableIntentions("Remove this spelling of the key").isEmpty())
    }

    @Test
    fun theFlatSpellingIsRemovedInYaml() {
        val text = applyRemoveFix("locales/en/common.yaml", "user:\n  name: Name\nuser.name: Login\ntitle: T\n", "user.name")
        Assertions.assertEquals("user:\n  name: Name\ntitle: T\n", text)
    }

    @Test
    fun aSpellingWhoseAnchorAnotherKeyRefersToOffersNoRemoval() {
        val content = "user:\n  name: Name\nuser.name: &login Login\nheading: *login\n"
        Assertions.assertEquals(2, warnings("locales/en/common.yaml", content).size)
        myFixture.editor.caretModel.moveToOffset(content.indexOf("user.name") + 1)
        Assertions.assertTrue(myFixture.filterAvailableIntentions("Remove this spelling of the key").isEmpty())
    }
}

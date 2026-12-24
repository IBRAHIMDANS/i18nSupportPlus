package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.PlaceholderConsistencyInspection
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaceholderConsistencyInspectionTest : PlatformBaseTest() {

    private fun placeholderWarnings(
        enContent: String,
        translatedContent: String,
        translatedFileName: String = "fr.json"
    ): List<String> {
        myFixture.enableInspections(PlaceholderConsistencyInspection::class.java)
        myFixture.addFileToProject("en.json", enContent)
        val file = myFixture.addFileToProject(translatedFileName, translatedContent)
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        return myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it.startsWith("Placeholder") }
    }

    // JSON — valid cases

    @Test
    fun testSamePlaceholdersNoWarning() {
        val warnings = placeholderWarnings(
            """{"greeting": "Hello {name}!"}""",
            """{"greeting": "Bonjour {name}!"}"""
        )
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun testNoPlaceholdersNoWarning() {
        val warnings = placeholderWarnings(
            """{"greeting": "Hello!"}""",
            """{"greeting": "Bonjour!"}"""
        )
        assertTrue(warnings.isEmpty())
    }

    // If the translated value has NO placeholders at all, the inspection skips it
    // (by design: the translator may have intentionally omitted them).
    @Test
    fun testTranslatedValueWithNoPlaceholdersSkipped() {
        val warnings = placeholderWarnings(
            """{"greeting": "Hello {name}!"}""",
            """{"greeting": "Bonjour!"}"""
        )
        assertTrue(warnings.isEmpty())
    }

    // JSON — invalid cases

    @Test
    fun testMissingPlaceholderInTranslation() {
        val warnings = placeholderWarnings(
            """{"msg": "Hello {name}, you have {count} messages!"}""",
            """{"msg": "Bonjour {name}!"}"""
        )
        assertTrue(warnings.any { it.contains("{count}") && it.contains("missing") })
    }

    @Test
    fun testLostVariableWithoutBraces() {
        val warnings = placeholderWarnings(
            """{"hi": "Hello :name", "user": "Hello %name%", "sum": "Total: %.2f", "kept": "Bye :name", "note": "See below"}""",
            """{"hi": "Bonjour", "user": "Bonjour", "sum": "Total", "kept": "Au revoir :name", "note": "Voir :ici"}"""
        )
        assertEquals(
            setOf(":name", "%name%", "%.2f").map { "Placeholder '$it' present in reference locale is missing here" }.toSet(),
            warnings.toSet()
        )
        assertEquals(3, warnings.size, warnings.toString())
    }

    @Test
    fun testExtraPlaceholderInTranslation() {
        val warnings = placeholderWarnings(
            """{"greeting": "Hello {name}!"}""",
            """{"greeting": "Bonjour {name} {surname}!"}"""
        )
        assertEquals(listOf("Placeholder '{surname}' is not in the reference locale"), warnings)
    }

    @Test
    fun testPluralFormMissingFromReferenceComparedToItsOtherForm() {
        val warnings = placeholderWarnings(
            """{"item_one": "{count} item in {cart}", "item_other": "{count} items in {cart}"}""",
            """{"item_one": "{count} товар в {cart}", "item_few": "товара в {basket}", "item_other": "{count} товаров в {cart}"}""",
            "ru.json"
        )
        assertEquals(
            setOf(
                "Placeholder '{cart}' present in reference locale is missing here",
                "Placeholder '{basket}' is not in the reference locale",
            ),
            warnings.toSet()
        )
    }

    @Test
    fun testCountNotComparedOnAPluralForm() {
        val warnings = placeholderWarnings(
            """{"item_one": "One item in {cart}", "item_other": "{count} items in {cart}"}""",
            """{"item_one": "{count} article dans {cart}", "item_other": "{count} articles dans {cart}"}"""
        )
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun testOneWordIcuFormsNoWarning() {
        val warnings = placeholderWarnings(
            """{"items": "{n, plural, =0 {none} other {# items}}", "pronoun": "{g, select, male {he} other {they}}"}""",
            """{"items": "{n, plural, =0 {rien} other {# éléments}}", "pronoun": "{g, select, male {il} other {iel}}"}"""
        )
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun testNameBetweenPercentSignsGivesOneWarning() {
        val warnings = placeholderWarnings(
            """{"due": "{n} due %date%", "from": "{n} from %sender%"}""",
            """{"due": "{n} à payer", "from": "{n} reçus"}"""
        )
        assertEquals(
            listOf("%date%", "%sender%").map { "Placeholder '$it' present in reference locale is missing here" },
            warnings.sorted()
        )
    }

    @Test
    fun testPlaceholderOutsideIcuBlockStillReported() {
        val warnings = placeholderWarnings(
            """{"items": "{user}: {n, plural, =0 {none} other {# items}}"}""",
            """{"items": "{x} : {n, plural, =0 {rien} other {# éléments}}"}"""
        )
        assertEquals(
            setOf(
                "Placeholder '{user}' present in reference locale is missing here",
                "Placeholder '{x}' is not in the reference locale",
            ),
            warnings.toSet()
        )
    }

    @Test
    fun testUnbalancedOpenBrace() {
        val warnings = placeholderWarnings(
            """{"greeting": "Hello {name}!"}""",
            """{"greeting": "Bonjour {prenom"}"""
        )
        assertTrue(warnings.any { it.contains("unbalanced braces") })
    }

    // No reference file → siblingFileTranslations returns emptyMap → no warning
    @Test
    fun testNoReferenceFileNoWarning() {
        myFixture.enableInspections(PlaceholderConsistencyInspection::class.java)
        val file = myFixture.addFileToProject("subdir/fr.json", """{"greeting": "Bonjour {name}!"}""")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        val warnings = myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it.startsWith("Placeholder") }
        assertTrue(warnings.isEmpty())
    }

    // YAML — valid case

    @Test
    fun testYamlSamePlaceholdersNoWarning() {
        myFixture.enableInspections(PlaceholderConsistencyInspection::class.java)
        myFixture.addFileToProject("en.yaml", "greeting: \"Hello {name}!\"")
        val file = myFixture.addFileToProject("fr.yaml", "greeting: \"Bonjour {name}!\"")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        val warnings = myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it.startsWith("Placeholder") }
        assertTrue(warnings.isEmpty())
    }

    // YAML — invalid case

    @Test
    fun testYamlMissingPlaceholder() {
        myFixture.enableInspections(PlaceholderConsistencyInspection::class.java)
        myFixture.addFileToProject("en.yaml", "msg: \"Hello {name}, you have {count} messages!\"")
        val file = myFixture.addFileToProject("fr.yaml", "msg: \"Bonjour {name}!\"")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        val warnings = myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it.startsWith("Placeholder") }
        assertTrue(warnings.any { it.contains("{count}") && it.contains("missing") })
    }

    /** A module template declares each file's locale and namespace: the reference is the same namespace's file. */
    private fun templateWarnings(template: String, english: String, french: String): List<String> = run {
        var warnings = emptyList<String>()
        myFixture.runWithConfig(Config(modules = listOf(ModuleConfig(name = "app", pathTemplate = template)))) {
            myFixture.enableInspections(PlaceholderConsistencyInspection::class.java)
            myFixture.addFileToProject(english, """{"msg": "Hello {name}"}""")
            myFixture.addFileToProject(english.replace("common", "other"), """{"msg": "Hello"}""")
            val file = myFixture.addFileToProject(french, """{"msg": "Bonjour {nom}"}""")
            myFixture.configureFromExistingVirtualFile(file.virtualFile)
            warnings = myFixture.doHighlighting().mapNotNull { it.description }.filter { it.startsWith("Placeholder") }
        }
        warnings
    }

    @Test
    fun testFolderPerNamespaceTemplateComparesToItsNamespace() {
        val warnings = templateWarnings("locales/{ns}/{lang}.json", "locales/common/en.json", "locales/common/fr.json")
        assertTrue(warnings.any { it.contains("{name}") }, "$warnings")
    }

    @Test
    fun testFolderPerLocaleTemplateComparesToItsNamespace() {
        val warnings = templateWarnings("locales/{lang}/{ns}.json", "locales/en/common.json", "locales/fr/common.json")
        assertTrue(warnings.any { it.contains("{name}") }, "$warnings")
    }
}

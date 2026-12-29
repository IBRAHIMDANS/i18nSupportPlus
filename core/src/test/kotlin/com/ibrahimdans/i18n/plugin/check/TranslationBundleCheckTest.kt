package com.ibrahimdans.i18n.plugin.check

import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** An export of two locales, `en_GB` and `fr_FR`, holding one of each problem. */
class TranslationBundleCheckTest {

    @TempDir
    lateinit var dir: Path

    private val locale = CoreMessages.locale

    @BeforeEach
    fun english() {
        CoreMessages.locale = { Locale.ENGLISH }
    }

    @AfterEach
    fun restore() {
        CoreMessages.locale = locale
    }

    private fun write(name: String, text: String) {
        val file = dir.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun read(path: Path = dir, namespaces: Set<String> = emptySet()) = TranslationBundle.read(path, Config(), namespaces)

    private val project = mapOf(
        "save" to mapOf("en" to "Save"),
        "mail" to mapOf("en" to "Write to {{email}}"),
        "title" to mapOf("en" to "Account settings"),
        "item_one" to mapOf("en" to "{{count}} item"),
        "item_other" to mapOf("en" to "{{count}} items"),
        "name" to mapOf("en" to "{{name}}"),
        "email" to mapOf("en" to "{{count}} Email"),
    )

    private fun report(used: Set<String> = emptySet()) =
        TranslationBundleCheck.run(read(), project, "en", usedByCode = { keys -> keys.filterTo(HashSet()) { it in used } })

    private fun export() {
        write("en_GB.json", """{"save": "Save", "mail": "Write to {{email}}", "title": "Account settings", "item_one": "{{count}} item", "item_other": "{{count}} items", "name": "{{name}}", "email": "{{count}} Email", "V_2_0-I2065:15991": "Frame"}""")
        write("fr_FR.json", """{"mail": "Écrire à {{value}}", "title": "Account settings", "item_one": "{{count}} élément", "name": "{{name}}", "email": "{{count}} Email", "V_2_0-I2065:15991": "Frame"}""")
    }

    @Test
    fun `each kind of problem is reported once, in its group`() {
        export()

        val problems = report().problems.map { Triple(it.kind, it.locale, it.key) }

        assertEquals(
            listOf(
                Triple(BundleProblemKind.MISSING, "fr_FR", "save"),
                Triple(BundleProblemKind.VARIABLES, "fr_FR", "mail"),
                Triple(BundleProblemKind.PLURALS, "fr_FR", "item_other"),
                Triple(BundleProblemKind.UNTRANSLATED, "fr_FR", "title"),
                Triple(BundleProblemKind.TO_REVIEW, "fr_FR", "V_2_0-I2065:15991"),
                Triple(BundleProblemKind.TO_REVIEW, "fr_FR", "email"),
                Triple(BundleProblemKind.NEW, "en_GB, fr_FR", "V_2_0-I2065:15991"),
            ),
            problems.filterNot { it.third == "item_many" },
        )
    }

    @Test
    fun `a lost variable without braces is reported`() {
        write("fr_FR.json", """{"hi": "Bonjour", "bye": "Au revoir :name"}""")
        val project = mapOf("hi" to mapOf("en" to "Hello :name"), "bye" to mapOf("en" to "Bye :name"))

        val problem = TranslationBundleCheck.run(read(), project, "en", usedByCode = { emptySet() }).problems.single()

        assertEquals(BundleProblemKind.VARIABLES to "hi", problem.kind to problem.key)
        assertTrue(":name" in problem.detail, problem.detail)
    }

    @Test
    fun `a value made only of variables is the same in every language`() {
        write("fr_FR.json", """{"user": ":name", "date": "%date%", "sum": "%sum% / %total%", "mail": ":count Email"}""")
        val project = mapOf(
            "user" to mapOf("en" to ":name"),
            "date" to mapOf("en" to "%date%"),
            "sum" to mapOf("en" to "%sum% / %total%"),
            "mail" to mapOf("en" to ":count Email"),
        )

        val problem = TranslationBundleCheck.run(read(), project, "en", usedByCode = { emptySet() }).problems.single()

        assertEquals(BundleProblemKind.TO_REVIEW to "mail", problem.kind to problem.key)
    }

    @Test
    fun `the variables of a text are read whole`() {
        assertEquals(setOf("%date%", "{{n}}", "%d"), TranslationBundleCheck.variablesOf("%date%: {{n}}, %d"))
    }

    @Test
    fun `a new key says whether the code uses it yet`() {
        export()

        assertEquals("Not used by the code yet", report().problems.single { it.kind == BundleProblemKind.NEW }.detail)
        assertEquals("", report(used = setOf("V_2_0-I2065:15991")).problems.single { it.kind == BundleProblemKind.NEW }.detail)
    }

    @Test
    fun `a key renamed on the platform is found by its reference text, and no longer missing`() {
        write("en_GB.json", """{"logIn_title": "Log in", "save": "Save", "mail": "Write to {{email}}"}""")
        write("fr_FR.json", """{"logIn_title": "Connexion", "save": "Enregistrer", "mail": "Écrire à {{email}}"}""")
        val project = mapOf(
            "login.title" to mapOf("en" to "Log in", "fr" to "Se connecter"),
            "save" to mapOf("en" to "Save"),
            "mail" to mapOf("en" to "Write to {{email}}"),
        )
        val bundle = read()

        val report = TranslationBundleCheck.run(bundle, project, "en", usedByCode = { emptySet() })
        val plan = TranslationBundleImport.plan(bundle, project, report)

        assertEquals(listOf(Triple(BundleProblemKind.RENAMED, "logIn_title", "login.title")), report.problems.map { Triple(it.kind, it.key, it.previousKey) })
        assertEquals(
            listOf(BundleRename("login.title", "logIn_title", listOf(ImportEntry("logIn_title", "fr", "Connexion", current = "Se connecter")))),
            plan.renames,
        )
        assertEquals(emptyList<ImportEntry>(), plan.newKeys)
    }

    @Test
    fun `a new key is imported with its reference text, and an edited source apart`() {
        write("en_GB.json", """{"save": "Save now", "archive": "Archive"}""")
        write("fr_FR.json", """{"save": "Enregistrer", "archive": "Archiver"}""")
        val project = mapOf("save" to mapOf("en" to "Save", "fr" to "Enregistrer"))
        val bundle = read()

        val report = TranslationBundleCheck.run(bundle, project, "en", usedByCode = { emptySet() })
        val plan = TranslationBundleImport.plan(bundle, project, report)

        assertEquals(listOf(ImportEntry("archive", "en", "Archive", null), ImportEntry("archive", "fr", "Archiver", null)), plan.newKeys)
        assertEquals(listOf(ImportEntry("save", "en", "Save now", current = "Save")), plan.sourceChanges)
        assertEquals(emptyList<ImportEntry>(), plan.updates)
    }

    @Test
    fun `a key of a file named freely is attached to the only namespace holding it`() {
        write("fr/web.json", """{"save": "Enregistrer", "title": "Titre", "new": "Nouveau"}""")
        val projectKeys = setOf("common:save", "common:title", "admin:title")

        val bundle = read(namespaces = setOf("common", "admin")).attachedTo(projectKeys)

        assertEquals(setOf("common:save", "title", "new"), bundle.translations.keys)
    }

    @Test
    fun `a new locale is spelled as the project spells its own`() {
        assertEquals(mapOf("de_DE" to "de"), TranslationBundleImport.newLocaleNames(listOf("de_DE"), listOf("en", "fr")))
        assertEquals(mapOf("de_DE" to "de-DE"), TranslationBundleImport.newLocaleNames(listOf("de_DE"), listOf("en-GB")))
        assertEquals(mapOf("pt_BR" to "pt_BR", "pt_PT" to "pt_PT"), TranslationBundleImport.newLocaleNames(listOf("pt_BR", "pt_PT"), listOf("en")))
    }

    @Test
    fun `the locale is the outermost folder's, then the file's, and only a namespace of the project is one`() {
        write("fr/locales/en.json", """{"a": "1"}""")
        write("de/common.json", """{"b": "2"}""")
        write("es/web-app.json", """{"c": "3"}""")
        write("notes.json", """{"d": "4"}""")
        write("it.json", "{")

        val bundle = read(namespaces = setOf("common"))

        assertEquals(mapOf("a" to mapOf("fr" to "1"), "common:b" to mapOf("de" to "2"), "c" to mapOf("es" to "3")), bundle.translations)
        assertEquals(listOf("it.json", "notes.json"), bundle.unread)
    }

    @Test
    fun `a zip is read as a folder is`() {
        val zip = dir.resolve("export.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use { out ->
            for ((name, text) in listOf("fr_FR.json" to """{"save": "Enregistrer"}""", "__MACOSX/fr_FR.json" to "x", "README.md" to "x")) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }

        val bundle = read(zip)

        assertEquals(mapOf("save" to mapOf("fr_FR" to "Enregistrer")), bundle.translations)
        assertEquals(emptyList<String>(), bundle.unread)
    }

    @Test
    fun `the report keeps a text in its cell`() {
        val report = BundleReport("en", listOf("fr"), listOf(BundleProblem(BundleProblemKind.UNTRANSLATED, listOf("fr"), "a", "x | <b>y</b>\nz", "=1+1")))

        assertTrue("| fr | a | x \\| &lt;b>y&lt;/b><br>z | =1+1 |  |" in report.toMarkdown(), report.toMarkdown())
        assertTrue("## Not translated (1)" in report.toMarkdown())
        assertEquals("Not translated,fr,a,\"x | <b>y</b>\nz\",'=1+1,", report.toCsv().substringAfter("\r\n"))
    }

    @Test
    fun `only the values without a problem are imported, into the project's own locales`() {
        write("en_GB.json", """{"save": "Keep"}""")
        write("fr_FR.json", """{"save": "Enregistrer", "mail": "Écrire à {{value}}", "title": "Réglages", "item_many": "{{count}} d'éléments", "figma": "Frame"}""")
        write("de.json", """{"save": "Speichern"}""")
        val project = project + ("title" to mapOf("en" to "Account settings", "fr" to "Paramètres"))
        val bundle = read()

        val plan = TranslationBundleImport.plan(bundle, project, TranslationBundleCheck.run(bundle, project, "en", usedByCode = { emptySet() }))

        assertEquals(
            listOf(
                ImportEntry("item_many", "fr", "{{count}} d'éléments", current = null),
                ImportEntry("save", "fr", "Enregistrer", current = null),
                ImportEntry("title", "fr", "Réglages", current = "Paramètres"),
            ),
            plan.updates,
        )
        // `figma` has no reference text in the export: no key is created without one.
        assertEquals(emptyList<ImportEntry>(), plan.newKeys)
        assertEquals(listOf(ImportEntry("save", "en", "Keep", current = "Save")), plan.sourceChanges)
        assertEquals(listOf(BundleNewLocale("de", "de", listOf(ImportEntry("save", "de", "Speichern", null)))), plan.newLocales)
        assertEquals(emptyList<String>(), plan.ignoredColumns)
    }

    @Test
    fun `two regions of a language are not both written into it`() {
        write("fr_FR.json", """{"save": "Enregistrer"}""")
        write("fr_CA.json", """{"save": "Sauvegarder"}""")
        val project = mapOf("save" to mapOf("en" to "Save", "fr" to "Garder"))
        val bundle = read()

        val plan = TranslationBundleImport.plan(bundle, project, TranslationBundleCheck.run(bundle, project, "en", usedByCode = { emptySet() }))

        assertEquals(emptyList<ImportEntry>(), plan.updates)
        assertEquals(emptyList<BundleNewLocale>(), plan.newLocales)
        assertEquals(listOf("fr_CA", "fr_FR"), plan.ignoredColumns)
    }

    @Test
    fun `a damaged text is named with what it should read, and left out of the import`() {
        write("fr.json", """{"save": "TÃ©lÃ©charger", "title": "Compte"}""")
        val exported = read()
        val report = TranslationBundleCheck.run(exported, mapOf("save" to mapOf("en" to "Save", "fr" to ""), "title" to mapOf("en" to "Account")), "en", { emptySet() })

        val damaged = report.problems.single { it.kind == BundleProblemKind.DAMAGED }
        assertEquals("save" to "Should read 'Télécharger'", damaged.key to damaged.detail)
        val plan = TranslationBundleImport.plan(exported, mapOf("save" to mapOf("en" to "Save", "fr" to ""), "title" to mapOf("en" to "Account")), report)
        assertEquals(listOf("title"), plan.updates.map { it.key })
    }
}

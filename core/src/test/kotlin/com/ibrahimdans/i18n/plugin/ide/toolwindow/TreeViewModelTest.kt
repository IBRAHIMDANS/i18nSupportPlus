package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Locale

class TreeViewModelTest {

    private val viewModel = TreeViewModel()

    @BeforeEach
    fun setUp() {
        // The default group's label is asserted in English.
        CoreMessages.locale = { Locale.ENGLISH }
    }

    @AfterEach
    fun tearDown() {
        CoreMessages.locale = Locale::getDefault
    }

    @Test
    fun `loadTranslations returns empty root when no translations exist`() {
        val data = emptyMap<String, Map<String, String>>()

        val root = viewModel.buildTree(data, Config())

        assertEquals("root", root.key)
        assertEquals("", root.fullPath)
        assertTrue(root.children.isEmpty())
    }

    @Test
    fun `loadTranslations builds single-level keys`() {
        val data = mapOf(
            "greeting" to mapOf("en" to "Hello", "fr" to "Bonjour"),
            "farewell" to mapOf("en" to "Goodbye", "fr" to "Au revoir")
        )

        val root = viewModel.buildTree(data, Config())

        assertEquals(2, root.children.size)
        assertTrue(root.children.containsKey("greeting"))
        assertTrue(root.children.containsKey("farewell"))

        val greeting = root.children["greeting"]!!
        assertTrue(greeting.isLeaf)
        assertEquals("greeting", greeting.fullPath)
        assertEquals("Hello", greeting.values["en"])
        assertEquals("Bonjour", greeting.values["fr"])
    }

    @Test
    fun `loadTranslations builds nested hierarchical tree`() {
        val data = mapOf(
            "common.buttons.save" to mapOf("en" to "Save"),
            "common.buttons.cancel" to mapOf("en" to "Cancel"),
            "common.title" to mapOf("en" to "App")
        )

        val root = viewModel.buildTree(data, Config())

        // root -> common -> buttons -> save, cancel
        //                -> title
        val common = root.children["common"]!!
        assertFalse(common.isLeaf)
        assertEquals("common", common.fullPath)
        assertEquals(2, common.children.size)

        val buttons = common.children["buttons"]!!
        assertFalse(buttons.isLeaf)
        assertEquals("common.buttons", buttons.fullPath)
        assertEquals(2, buttons.children.size)

        val save = buttons.children["save"]!!
        assertTrue(save.isLeaf)
        assertEquals("common.buttons.save", save.fullPath)
        assertEquals("Save", save.values["en"])

        val cancel = buttons.children["cancel"]!!
        assertTrue(cancel.isLeaf)
        assertEquals("common.buttons.cancel", cancel.fullPath)
        assertEquals("Cancel", cancel.values["en"])

        val title = common.children["title"]!!
        assertTrue(title.isLeaf)
        assertEquals("common.title", title.fullPath)
        assertEquals("App", title.values["en"])
    }

    @Test
    fun `loadTranslations preserves multiple locale values on leaf nodes`() {
        val data = mapOf(
            "nav.home" to mapOf("en" to "Home", "fr" to "Accueil", "de" to "Startseite")
        )

        val root = viewModel.buildTree(data, Config())
        val home = root.children["nav"]!!.children["home"]!!

        assertEquals(3, home.values.size)
        assertEquals("Home", home.values["en"])
        assertEquals("Accueil", home.values["fr"])
        assertEquals("Startseite", home.values["de"])
    }

    // --- namespace grouping ---

    @Test
    fun `loadTranslations groups keys under their namespace`() {
        val data = mapOf(
            "common:actions.save" to mapOf("en" to "Save"),
            "common:appName" to mapOf("en" to "App"),
            "dashboard:title" to mapOf("en" to "Dashboard")
        )

        val root = viewModel.buildTree(data, Config())

        assertEquals(setOf("common", "dashboard"), root.children.keys)
        val common = root.children.getValue("common")
        assertEquals(NamespaceFilter.Named("common"), common.namespace)
        assertEquals("common:", common.fullPath)
        assertFalse(common.isLeaf)
        // Keys hang below the group without their prefix, but keep the full key as path.
        assertEquals(setOf("actions", "appName"), common.children.keys)
        assertEquals("common:actions", common.children.getValue("actions").fullPath)
        assertEquals("common:actions.save", common.children.getValue("actions").children.getValue("save").fullPath)
        assertEquals("common:appName", common.children.getValue("appName").fullPath)
        assertNull(common.children.getValue("appName").namespace)
    }

    @Test
    fun `loadTranslations puts prefix-less keys in a default group when namespaces exist`() {
        val data = mapOf(
            "common:appName" to mapOf("en" to "App"),
            "greeting" to mapOf("en" to "Hello")
        )

        val root = viewModel.buildTree(data, Config())

        // Config() names a single default namespace, so the group says which one.
        val default = root.children.getValue("translation (default)")
        assertEquals(NamespaceFilter.Default, default.namespace)
        assertEquals(setOf("greeting"), default.children.keys)
        assertEquals("greeting", default.children.getValue("greeting").fullPath)
    }

    @Test
    fun `the default group comes first, the other groups and keys by name`() {
        val data = mapOf(
            "navigation:menu" to mapOf("en" to "Menu"),
            "auth:login" to mapOf("en" to "Log in"),
            "greeting" to mapOf("en" to "Hello"),
            "auth:errors" to mapOf("en" to "Errors"),
        )

        val root = viewModel.buildTree(data, Config())

        assertEquals(listOf("translation (default)", "auth", "navigation"), viewModel.orderedChildren(root).map { it.key })
        assertEquals(listOf("errors", "login"), viewModel.orderedChildren(root.children.getValue("auth")).map { it.key })
    }

    @Test
    fun `loadTranslations does not group a single default namespace`() {
        val data = mapOf(
            "menu.home" to mapOf("en" to "Home"),
            "greeting" to mapOf("en" to "Hello")
        )

        val root = viewModel.buildTree(data, Config())

        assertEquals(setOf("menu", "greeting"), root.children.keys)
        assertTrue(root.children.values.all { it.namespace == null })
    }

    @Test
    fun `describeTree aggregates completeness on the namespace group`() {
        val data = mapOf(
            "common:actions.save" to mapOf("en" to "Save", "fr" to "Enregistrer"),
            "common:actions.cancel" to mapOf("en" to "Cancel"),
            "common:appName" to mapOf("en" to "App", "fr" to "App")
        )

        val root = viewModel.buildTree(data, Config())
        val statuses = viewModel.describeTree(root, listOf("en", "fr"))

        val common = statuses.getValue("common:")
        assertEquals(KeyStatus.MISSING, common.status)
        assertEquals(NodeCompleteness(complete = 2, total = 3), common.completeness)
        assertTrue(common.localeStates.isEmpty())
    }

    @Test
    fun `describeTree counts a plural group as one key`() {
        val data = mapOf(
            "dashboard:stats.count_one" to mapOf("en" to "{{count}} user", "fr" to "{{count}} utilisateur"),
            "dashboard:stats.count_other" to mapOf("en" to "{{count}} users", "fr" to "{{count}} utilisateurs"),
            "dashboard:stats.label" to mapOf("en" to "Users", "fr" to "Utilisateurs")
        )

        val statuses = viewModel.describeTree(viewModel.buildTree(data, Config()), listOf("en", "fr"))

        assertEquals(NodeCompleteness(complete = 2, total = 2), statuses.getValue("dashboard:stats").completeness)
        assertEquals(NodeCompleteness(complete = 2, total = 2), statuses.getValue("dashboard:").completeness)
    }

    @Test
    fun `describeTree reads a plural group as translated by any of its forms`() {
        // ru has few and many, en has not: each language holds the group with its own categories.
        val data = mapOf(
            "item_one" to mapOf("en" to "item", "ru" to "предмет"),
            "item_few" to mapOf("ru" to "предмета"),
            "item_many" to mapOf("ru" to "предметов"),
            "item_other" to mapOf("en" to "items", "ru" to "предмета")
        )

        val root = viewModel.describeTree(viewModel.buildTree(data, Config()), listOf("en", "ru")).getValue("")

        assertEquals(NodeCompleteness(complete = 1, total = 1), root.completeness)
    }

    @Test
    fun `describeTree reports a plural group no locale form of which is filled as incomplete`() {
        val data = mapOf(
            "item_one" to mapOf("en" to "item", "fr" to ""),
            "item_other" to mapOf("en" to "items")
        )

        val root = viewModel.describeTree(viewModel.buildTree(data, Config()), listOf("en", "fr")).getValue("")

        assertEquals(NodeCompleteness(complete = 0, total = 1), root.completeness)
    }

    /** `en-GB` inherits from `en` (#767): the tree counts it as *Stats* does, not as missing. */
    @Test
    fun `describeTree reads a key a regional locale inherits as translated, like the Stats view`() {
        val data = mapOf(
            "save" to mapOf("en" to "Save", "en-GB" to "Save", "fr" to "Enregistrer"),
            "color" to mapOf("en" to "Color", "fr" to "Couleur"),
            "cancel" to mapOf("en" to "Cancel", "fr" to "Annuler", "en-GB" to ""),
            "item_one" to mapOf("en" to "{{count}} item", "fr" to "{{count}} article"),
            "item_other" to mapOf("en" to "{{count}} items", "fr" to "{{count}} articles"),
        )
        val locales = listOf("en", "en-GB", "fr")
        val parent = Config()::parentLocale

        val statuses = viewModel.describeTree(viewModel.buildTree(data, Config()), locales, parent)
        val stats = TranslationCoverage.analyze(data, locales, parent).single { it.locale == "en-GB" }

        assertEquals(LocaleState.INHERITED, statuses.getValue("color").localeStates["en-GB"], "inherited from en")
        assertEquals(LocaleState.PRESENT, statuses.getValue("save").localeStates["en-GB"], "its own value, even equal to en's")
        assertEquals(KeyStatus.COMPLETE, statuses.getValue("color").status, "an inherited key is translated")
        assertEquals(KeyStatus.EMPTY, statuses.getValue("cancel").status, "a blank en-GB value is its own, not inherited")
        // save, color and item are complete everywhere; cancel is blank in en-GB.
        assertEquals(NodeCompleteness(3, 4), statuses.getValue("").completeness)
        assertEquals(stats.translated, statuses.getValue("").completeness.complete, "the badge matches Stats for en-GB")

        val flat = viewModel.describeTree(viewModel.buildTree(data, Config()), locales)
        assertEquals(KeyStatus.MISSING, flat.getValue("color").status, "without a parent, en-GB lacks color")
    }

    @Test
    fun `a regional locale whose language has no file inherits nothing`() {
        val data = mapOf("save" to mapOf("en" to "Save"))

        val statuses = viewModel.describeTree(viewModel.buildTree(data, Config()), listOf("en", "pt-BR"), Config()::parentLocale)

        assertEquals(LocaleState.MISSING, statuses.getValue("save").localeStates["pt-BR"], "no pt to read from")
        assertEquals(KeyStatus.MISSING, statuses.getValue("save").status)
    }

    @Test
    fun `describeTree gives each namespace the totals of the Stats view`() {
        val data = mapOf(
            "dashboard:title" to mapOf("en" to "Dashboard", "fr" to "Tableau de bord"),
            "dashboard:stats.users.count" to mapOf("en" to "{{count}} users", "fr" to "{{count}} utilisateurs"),
            "dashboard:stats.users.count_one" to mapOf("en" to "{{count}} user", "fr" to "{{count}} utilisateur"),
            "dashboard:stats.users.count_other" to mapOf("en" to "{{count}} users", "fr" to "{{count}} utilisateurs"),
            "dashboard:notifications.unread_one" to mapOf("en" to "{{count}} unread"),
            "dashboard:notifications.unread_other" to mapOf("en" to "{{count}} unread"),
            "common:save" to mapOf("en" to "Save", "fr" to "Enregistrer")
        )
        val locales = listOf("en", "fr")

        val statuses = viewModel.describeTree(viewModel.buildTree(data, Config()), locales)
        val report = TranslationCoverage.report(data)

        for (namespace in report.namespaces) {
            val group = namespace.group as NamespaceFilter.Named
            val completeness = statuses.getValue(group.name + ":").completeness
            assertEquals(namespace.total, completeness.total, group.name)
            // Here every key translated in fr is translated in en too: the least translated locale gives the count.
            val translatedEverywhere = locales.minOf { namespace.of(it)!!.translated }
            assertEquals(translatedEverywhere, completeness.complete, group.name)
        }
    }

    @Test
    fun `filter keeps the namespace group of a matching key`() {
        val data = mapOf(
            "common:actions.save" to mapOf("en" to "Save"),
            "dashboard:title" to mapOf("en" to "Dashboard")
        )

        val root = viewModel.buildTree(data, Config())
        val filtered = viewModel.filter("save", root)

        assertEquals(setOf("common"), filtered.children.keys)
        val common = filtered.children.getValue("common")
        assertEquals(NamespaceFilter.Named("common"), common.namespace)
        assertEquals(setOf("actions"), common.children.keys)
    }

    @Test
    fun `filter finds a key by the text its value shows once filled in`() {
        val data = mapOf("greeting" to mapOf("en" to "Hello {{name}}, welcome"), "bye" to mapOf("en" to "Bye {{name}}"))

        assertEquals(setOf("greeting"), viewModel.filter("Hello Mary", viewModel.buildTree(data, Config())).children.keys)
    }

    // --- getMissingKeys tests ---

    @Test
    fun `getMissingKeys returns empty set when all locales are present`() {
        val root = TranslationNode(
            key = "root", fullPath = "", values = emptyMap(),
            children = mutableMapOf(
                "hello" to TranslationNode(
                    key = "hello", fullPath = "hello",
                    values = mapOf("en" to "Hello", "fr" to "Bonjour"),
                    isLeaf = true
                )
            )
        )

        val missing = viewModel.getMissingKeys(root, listOf("en", "fr"))
        assertTrue(missing.isEmpty())
    }

    @Test
    fun `getMissingKeys detects key missing in one locale`() {
        val root = TranslationNode(
            key = "root", fullPath = "", values = emptyMap(),
            children = mutableMapOf(
                "hello" to TranslationNode(
                    key = "hello", fullPath = "hello",
                    values = mapOf("en" to "Hello"),
                    isLeaf = true
                )
            )
        )

        val missing = viewModel.getMissingKeys(root, listOf("en", "fr"))
        assertEquals(setOf("hello"), missing)
    }

    @Test
    fun `getMissingKeys detects multiple missing keys in nested tree`() {
        val root = TranslationNode(
            key = "root", fullPath = "", values = emptyMap(),
            children = mutableMapOf(
                "common" to TranslationNode(
                    key = "common", fullPath = "common", values = emptyMap(),
                    children = mutableMapOf(
                        "save" to TranslationNode(
                            key = "save", fullPath = "common.save",
                            values = mapOf("en" to "Save", "fr" to "Sauvegarder"),
                            isLeaf = true
                        ),
                        "delete" to TranslationNode(
                            key = "delete", fullPath = "common.delete",
                            values = mapOf("en" to "Delete"),
                            isLeaf = true
                        )
                    )
                ),
                "title" to TranslationNode(
                    key = "title", fullPath = "title",
                    values = mapOf("fr" to "Titre"),
                    isLeaf = true
                )
            )
        )

        val missing = viewModel.getMissingKeys(root, listOf("en", "fr"))
        assertEquals(setOf("common.delete", "title"), missing)
    }

    @Test
    fun `getMissingKeys ignores non-leaf nodes`() {
        val root = TranslationNode(
            key = "root", fullPath = "", values = emptyMap(),
            children = mutableMapOf(
                "section" to TranslationNode(
                    key = "section", fullPath = "section",
                    values = emptyMap(), // branch node, no values — should NOT be flagged
                    isLeaf = false,
                    children = mutableMapOf(
                        "item" to TranslationNode(
                            key = "item", fullPath = "section.item",
                            values = mapOf("en" to "Item", "fr" to "Element"),
                            isLeaf = true
                        )
                    )
                )
            )
        )

        val missing = viewModel.getMissingKeys(root, listOf("en", "fr"))
        assertTrue(missing.isEmpty())
    }

    @Test
    fun `getMissingKeys with empty locales list returns empty set`() {
        val root = TranslationNode(
            key = "root", fullPath = "", values = emptyMap(),
            children = mutableMapOf(
                "key" to TranslationNode(
                    key = "key", fullPath = "key",
                    values = mapOf("en" to "Value"),
                    isLeaf = true
                )
            )
        )

        val missing = viewModel.getMissingKeys(root, emptyList())
        assertTrue(missing.isEmpty())
    }

    @Test
    fun `getMissingKeys detects leaf with no values at all`() {
        val root = TranslationNode(
            key = "root", fullPath = "", values = emptyMap(),
            children = mutableMapOf(
                "orphan" to TranslationNode(
                    key = "orphan", fullPath = "orphan",
                    values = emptyMap(),
                    isLeaf = true
                )
            )
        )

        val missing = viewModel.getMissingKeys(root, listOf("en"))
        assertEquals(setOf("orphan"), missing)
    }

    // --- localeStates tests ---

    @Test
    fun `localeStates reports one state per locale, in the order given`() {
        val leaf = leaf("hello", mapOf("en" to "Hello", "fr" to "", "de" to "Hallo"))

        val states = viewModel.localeStates(leaf, listOf("en", "fr", "de", "es"))

        assertEquals(listOf("en", "fr", "de", "es"), states.keys.toList())
        assertEquals(LocaleState.PRESENT, states["en"])
        assertEquals(LocaleState.EMPTY, states["fr"])
        assertEquals(LocaleState.PRESENT, states["de"])
        assertEquals(LocaleState.MISSING, states["es"])
    }

    @Test
    fun `localeStates treats a whitespace-only value as empty`() {
        val states = viewModel.localeStates(leaf("hello", mapOf("en" to "   ")), listOf("en"))

        assertEquals(LocaleState.EMPTY, states["en"])
    }

    @Test
    fun `localeStates appends locales the key carries but the project did not discover`() {
        val states = viewModel.localeStates(leaf("hello", mapOf("en" to "Hello", "it" to "Ciao")), listOf("en"))

        assertEquals(listOf("en", "it"), states.keys.toList())
        assertEquals(LocaleState.PRESENT, states["it"])
    }

    @Test
    fun `localeStates returns nothing for a branch node`() {
        val branch = TranslationNode(key = "menu", fullPath = "menu", values = emptyMap())

        assertTrue(viewModel.localeStates(branch, listOf("en", "fr")).isEmpty())
    }

    // --- describeTree tests ---

    @Test
    fun `describeTree marks a leaf complete when every locale carries a value`() {
        val root = rootOf(leaf("hello", mapOf("en" to "Hello", "fr" to "Bonjour")))

        val status = viewModel.describeTree(root, listOf("en", "fr")).getValue("hello")

        assertEquals(KeyStatus.COMPLETE, status.status)
        assertEquals(NodeCompleteness(1, 1), status.completeness)
    }

    @Test
    fun `describeTree marks a leaf missing when a locale has no entry`() {
        val root = rootOf(leaf("hello", mapOf("en" to "Hello")))

        val status = viewModel.describeTree(root, listOf("en", "fr")).getValue("hello")

        assertEquals(KeyStatus.MISSING, status.status)
        assertEquals(NodeCompleteness(0, 1), status.completeness)
    }

    @Test
    fun `describeTree marks a leaf empty when a locale has a blank value`() {
        val root = rootOf(leaf("hello", mapOf("en" to "Hello", "fr" to "")))

        val status = viewModel.describeTree(root, listOf("en", "fr")).getValue("hello")

        assertEquals(KeyStatus.EMPTY, status.status)
        assertEquals(NodeCompleteness(0, 1), status.completeness)
    }

    @Test
    fun `describeTree gives a missing locale precedence over an empty one`() {
        val root = rootOf(leaf("hello", mapOf("en" to "")))

        val status = viewModel.describeTree(root, listOf("en", "fr")).getValue("hello")

        assertEquals(KeyStatus.MISSING, status.status)
    }

    @Test
    fun `describeTree counts completeness on a branch node`() {
        val root = rootOf(
            TranslationNode(
                key = "menu", fullPath = "menu", values = emptyMap(),
                children = mutableMapOf(
                    "home" to leaf("home", mapOf("en" to "Home", "fr" to "Accueil"), "menu.home"),
                    "about" to leaf("about", mapOf("en" to "About", "fr" to "À propos"), "menu.about"),
                    "help" to leaf("help", mapOf("en" to "Help"), "menu.help")
                )
            )
        )

        val statuses = viewModel.describeTree(root, listOf("en", "fr"))

        val menu = statuses.getValue("menu")
        assertEquals(NodeCompleteness(2, 3), menu.completeness)
        assertEquals(66, menu.completeness.percent)
        assertFalse(menu.completeness.isComplete)
        // A branch carries no per-locale badge: only its keys do.
        assertTrue(menu.localeStates.isEmpty())
    }

    @Test
    fun `describeTree propagates the worst descendant status up the branches`() {
        val root = rootOf(
            TranslationNode(
                key = "menu", fullPath = "menu", values = emptyMap(),
                children = mutableMapOf(
                    "ok" to leaf("ok", mapOf("en" to "Ok", "fr" to "Ok"), "menu.ok"),
                    "blank" to leaf("blank", mapOf("en" to "X", "fr" to " "), "menu.blank")
                )
            ),
            TranslationNode(
                key = "footer", fullPath = "footer", values = emptyMap(),
                children = mutableMapOf(
                    "gone" to leaf("gone", mapOf("en" to "Gone"), "footer.gone")
                )
            )
        )

        val statuses = viewModel.describeTree(root, listOf("en", "fr"))

        assertEquals(KeyStatus.EMPTY, statuses.getValue("menu").status)
        assertEquals(KeyStatus.MISSING, statuses.getValue("footer").status)
        // The root aggregates both: the worst one wins.
        assertEquals(KeyStatus.MISSING, statuses.getValue("").status)
        assertEquals(NodeCompleteness(1, 3), statuses.getValue("").completeness)
    }

    @Test
    fun `describeTree counts a node that is both a key and a branch`() {
        val menu = TranslationNode(
            key = "menu", fullPath = "menu",
            values = mapOf("en" to "Menu"),
            isLeaf = true,
            children = mutableMapOf(
                "home" to leaf("home", mapOf("en" to "Home", "fr" to "Accueil"), "menu.home")
            )
        )

        val statuses = viewModel.describeTree(rootOf(menu), listOf("en", "fr"))

        val status = statuses.getValue("menu")
        assertEquals(KeyStatus.MISSING, status.status)
        // Its own key counts alongside its children's.
        assertEquals(NodeCompleteness(1, 2), status.completeness)
        assertEquals(LocaleState.MISSING, status.localeStates["fr"])
    }

    @Test
    fun `describeTree reports an empty tree as complete`() {
        val statuses = viewModel.describeTree(
            TranslationNode(key = "root", fullPath = "", values = emptyMap()),
            listOf("en", "fr")
        )

        val root = statuses.getValue("")
        assertEquals(KeyStatus.COMPLETE, root.status)
        assertEquals(NodeCompleteness(0, 0), root.completeness)
        assertEquals(100, root.completeness.percent)
        assertTrue(root.completeness.isComplete)
    }

    @Test
    fun `describeTree describes every node of the tree`() {
        val root = rootOf(
            TranslationNode(
                key = "common", fullPath = "common", values = emptyMap(),
                children = mutableMapOf(
                    "save" to leaf("save", mapOf("en" to "Save"), "common.save")
                )
            )
        )

        val statuses = viewModel.describeTree(root, listOf("en"))

        assertEquals(setOf("", "common", "common.save"), statuses.keys)
    }

    // --- helpers ---

    private fun leaf(key: String, values: Map<String, String>, fullPath: String = key) =
        TranslationNode(key = key, fullPath = fullPath, values = values, isLeaf = true)

    private fun rootOf(vararg children: TranslationNode) = TranslationNode(
        key = "root", fullPath = "", values = emptyMap(),
        children = children.associateBy { it.key }.toMutableMap()
    )
}

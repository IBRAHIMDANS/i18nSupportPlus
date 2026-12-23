package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.ide.settings.rules.EditorRuleState
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.project.Project
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JSpinner
import javax.swing.JTextField

/**
 * Finds the component named [name] anywhere under [root].
 *
 * The settings panel names every control after its bundle label, which is how the UI test
 * drives it. These tests hold that convention from the outside — it has to survive the
 * split of the two tables into master-detail forms.
 */
private fun findByName(root: Component, name: String): Component? {
    if (root.name == name) return root
    if (root !is Container) return null
    return root.components.firstNotNullOfOrNull { findByName(it, name) }
}

private fun requireByName(root: Component, key: String): Component {
    val label = PluginBundle.getMessage(key)
    val component = findByName(root, label)
    assertNotNull(component, "no component named '$label' (key $key)")
    return component!!
}

/**
 * Fails when the Add/Remove row is wider than the panel that has to hold it.
 *
 * `ListEditorPanel` puts its list and that row in a panel it hands to `BorderLayout.WEST`, and
 * BorderLayout gives a WEST child exactly its *preferred* width — never more. A preferred width
 * fixed without looking at the row therefore clips it, and the second button is the one that
 * loses: *Remove module* reaches the screen as "Remove m…".
 *
 * Asserted here because nothing else can catch it. No test renders a Swing component, so the
 * defect shipped invisible to the suite; and both labels are translated, so a width that happens
 * to fit in English still clips in a language whose words are longer.
 */
private fun assertButtonRowFits(root: Component, addButtonName: String) {
    val add = findByName(root, addButtonName)
    assertNotNull(add, "no add button named '$addButtonName'")
    val row = (add as JButton).parent
    val master = row.parent

    assertTrue(
        master.preferredSize.width >= row.preferredSize.width,
        "the list panel is ${master.preferredSize.width}px wide for a ${row.preferredSize.width}px " +
            "button row: BorderLayout.WEST clips the difference"
    )
}

/**
 * Fails when an editor panel is pinned narrower than the form it has to hold.
 *
 * Both editors set `preferredSize = Dimension(700, …)` on themselves while their content — the
 * item list, the gap and the detail form — is laid out to whatever it actually needs. Anything
 * past 700px is not scrolled, it is simply cut off the right edge, which is how the field
 * comments reach the screen mid-sentence.
 */
private fun assertFormIsNotSqueezed(panel: javax.swing.JPanel, name: String) {
    val editor = panel.components.filterIsInstance<ListEditorPanel<*>>().single()
    assertTrue(
        panel.preferredSize.width >= editor.preferredSize.width,
        "$name is pinned to ${panel.preferredSize.width}px for content that needs " +
            "${editor.preferredSize.width}px: the difference is cut off, not scrolled"
    )
}

class ModulesEditorPanelTest {

    private val project = mockk<Project>()

    @AfterEach
    fun tearDown() = unmockkAll()

    private fun panelWith(vararg modules: ModuleConfig): Pair<Settings, ModulesEditorPanel> {
        every { project.basePath } returns null
        val settings = Settings()
        settings.modules.addAll(modules)
        return settings to ModulesEditorPanel(settings, project)
    }

    @Test
    fun testEveryFieldIsNamedAfterItsBundleLabel() {
        val (_, panel) = panelWith(ModuleConfig(name = "frontend"))

        listOf(
            "settings.modules.name",
            "settings.modules.rootDirectory",
            "settings.modules.pathTemplate",
            "settings.modules.fileTemplate",
            "settings.modules.keyTemplate",
            "settings.modules.referenceLocale",
            "settings.modules.preset",
            "settings.modules.resolution"
        ).forEach { key -> requireByName(panel, key) }
    }

    @Test
    fun testThePresetIsPickedFromAListInsteadOfTyped() {
        val (_, panel) = panelWith(ModuleConfig(name = "frontend"))

        val preset = requireByName(panel, "settings.modules.preset")

        assertTrue(preset is JComboBox<*>, "the framework preset must be a combo box")
        assertTrue((preset as JComboBox<*>).itemCount > 1, "the combo must offer the known frameworks")
    }

    @Test
    fun testEditingAFieldReplacesTheModuleRatherThanMutatingIt() {
        val original = ModuleConfig(name = "frontend")
        val (settings, panel) = panelWith(original)

        (requireByName(panel, "settings.modules.name") as JTextField).text = "admin"

        assertEquals("admin", settings.modules[0].name)
        // Configurable snapshots the module list by copying the list, not its elements: an
        // in-place edit would be invisible to isModified and Apply would stay grey.
        assertEquals("frontend", original.name)
    }

    @Test
    fun testTheReferenceLocaleIsEditableFromTheForm() {
        val (settings, panel) = panelWith(ModuleConfig(name = "frontend"))

        (requireByName(panel, "settings.modules.referenceLocale") as JTextField).text = "fr"

        assertEquals("fr", settings.modules[0].referenceLocale)
    }

    @Test
    fun testTheCallTemplateIsEditableAndValidated() {
        val (settings, panel) = panelWith(ModuleConfig(name = "frontend"))
        val field = requireByName(panel, "settings.modules.callTemplate") as JTextField
        val problem = requireByName(panel, "settings.modules.callTemplate.invalid")

        field.text = "translate({key})"
        assertEquals("translate({key})", settings.modules[0].callTemplate)
        assertFalse(problem.isVisible, "a template holding one {key} is valid")

        field.text = "translate()"
        assertTrue(problem.isVisible, "a template without {key} must be flagged")
    }

    @Test
    fun testTheModuleFormIsNotSqueezed() {
        assertFormIsNotSqueezed(panelWith(ModuleConfig(name = "frontend")).second, "the modules editor")
    }

    @Test
    fun testTheModuleButtonsAreNotClipped() {
        assertButtonRowFits(panelWith().second, "modules.add")
    }

    @Test
    fun testANewModuleComesWithATemplateRatherThanEmpty() {
        val (settings, panel) = panelWith()

        val addButton = findByName(panel, "modules.add")
        assertNotNull(addButton, "the modules list must keep its add button")
        (addButton as JButton).doClick()

        assertEquals(1, settings.modules.size)
        assertTrue(settings.modules[0].name.isNotBlank(), "a new module must be named")
        assertTrue(settings.modules[0].pathTemplate.isNotBlank(), "a new module must show the expected template")
    }

    /** The page as it shows when `i18n-check.json` lists the modules. */
    private fun panelHeldByFile(vararg modules: ModuleConfig, edit: (() -> Unit)? = null): Pair<Settings, ModulesEditorPanel> {
        every { project.basePath } returns null
        val settings = Settings()
        // Set, so that config() does not look the default format up through a platform these tests do not start.
        settings.preferredLocalization = "json"
        settings.modules.addAll(modules)
        val view = ConfigFileView(held = mapOf(ProjectConfigFile.MODULES to ""), edit = edit)
        return settings to ModulesEditorPanel(settings, project, view)
    }

    @Test
    fun testAModuleTheFileListsIsGreyedOutButForItsActiveBox() {
        val (_, panel) = panelHeldByFile(ModuleConfig(name = "web", rootDirectory = "apps/web"))

        listOf("settings.modules.name", "settings.modules.rootDirectory", "settings.modules.pathTemplate", "settings.modules.preset")
            .forEach { key -> assertFalse(requireByName(panel, key).isEnabled, "$key is set by the file") }
        assertTrue(requireByName(panel, "settings.modules.enabled").isEnabled, "putting a module aside stays each developer's choice")
        assertFalse(findByName(panel, "modules.add")!!.isEnabled, "a module is added in the file")
        assertFalse(findByName(panel, "modules.remove")!!.isEnabled, "a module is removed in the file")
    }

    @Test
    fun testTheActiveBoxOfAModuleTheFileListsIsStoredHere() {
        val (settings, panel) = panelHeldByFile(ModuleConfig(name = "web"), ModuleConfig(name = "admin"))

        (requireByName(panel, "settings.modules.enabled") as JCheckBox).doClick()

        assertEquals(listOf(false, true), settings.config().modules.map { it.enabled })
    }

    @Test
    fun testTheModulesPageOpensTheFileThatListsThem() {
        var edited = 0
        val (_, panel) = panelHeldByFile(ModuleConfig(name = "web"), edit = { edited++ })

        val edit = findByName(panel, PluginBundle.message("settings.config.file.edit", ProjectConfigFile.PATH))
        assertNotNull(edit, "the page must offer to edit the file that lists the modules")
        (edit as JButton).doClick()

        assertEquals(1, edited)
    }

    @Test
    fun testAnEmptyListTheFileHoldsOffersNoModuleToAdd() {
        val (_, panel) = panelHeldByFile()

        val add = buttons(panel).filter { it.text == PluginBundle.message("settings.modules.add") }
        assertEquals(1, add.size)
        assertFalse(add.single().isEnabled, "a module is added in the file")
    }

    private fun buttons(root: Container): List<JButton> =
        root.components.flatMap { listOfNotNull(it as? JButton) + ((it as? Container)?.let(::buttons) ?: emptyList()) }

    @Test
    fun testModulesTheFileDoesNotListStayEditable() {
        val (_, panel) = panelWith(ModuleConfig(name = "web"))

        assertTrue(requireByName(panel, "settings.modules.name").isEnabled)
        assertTrue(findByName(panel, "modules.add")!!.isEnabled)
        assertNull(findByName(panel, PluginBundle.message("settings.config.file.edit", ProjectConfigFile.PATH)))
    }
}

class RulesEditorPanelTest {

    private fun panelWith(vararg rules: EditorRuleState): Pair<Settings, RulesEditorPanel> {
        val settings = Settings()
        settings.rules.addAll(rules)
        return settings to RulesEditorPanel(settings)
    }

    @Test
    fun testEveryFieldIsNamedAfterItsBundleLabel() {
        val (_, panel) = panelWith(EditorRuleState(id = "first"))

        listOf(
            "settings.rules.col.id",
            "settings.rules.col.language",
            "settings.rules.col.trigger",
            "settings.rules.col.priority",
            "settings.rules.col.exclude",
            "settings.rules.col.type",
            "settings.rules.col.value",
            "settings.rules.col.matchMode",
            "settings.rules.col.negated"
        ).forEach { key -> requireByName(panel, key) }
    }

    @Test
    fun testTheFlagsAreCheckboxesSoTheyCannotBeMistyped() {
        val (settings, panel) = panelWith(EditorRuleState(id = "first"))

        val exclude = requireByName(panel, "settings.rules.col.exclude")
        assertTrue(exclude is JCheckBox, "exclude must be a checkbox")
        (exclude as JCheckBox).isSelected = true

        assertTrue(settings.rules[0].exclude)
    }

    @Test
    fun testThePriorityIsANumberFieldSoATypoCannotSilentlyMeanZero() {
        val (settings, panel) = panelWith(EditorRuleState(id = "first", priority = 3))

        val priority = requireByName(panel, "settings.rules.col.priority")
        assertTrue(priority is JSpinner, "priority must be a number field")
        val spinner = priority as JSpinner
        assertEquals(3, spinner.value as Int)
        spinner.value = 7

        assertEquals(7, settings.rules[0].priority)
    }

    /** Language, constraint and match mode offer what the rules engine reads, not free text. */
    @Test
    fun testTheRuleChoicesAreListsOfWhatTheEngineReads() {
        val (settings, panel) = panelWith(EditorRuleState(id = "first"))

        val type = requireByName(panel, "settings.rules.col.type") as JComboBox<*>
        val mode = requireByName(panel, "settings.rules.col.matchMode") as JComboBox<*>
        val language = requireByName(panel, "settings.rules.col.language") as JComboBox<*>
        assertEquals(listOf("", "filePath", "import", "keyPattern"), (0 until type.itemCount).map { type.getItemAt(it) })
        assertEquals(listOf("exact", "prefix", "regex"), (0 until mode.itemCount).map { mode.getItemAt(it) })

        type.selectedItem = "filePath"
        mode.selectedItem = "regex"
        language.selectedItem = "php"

        assertEquals(EditorRuleState(id = "first", language = "php", constraintType = "filePath", matchMode = "regex"), settings.rules[0])
    }

    /** A value written by hand or by a newer version stays selected instead of being rewritten. */
    @Test
    fun testAnUnknownStoredValueIsKept() {
        val (settings, panel) = panelWith(EditorRuleState(id = "first", constraintType = "branch"))

        val type = requireByName(panel, "settings.rules.col.type") as JComboBox<*>
        assertEquals("branch", type.selectedItem)
        assertEquals("branch", settings.rules[0].constraintType)
    }

    @Test
    fun testAnInvalidRegexIsFlagged() {
        val (_, panel) = panelWith(EditorRuleState(id = "first", constraintType = "keyPattern", matchMode = "regex", value = "a("))
        val problem = requireByName(panel, "settings.rules.value.invalidRegex")
        assertTrue(problem.isVisible, "an uncompilable regex must be flagged")

        (requireByName(panel, "settings.rules.col.value") as JTextField).text = "a(b)"
        assertTrue(!problem.isVisible, "a valid regex must clear the flag")
    }

    @Test
    fun testTheRuleFormIsNotSqueezed() {
        assertFormIsNotSqueezed(panelWith(EditorRuleState(id = "first")).second, "the rules editor")
    }

    @Test
    fun testTheRuleButtonsAreNotClipped() {
        assertButtonRowFits(panelWith().second, "rules.add")
    }

    @Test
    fun `with no rule a sentence replaces the form, and there is nothing to remove`() {
        val panel = RulesEditorPanel(Settings())
        val form = requireByName(panel, "settings.rules.col.trigger").parent
        val remove = findByName(panel, "rules.remove") as JButton

        assertFalse(form.isVisible)
        assertFalse(remove.isEnabled)

        (findByName(panel, "rules.add") as JButton).doClick()
        assertTrue(form.isVisible)
        assertTrue(remove.isEnabled)

        remove.doClick()
        assertFalse(form.isVisible)
        assertFalse(remove.isEnabled)
    }

    @Test
    fun `an empty list gives way to what rules are for, with both ways to add some`() {
        val panel = RulesEditorPanel(Settings())
        val list = findByName(panel, "rules.list")!!
        val importRow = findByName(panel, "rules.import.i18nAlly")!!.parent
        val importFirst = findByName(panel, "rules.import.i18nAlly.empty")!!
        val addFirst = importFirst.parent.components.filterIsInstance<JButton>().single { it.text == PluginBundle.message("settings.rules.add") }

        assertFalse(shownIn(list, panel), "an empty list says nothing")
        assertFalse(shownIn(importRow, panel))
        assertTrue(shownIn(addFirst, panel))

        addFirst.doClick()

        assertTrue(shownIn(list, panel))
        assertTrue(shownIn(importRow, panel))
        assertFalse(shownIn(addFirst, panel))
    }

    @Test
    fun `an empty list takes the height of its sentence, not of the hidden form`() {
        val panel = RulesEditorPanel(Settings())
        val empty = panel.minimumSize.height

        (findByName(panel, "rules.add") as JButton).doClick()

        assertTrue(panel.minimumSize.height > empty * 2, "$empty, then ${panel.minimumSize.height}")
    }

    /** Whether [component] would show if [root] did: no window is opened here. */
    private fun shownIn(component: Component, root: Component): Boolean =
        generateSequence(component) { it.parent }.takeWhile { it !== root }.all { it.isVisible }
}

package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDocumentManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.io.File

/**
 * An agent lists the hard-coded texts *Internationalize…* would extract, with the keys it proposes, page by
 * page and never outside the project.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class HardcodedTextsTest : PlatformBaseTest() {

    private val config = Config(preferredLocalization = "json", defaultNs = "common")

    private fun list(path: String? = null, limit: Int = 50, offset: Int = 0): HardcodedTexts.Page =
        readOffEdt { HardcodedTexts(project).list(path, limit, offset) }

    private fun seed() {
        addFileToProject("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        addFileToProject("src/menu/Menu.tsx", "export const Menu = () => <nav>\n  <p>Save</p>\n  <p>Open</p>\n</nav>;")
        addFileToProject("src/pages/Home.tsx", "export function Home() {\n  const site = 'https://example.com';\n  return <h1>Welcome</h1>;\n}")
    }

    @Test
    fun `each text comes with its file, line and proposed key, data left out`() = myFixture.runWithConfig(config) {
        seed()

        val page = list()

        Assertions.assertEquals(
            listOf(
                HardcodedTexts.Item("src/menu/Menu.tsx", 2, "Save", "actions.save", reused = true),
                HardcodedTexts.Item("src/menu/Menu.tsx", 3, "Open", "menu.open", reused = false),
                HardcodedTexts.Item("src/pages/Home.tsx", 3, "Welcome", "home.welcome", reused = false),
            ),
            page.items,
        )
        Assertions.assertEquals(3, page.total)
        Assertions.assertEquals(1, page.notText)
    }

    @Test
    fun `a file or a folder is read alone, and the texts come page by page`() = myFixture.runWithConfig(config) {
        seed()

        Assertions.assertEquals(listOf("Welcome"), list("src/pages").items.map { it.text })
        Assertions.assertEquals(listOf("Save", "Open"), list("./src/menu/Menu.tsx").items.map { it.text })
        Assertions.assertEquals(listOf("Welcome"), list(project.guessProjectDir()!!.path + "/src/pages/Home.tsx").items.map { it.text })

        val second = list(limit = 1, offset = 1)
        Assertions.assertEquals(listOf("Open"), second.items.map { it.text })
        Assertions.assertEquals(3, second.total)
        Assertions.assertEquals(emptyList<HardcodedTexts.Item>(), list(offset = 10).items)
    }

    @Test
    fun `a text written between two pages is listed by the next one`() = myFixture.runWithConfig(config) {
        seed()
        Assertions.assertEquals(3, list(limit = 1).total)

        addFileToProject("src/pages/About.tsx", "export const About = () => <h1>About us</h1>;")
        Assertions.assertEquals(4, list(limit = 1, offset = 1).total, "a file added")

        val home = myFixture.findFileInTempDir("src/pages/Home.tsx")
        WriteAction.runAndWait<Throwable> { VfsUtil.saveText(home, "export const Home = () => null;") }
        // As the tool does before it answers: TranslationFilesRefresh.refreshCode.
        ApplicationManager.getApplication().invokeAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }
        Assertions.assertEquals(3, list(limit = 1, offset = 2).total, "a text removed")
    }

    @Test
    fun `a path outside the project, or naming nothing, is refused`() = myFixture.runWithConfig(config) {
        seed()

        for (path in listOf("..", "src/../..", "../", "/etc", "/src/nowhere", "nowhere.tsx")) {
            Assertions.assertThrows(TranslationAgentTools.Refused::class.java, { list(path) }, path)
        }
    }

    @Test
    fun `a key the code spells with another separator is also given as the tools spell it`() = myFixture.runWithConfig(config.copy(nsSeparator = "/")) {
        addFileToProject("locales/en/common.json", "{}")
        addFileToProject("locales/en/account.json", "{}")
        addFileToProject(
            "src/Account.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export function Account() { const { t } = useTranslation('account'); return <p>Delete account</p>; }",
        )

        val item = list().items.single()

        Assertions.assertEquals("account/account.delete_account", item.key)
        Assertions.assertEquals("account:account.delete_account", item.createAs)
    }

    /** Without the JavaScript plugin the tool could not load the classes it reads the code with. */
    @Test
    fun `the tool is declared with both the MCP server and JavaScript only`() {
        val declaration = "I18nHardcodedTextToolset"
        val declaring = File("src/main/resources/META-INF").listFiles().orEmpty().filter { it.extension == "xml" && declaration in it.readText() }
        Assertions.assertEquals(listOf("mcpJsConfig.xml"), declaring.map { it.name })
        Assertions.assertTrue("mcpJsConfig.xml" in File("src/main/resources/META-INF/jsConfig.xml").readText())
    }
}

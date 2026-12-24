package com.ibrahimdans.i18n.plugin.utils

import com.ibrahimdans.i18n.extensions.technology.paraglide.ParaglideTechnology
import com.ibrahimdans.i18n.extensions.technology.transloco.TranslocoScopes
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.walksContent
import com.intellij.json.JsonFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.PsiTestUtil
import com.intellij.util.IdempotenceChecker
import com.intellij.util.ThrowableRunnable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/** The files that tell what a project uses, found without going into its installed packages. */
class ProjectFileLookupTest : PlatformBaseTest() {

    private val transloco = """{"dependencies": {"@jsverse/transloco": "7.0.0"}}"""
    private val other = """{"dependencies": {"left-pad": "1.0.0"}}"""

    /** The path of [this] under the content root of the light project. */
    private fun VirtualFile.relative(): String = path.removePrefix("/src/")

    private fun manifests(): List<String> = ProjectFileLookup.named(project, "package.json").map { it.relative() }.sorted()

    /** Every file and folder a lookup looks at. */
    private fun visited(): List<String> {
        val seen = mutableListOf<String>()
        ProjectFileLookup.find(project, { seen += it.relative() }) { it == "package.json" }
        return seen
    }

    /** The changes counted by the lookup itself, those of the project's roots left out. */
    private fun changes(): Long =
        ProjectFileLookup.getInstance(project).modificationCount - ProjectRootManager.getInstance(project).modificationCount

    @Test
    fun theManifestsOfAMonorepoAreFound() {
        addFileToProject("package.json", other)
        addFileToProject("packages/web/package.json", other)
        assertEquals(listOf("package.json", "packages/web/package.json"), manifests())
    }

    @Test
    fun noFileUnderNodeModulesIsVisited() {
        addFileToProject("package.json", other)
        addFileToProject("packages/web/package.json", other)
        addFileToProject("node_modules/left-pad/package.json", other)
        addFileToProject("packages/web/node_modules/left-pad/package.json", other)

        val visited = visited()
        assertTrue("packages/web/package.json" in visited, "visited: $visited")
        assertEquals(emptyList<String>(), visited.filter { "node_modules/" in it })
        assertEquals(listOf("package.json", "packages/web/package.json"), manifests())
    }

    @Test
    fun composersVendorIsNotVisitedAnApplicationOfThatNameIs() {
        addFileToProject("composer.json", "{}")
        addFileToProject("vendor/acme/lib/package.json", other)
        addFileToProject("apps/vendor/package.json", other)

        assertEquals(emptyList<String>(), visited().filter { it.startsWith("vendor/") })
        assertEquals(listOf("apps/vendor/package.json"), manifests())
    }

    @Test
    fun anExcludedFolderIsNotVisited() {
        addFileToProject("src/package.json", other)
        val excluded = addFileToProject("generated/app/package.json", other).virtualFile.parent.parent
        PsiTestUtil.addExcludedRoot(module, excluded)
        try {
            assertEquals(emptyList<String>(), visited().filter { it.startsWith("generated/") })
            assertEquals(listOf("src/package.json"), manifests())
        } finally {
            PsiTestUtil.removeExcludedRoot(module, excluded)
        }
    }

    @Test
    fun installingAPackageKeepsTheAnswer() {
        addFileToProject("package.json", other)
        addFileToProject("node_modules/left-pad/package.json", other)
        val before = changes()

        addFileToProject("node_modules/right-pad/package.json", other)
        assertEquals(before, changes(), "a package installed changes nothing")

        addFileToProject("index.js", "")
        assertEquals(before, changes(), "nor does a file no lookup asks for")

        addFileToProject("packages/web/package.json", other)
        assertTrue(changes() > before, "a manifest of the project does")
    }

    @Test
    fun aManifestAddedEditedOrDeletedIsSeen() {
        assertFalse(TranslocoScopes.isTransloco(project))

        val manifest = addFileToProject("packages/web/package.json", transloco).virtualFile
        assertTrue(TranslocoScopes.isTransloco(project), "added")

        WriteAction.runAndWait<Throwable> { VfsUtil.saveText(manifest, other) }
        assertFalse(TranslocoScopes.isTransloco(project), "edited")

        WriteAction.runAndWait<Throwable> { VfsUtil.saveText(manifest, transloco) }
        assertTrue(TranslocoScopes.isTransloco(project), "edited back")

        WriteAction.runAndWait<Throwable> { manifest.delete(this) }
        assertFalse(TranslocoScopes.isTransloco(project), "deleted")
    }

    @Test
    fun aRenamedOrMovedManifestIsSeen() {
        val file = addFileToProject("web/package.json.bak", transloco).virtualFile
        assertEquals(emptyList<String>(), manifests())

        WriteAction.runAndWait<Throwable> { file.rename(this, "package.json") }
        assertEquals(listOf("web/package.json"), manifests())

        val installed = addFileToProject("node_modules/web/index.js", "").virtualFile.parent
        WriteAction.runAndWait<Throwable> { file.move(this, installed) }
        assertEquals(emptyList<String>(), manifests(), "moved into node_modules")
    }

    @Test
    fun aPackageInstalledDoesNotMakeATranslocoProject() {
        addFileToProject("package.json", other)
        addFileToProject("node_modules/@jsverse/transloco/package.json", transloco)
        assertFalse(TranslocoScopes.isTransloco(project))
    }

    @Test
    fun anInlangProjectIsReadFromTheProjectNotFromItsPackages() {
        val settings = """{"baseLocale": "en", "locales": ["en", "fr"], "plugin.inlang.messageFormat": {"pathPattern": "./messages/{locale}.json"}}"""
        addFileToProject("node_modules/acme/project.inlang/settings.json", settings)
        assertEquals(emptyList<String>(), ParaglideTechnology.projects(project).map { it.first.relative() })

        addFileToProject("apps/web/project.inlang/settings.json", settings)
        assertEquals(listOf("apps/web"), ParaglideTechnology.projects(project).map { it.first.relative() })
    }

    @Test
    fun theFilesOfAnExtensionAreFoundOutsideThePackages() {
        addFileToProject("app/resources/messages_fr.properties", "a=b")
        addFileToProject("node_modules/acme/gradle.properties", "a=b")
        assertEquals(listOf("app/resources/messages_fr.properties"), ProjectFileLookup.withExtension(project, "properties").map { it.relative() })

        addFileToProject("app/resources/messages_de.PROPERTIES", "a=b")
        assertEquals(2, ProjectFileLookup.withExtension(project, "properties").size)
    }

    @Test
    fun theFilesAreFoundWhileTheIdeIndexes() {
        addFileToProject("package.json", transloco)
        DumbModeTestUtils.runInDumbModeSynchronously(project, ThrowableRunnable<Throwable> {
            assertEquals(listOf("package.json"), manifests())
        })
    }

    @Test
    fun aBackgroundThreadNeedsNoReadActionOfItsOwn() {
        addFileToProject("package.json", transloco)
        val found = ApplicationManager.getApplication()
            .executeOnPooledThread<Boolean> { TranslocoScopes.isTransloco(project) }
            .get(30, TimeUnit.SECONDS)
        assertTrue(found)
    }

    @Test
    fun aLookupStopsOnceCancelled() {
        addFileToProject("package.json", other)
        addFileToProject("packages/web/package.json", other)
        val seen = ApplicationManager.getApplication().executeOnPooledThread<Int> {
            val indicator = EmptyProgressIndicator()
            var count = 0
            try {
                ProgressManager.getInstance().runProcess(Runnable {
                    ProjectFileLookup.find(project, { count++; indicator.cancel() }) { true }
                }, indicator)
            } catch (_: ProcessCanceledException) {
                // Expected: the lookup must let it through.
            }
            count
        }.get(30, TimeUnit.SECONDS)
        assertEquals(1, seen, "files looked at after the cancellation")
    }

    private fun json(): List<String> =
        ReadAction.compute<List<String>, RuntimeException> { ProjectFileLookup.ofTypes(project, listOf(JsonFileType.INSTANCE)).map { it.relative() }.sorted() }

    @Test
    fun theFilesOfATypeAreThoseOfTheIndexWithoutTheInstalledPackages() {
        listOf("package.json", "locales/en.json", "lang/vendor/acme/en.json", "vendor/app/en.json", ".babelrc", "locales/en.yml", "lang/en/messages.php", "src/a.ts")
            .forEach { addFileToProject(it, "{}") }
        addFileToProject("node_modules/acme/locales/en.json", "{}")
        val excluded = addFileToProject("generated/locales/en.json", "{}").virtualFile.parent.parent
        PsiTestUtil.addExcludedRoot(module, excluded)
        try {
            val types = FileTypeManager.getInstance().registeredFileTypes.filter { it.name in setOf("JSON", "YAML", "PHP", "TypeScript") }
            val scope = GlobalSearchScope.projectScope(project)
            val (indexed, walked) = ReadAction.compute<Pair<List<String>, List<String>>, RuntimeException> {
                types.flatMap { FileTypeIndex.getFiles(it, scope) }.map { it.relative() }.filter { !it.startsWith("node_modules/") }.sorted() to
                    ProjectFileLookup.ofTypes(project, types).map { it.relative() }.sorted()
            }
            assertTrue("locales/en.json" in indexed && "src/a.ts" in indexed, "indexed: $indexed")
            assertEquals(indexed, walked)
        } finally {
            PsiTestUtil.removeExcludedRoot(module, excluded)
        }
    }

    @Test
    fun aTypeFollowsTheAssociationsOfTheUser() {
        addFileToProject("locales/en.i18nfixture", """{"a": "b"}""")
        assertEquals(emptyList<String>(), json(), "a name of no known type is not read to guess it")

        val fileTypes = FileTypeManager.getInstance()
        WriteAction.runAndWait<Throwable> { fileTypes.associateExtension(JsonFileType.INSTANCE, "i18nfixture") }
        try {
            assertEquals(listOf("locales/en.i18nfixture"), json())
        } finally {
            WriteAction.runAndWait<Throwable> { fileTypes.removeAssociatedExtension(JsonFileType.INSTANCE, "i18nfixture") }
        }
        assertEquals(emptyList<String>(), json(), "association removed")
    }

    @Test
    fun oneWalkServesEveryNameAndTypeUntilAFileOfTheProjectComesOrGoes() {
        // In tests the platform computes a cached value twice now and then, to compare the answers.
        IdempotenceChecker.disableRandomChecksUntil(testRootDisposable)
        addFileToProject("package.json", other)
        addFileToProject("node_modules/left-pad/package.json", other)
        val walks = ProjectFileLookup.getInstance(project).walks
        manifests()
        val before = walks.get()

        FileTypeManager.getInstance().registeredFileTypes.forEach { type ->
            ReadAction.compute<Any, RuntimeException> { ProjectFileLookup.ofTypes(project, listOf(type)) }
        }
        ProjectFileLookup.withExtension(project, "properties")
        assertEquals(before, walks.get(), "each type and name asked")

        addFileToProject("node_modules/left-pad/lang.json", "{}")
        json()
        assertEquals(before, walks.get(), "a file of an installed package")

        addFileToProject("en.json", "{}")
        assertEquals(listOf("en.json", "package.json"), json())
        assertEquals(before + 1, walks.get(), "a file of the project")
    }

    /** Such a root is read through the index, as when the search is not limited to the project. */
    @Test
    fun theWalkIsNotUsedForARootAmongTheInstalledPackages() {
        assertTrue(Config().walksContent())
        assertTrue(Config(translationsRoot = "public/locales").walksContent())
        assertFalse(Config(translationsRoot = "node_modules/acme/locales").walksContent())
        assertFalse(Config(translationsRoot = "./vendor/acme/lang/").walksContent())
        assertFalse(Config(searchInProjectOnly = false).walksContent())
    }
}

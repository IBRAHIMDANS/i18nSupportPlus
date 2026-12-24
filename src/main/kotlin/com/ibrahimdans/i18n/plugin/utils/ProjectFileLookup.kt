package com.ibrahimdans.i18n.plugin.utils

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import java.io.IOException

/**
 * The files that tell what a project uses (`package.json`, `composer.json`), found by walking its
 * content without going into the installed packages.
 *
 * `FilenameIndex` cannot do it: it turns the id of every file of that name into a file before it asks
 * the search scope, so each `package.json` of `node_modules` was loaded, thousands of them, and the
 * platform reported an error in the plugin's name when one was being installed at that moment.
 *
 * One walk serves every name, and is kept until one of these files, or a folder, is added, removed,
 * renamed or moved outside the installed packages: this service counts those changes. What reads the
 * content of a file it finds must depend on that file too.
 */
@Service(Service.Level.PROJECT)
internal class ProjectFileLookup(private val project: Project) : ModificationTracker, Disposable {

    private val changes = SimpleModificationTracker()

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val roots = contentRoots(project)
                if (events.any { concerns(it, roots) }) changes.incModificationCount()
            }
        })
    }

    override fun getModificationCount(): Long =
        changes.modificationCount + ProjectRootManager.getInstance(project).modificationCount

    /** A folder counts whatever its name: it comes and goes with the files it holds, which have no event of their own. */
    private fun concerns(event: VFileEvent, roots: Set<VirtualFile>): Boolean = when (event) {
        is VFileCreateEvent ->
            (event.isDirectory || isKept(event.childName)) && isWalked(event.parent, roots)
        is VFileCopyEvent ->
            (event.file.isDirectory || isKept(event.newChildName)) && isWalked(event.newParent, roots)
        is VFileDeleteEvent ->
            (event.file.isDirectory || isKept(event.file.name)) && isWalked(event.file.parent, roots)
        is VFileMoveEvent ->
            (event.file.isDirectory || isKept(event.file.name)) &&
                (isWalked(event.oldParent, roots) || isWalked(event.newParent, roots))
        is VFilePropertyChangeEvent ->
            event.isRename &&
                (event.file.isDirectory || isKept(event.oldValue.toString()) || isKept(event.newValue.toString())) &&
                isWalked(event.file.parent, roots)
        else -> false
    }

    /** Whether the walk reaches [folder]: it lies in a content root, with no folder of installed packages between them. */
    private fun isWalked(folder: VirtualFile?, roots: Set<VirtualFile>): Boolean {
        for (ancestor in generateSequence(folder) { it.parent }) {
            if (ancestor in roots) return true
            if (holdsInstalledPackages(ancestor)) return false
        }
        return false
    }

    override fun dispose() {}

    companion object {

        private val NAMES = setOf(
            "package.json", "composer.json", "angular.json",
            // Paraglide: `project.inlang/settings.json`, and the `runtime.js` it compiles.
            "settings.json", "runtime.js",
            // Meteor: `.meteor/packages`.
            "packages",
            // Symfony's folder of catalogues.
            "translations",
            ".typesafe-i18n.json", "i18n-types.ts", "i18n-util.ts", "i18n-util.js",
        )

        /** Java's resource bundles and Flutter's catalogues, known by their extension alone. */
        private val EXTENSIONS = setOf("properties", "arb")

        fun getInstance(project: Project): ProjectFileLookup = project.service()

        /** The files and folders of [project] named [name], one of [NAMES]. */
        fun named(project: Project, name: String): List<VirtualFile> {
            require(name in NAMES) { "$name is not looked for" }
            return kept(project).filter { it.name == name }
        }

        /** The files of [project] with [extension], one of [EXTENSIONS], in any case. */
        fun withExtension(project: Project, extension: String): List<VirtualFile> {
            require(extension in EXTENSIONS) { "*.$extension is not looked for" }
            return kept(project).filter { !it.isDirectory && extensionOf(it.name) == extension }
        }

        /** The JSON files of [project] named after a locale: `en.json`. */
        fun localeJsonFiles(project: Project): List<VirtualFile> =
            kept(project).filter { !it.isDirectory && isLocaleJson(it.name) }

        /** The text of [file]; null for a folder, or a file that cannot be read. */
        fun textOf(file: VirtualFile): String? {
            if (file.isDirectory) return null
            // Nothing wider: a cancellation has to go through.
            return try { VfsUtilCore.loadText(file) } catch (_: IOException) { null }
        }

        /**
         * The files and folders of [project]'s content whose name is [wanted], installed packages and
         * excluded folders left out. Walks the content each time; [onVisit] is told each file looked at.
         */
        fun find(project: Project, onVisit: (VirtualFile) -> Unit = {}, wanted: (String) -> Boolean): List<VirtualFile> = runReadAction {
            val index = ProjectFileIndex.getInstance(project)
            val roots = contentRoots(project)
            val found = mutableListOf<VirtualFile>()
            for (root in roots) {
                VfsUtilCore.visitChildrenRecursively(root, object : VirtualFileVisitor<Unit>() {
                    override fun visitFile(file: VirtualFile): Boolean {
                        ProgressManager.checkCanceled()
                        onVisit(file)
                        // A content root inside another is walked on its own.
                        if (file != root && file.isDirectory && (file in roots || holdsInstalledPackages(file))) return false
                        val isWanted = wanted(file.name)
                        if (!file.isDirectory && !isWanted) return true
                        if (!index.isInContent(file)) return false
                        if (isWanted) found += file
                        return true
                    }
                })
            }
            found
        }

        private fun kept(project: Project): List<VirtualFile> = runReadAction {
            CachedValuesManager.getManager(project).getCachedValue(project) {
                CachedValueProvider.Result.create(find(project) { isKept(it) }, getInstance(project))
            }.filter { it.isValid }
        }

        private fun isKept(name: String): Boolean = name in NAMES || extensionOf(name) in EXTENSIONS || isLocaleJson(name)

        private fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

        private fun isLocaleJson(name: String): Boolean =
            name.endsWith(".json") && LocaleNames.looksLikeLocale(name.removeSuffix(".json"))

        private fun contentRoots(project: Project): Set<VirtualFile> =
            ProjectRootManager.getInstance(project).contentRoots.toSet()

        /** npm's `node_modules`, or Composer's `vendor`, next to its `composer.json`: an application may be named `vendor`. */
        private fun holdsInstalledPackages(folder: VirtualFile): Boolean = when (folder.name) {
            "node_modules" -> true
            "vendor" -> folder.parent?.takeIf { it.isValid }?.findChild("composer.json") != null
            else -> false
        }
    }
}

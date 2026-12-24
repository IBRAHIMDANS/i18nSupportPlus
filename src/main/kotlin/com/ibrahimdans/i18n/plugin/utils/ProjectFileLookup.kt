package com.ibrahimdans.i18n.plugin.utils

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeEvent
import com.intellij.openapi.fileTypes.FileTypeListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.vfs.VFileProperty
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
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicInteger

/**
 * The project's own files, by name (`package.json`, `composer.json`) or by type, found by walking its
 * content without going into the installed packages.
 *
 * The file indexes cannot do it: they turn the id of every file of a name or type into a file before
 * they ask the search scope, so each `package.json` of `node_modules` was loaded, thousands of them, and
 * the platform reported an error in the plugin's name when one was being installed at that moment.
 *
 * One walk serves every name and type, and is kept until a file is added, removed, renamed or moved
 * outside the installed packages ([content]). This service, as a tracker, counts fewer of them: those of
 * a folder or of a file found by its name. What reads the content of a file must depend on it too.
 */
@Service(Service.Level.PROJECT)
internal class ProjectFileLookup(private val project: Project) : ModificationTracker, Disposable {

    private val changes = SimpleModificationTracker()
    private val contentChanges = SimpleModificationTracker()

    /** Moves with every file added, removed, renamed or moved outside the installed packages, and with the file types. */
    val content = ModificationTracker {
        contentChanges.modificationCount + ProjectRootManager.getInstance(project).modificationCount
    }

    /** How many times the content was walked. */
    @get:TestOnly
    val walks = AtomicInteger()

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val roots = contentRoots(project)
                val walked = events.filter { isWalked(it, roots) }
                if (walked.isEmpty()) return
                contentChanges.incModificationCount()
                if (walked.any(::concernsKept)) changes.incModificationCount()
            }
        })
        connection.subscribe(FileTypeManager.TOPIC, object : FileTypeListener {
            override fun fileTypesChanged(event: FileTypeEvent) = contentChanges.incModificationCount()
        })
    }

    override fun getModificationCount(): Long =
        changes.modificationCount + ProjectRootManager.getInstance(project).modificationCount

    /** Whether the walk reaches [file]. */
    fun reaches(file: VirtualFile): Boolean = isWalked(file.parent, contentRoots(project))

    /** Whether [event] adds, removes, renames or moves a file where the walk goes. */
    private fun isWalked(event: VFileEvent, roots: Set<VirtualFile>): Boolean = when (event) {
        is VFileCreateEvent -> isWalked(event.parent, roots)
        is VFileCopyEvent -> isWalked(event.newParent, roots)
        is VFileDeleteEvent -> isWalked(event.file.parent, roots)
        is VFileMoveEvent -> isWalked(event.oldParent, roots) || isWalked(event.newParent, roots)
        is VFilePropertyChangeEvent -> event.isRename && isWalked(event.file.parent, roots)
        else -> false
    }

    /** A folder counts whatever its name: it comes and goes with the files it holds, which have no event of their own. */
    private fun concernsKept(event: VFileEvent): Boolean = when (event) {
        is VFileCreateEvent -> event.isDirectory || isKept(event.childName)
        is VFileCopyEvent -> event.file.isDirectory || isKept(event.newChildName)
        is VFileDeleteEvent -> event.file.isDirectory || isKept(event.file.name)
        is VFileMoveEvent -> event.file.isDirectory || isKept(event.file.name)
        is VFilePropertyChangeEvent ->
            event.file.isDirectory || isKept(event.oldValue.toString()) || isKept(event.newValue.toString())
        else -> false
    }

    /**
     * Whether the walk reaches [folder]: it lies in a content root, with no folder of installed packages
     * between them, and is not excluded, where builds write.
     */
    private fun isWalked(folder: VirtualFile?, roots: Set<VirtualFile>): Boolean {
        if (folder == null || ProjectFileIndex.getInstance(project).isExcluded(folder)) return false
        for (ancestor in generateSequence(folder) { it.parent }) {
            if (ancestor in roots) return true
            if (holdsInstalledPackages(ancestor)) return false
        }
        return false
    }

    override fun dispose() {}

    /** What one walk finds: the files and folders [kept] for their name, and every file by the name of its type. */
    private data class Content(val kept: List<VirtualFile>, val byType: Map<String, List<VirtualFile>>)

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

        /**
         * The files of [types], as the type index finds them: by name, the user's associations included.
         * A name of no known type is left out rather than read to guess its type.
         */
        fun ofTypes(project: Project, types: Collection<FileType>): List<VirtualFile> {
            val byType = content(project).byType
            return types.map { it.name }.distinct().flatMap { byType[it].orEmpty() }.filter { it.isValid }
        }

        /**
         * Walks the content now if it has to be. Called with no read action, before one that asks for
         * files: the walk then gives way to a write action, and starts again after it.
         */
        fun prepare(project: Project) {
            content(project)
        }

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
            val found = mutableListOf<VirtualFile>()
            walk(project, onVisit) { if (wanted(it.name)) found += it }
            found
        }

        private fun walk(project: Project, onVisit: (VirtualFile) -> Unit, take: (VirtualFile) -> Unit) {
            val index = ProjectFileIndex.getInstance(project)
            val scope = GlobalSearchScope.projectScope(project)
            val roots = contentRoots(project)
            for (root in roots) {
                VfsUtilCore.visitChildrenRecursively(root, object : VirtualFileVisitor<Unit>() {
                    override fun visitFile(file: VirtualFile): Boolean {
                        ProgressManager.checkCanceled()
                        onVisit(file)
                        // A content root inside another is walked on its own.
                        if (file != root && file.isDirectory && (file in roots || holdsInstalledPackages(file))) return false
                        if (file != root && file.`is`(VFileProperty.SYMLINK) && !isFollowed(file, index)) return false
                        val isOwn = if (file.isDirectory) index.isInContent(file) else scope.contains(file)
                        if (isOwn) take(file)
                        return isOwn
                    }
                })
            }
        }

        /** As the indexes do: a link is followed unless it is broken or leads to an excluded folder. */
        private fun isFollowed(link: VirtualFile, index: ProjectFileIndex): Boolean =
            link.canonicalFile?.let { !index.isExcluded(it) } ?: false

        private fun kept(project: Project): List<VirtualFile> = content(project).kept.filter { it.isValid }

        private fun content(project: Project): Content {
            val application = ApplicationManager.getApplication()
            if (application.isReadAccessAllowed || application.isDispatchThread) return runReadAction { cachedContent(project) }
            return ReadAction.nonBlocking<Content>(Callable { cachedContent(project) }).executeSynchronously()
        }

        private fun cachedContent(project: Project): Content =
            CachedValuesManager.getManager(project).getCachedValue(project) {
                CachedValueProvider.Result.create(readContent(project), getInstance(project).content)
            }

        private fun readContent(project: Project): Content {
            getInstance(project).walks.incrementAndGet()
            val kept = mutableListOf<VirtualFile>()
            val byType = mutableMapOf<String, MutableList<VirtualFile>>()
            walk(project, {}) { file ->
                if (isKept(file.name)) kept += file
                typeOf(file)?.let { byType.getOrPut(it.name) { mutableListOf() } += file }
            }
            return Content(kept, byType)
        }

        /** The type of [file]; null for a folder, or a type only the content of the file would tell. */
        private fun typeOf(file: VirtualFile): FileType? {
            if (file.isDirectory) return null
            val named = FileTypeRegistry.getInstance().getFileTypeByFileName(file.name)
            if (named == UnknownFileType.INSTANCE || named.name == DETECTED_BY_CONTENT) return null
            // Read from the file all the same: the user may have marked it as plain text.
            return file.fileType
        }

        /** The type of the names the user asks the IDE to read the content of. */
        private const val DETECTED_BY_CONTENT = "AUTO_DETECTED"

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

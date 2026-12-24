package com.ibrahimdans.i18n.plugin.review

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.util.messages.Topic
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The review files of the project, `<root>/.i18n-reviews/<locale>.json` — see [ReviewLocation] for
 * where `root` is, [ReviewCodec] for the format.
 *
 * Reads are cached per file and served again while its modification stamp — the document's when the
 * file is open or was just written, the file's otherwise — has not moved. A change on disk (`git pull`,
 * a merge) drops the cache and publishes [CHANGED], as does every write made here.
 *
 * Writes go through the file's `Document`, never `java.io`: made inside the caller's
 * `WriteCommandAction`, they belong to its command, so that one Ctrl+Z undoes the values a machine
 * translation wrote *and* the marks it left. A command touching translation files too should use
 * `withGlobalUndo()` and `UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION`, as `I18nizeApply` does.
 * The document is left for the IDE to save, like every other edit.
 *
 * An entry that cannot be read is written back as it was, and reported once ([reportUnread]).
 *
 * Nothing is ever purged here: a key whose translation is gone keeps its review (an orphan, which
 * [shown] hides) — a translation load coming back empty must not wipe every review.
 */
@Service(Service.Level.PROJECT)
class ReviewStore(private val project: Project) : Disposable {

    /** Told when a review file changed, by a write of the store or on disk. */
    fun interface Listener {
        fun reviewsChanged()
    }

    private data class Cached(val stamp: Long, val fromDocument: Boolean, val decoded: ReviewCodec.Decoded)

    private val cache = ConcurrentHashMap<String, Cached>()

    private val unreadReported = AtomicBoolean()

    /** The clock reviews are dated with; replaced by tests. */
    internal var now: () -> Instant = { Instant.now() }

    /** The name reviews are signed with for a root; replaced by tests. */
    internal var reviewer: (VirtualFile) -> String = { root -> ReviewerIdentity.current(project, root) }

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val touched = events.filter { ReviewLocation.isReviewPath(it.path) }
                if (touched.isEmpty()) return
                touched.forEach { event -> cache.keys.removeIf { it.startsWith(event.path) } }
                publish()
            }
        })
    }

    /** True when reviews are on under [root]: its `.i18n-reviews` folder exists. */
    fun isEnabled(root: VirtualFile): Boolean = ReviewLocation.directoryOf(root) != null

    /**
     * The reviews of [locale] under [root], by key. Empty — never an exception — when reviews are off,
     * the file is absent, empty or unreadable.
     */
    fun reviews(root: VirtualFile, locale: String): Map<ReviewKey, Review> = decoded(root, locale).reviews

    /**
     * Whether [locale]'s reviews under [root] can be read and written: reviews are on, and the file, when there
     * is one, is readable — no merge conflict left in it — and not read-only. To ask before a long work [update] records.
     */
    fun canUpdate(root: VirtualFile, locale: String): Boolean = ReadAction.compute<Boolean, RuntimeException> {
        val directory = ReviewLocation.directoryOf(root) ?: return@compute false
        (ReviewLocation.fileOf(directory, locale) ?: directory).isWritable && decoded(root, locale).readable
    }

    /**
     * Turns reviews on under [root] by creating its `.i18n-reviews` folder, and returns it. Only on a
     * person's request: the folder is versioned and switches reviews on for the whole team.
     * In a write action.
     */
    fun enable(root: VirtualFile): VirtualFile {
        ApplicationManager.getApplication().assertWriteAccessAllowed()
        return ReviewLocation.directoryOf(root) ?: root.createChildDirectory(this, ReviewLocation.DIRECTORY)
    }

    /**
     * Rewrites [locale]'s reviews under [root] with [edit], creating the locale's file if needed.
     *
     * In a write action, inside the caller's command for its undo. Writes nothing and returns false
     * when reviews are off under [root] (no folder: see [enable]) or when the file is there but cannot
     * be read — a merge conflict left in it — rather than overwrite every review it holds.
     */
    fun update(root: VirtualFile, locale: String, edit: (Map<ReviewKey, Review>) -> Map<ReviewKey, Review>): Boolean =
        rewrite(root, locale) { it.copy(reviews = edit(it.reviews)) }

    /**
     * [update] for an [edit] that moves or drops whole entries: it is handed the raw JSON of those that
     * cannot be read too, a [String] next to the [Review]s, so that they follow their key unaltered.
     */
    internal fun rekey(root: VirtualFile, locale: String, edit: (Map<ReviewKey, Any>) -> Map<ReviewKey, Any>): Boolean =
        rewrite(root, locale) { current ->
            val unread = current.unread.mapNotNull { (stored, raw) -> ReviewKey.parse(stored)?.let { it to raw } }.toMap()
            // A review replaces the unread entry of its key, as when the file is written.
            val entries = edit(unread + current.reviews)
            current.copy(
                reviews = entries.mapNotNull { (key, entry) -> (entry as? Review)?.let { key to it } }.toMap(),
                // An entry under a name that is no key follows nothing.
                unread = current.unread.filterKeys { ReviewKey.parse(it) == null } +
                    entries.mapNotNull { (key, entry) -> (entry as? String)?.let { key.stored to it } },
            )
        }

    private fun rewrite(root: VirtualFile, locale: String, edit: (ReviewCodec.Decoded) -> ReviewCodec.Decoded): Boolean {
        ApplicationManager.getApplication().assertWriteAccessAllowed()
        val directory = ReviewLocation.directoryOf(root) ?: return false
        val current = decoded(root, locale)
        if (!current.readable) return false
        val updated = edit(current)
        if (updated == current) return true
        try {
            val file = ReviewLocation.fileOf(directory, locale)
                ?: directory.createChildData(this, ReviewLocation.fileName(locale))
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return false
            val text = ReviewCodec.write(updated.reviews, updated.unread, updated.root)
            if (document.text != text) document.setText(text)
            cache.remove(file.path)
        } catch (_: IOException) {
            return false
        }
        publish()
        return true
    }

    /**
     * [values] (key → value just written) marked to review, from [origin], with the source each one
     * was translated from in [sources] — a key left out keeps its own. See [ReviewEdits.markToReview].
     */
    fun mark(
        root: VirtualFile, locale: String, values: Map<ReviewKey, String>, origin: String,
        sources: Map<ReviewKey, ReviewSource> = emptyMap()
    ): Boolean {
        if (values.isEmpty()) return true
        return update(root, locale) { ReviewEdits.markToReview(it, values, origin, reviewer(root), timestamp(), sources) }
    }

    /**
     * [key]'s decision set to [state] on [value] and [source] — null keeps the key's own; [text] is
     * required for a change request. See [ReviewEdits.decide].
     */
    fun decide(
        root: VirtualFile, locale: String, key: ReviewKey, state: ReviewState, value: String, text: String = "",
        source: ReviewSource? = null
    ): Boolean =
        update(root, locale) { ReviewEdits.decide(it, key, state, value, reviewer(root), timestamp(), text, source) }

    /** [text] added to [key]'s thread; [source] is only recorded on a key never reviewed. See [ReviewEdits.comment]. */
    fun comment(root: VirtualFile, locale: String, key: ReviewKey, value: String, text: String, source: ReviewSource? = null): Boolean =
        update(root, locale) { ReviewEdits.comment(it, key, value, reviewer(root), timestamp(), text, source) }

    /** Tells, once per project session, that [count] entries of [file] — reviews or notes — could not be read. */
    internal fun reportUnread(file: VirtualFile, count: Int) {
        if (count == 0 || !unreadReported.compareAndSet(false, true)) return
        PluginNotifications.notify(
            project, PluginBundle.message("review.unread.entries", count, file.presentableUrl), NotificationType.WARNING
        )
    }

    override fun dispose() {
        cache.clear()
    }

    private fun timestamp(): String = now().truncatedTo(ChronoUnit.SECONDS).toString()

    private fun publish() {
        if (!project.isDisposed) project.messageBus.syncPublisher(CHANGED).reviewsChanged()
    }

    private fun decoded(root: VirtualFile, locale: String): ReviewCodec.Decoded = ReadAction.compute<ReviewCodec.Decoded, RuntimeException> {
        val file = ReviewLocation.directoryOf(root)?.let { ReviewLocation.fileOf(it, locale) }
        if (file == null || !file.isValid || file.isDirectory) return@compute EMPTY
        val document = FileDocumentManager.getInstance().getCachedDocument(file)
        val stamp = document?.modificationStamp ?: file.modificationStamp
        cache[file.path]?.takeIf { it.stamp == stamp && it.fromDocument == (document != null) }?.let { return@compute it.decoded }
        val text = try {
            document?.text ?: VfsUtilCore.loadText(file)
        } catch (_: IOException) {
            return@compute UNREADABLE
        }
        ReviewCodec.decode(text).also {
            cache[file.path] = Cached(stamp, document != null, it)
            reportUnread(file, it.unreadCount)
        }
    }

    companion object {
        @JvmField
        val CHANGED: Topic<Listener> = Topic.create("i18n reviews changed", Listener::class.java)

        private val EMPTY = ReviewCodec.Decoded(emptyMap(), readable = true)
        private val UNREADABLE = ReviewCodec.Decoded(emptyMap(), readable = false)

        fun getInstance(project: Project): ReviewStore = project.getService(ReviewStore::class.java)
    }
}

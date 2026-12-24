package com.ibrahimdans.i18n.plugin.context

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import java.io.IOException

/**
 * The notes of a module's keys ([KeyNote]), kept in one file at its root, `.i18n-context.json`:
 *
 * ```json
 * {
 *   "version": 1,
 *   "keys": {
 *     "common:cart.checkout": {
 *       "description": "Button at the end of the cart",
 *       "maxLength": 20
 *     }
 *   }
 * }
 * ```
 *
 * One file for every translation format, committed with the project: a note is about the key, not about
 * one of its translations. Keys are sorted and each property has its line, so that a note is a diff of
 * a few lines. What an entry or the file holds besides is kept, and so is an entry that cannot be read.
 * The file is created by the first note and nothing else: a project without notes never sees it.
 *
 * It hangs under the directory reviews do ([ReviewLocation.rootOf]), and is written like them, through
 * its document in the caller's command.
 */
object KeyNotes {

    /** Left out of the translation sources by `SourceDiscovery.DEFAULT_EXCLUDED_DIRECTORIES`. */
    const val FILE_NAME = ".i18n-context.json"

    private const val VERSION = 1
    private const val DESCRIPTION = "description"
    private const val MAX_LENGTH = "maxLength"

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    // ── The file ───────────────────────────────────────────────────────────────

    /**
     * A file as read: its [entries] by key, [unread], by stored key, what is no entry of a key, and [root],
     * the file itself, whose other properties are written back.
     */
    private class Decoded(val entries: Map<ReviewKey, JsonObject>, val unread: Map<String, JsonElement>, val root: JsonObject = JsonObject())

    /** What a file holds; null when it cannot be read — a merge conflict, a later version — and must not be written over. */
    private fun decode(text: String): Decoded? {
        if (text.isBlank()) return Decoded(emptyMap(), emptyMap())
        return try {
            val root = JsonParser.parseString(text).asJsonObject
            if ((root.get("version")?.asInt ?: VERSION) > VERSION) return null
            val entries = mutableMapOf<ReviewKey, JsonObject>()
            val unread = mutableMapOf<String, JsonElement>()
            root.getAsJsonObject("keys")?.entrySet()?.forEach { (stored, value) ->
                val key = ReviewKey.parse(stored)
                if (key != null && value is JsonObject) entries[key] = value else unread[stored] = value
            }
            Decoded(entries, unread, root)
        } catch (_: RuntimeException) {
            null
        }
    }

    /** An entry replaces the unread one of its key. */
    private fun encode(entries: Map<ReviewKey, JsonObject>, unread: Map<String, JsonElement>, root: JsonObject): String {
        val keys = JsonObject()
        // The order of ReviewKey.ORDER, unread entries included.
        (unread + entries.mapKeys { it.key.stored }).toSortedMap().forEach { (stored, entry) -> keys.add(stored, entry) }
        // A property replaced in place keeps its position: those of a later version stay where they were.
        val file = root.deepCopy().apply { addProperty("version", VERSION); add("keys", keys) }
        return gson.toJson(file) + "\n"
    }

    private fun noteOf(entry: JsonObject): KeyNote {
        fun primitive(name: String) = entry.get(name) as? JsonPrimitive
        return KeyNote(
            primitive(DESCRIPTION)?.asString.orEmpty(),
            primitive(MAX_LENGTH)?.takeIf { it.isNumber }?.asInt?.takeIf { it > 0 },
        )
    }

    // ── Reading ────────────────────────────────────────────────────────────────

    /** True when the keys under [root] have notes. */
    fun existIn(root: VirtualFile): Boolean = root.findChild(FILE_NAME)?.isDirectory == false

    /** The notes under [root], by key; empty without a readable file. */
    fun of(root: VirtualFile): Map<ReviewKey, KeyNote> = notesOf(read(root))

    private fun notesOf(decoded: Decoded?): Map<ReviewKey, KeyNote> =
        decoded?.entries.orEmpty().mapValues { noteOf(it.value) }.filterValues { !it.isEmpty }

    /** The notes of [module]'s keys, spelled as the table spells them; empty without any. */
    fun spelled(project: Project, module: ModuleConfig?): Map<String, KeyNote> {
        val root = ReviewLocation.rootOf(project, module) ?: return emptyMap()
        val file = root.findChild(FILE_NAME)?.takeUnless { it.isDirectory } ?: return emptyMap()
        val decoded = read(root)
        ReviewStore.getInstance(project).reportUnread(file, decoded?.unread?.size ?: 0)
        val defaults = Settings.getInstance(project).config().defaultNamespaces()
        return notesOf(decoded).mapKeys { it.key.spelling(defaults) }
    }

    /**
     * The key of [notes] speaking of [key]: itself, else another form of its plural — `item_other`
     * describes `item_few`, which the reference may not even have. Null when none does.
     */
    fun <K> entryFor(notes: Map<K, *>, key: K, path: (K) -> String, pluralSeparator: String): K? {
        if (key in notes) return key
        val base = PluralKey.stripSuffix(path(key), pluralSeparator)
        // Another form only: `item` itself is another key.
        return if (base == path(key)) null
        else notes.keys.firstOrNull { path(it) != base && PluralKey.stripSuffix(path(it), pluralSeparator) == base }
    }

    /** The note of [key] among [notes], spelled as the table spells them; its plural's when it has none. */
    fun noteFor(notes: Map<String, KeyNote>, key: String, pluralSeparator: String): KeyNote? =
        if (notes.isEmpty()) null else entryFor(notes, key, { it }, pluralSeparator)?.let(notes::get)

    // ── Writing (write action, inside the caller's command) ────────────────────

    /** [note] kept for [key] under [root], or the one there forgotten when it is empty. False when the file cannot be written. */
    fun set(root: VirtualFile, key: ReviewKey, note: KeyNote): Boolean = update(root) { entries ->
        val entry = entries[key]?.deepCopy() ?: JsonObject()
        entry.remove(DESCRIPTION)
        entry.remove(MAX_LENGTH)
        // Rebuilt so that the two properties come first, whatever else the entry holds.
        val written = JsonObject()
        note.description.trim().takeIf { it.isNotEmpty() }?.let { written.addProperty(DESCRIPTION, it) }
        note.maxLength?.let { written.addProperty(MAX_LENGTH, it) }
        entry.entrySet().forEach { (name, value) -> written.add(name, value) }
        if (written.size() == 0) entries - key else entries + (key to written)
    }

    /** Rewrites the entries under [root] with [edit]; the file is created only when there is something to write. */
    private fun update(root: VirtualFile, edit: (Map<ReviewKey, JsonObject>) -> Map<ReviewKey, JsonObject>): Boolean =
        rewrite(root) { Decoded(edit(it.entries), it.unread, it.root) }

    /**
     * Rewrites the entries under [root] with [edit], which moves or drops whole entries: it is handed those
     * that are no object too, so that they follow their key unaltered.
     */
    internal fun rekey(root: VirtualFile, edit: (Map<ReviewKey, JsonElement>) -> Map<ReviewKey, JsonElement>): Boolean =
        rewrite(root) { current ->
            val unread = current.unread.mapNotNull { (stored, value) -> ReviewKey.parse(stored)?.let { it to value } }.toMap()
            // A note replaces the unread entry of its key, as when the file is written.
            val edited = edit(unread + current.entries)
            val notes = mutableMapOf<ReviewKey, JsonObject>()
            // An entry under a name that is no key follows nothing.
            val left = current.unread.filterKeys { ReviewKey.parse(it) == null }.toMutableMap()
            edited.forEach { (key, value) -> if (value is JsonObject) notes[key] = value else left[key.stored] = value }
            Decoded(notes, left, current.root)
        }

    private fun rewrite(root: VirtualFile, edit: (Decoded) -> Decoded): Boolean {
        ApplicationManager.getApplication().assertWriteAccessAllowed()
        val current = read(root) ?: return false
        val updated = edit(current)
        if (updated.entries == current.entries && updated.unread == current.unread) return true
        return try {
            val file = root.findChild(FILE_NAME) ?: root.createChildData(this, FILE_NAME)
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return false
            document.setText(encode(updated.entries, updated.unread, updated.root))
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun read(root: VirtualFile): Decoded? = ReadAction.compute<Decoded?, RuntimeException> {
        val file = root.findChild(FILE_NAME)?.takeIf { it.isValid && !it.isDirectory }
            ?: return@compute Decoded(emptyMap(), emptyMap())
        val text = try {
            FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)
        } catch (_: IOException) {
            return@compute null
        }
        decode(text)
    }
}

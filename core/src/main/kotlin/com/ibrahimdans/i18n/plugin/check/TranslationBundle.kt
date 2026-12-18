package com.ibrahimdans.i18n.plugin.check

import com.ibrahimdans.i18n.ParsedFormat
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.ParsedLeaves
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationLeaves
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import com.ibrahimdans.i18n.plugin.utils.LocaleNames
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * The translations a translation platform (Crowdin, Lokalise…) exported, read from a folder or a zip
 * without touching the project: [translations] as key -> locale -> value, spelled as the tool window
 * spells keys, the [locales] found, and the files left [unread] — malformed, without a key, or whose
 * path names no locale.
 */
class TranslationBundle private constructor(
    val translations: Map<String, Map<String, String>>,
    val locales: List<String>,
    val unread: List<String>,
) {
    companion object {
        private val FORMATS = ParsedFormat.entries.flatMap { format -> format.extensions.map { it to format } }.toMap()

        /** Far above any real export: what stops a zip made to fill the memory. */
        private const val MAX_BYTES = 100L * 1024 * 1024
        private const val MAX_DEPTH = 12

        /**
         * The bundle at [path], a folder or a zip. A file holds the locale its path names — the outermost
         * folder first, since a platform may put the source file's own path below the target's
         * (`fr/locales/en.json`), then its name (`fr_FR.json`), then the chosen folder's name. Its name is a
         * namespace only when it is one of [namespaces], the project's: an export may name its file freely.
         *
         * @throws IllegalArgumentException when the export is too large to be one.
         */
        fun read(path: Path, config: Config, namespaces: Set<String>): TranslationBundle {
            val aliases = config.localeAliasMap()
            fun isLocale(name: String) = LocaleNames.looksLikeLocale(name) || name in aliases
            val rootName = path.fileName?.toString()?.takeIf { path.isDirectory() && isLocale(it) }

            val translations = mutableMapOf<String, MutableMap<String, String>>()
            val locales = sortedSetOf<String>()
            val unread = mutableListOf<String>()
            for ((name, text) in if (path.isDirectory()) folderFiles(path) else zipFiles(path)) {
                val segments = name.split('/')
                val stem = segments.last().substringBeforeLast('.')
                val locale = segments.dropLast(1).firstOrNull(::isLocale) ?: stem.takeIf(::isLocale) ?: rootName
                val extension = segments.last().substringAfterLast('.').lowercase()
                val tree = locale?.let { FORMATS.getValue(extension).parse(text.removePrefix("\uFEFF"), extension) }
                val leaves = mutableMapOf<String, MutableMap<String, String>>()
                if (tree != null) {
                    val prefix = if (stem in namespaces) stem + KeySpelling.NAMESPACE_SEPARATOR else ""
                    TranslationLeaves.collect(config, tree, prefix, locale, ParsedLeaves, leaves)
                }
                if (locale == null || leaves.isEmpty()) {
                    unread += name
                    continue
                }
                locales += locale
                leaves.forEach { (key, values) -> translations.getOrPut(key) { mutableMapOf() } += values }
            }
            return TranslationBundle(translations, locales.toList(), unread)
        }

        private fun isRead(name: String): Boolean =
            name.substringAfterLast('.', "").lowercase() in FORMATS &&
                name.split('/').none { it.startsWith(".") || it == "__MACOSX" || it == "node_modules" }

        private fun folderFiles(folder: Path): List<Pair<String, String>> {
            val files = Files.walk(folder, MAX_DEPTH).use { paths ->
                paths.filter { it.isRegularFile() && it.extension.isNotEmpty() }
                    .map { it.relativeTo(folder).invariantSeparatorsPathString to it }
                    .filter { (name, _) -> isRead(name) }
                    .toList()
            }.sortedBy { it.first }
            requireSize(files.sumOf { (_, file) -> Files.size(file) })
            return files.map { (name, file) -> name to String(Files.readAllBytes(file), Charsets.UTF_8) }
        }

        private fun zipFiles(zip: Path): List<Pair<String, String>> = ZipFile(zip.toFile()).use { archive ->
            var left = MAX_BYTES
            archive.entries().asSequence()
                .filter { !it.isDirectory && isRead(it.name) }
                .sortedBy { it.name }
                .map { entry ->
                    // Counted as it is read: the size an entry declares may be false.
                    val bytes = archive.getInputStream(entry).use { it.readNBytes((left + 1).toInt()) }
                    requireSize(MAX_BYTES - left + bytes.size)
                    left -= bytes.size
                    entry.name to String(bytes, Charsets.UTF_8)
                }
                .toList()
        }

        private fun requireSize(bytes: Long) =
            require(bytes <= MAX_BYTES) { CoreMessages.message("bundle.error.tooLarge", MAX_BYTES / (1024 * 1024)) }
    }
}

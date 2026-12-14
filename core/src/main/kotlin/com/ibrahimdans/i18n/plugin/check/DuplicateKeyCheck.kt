package com.ibrahimdans.i18n.plugin.check

/**
 * The keys one translation file holds, with the locale and the namespace it contributes them under.
 *
 * [file] is whatever designates the file to the caller — a path, a PSI file — compared by equality.
 */
data class FileKeys<F>(val file: F, val locale: String, val namespace: String, val keys: Set<String>)

/**
 * A key defined twice for one locale: two files of the same locale and the same namespace — the
 * default one of `src/a/locales/en.json` and `src/b/locales/en.json`, or `locales/en.json` beside
 * `locales/en.yaml` — both hold `title`. The framework merges them and one value silently wins; the
 * plugin's own views do not agree on which (Ctrl+click reaches both, the table keeps the last file read).
 *
 * Files of distinct namespaces never compare: `common:title` and `admin:title` are two keys.
 */
object DuplicateKeyCheck {

    /**
     * The keys of [file] another of [files] defines too for the same locale and namespace, each
     * with those other files in the order of [files]. [file] itself, when listed, is skipped.
     */
    fun <F> of(file: FileKeys<F>, files: List<FileKeys<F>>): Map<String, List<F>> {
        val others = files.filter { it.file != file.file && it.locale == file.locale && it.namespace == file.namespace }
        if (others.isEmpty()) return emptyMap()
        return file.keys
            .associateWith { key -> others.filter { key in it.keys }.map { it.file } }
            .filterValues { it.isNotEmpty() }
    }
}

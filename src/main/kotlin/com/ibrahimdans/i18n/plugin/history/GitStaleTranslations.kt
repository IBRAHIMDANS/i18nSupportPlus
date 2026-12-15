package com.ibrahimdans.i18n.plugin.history

import com.intellij.openapi.vfs.VirtualFile

/**
 * Which translations a file's git history says are stale — the reference value changed in a commit
 * after the translation's last change ([TranslationFreshness]). Implemented on Git4Idea by
 * `GitStaleTranslationService`, registered in `gitConfig.xml` only: without the Git plugin no
 * service answers, [of] is null and nothing is reported.
 */
interface GitStaleTranslations {

    /**
     * The freshness of each key path of [translation] against [reference]. Null while it is being
     * read — the read starts in the background and restarts the highlighting when done — and outside
     * a git repository. Never blocks: safe in an inspection.
     */
    fun cachedFreshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness>?

    /** The same, read now when it is not known. Runs `git`: off the EDT, cancellable. */
    fun freshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness>

    companion object {
        /** The service of [project], null without the Git plugin. */
        fun of(project: com.intellij.openapi.project.Project): GitStaleTranslations? =
            project.getService(GitStaleTranslations::class.java)
    }
}

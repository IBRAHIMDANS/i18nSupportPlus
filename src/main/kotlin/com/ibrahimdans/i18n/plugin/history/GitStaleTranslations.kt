package com.ibrahimdans.i18n.plugin.history

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.messages.Topic

/**
 * Which translations a file's git history says are stale — the reference value changed in a commit
 * after the translation's last change ([TranslationFreshness]). Implemented on Git4Idea by
 * `GitStaleTranslationService`, registered in `gitConfig.xml` only: without the Git plugin no
 * service answers, [of] is null and nothing is reported.
 */
interface GitStaleTranslations {

    /**
     * The freshness of each key path of [translation] against [reference]. Null while it is being
     * read — the read starts in the background, then restarts the highlighting and publishes [READ] — and outside
     * a git repository. Never blocks: safe in an inspection.
     */
    fun cachedFreshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness>?

    /** The same, read now when it is not known. Runs `git`: off the EDT, cancellable. */
    fun freshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness>

    /**
     * The text [file] had in its last commit before [epochMillis]; null outside a repository or when no commit
     * held it then. Runs `git`: off the EDT.
     */
    fun contentBefore(file: VirtualFile, epochMillis: Long): String? = null

    /** Told on [READ] that a file's history has been read: what was null in [cachedFreshness] is known now. */
    fun interface Listener {
        fun historyRead()
    }

    companion object {
        /** Published on the project bus when a background read of [cachedFreshness] ends, off the EDT. */
        @JvmField
        val READ: Topic<Listener> = Topic.create("i18n git history read", Listener::class.java)

        /** The service of [project], null without the Git plugin. */
        fun of(project: com.intellij.openapi.project.Project): GitStaleTranslations? =
            project.getService(GitStaleTranslations::class.java)
    }
}

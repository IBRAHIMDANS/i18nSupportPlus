package com.ibrahimdans.i18n.plugin.ide.usages

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiElement

/** Characters of a line of code shown in a list of usages. */
private const val MAX_LINE = 100

/** The line of [usage], then its file and line number: a literal alone reads the same at every call. */
internal fun usagePresentation(usage: PsiElement): TargetPresentation {
    val injection = InjectedLanguageManager.getInstance(usage.project)
    val file = injection.getTopLevelFile(usage)
    val offset = injection.injectedToHost(usage, usage.textRange).startOffset
    val document = file.viewProvider.document ?: return TargetPresentation.builder(usage.text).presentation()
    val line = document.getLineNumber(offset)
    val text = document.getText(TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))).trim()
    return TargetPresentation.builder(StringUtil.shortenTextWithEllipsis(text, MAX_LINE, 0))
        .locationText("${file.name}:${line + 1}", file.getIcon(0))
        .presentation()
}

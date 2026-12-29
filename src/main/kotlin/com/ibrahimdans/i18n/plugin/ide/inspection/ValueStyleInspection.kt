package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.options.OptPane
import com.intellij.psi.PsiElementVisitor

/**
 * Flags a value whose final punctuation or surrounding whitespace differs from the reference
 * locale's: `Save.` translated `Enregistrer` loses its full stop, `Name:` translated `Nom` its
 * colon, and a stray space at either end shows on screen. These are the commonest translation
 * slips after placeholders, which *Placeholder consistency* already covers.
 *
 * Only the presence of a final mark is compared, never which language writes it how: `?` and the
 * Arabic `؟`, `.` and the CJK `。`, full-width `！` `？` `：` are the same mark, `...` is `…`, and
 * French typography (`Nom :`, with a space before the colon) ends with the same `:`. A mark present
 * on both sides is never reported, even when it differs (`!` for `.`): a translator's choice.
 *
 * A run of spaces inside the value, line breaks all lost and, when asked for, a missing initial capital are told the same way.
 *
 * Off by default, as such rules are noisy on some projects; each check can be turned off in the
 * inspection options. *Align with the reference locale* rewrites the value the way *Sync Keys*
 * writes one, for JSON and YAML alike.
 */
class ValueStyleInspection : LocalInspectionTool() {

    @JvmField
    var checkPunctuation: Boolean = true

    @JvmField
    var checkLeadingWhitespace: Boolean = true

    @JvmField
    var checkTrailingWhitespace: Boolean = true

    @JvmField
    var checkRepeatedSpaces: Boolean = true

    @JvmField
    var checkLineBreaks: Boolean = true

    @JvmField
    var checkCapital: Boolean = false

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nValueStyle"

    override fun getOptionsPane(): OptPane = OptPane.pane(
        OptPane.checkbox("checkPunctuation", PluginBundle.message("inspection.style.option.punctuation")),
        OptPane.checkbox("checkLeadingWhitespace", PluginBundle.message("inspection.style.option.leading")),
        OptPane.checkbox("checkTrailingWhitespace", PluginBundle.message("inspection.style.option.trailing")),
        OptPane.checkbox("checkRepeatedSpaces", PluginBundle.message("inspection.style.option.repeated")),
        OptPane.checkbox("checkLineBreaks", PluginBundle.message("inspection.style.option.lines")),
        OptPane.checkbox("checkCapital", PluginBundle.message("inspection.style.option.capital")),
    )

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        referenceValueVisitor(holder) { literal, value, reference ->
            if (value.isBlank() || reference.isBlank()) return@referenceValueVisitor
            if (checkPunctuation) {
                val expected = finalMark(reference)
                val actual = finalMark(value)
                if (expected != null && actual == null) {
                    holder.registerProblem(
                        literal, PluginBundle.message("inspection.style.punctuation.missing", expected),
                        WriteValueFix(PluginBundle.message("inspection.style.fix.name"), withFinalMark(value, reference))
                    )
                } else if (expected == null && actual != null) {
                    holder.registerProblem(
                        literal, PluginBundle.message("inspection.style.punctuation.extra", actual),
                        WriteValueFix(PluginBundle.message("inspection.style.fix.name"), withoutFinalMark(value))
                    )
                }
            }
            if (checkRepeatedSpaces && REPEATED_SPACES.containsMatchIn(value) && !REPEATED_SPACES.containsMatchIn(reference)) {
                holder.registerProblem(
                    literal, PluginBundle.message("inspection.style.repeated"),
                    WriteValueFix(PluginBundle.message("inspection.style.fix.name"), REPEATED_SPACES.replace(value, " "))
                )
            }
            // Those at either end are whitespace, compared below.
            if (checkLineBreaks && '\n' in reference.trim() && '\n' !in value.trim()) {
                holder.registerProblem(literal, PluginBundle.message("inspection.style.lines"))
            }
            val capital = if (checkCapital) withReferenceCapital(value, reference) else null
            if (capital != null) {
                holder.registerProblem(
                    literal, PluginBundle.message("inspection.style.capital"),
                    WriteValueFix(PluginBundle.message("inspection.style.fix.name"), capital)
                )
            }
            val leading = checkLeadingWhitespace && leadingSpace(value) != leadingSpace(reference)
            val trailing = checkTrailingWhitespace && trailingSpace(value) != trailingSpace(reference)
            if (leading || trailing) {
                holder.registerProblem(
                    literal, PluginBundle.message("inspection.style.whitespace"),
                    WriteValueFix(PluginBundle.message("inspection.style.fix.name"), leadingSpace(reference) + value.trim(::isSpace) + trailingSpace(reference))
                )
            }
        }

    internal companion object {

        /** Final marks, each language's spelling mapped to the one the messages show. */
        private val MARKS = mapOf(
            '.' to ".", '。' to ".", '．' to ".",
            '?' to "?", '؟' to "?", '？' to "?",
            '!' to "!", '！' to "!",
            ':' to ":", '：' to ":",
            '…' to "…",
        )

        /** Two spaces or more inside a line, not the indentation of one. */
        private val REPEATED_SPACES = Regex("(?<=\\S) {2,}(?=\\S)")

        /**
         * [value] starting with a capital as [reference] does, or null when it already does or cannot. A capital
         * the reference lacks is not reported, since German writes its nouns with one; nor is `iPhone`.
         */
        fun withReferenceCapital(value: String, reference: String): String? {
            if (reference.firstOrNull()?.isUpperCase() != true || value.firstOrNull()?.isLowerCase() != true) return null
            if (value.getOrNull(1)?.isUpperCase() == true) return null
            return value.replaceFirstChar { it.titlecase() }.takeIf { it != value }
        }

        /** Whitespace, the no-break spaces French typography puts before `:?!;` included. */
        fun isSpace(char: Char): Boolean = char.isWhitespace() || char == ' ' || char == ' '

        /** The final mark of [text] as the messages show it (`؟` is `?`, `...` is `…`), or null. */
        fun finalMark(text: String): String? {
            val trimmed = text.trimEnd(::isSpace)
            if (trimmed.endsWith("...")) return "…"
            return trimmed.lastOrNull()?.let(MARKS::get)
        }

        private fun leadingSpace(text: String): String = text.takeWhile(::isSpace)
        private fun trailingSpace(text: String): String = text.takeLastWhile(::isSpace)

        /** [value] ending with the reference's own final mark, before any trailing whitespace. */
        fun withFinalMark(value: String, reference: String): String {
            val trimmedReference = reference.trimEnd(::isSpace)
            val mark = if (trimmedReference.endsWith("...")) "..." else trimmedReference.last().toString()
            val body = value.trimEnd(::isSpace)
            return body + mark + value.substring(body.length)
        }

        /** [value] without its final mark, nor the space French typography puts before it. */
        fun withoutFinalMark(value: String): String {
            val body = value.trimEnd(::isSpace)
            val withoutMark = if (body.endsWith("...")) body.dropLast(3) else body.dropLast(1)
            return withoutMark.trimEnd(::isSpace) + value.substring(body.length)
        }
    }
}

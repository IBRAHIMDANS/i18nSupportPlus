package com.ibrahimdans.i18n.cli

import com.ibrahimdans.i18n.plugin.ide.inspection.KeepList
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    CoreMessages.locale = { reportLocale(Locale.getDefault()) }
    exitProcess(I18nCheck.run(args.toList(), System.out, System.err))
}

/**
 * The language of the report `--since` writes: French on a [system] in French, English elsewhere. The other
 * languages of the bundles are the IDE's, a pull request's comment does not follow the machine that writes it.
 */
internal fun reportLocale(system: Locale): Locale = if (system.language == "fr") system else Locale.ENGLISH

/** A command line the check cannot run: printed with the usage. */
class UsageError(message: String) : Exception(message)

/** Something on disk keeps the check from running: no translations, an unknown locale, a file it cannot parse. */
class CannotCheck(message: String) : Exception(message)

/**
 * What the command line asks for. [project] is where `.idea/i18nSettings.xml` is looked for, and the
 * translation files too unless [locales] names their directory; [code] checks the keys the code uses,
 * [values] the placeholders, tags and ICU of the translations. With [since], an earlier copy of the
 * project, only what changed from it is reported ([TranslationsSince]).
 */
data class Options(
    val project: Path,
    val locales: Path?,
    val reference: String?,
    val format: Format,
    val maxProblems: Int,
    val code: Boolean = false,
    val values: Boolean = true,
    val since: Path? = null,
) {
    companion object {
        /** The options of [args], or null when they ask for the help. */
        fun parse(args: List<String>): Options? {
            var project: Path? = null
            var locales: Path? = null
            var reference: String? = null
            var format = Format.TEXT
            var maxProblems = 0
            var code = false
            var values = true
            var since: Path? = null
            val rest = args.iterator()
            fun value(option: String): String =
                if (rest.hasNext()) rest.next() else throw UsageError("$option needs a value")
            while (rest.hasNext()) {
                when (val arg = rest.next()) {
                    "-h", "--help" -> return null
                    "--locales" -> locales = Path.of(value(arg))
                    "--reference" -> reference = value(arg)
                    "--since" -> since = Path.of(value(arg))
                    "--code" -> code = true
                    "--no-values" -> values = false
                    "--format" -> format = value(arg).let { name ->
                        Format.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                            ?: throw UsageError("unknown format '$name', expected text, json or github")
                    }
                    "--max-problems" -> maxProblems = value(arg).let { count ->
                        count.toIntOrNull()?.takeIf { it >= 0 } ?: throw UsageError("--max-problems expects a number >= 0, not '$count'")
                    }
                    else -> when {
                        arg.startsWith("-") -> throw UsageError("unknown option $arg")
                        project != null -> throw UsageError("only one project directory, got $project and $arg")
                        else -> project = Path.of(arg)
                    }
                }
            }
            if (code && locales != null) throw UsageError("--code checks a whole project: drop --locales")
            if (since != null && (code || locales != null || format != Format.TEXT)) {
                throw UsageError("--since writes a report of its own: drop --code, --locales and --format")
            }
            return Options(project ?: Path.of("."), locales, reference, format, maxProblems, code, values, since)
        }
    }
}

/**
 * `i18n-check`: compares the translation files of a project to its reference locale.
 *
 * Exits with [OK] when the problems found do not exceed `--max-problems`, [PROBLEMS] when they do,
 * and [CANNOT_CHECK] when the command line is wrong or there is nothing it can check.
 */
object I18nCheck {

    const val OK = 0
    const val PROBLEMS = 1
    const val CANNOT_CHECK = 2

    val USAGE = """
        Usage: i18n-check [project] [--locales <dir> | --code] [--reference <locale>] [--format text|json|github] [--max-problems N] [--no-values]
               i18n-check [project] --since <dir> [--reference <locale>] [--max-problems N]

          project              the project checked, where .idea/i18nSettings.xml is read from (default: the current directory)
          --locales <dir>      only check the directory holding <locale>.json|yml or <locale>/<namespace>.json|yml
          --code               also report the keys the code (i18next, next-intl, vue-i18n, Transloco, ngx-translate, react-intl, Lingui, svelte-i18n, Laravel) never uses, and those it uses but the reference lacks
          --since <dir>        an earlier copy of the project: only report, in Markdown, the translations changed since and
                               the locales that did not follow the reference; each key left behind is a problem
          --reference <locale> the locale the others are compared to (default: the module's or the settings', then en)
          --format text|json|github
                               the report's format (default: text); github prints GitHub Actions annotations
                               and writes a table to ${'$'}GITHUB_STEP_SUMMARY
          --max-problems N     the problems allowed before exiting with 1 (default: 0)
          --no-values          do not check the placeholders, tags and ICU syntax of the values
    """.trimIndent()

    /** [env] reads the environment: `GITHUB_STEP_SUMMARY`, for `--format github`. */
    fun run(args: List<String>, out: PrintStream, err: PrintStream, env: (String) -> String? = System::getenv): Int {
        val options = try {
            Options.parse(args) ?: return OK.also { out.println(USAGE) }
        } catch (e: UsageError) {
            err.println("i18n-check: ${e.message}")
            err.println(USAGE)
            return CANNOT_CHECK
        }
        return try {
            options.since?.let { since ->
                val report = TranslationsSince.report(options.project, since, readSettings(options.project), options.reference)
                out.print(report.markdown)
                return if (report.lagging > options.maxProblems) PROBLEMS else OK
            }
            val result = check(options, err)
            warnUnreadLocales(options, err)
            out.println(options.format.render(result, options.maxProblems, options.project))
            if (options.format == Format.GITHUB) GithubReport.summarize(result, options.maxProblems, env)
            if (result.problems > options.maxProblems) PROBLEMS else OK
        } catch (e: CannotCheck) {
            err.println("i18n-check: ${e.message}")
            CANNOT_CHECK
        }
    }

    /** A `gb/` folder beside `en/` and `fr/` is no locale: said once per path, on the error stream. */
    private fun warnUnreadLocales(options: Options, err: PrintStream) {
        val config = runCatching { SettingsFile.read(options.project) }.getOrNull() ?: return
        val root = options.locales ?: options.project
        for (path in UnreadLocales.find(root, config)) {
            val name = path.substringAfterLast('/').substringBefore('.')
            err.println("i18n-check: $path not checked, '$name' is a country code, not a language code; to check it, alias it: \"localeAliases\": \"$name=<locale>\"")
        }
    }

    private fun readSettings(project: Path): Config = try {
        SettingsFile.read(project)
    } catch (e: Exception) {
        throw CannotCheck("cannot read ${e.message}")
    }

    /** [err] takes the warnings of the code's reading: a source file that is not UTF-8. */
    private fun check(options: Options, err: PrintStream): ProjectResult {
        val config = readSettings(options.project)
        val scopes = scopesOf(options, config)
        val results = scopes.map { scope ->
            // A locale whose files hold no value is a locale still: `fr.json` = `{}` has every key missing.
            val fileLocales = scope.files.map { it.locale }
            val labels = (scope.translations.values.flatMap { it.keys } + fileLocales).distinct().sorted()
            // `--reference en` finds `en-US` as the settings' locale does.
            val wanted = options.reference ?: ReferenceLocale.wanted(scope.module, config)
            val reference = LocaleMatching.pick(wanted, labels)
                ?: throw CannotCheck("reference locale $wanted not found among ${labels.joinToString()}" + scope.module?.let { " in module ${it.name}" }.orEmpty())
            val result = TranslationCheck.run(
                scope.translations, reference, config::aliasedLocale, config::parentLocale, options.values, fileLocales,
            )
            fun checked(locale: String) = locale == reference || !config.ignoresLocale(locale)
            result.copy(
                locales = result.locales.filter { checked(it.locale) },
                values = result.values?.filterKeys(::checked),
                module = scope.module?.name,
                files = scope.files,
            )
        }
        if (!options.code) return ProjectResult(results)
        val code = CodeUsages(options.project, config) { err.println("i18n-check: $it") }
        // A module's keys are used by its own code only, as the IDE reads them.
        val referenceKeys = scopes.zip(results) { scope, result ->
            scope.module to scope.translations.filterValues { result.reference in it }.keys
        }
        // What the project declares used although no code names it: `keptKeys`.
        val kept = KeepList.of(config)
        // The keys of a format whose code is not read (ARB, `.properties`) are never unused, as the IDE leaves them out.
        return ProjectResult(
            results.mapIndexed { i, result ->
                val (module, keys) = referenceKeys[i]
                result.copy(unused = code.unused(keys - scopes[i].codeUnread, module).filterNot(kept::matches))
            },
            code.unknown(referenceKeys),
        )
    }

    /** The translations [options] point to: the `--locales` directory, or every module of the project. */
    private fun scopesOf(options: Options, config: Config): List<Scope> {
        val locales = options.locales
        if (locales == null) {
            if (!Files.isDirectory(options.project)) throw CannotCheck("no such directory: ${options.project}")
            return ProjectSources.read(options.project, config).ifEmpty {
                throw CannotCheck("no translation file in ${options.project}: expected <locale>.json|yml or <locale>/<namespace>.json|yml")
            }
        }
        if (!Files.isDirectory(locales)) throw CannotCheck("no such directory: $locales")
        val scope = LocaleDirectory.read(locales, config)
        if (scope.translations.isEmpty()) {
            throw CannotCheck("no translation file in $locales: expected <locale>.json|yml or <locale>/<namespace>.json|yml")
        }
        return listOf(scope)
    }
}

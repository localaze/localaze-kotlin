package dev.sharpy.localaze

/**
 * Choosing which of a release's languages to show a person.
 *
 * One rule for every SDK, so one person gets one language whichever platform
 * asks. See `contract/runtime-contract.md` section 13.
 */

/**
 * The first of [preferred] that the release carries, or [fallback].
 *
 * Each preferred tag, most preferred first, is matched exactly, then by its
 * language alone (`ru-RU` takes `ru`), then by another region of that language
 * (`pt` and `pt-PT` take `pt-BR`); the first to find a language wins. Tags are
 * compared with surrounding whitespace ignored, `_` read as `-`, and case
 * ignored. The result is spelled as [supported] spells it. A tag that matches
 * nothing, however malformed, is passed over; nothing here throws.
 *
 * [supported] is the release's languages in the manifest's order, such as the
 * generated `Localaze.supportedLocales`, and [fallback] is normally the source
 * language.
 *
 * With [aliases], prefer [createLocaleMatcher]: this checks them, and reports
 * any it cannot honour, on every call.
 */
fun matchLocale(
    preferred: List<String>,
    supported: List<String>,
    fallback: String,
    aliases: Map<String, String> = emptyMap(),
    onDiagnostic: LocalazeDiagnostic? = null,
): String = createLocaleMatcher(supported, fallback, aliases, onDiagnostic)(preferred)

/**
 * A matcher for one release's languages, for an app that matches often.
 *
 * It chooses as [matchLocale] does. [aliases] map an app's own values to
 * languages, such as `"AZE" to "az"` for a code a database column holds. An
 * alias is compared like a tag but only as a whole value, so `AZE` matches
 * ` aze ` and not `aze-AZ`, and the language it names still goes through
 * matching, so `"Portuguese" to "pt"` takes `pt-BR`.
 *
 * Aliases are checked here, once: an alias whose language matches nothing in
 * [supported] is ignored, and reported through [onDiagnostic] once rather than
 * on every match.
 */
fun createLocaleMatcher(
    supported: List<String>,
    fallback: String,
    aliases: Map<String, String> = emptyMap(),
    onDiagnostic: LocalazeDiagnostic? = null,
): (List<String>) -> String {
    // Read as Any?, so a null a Java caller slips into a list is a tag that
    // matches nothing rather than a NullPointerException.
    val carried: List<Any?> = supported
    val languages = LocaleLanguages(carried.filterIsInstance<String>())

    val diagnostics = Diagnostics(onDiagnostic)
    val named: Map<*, *> = aliases
    // Each alias stored with the language it resolves to: matching it again on
    // every call would give the same answer.
    val resolved = HashMap<String, String>()
    for ((name, target) in named) {
        val match = if (target is String) languages.find(target) else null
        if (name is String && match != null) {
            resolved[normaliseLocaleTag(name)] = match
        } else {
            diagnostics.report(
                "The alias \"$name\" names \"$target\", which matches no language this release carries")
        }
    }

    return { preferred ->
        val tags: List<Any?> = preferred
        tags.firstNotNullOfOrNull { tag ->
            if (tag is String) resolved[normaliseLocaleTag(tag)] ?: languages.find(tag) else null
        } ?: fallback
    }
}

/** Steps 2 to 4 of contract section 13, over one release's languages. */
private class LocaleLanguages(private val supported: List<String>) {
    /** By normalised tag. A tag spelled twice keeps its last spelling. */
    private val byTag: Map<String, String> = supported.associateBy(::normaliseLocaleTag)

    /** Each supported tag with its language, in the release's order. */
    private val byLanguage: List<Pair<String, String>> = supported.map { localeLanguage(it) to it }

    fun find(tag: String): String? {
        val normalised = normaliseLocaleTag(tag)
        val language = normalised.substringBefore('-')
        return byTag[normalised]
            ?: byTag[language]
            ?: byLanguage.firstOrNull { it.first == language }?.second
    }
}

/** Surrounding whitespace ignored, `_` read as `-`, case ignored. */
private fun normaliseLocaleTag(tag: String): String = tag.trim().replace('_', '-').lowercase()

/** The first subtag: `az` for `az-Latn-AZ`, `ru` for `ru_RU.UTF-8`. */
private fun localeLanguage(tag: String): String = normaliseLocaleTag(tag).substringBefore('-')

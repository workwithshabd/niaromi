package niaromi.ui.watch

private val seasonSuffixRegex = Regex(
    """(?i)(?:\s*[:\-–—]\s*|\s+)(?:\(\s*)?(?:\b(?:season\s*\d+|\d+(?:st|nd|rd|th)\s*season|final\s*season|part\s*\d+|cour\s*\d+)\b(?:\s*[:\-–—]\s*.*)?|\b(?:s\s*\d+|ii|iii|iv|v)\b)(?:\s*\))?(?:\s*[\(\[]\s*(?:tv|sub|dub|uncensored|re|\d{4})\s*[\)\]])*\s*$""",
)

private val seasonExtractRegex = Regex(
    """(?i)\b(season\s*\d+|s\s*\d+|\d+(?:st|nd|rd|th)\s*season|part\s*\d+|cour\s*\d+|final\s*season|ii|iii|iv|v)\b(?:\s*[\)\]])?(?:\s*[:\-–—].*|\s*[\(\[]\s*(?:tv|sub|dub|uncensored|re|\d{4})\s*[\)\]])*\s*$""",
)

private val trailingTagRegex = Regex(
    """(?i)(?:\s*[\(\[]\s*(?:tv|sub|dub|uncensored|re|(?:19|20)\d{2})\s*[\)\]]|\s*[-–—]\s*(?:sub|dub|tv|uncensored))\s*$""",
)

private val groupPunctuationRegex = Regex("""[:\-–—'’._]+""")

internal fun baseTitle(raw: String): String {
    var current = raw.trim().replace(Regex("\\s+"), " ")
    while (true) {
        val stripped = current
            .replace(trailingTagRegex, "")
            .replace(seasonSuffixRegex, "")
            .trim()
            .trimEnd(':', '-', '–', '—')
        if (stripped.isEmpty() || stripped == current) break
        current = stripped
    }
    return current
}

internal fun seasonKey(title: AnimeTitle): String =
    "${title.pkg}:${title.sourceId}:${baseTitle(title.anime.title).lowercase()}"

internal fun libraryGroupKey(title: AnimeTitle): String =
    groupPunctuationRegex.replace(baseTitle(title.anime.title).lowercase(), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun parsedSeasonOrder(raw: String): Double {
    val label = seasonExtractRegex.find(raw.trim())?.groupValues?.getOrNull(1)?.lowercase()
        ?: return 1.0
    return when (label) {
        "ii" -> 2.0
        "iii" -> 3.0
        "iv" -> 4.0
        "v" -> 5.0
        "final season" -> 99.0
        else -> Regex("""\d+""").find(label)?.value?.toDoubleOrNull() ?: 1.0
    }
}

internal fun seasonLabel(raw: String, index: Int): String {
    val match = seasonExtractRegex.find(raw.trim())?.groupValues?.getOrNull(1)?.trim()
    return when {
        match != null -> match.replace(Regex("""(?i)^s\s*(\d+)$"""), "Season $1")
            .replaceFirstChar { it.titlecase() }
        index == 0 -> "Season 1"
        else -> "Season ${index + 1}"
    }
}

private val seasonComparator = compareBy<AnimeTitle> {
    it.anime.season_number.takeIf { n -> n > 0 } ?: parsedSeasonOrder(it.anime.title)
}
    .thenBy { it.anime.title.length }
    .thenBy { it.anime.title }

internal fun groupSeries(titles: List<AnimeTitle>): List<List<AnimeTitle>> =
    titles.groupBy(::seasonKey).values.map { group -> group.sortedWith(seasonComparator) }

internal fun groupLibrarySeries(titles: List<AnimeTitle>): List<List<AnimeTitle>> =
    titles.groupBy(::libraryGroupKey).values.map { group -> group.sortedWith(seasonComparator) }

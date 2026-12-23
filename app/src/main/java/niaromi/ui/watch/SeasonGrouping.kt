package niaromi.ui.watch

private val seasonSuffixRegex = Regex(
    """(?i)(?:\s*[:\-–—]\s*|\s+)(?:\(\s*)?(?:\b(?:season\s*\d+|\d+(?:st|nd|rd|th)\s*season|final\s*season|part\s*\d+|cour\s*\d+)\b(?:\s*[:\-–—]\s*.*)?|\b(?:s\s*\d+|ii|iii|iv|v)\b)(?:\s*\))?(?:\s*\(\s*(?:tv|sub|dub|uncensored|re)\s*\))?\s*$""",
)

private val seasonExtractRegex = Regex(
    """(?i)\b(season\s*\d+|s\s*\d+|\d+(?:st|nd|rd|th)\s*season|part\s*\d+|cour\s*\d+|final\s*season|ii|iii|iv|v)\b(?:\s*\))?(?:\s*[:\-–—].*|\s*\(\s*(?:tv|sub|dub|uncensored|re)\s*\))?\s*$""",
)

private val trailingTagRegex = Regex("""(?i)\s*\(\s*(?:tv|sub|dub|uncensored|re)\s*\)\s*$""")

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
    baseTitle(title.anime.title).lowercase()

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
    it.anime.season_number.takeIf { n -> n > 0 } ?: Double.MAX_VALUE
}
    .thenBy { it.anime.title.length }
    .thenBy { it.anime.title }

internal fun groupSeries(titles: List<AnimeTitle>): List<List<AnimeTitle>> =
    titles.groupBy(::seasonKey).values.map { group -> group.sortedWith(seasonComparator) }

internal fun groupLibrarySeries(titles: List<AnimeTitle>): List<List<AnimeTitle>> =
    titles.groupBy(::libraryGroupKey).values.map { group -> group.sortedWith(seasonComparator) }

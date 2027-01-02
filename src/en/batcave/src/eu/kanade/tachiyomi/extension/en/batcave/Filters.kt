package eu.kanade.tachiyomi.extension.en.batcave

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

interface PathFilter {
    val segments: List<String>
}

class TriStateItem(val item: FilterItem) : Filter.TriState(item.name)

open class TriStateGroup(name: String, private val key: String, items: List<FilterItem>) :
    Filter.Group<TriStateItem>(name, items.map(::TriStateItem)),
    PathFilter {

    override val segments get() = state.toSegments(key)
}

private fun List<TriStateItem>.toSegments(key: String) = listOfNotNull(
    filter { it.isIncluded() }.ifEmpty { null }?.joinToString(",", "$key=") { it.item.id.toString() },
    filter { it.isExcluded() }.ifEmpty { null }?.joinToString(",", "exc_$key=") { it.item.id.toString() },
)

class LetterGroup(letter: String, publishers: List<FilterItem>) : Filter.Group<TriStateItem>(letter, publishers.map(::TriStateItem))

class PublisherFilter(publishers: List<FilterItem>) :
    Filter.Group<LetterGroup>(
        "Publisher",
        publishers
            .groupBy { it.name.first().uppercaseChar().takeIf { letter -> letter in 'A'..'Z' }?.toString() ?: "0-9" }
            .map { (letter, items) -> LetterGroup(letter, items) },
    ),
    PathFilter {

    override val segments get() = state.flatMap { it.state }.toSegments("p")
}

class GenreFilter(genres: List<FilterItem>) : TriStateGroup("Genre", "g", genres)

class AgeRatingFilter(ageRatings: List<FilterItem>) : TriStateGroup("Age rating", "adult", ageRatings)

open class TextFilter(name: String, private val key: String) :
    Filter.Text(name),
    PathFilter {

    // The site refuses apostrophes; _ matches any character
    override val segments get() = listOfNotNull(state.trim().ifEmpty { null }?.let { "$key=${it.replace('\'', '_')}" })
}

class WriterFilter : TextFilter("Writer", "w")

class ArtistFilter : TextFilter("Artist", "a")

class YearFilter :
    Filter.Group<TextFilter>("Year of issue", listOf(TextFilter("From", "y[from]"), TextFilter("To", "y[to]"))),
    PathFilter {

    override val segments get() = state.flatMap { it.segments }
}

class SortFilter : Filter.Sort("Sort", SORTS.map { it.first }.toTypedArray(), Selection(RATING, false)) {
    val selected get() = SORTS[state!!.index].second
    val direction get() = if (state!!.ascending) "asc" else "desc"
}

fun FilterList.toPathSegments() = filterIsInstance<PathFilter>().flatMap { it.segments }

// The default, also the order of Popular
private const val RATING = 2

private val SORTS = listOf(
    "Date" to "date",
    "Date of change" to "editdate",
    "Rating" to "rating",
    "Read" to "news_read",
    "Comments" to "comm_num",
    "Title" to "title",
)

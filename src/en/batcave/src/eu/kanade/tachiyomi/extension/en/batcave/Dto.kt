package eu.kanade.tachiyomi.extension.en.batcave

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
class FilterResponse(
    @SerialName("filter_items") val filters: FilterData,
)

@Serializable
class FilterData(
    @SerialName("p") val publishers: FilterValues,
    @SerialName("g") val genres: FilterValues,
    @SerialName("adult") val ageRatings: FilterValues,
)

@Serializable
class FilterValues(
    val values: List<FilterItem>,
)

@Serializable
class FilterItem(
    val id: Int,
    @SerialName("value") val name: String,
)

@Serializable
class ChapterList(
    @SerialName("news_id") private val comicId: Int,
    private val chapters: List<Chapter>,
) {
    fun toSChapters() = chapters.map { it.toSChapter(comicId) }
}

@Serializable
class Chapter(
    private val id: Int,
    private val title: String,
    private val date: String,
) {
    fun toSChapter(comicId: Int) = SChapter(
        url = "/reader/$comicId/$id",
        name = title,
        number = ISSUE_NUMBER.find(title)?.groupValues?.get(1)?.toDouble(),
        dateUpload = DATE_FORMAT.tryParseDate(date),
    )
}

@Serializable
class RenderedPage(
    val url: String,
    val status: Int,
    val html: String,
)

@Serializable
class ReaderPages(
    val images: List<String>,
    val placeholders: Boolean,
)

@Serializable
class StructuredData(
    @SerialName("@graph") private val items: List<Item>,
) {
    val genres get() = items.flatMap { it.genre }

    @Serializable
    class Item(
        val genre: List<String> = emptyList(),
    )
}

@Serializable
class RelatedComic(
    private val url: String,
    private val title: String,
    private val thumbnail: String?,
) {
    fun toSManga() = SManga(url = url, title = title, thumbnailUrl = thumbnail)
}

private val ISSUE_NUMBER = Regex("""#(\d+(?:\.\d+)?)""")

private val DATE_FORMAT = DateTimeFormatter.ofPattern("d.M.yyyy", Locale.ROOT).withZone(ZoneId.of("Europe/Moscow"))

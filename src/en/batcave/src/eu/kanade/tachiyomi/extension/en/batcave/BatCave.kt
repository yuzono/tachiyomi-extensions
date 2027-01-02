package eu.kanade.tachiyomi.extension.en.batcave

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.setMobileUserAgent
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.WebViewTimeoutException
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstance
import keiyoushi.utils.ownTextOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.parseCount
import keiyoushi.utils.runWebView
import keiyoushi.utils.textOrNull
import keiyoushi.utils.toJsonElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

@Source
abstract class BatCave : KeiSource() {

    // The reader answers desktop browsers with a 401
    override fun Headers.Builder.configureHeaders() = setMobileUserAgent()

    override fun OkHttpClient.Builder.configureClient() = apply {
        addInterceptor(ImageInterceptor(baseUrl))
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage = catalog(page, FilterList(SortFilter()))

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            if (page > 1) addPathSegments("page/$page/")
        }.build()

        val document = openPage(url.toString())

        val entries = document.select("#content-load > .latest.grid-item").mapNotNull { element ->
            val link = element.selectFirst(".latest__title > a")!!
            SManga(
                url = link.absUrl("href").toHttpUrl().encodedPath,
                title = link.ownTextOrNull() ?: return@mapNotNull null,
                // The size the other lists use
                thumbnailUrl = element.selectFirst("img")?.absUrl("src")?.replace("/120x180/", "/300x450/"),
            )
        }

        val hasNextPage = document.selectFirst("li.pagination a[href]") != null

        return MangasPage(entries, hasNextPage)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isEmpty()) return catalog(page, filters)
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("search")
            addPathSegment(query)
            if (page > 1) addPathSegments("page/$page/")
        }.build()
        return parseSearchMangas(openPage(url.toString()))
    }

    private suspend fun catalog(page: Int, filters: FilterList): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("ComicList")
            // Without filters the site redirects to a list with half the comics a page
            filters.toPathSegments().ifEmpty { listOf("exc_g=0") }.forEach(::addPathSegment)
            if (page > 1) addPathSegments("page/$page")
            addPathSegment("")
        }.build()

        return parseSearchMangas(openPage(url.toString(), filters.firstInstance<SortFilter>()))
    }

    private fun parseSearchMangas(document: Document): MangasPage {
        val entries = document.selectFirst("#dle-content")!!.select("> .readed").map { element ->
            val link = element.selectFirst(".readed__title > a")!!
            SManga(
                url = link.absUrl("href").toHttpUrl().encodedPath,
                title = link.ownText(),
                thumbnailUrl = element.selectFirst("img")?.absUrl("data-src"),
            )
        }
        val hasNextPage = document.selectFirst("div.pagination__pages")
            ?.children()?.last()?.tagName() == "a"

        return MangasPage(entries, hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val comicId = COMIC_PATH.matchEntire(url.encodedPath)?.groupValues?.get(1) ?: return null
        // The site redirects any slug to the comic's own
        return parseMangaDetails(openPage("$baseUrl/$comicId-comic.html")).apply { initialized = true }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = openPage(getMangaUrl(manga))
        return SMangaUpdate(parseMangaDetails(document), parseChapterList(document))
    }

    private fun parseMangaDetails(document: Document) = SManga(
        url = document.location().toHttpUrl().encodedPath,
        title = document.selectFirst("header.page__header h1")!!.text(),
        thumbnailUrl = document.selectFirst("div.page__poster img")?.absUrl("src"),
        author = document.getPageListItem("Writer"),
        artist = document.getPageListItem("Artist"),
        status = when (document.getPageListItem("Release type")) {
            "Ongoing" -> SManga.Status.ONGOING
            "Completed" -> SManga.Status.COMPLETED
            else -> SManga.Status.UNKNOWN
        },
        contentRating = when (document.selectFirst(".page__poster .poster__label--age")?.text()) {
            "13+" -> SManga.ContentRating.Teen
            "18+" -> SManga.ContentRating.Adults
            else -> null
        },
        rating = document.parseRating(),
        // "706 people added to their list"
        stats = SManga.Stats(followers = document.selectFirst(".page__activity-title")?.text()?.parseCount()),
        description = MarkdownDescription.Builder().description(document.selectFirst("div.page__text")).build(),
        genres = document.selectFirst("script[type=application/ld+json]:containsData(ComicSeries)")?.data()
            ?.parseAs<StructuredData>()?.genres.orEmpty() + "Comic",
        extraInfo = listOf(
            SManga.ExtraInfo("Publisher", document.getPageListItem("Publisher")),
            SManga.ExtraInfo("Year", document.getPageListItem("Year")),
            SManga.ExtraInfo("Characters", document.select(".char-block .char-chip").eachAttr("title")),
        ),
        memo = buildJsonObject {
            val similar = document.select(".page__similar-panel.is-active .scroller-2 a.poster").mapNotNull {
                RelatedComic(
                    url = it.absUrl("href").toHttpUrl().encodedPath,
                    title = it.selectFirst(".poster__title")?.textOrNull() ?: return@mapNotNull null,
                    thumbnail = it.selectFirst("img")?.absUrl("src"),
                )
            }
            put(RELATED_COMICS, similar.toJsonElement())
        },
    )

    // Unrated comics show a score of 0 with 0 votes
    private fun Document.parseRating(): SManga.Rating? {
        val votes = selectFirst(".page__poster-rating-votes [data-vote-num-id]")?.text()?.parseCount()?.takeIf { it > 0 } ?: return null
        return SManga.Rating.of(selectFirst(".page__poster-rating-score")?.text()?.toDoubleOrNull(), max = 5, votes = votes)
    }

    private fun Document.getPageListItem(label: String): String? = selectFirst(".page__list > li:has(> div:contains($label))")
        ?.text()?.substringAfter(":")?.trim()?.ifEmpty { null }

    private fun parseChapterList(document: Document): List<SChapter> = document.selectFirst("script:containsData(window.__DATA__ = )")!!.data()
        .substringAfter("window.__DATA__ = ")
        .substringBefore("window.__DATA__")
        .substringBeforeLast(";")
        .parseAs<ChapterList>().toSChapters()

    override val supportsRelatedMangas get() = true

    override suspend fun getRelatedMangaList(manga: SManga): List<SManga> = manga.memo[RELATED_COMICS]
        ?.parseAs<List<RelatedComic>>()?.map { it.toSManga() }.orEmpty()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        awaitReaderSlot()
        val reader = readPage(getChapterUrl(chapter), READER_PAGES_SCRIPT).parseAs<ReaderPages>()
        if (reader.placeholders) throw Exception(LIMIT_MESSAGE)

        return reader.images.mapIndexed { index, image -> Page(index, imageUrl = image) }
    }

    private val readerMutex = Mutex()
    private val readerOpens = ArrayDeque<TimeMark>()

    // The site sends placeholders after 60 chapters in 10 minutes; rateLimit doesn't see WebView requests
    private suspend fun awaitReaderSlot() = readerMutex.withLock {
        if (readerOpens.size == 5) {
            delay(1.minutes - readerOpens.first().elapsedNow())
            readerOpens.removeFirst()
        }
        readerOpens.addLast(TimeSource.Monotonic.markNow())
    }

    private suspend fun openPage(url: String, sort: SortFilter? = null): Document {
        val page = readPage(url, pageScript(sort)).parseAs<RenderedPage>()
        if (page.status >= 400) throw HttpException(page.status)
        return page.html.asJsoup(page.url)
    }

    // The first result of the script that isn't null, as JSON
    private suspend fun readPage(url: String, script: String): String = try {
        runWebView {
            userAgent = headers["User-Agent"]!!
            blockImages = true
            onReceivedError { request, error ->
                if (request.isForMainFrame) reject(IOException("Page didn't load: ${error.description}"))
            }
            poll(200.milliseconds) { evaluateJs(script) { if (it != "null") resolve(it) } }
            loadUrl(url)
        }
    } catch (e: WebViewTimeoutException) {
        throw Exception("Page didn't load, retry or open it in WebView", e)
    }

    // Null on the site's guard page, which passes by itself
    private fun pageScript(sort: SortFilter?) = """
        (() => {
            if (document.readyState === 'loading' || location.origin !== '$baseUrl' || location.pathname.startsWith('/_c')) return null;
            const status = performance.getEntriesByType('navigation')[0]?.responseStatus ?? 200;
            ${if (sort == null) "" else sortScript(sort)}
            return { url: location.href, status, html: document.documentElement.outerHTML };
        })();
    """.trimIndent()

    // The site keeps the sort in its session and marks the active one with the direction a click switches it to.
    // Another sort is sent once, and the page that answers is taken as it is
    private fun sortScript(sort: SortFilter) = """
        if (status < 400) {
            const form = document.querySelector('#news_set_sort');
            const sentFrom = sessionStorage.getItem('sortSentFrom');
            if (sentFrom === String(performance.timeOrigin)) return null;
            if (!sentFrom && !form.querySelector('.sort_by_${sort.selected}.${if (sort.direction == "asc") "desc" else "asc"}')) {
                sessionStorage.setItem('sortSentFrom', performance.timeOrigin);
                form.dlenewssortby.value = '${sort.selected}';
                form.dledirection.value = '${sort.direction}';
                form.submit();
                return null;
            }
        }
    """.trimIndent()

    override val supportsFilterFetching = true

    override suspend fun fetchFilterData(): JsonElement = openPage("$baseUrl/comix/")
        .selectFirst("script:containsData(window.__XFILTER__)")!!.data()
        .substringAfter("window.__XFILTER__ = ")
        .substringBeforeLast(";")
        .parseAs<FilterResponse>().filters.toJsonElement()

    override fun getFilterList(data: JsonElement?): FilterList {
        val fetched = data?.parseAs<FilterData>()
        return FilterList(
            listOfNotNull(
                Filter.Header("Filters don't work with text search"),
                Filter.Separator(),
                SortFilter(),
                YearFilter(),
                WriterFilter(),
                ArtistFilter(),
                fetched?.let { PublisherFilter(it.publishers.values) },
                fetched?.let { GenreFilter(it.genres.values) },
                fetched?.let { AgeRatingFilter(it.ageRatings.values) },
            ),
        )
    }

    companion object {
        private val COMIC_PATH = Regex("""/(?:reader/)?(\d+)(?:/\d+|-.+\.html)""")
        private const val RELATED_COMICS = "relatedComics"

        // Null until the reader has stored its page list. Past the limit that list is the html's own, placeholders after page 1
        private val READER_PAGES_SCRIPT = """
            (() => {
                if (!window.__DATA__) return null;
                const { images, pages } = window.__DATA__;
                const loaded = pages <= 1 || Object.keys(sessionStorage).some((key) => key.startsWith('bc_ch_'));
                if (!loaded) return null;
                const urls = images.slice(0, pages).map((image) => new URL(image, location.href));
                const secondPage = urls[1]?.pathname.split('/').pop();
                return {
                    images: urls.map((url) => url.href),
                    placeholders: urls.length > 1 && [...document.scripts].some((script) => script.text.includes(secondPage)),
                };
            })();
        """.trimIndent()
    }
}

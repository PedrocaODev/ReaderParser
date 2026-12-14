package com.opus.readerparser.sources.asurascans

import com.opus.readerparser.core.util.computeSourceId
import com.opus.readerparser.domain.model.Chapter
import com.opus.readerparser.domain.model.ChapterContent
import com.opus.readerparser.domain.model.ContentType
import com.opus.readerparser.domain.model.FilterList
import com.opus.readerparser.domain.model.Series
import com.opus.readerparser.domain.model.SeriesStatus
import com.opus.readerparser.testutil.mockHttpClient
import com.opus.readerparser.testutil.respondHtml
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser tests for [AsuraScans] using [mockHttpClient] + inline HTML snippets.
 */
class AsuraScansTest {

    private val seriesDetailHtml = """
        <html lang="en">
        <head>
          <meta name="description" content="You're a genius. Those words he heard as a child were poison. Encrid dreamed of becoming a knight..." />
        </head>
        <body>
          <article>
            <div id="desktop-cover-container">
              <img src="https://cdn.asurascans.com/asura-images/covers/eternally-regressing-knight.b0c5e0-400.webp" alt="Eternally Regressing Knight" />
            </div>
            <h1>Eternally Regressing Knight</h1>
            <a href="/browse?author=Kanara">Kanara</a>
            <a href="/browse?artist=JQ%20Comics">JQ Comics</a>
            <span class="capitalize"> ongoing </span>
            <a href="/browse?genres=action"> Action </a>
            <a href="/browse?genres=adventure"> Adventure </a>
            <a href="/browse?genres=fantasy"> Fantasy </a>
            <a href="/browse?genres=regression"> Regression </a>
            <a href="/comics/eternally-regressing-knight-b6e039fe/chapter/108" data-astro-prefetch="hover">
              <span class="font-medium">Chapter 108</span><span class="text-sm text-white/40">22 hours ago</span>
            </a>
            <a href="/comics/eternally-regressing-knight-b6e039fe/chapter/107" data-astro-prefetch="hover">
              <span class="font-medium">Chapter 107</span><span class="text-sm text-white/40">last week</span>
            </a>
            <a href="/comics/eternally-regressing-knight-b6e039fe/chapter/106" data-astro-prefetch="hover">
              <span class="font-medium">Chapter 106</span><span class="text-sm text-white/40">Apr 4, 2026</span>
            </a>
            <a href="/comics/eternally-regressing-knight-b6e039fe/chapter/105" data-astro-prefetch="hover">
              <span class="font-medium">Chapter 105</span><span class="text-sm text-white/40">3 weeks ago</span>
            </a>
          </article>
        </body>
        </html>
    """.trimIndent()

    // =========================================================================
    // Identity
    // =========================================================================

    @Test
    fun `id is computed from name + lang + type`() = runTest {
        val source = asuraScans("<html></html>")

        assertEquals(
            computeSourceId("AsuraScans", "en", ContentType.MANHWA),
            source.id,
        )
    }

    @Test
    fun `type is MANHWA`() = runTest {
        val source = asuraScans("<html></html>")
        assertEquals(ContentType.MANHWA, source.type)
    }

    @Test
    fun `name is AsuraScans`() = runTest {
        val source = asuraScans("<html></html>")
        assertEquals("AsuraScans", source.name)
    }

    @Test
    fun `lang is en`() = runTest {
        val source = asuraScans("<html></html>")
        assertEquals("en", source.lang)
    }

    @Test
    fun `baseUrl is asurascans dot com`() = runTest {
        val source = asuraScans("<html></html>")
        assertEquals("https://asurascans.com", source.baseUrl)
    }

    // =========================================================================
    // getPopular — browse page fixtures
    // =========================================================================

    @Test
    fun `getPopular page 1 and 2 request distinct urls and parse distinct content`() = runTest {
        val page1Html = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/page-one-b6e039fe"><img src="https://cdn.asurascans.com/page-one.webp"/></a>
                  <div class="p-3">
                    <a href="/comics/page-one-b6e039fe"><h3>Page One</h3></a>
                    <div><span>10 Chapters</span><span class="capitalize">Ongoing</span></div>
                  </div>
                </div>
              </div>
              <a href="/browse?page=2" aria-label="Next page">Next</a>
            </body></html>
        """.trimIndent()
        val page2Html = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/page-two-b6e039fe"><img src="https://cdn.asurascans.com/page-two.webp"/></a>
                  <div class="p-3">
                    <a href="/comics/page-two-b6e039fe"><h3>Page Two</h3></a>
                    <div><span>20 Chapters</span><span class="capitalize">Completed</span></div>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val requestedUrls = mutableListOf<String>()
        val source = AsuraScans(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when {
                    request.url.encodedPath == "/browse" && request.url.parameters["page"] == null -> respondHtml(page1Html)
                    request.url.encodedPath == "/browse" && request.url.parameters["page"] == "2" -> respondHtml(page2Html)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val page1 = source.getPopular(1)
        val page2 = source.getPopular(2)

        assertEquals(
            listOf(
                "https://asurascans.com/browse",
                "https://asurascans.com/browse?page=2",
            ),
            requestedUrls,
        )
        assertEquals("Page One", page1.series.single().title)
        assertEquals("Page Two", page2.series.single().title)
        assertNotEquals(page1.series.single().title, page2.series.single().title)
        assertTrue(page1.hasNextPage)
        assertFalse(page2.hasNextPage)
    }

    @Test
    fun `getPopular hasNextPage true when Next page link exists`() = runTest {
        val html = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/eternally-regressing-knight-b6e039fe">
                    <img src="https://cdn.asurascans.com/asura-images/covers/eternally-regressing-knight.b0c5e0-400.webp" alt="Eternally Regressing Knight" />
                  </a>
                  <div class="p-3">
                    <a href="/comics/eternally-regressing-knight-b6e039fe"><h3>Eternally Regressing Knight</h3></a>
                    <div><span>109 Chapters</span><span class="capitalize">ongoing</span></div>
                  </div>
                </div>
                <div class="series-card">
                  <a href="/comics/sword-devouring-swordmaster-b6e039fe">
                    <img src="https://cdn.asurascans.com/asura-images/covers/sword-devouring-swordmaster.1b5fe5-400.webp" alt="Sword-Devouring Swordmaster" />
                  </a>
                  <div class="p-3">
                    <a href="/comics/sword-devouring-swordmaster-b6e039fe"><h3>Sword-Devouring Swordmaster</h3></a>
                    <div><span>27 Chapters</span><span class="capitalize">ongoing</span></div>
                  </div>
                </div>
                <div class="series-card">
                  <a href="/comics/the-great-mage-returns-after-4000-years-b6e039fe">
                    <img src="https://cdn.asurascans.com/asura-images/covers/the-great-mage-returns-after-4000-years.c5b622-400.webp" alt="The Great Mage Returns After 4000 Years" />
                  </a>
                  <div class="p-3">
                    <a href="/comics/the-great-mage-returns-after-4000-years-b6e039fe"><h3>The Great Mage Returns After 4000 Years</h3></a>
                    <div><span>255 Chapters</span><span class="capitalize">ongoing</span></div>
                  </div>
                </div>
              </div>
              <a href="/browse?page=2" aria-label="Next page">Next</a>
            </body></html>
        """.trimIndent()
        val source = asuraScans(html)

        val result = source.getPopular(1)

        assertEquals(3, result.series.size)
        assertEquals("Eternally Regressing Knight", result.series[0].title)
        assertEquals(source.id, result.series[0].sourceId)
        assertTrue("Fixture has Next page link", result.hasNextPage)
    }

    // =========================================================================
    // getLatest — homepage latest updates
    // =========================================================================

    @Test
    fun `getLatest page 1 parses series from latest updates grid`() = runTest {
        val html = """
            <html><body>
              <div class="grid grid-cols-1 md:grid-cols-2 content-start px-4 md:px-8">
                <div class="grid grid-cols-12 gap-2 py-4 px-2 border-b border-[#312f40]">
                  <a href="/comics/eternally-regressing-knight-b6e039fe"><img src="https://cdn.asurascans.com/asura-images/covers/eternally-regressing-knight.b0c5e0-400.webp" /></a>
                  <div><a href="/comics/eternally-regressing-knight-b6e039fe" class="font-bold text-base line-clamp-1">Eternally Regressing Knight</a></div>
                </div>
                <div class="grid grid-cols-12 gap-2 py-4 px-2 border-b border-[#312f40]">
                  <a href="/comics/solo-max-level-newbie-b6e039fe"><img src="https://cdn.asurascans.com/asura-images/covers/solo-max-level-newbie.abc123-400.webp" /></a>
                  <div><a href="/comics/solo-max-level-newbie-b6e039fe" class="font-bold text-base line-clamp-1">Solo Max-Level Newbie</a></div>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val source = asuraScans(html)

        val result = source.getLatest(1)

        assertFalse("Homepage has no pagination", result.hasNextPage)
        assertEquals(2, result.series.size)

        assertEquals("Eternally Regressing Knight", result.series[0].title)
        assertEquals(source.id, result.series[0].sourceId)
        assertTrue(result.series[0].url.endsWith("-b6e039fe"))
        assertNotNull(result.series[0].coverUrl)
        assertTrue(result.series[0].coverUrl!!.contains("cdn.asurascans.com"))

        assertEquals("Solo Max-Level Newbie", result.series[1].title)
    }

    @Test
    fun `getLatest page 2 returns empty SeriesPage`() = runTest {
        val source = asuraScans("<html></html>")
        val result = source.getLatest(2)
        assertTrue(result.series.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `getPopular and getLatest use distinct urls and return distinct content`() = runTest {
        val popularHtml = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/popular-series-b6e039fe"><img src="https://cdn.asurascans.com/pop.webp"/></a>
                  <div class="p-3">
                    <a href="/comics/popular-series-b6e039fe"><h3>Popular Series</h3></a>
                    <div><span>10 Chapters</span><span class="capitalize">Ongoing</span></div>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val latestHtml = """
            <html><body>
              <div class="grid grid-cols-12 gap-2 py-4 px-2 border-b border-[#312f40]">
                <a href="/comics/latest-series-b6e039fe" class="col-span-4">
                  <img src="https://cdn.asurascans.com/latest.webp" />
                </a>
                <div class="col-span-8 flex flex-col min-w-0">
                  <a href="/comics/latest-series-b6e039fe" class="font-bold text-base line-clamp-1">Latest Series</a>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val requestedUrls = mutableListOf<String>()
        val source = AsuraScans(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when {
                    request.url.encodedPath == "/browse" -> respondHtml(popularHtml)
                    request.url.encodedPath.isEmpty() -> respondHtml(latestHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val popular = source.getPopular(1)
        val latest = source.getLatest(1)

        assertEquals(listOf("https://asurascans.com/browse", "https://asurascans.com"), requestedUrls.map { it.removeSuffix("/") })
        assertTrue("Popular series URL should not be blank", popular.series.single().url.isNotBlank())
        assertTrue("Latest series URL should not be blank", latest.series.single().url.isNotBlank())
        assertEquals("Popular Series", popular.series.single().title)
        assertEquals("Latest Series", latest.series.single().title)
        assertNotEquals(popular.series.single().url, latest.series.single().url)
    }

    // =========================================================================
    // search
    // =========================================================================

    @Test
    fun `search page 1 and 2 request distinct urls and parse distinct content`() = runTest {
        val page1Html = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/search-one-b6e039fe"><img src="https://cdn.asurascans.com/search-one.webp"/></a>
                  <div class="p-3">
                    <a href="/comics/search-one-b6e039fe"><h3>Search One</h3></a>
                    <div><span>7 Chapters</span><span class="capitalize">Ongoing</span></div>
                  </div>
                </div>
              </div>
              <a href="/browse?search=solo%20leveling&page=2" aria-label="Next page">Next</a>
            </body></html>
        """.trimIndent()
        val page2Html = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/search-two-b6e039fe"><img src="https://cdn.asurascans.com/search-two.webp"/></a>
                  <div class="p-3">
                    <a href="/comics/search-two-b6e039fe"><h3>Search Two</h3></a>
                    <div><span>12 Chapters</span><span class="capitalize">Completed</span></div>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val requestedUrls = mutableListOf<String>()
        val source = AsuraScans(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when {
                    request.url.encodedPath == "/browse" && request.url.parameters["search"] == "solo leveling" && request.url.parameters["page"] == null -> respondHtml(page1Html)
                    request.url.encodedPath == "/browse" && request.url.parameters["search"] == "solo leveling" && request.url.parameters["page"] == "2" -> respondHtml(page2Html)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val page1 = source.search("solo leveling", 1, FilterList())
        val page2 = source.search("solo leveling", 2, FilterList())

        assertEquals(
            listOf(
                "https://asurascans.com/browse?search=solo%20leveling",
                "https://asurascans.com/browse?search=solo%20leveling&page=2",
            ),
            requestedUrls,
        )
        assertEquals("Search One", page1.series.single().title)
        assertEquals("Search Two", page2.series.single().title)
        assertNotEquals(page1.series.single().title, page2.series.single().title)
        assertTrue(page1.hasNextPage)
        assertFalse(page2.hasNextPage)
    }

    @Test
    fun `search parses results`() = runTest {
        val html = """
            <html><body>
              <div id="series-grid">
                <div class="series-card">
                  <a href="/comics/solo-max-level-newbie-b6e039fe"><img src="https://cdn.asurascans.com/asura-images/covers/solo-max-level-newbie.abc123-400.webp" /></a>
                  <div class="p-3">
                    <a href="/comics/solo-max-level-newbie-b6e039fe"><h3>Solo Max-Level Newbie</h3></a>
                    <div><span class="capitalize">ongoing</span></div>
                  </div>
                </div>
                <div class="series-card">
                  <a href="/comics/emperor-of-solo-play-b6e039fe"><img src="https://cdn.asurascans.com/asura-images/covers/emperor-of-solo-play.0d7530-400.webp" /></a>
                  <div class="p-3">
                    <a href="/comics/emperor-of-solo-play-b6e039fe"><h3>Emperor of Solo Play</h3></a>
                    <div><span class="capitalize">ongoing</span></div>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val source = asuraScans(html)

        val result = source.search("solo", 1, FilterList())

        assertEquals(2, result.series.size)
        assertEquals("Solo Max-Level Newbie", result.series[0].title)
        assertEquals("Emperor of Solo Play", result.series[1].title)
    }

    // =========================================================================
    // getSeriesDetails
    // =========================================================================

    @Test
    fun `getSeriesDetails enriches with author artist description genres status`() = runTest {
        val source = asuraScans(seriesDetailHtml)

        val input = Series(
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            title = "Eternally Regressing Knight",
            type = ContentType.MANHWA,
        )
        val result = source.getSeriesDetails(input)

        assertEquals("Kanara", result.author)
        assertEquals("JQ Comics", result.artist)
        assertEquals("Eternally Regressing Knight", result.title) // preserved
        assertEquals(SeriesStatus.ONGOING, result.status)
        assertEquals(4, result.genres.size)
        assertTrue(result.genres.contains("Action"))
        assertTrue(result.genres.contains("Fantasy"))
        assertNotNull("Description should be present", result.description)
        assertTrue(result.description!!.contains("genius"))
        assertNotNull("Cover URL should be present", result.coverUrl)
    }

    @Test
    fun `getSeriesDetails prefers extracted detail title`() = runTest {
        val source = asuraScans(seriesDetailHtml)

        val result = source.getSeriesDetails(
            Series(source.id, "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe", "Listing title", type = ContentType.MANHWA),
        )

        assertEquals("Eternally Regressing Knight", result.title)
    }

    @Test
    fun `getSeriesDetails falls back to nonblank incoming title when detail title is blank`() = runTest {
        val source = asuraScans("<html><body><article></article></body></html>")

        val result = source.getSeriesDetails(
            Series(source.id, "https://asurascans.com/comics/test", "Listing title", type = ContentType.MANHWA),
        )

        assertEquals("Listing title", result.title)
    }

    @Test
    fun `getSeriesDetails does not use blank incoming title when detail title is blank`() = runTest {
        val source = asuraScans("<html><body><article></article></body></html>")

        val result = source.getSeriesDetails(
            Series(source.id, "https://asurascans.com/comics/test", "   ", type = ContentType.MANHWA),
        )

        assertEquals("", result.title)
    }

    // =========================================================================
    // getChapterList
    // =========================================================================

    @Test
    fun `getChapterList parses chapter rows from series detail`() = runTest {
        val source = asuraScans(seriesDetailHtml)

        val series = Series(
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            title = "Eternally Regressing Knight",
            type = ContentType.MANHWA,
        )
        val chapters = source.getChapterList(series)

        assertEquals(4, chapters.size)

        // Chapter 108 (latest, first in list)
        assertEquals("Chapter 108", chapters[0].name)
        assertEquals(108f, chapters[0].number)
        assertTrue(chapters[0].url.contains("/chapter/108"))
        assertEquals(series.url, chapters[0].seriesUrl)
        assertEquals(source.id, chapters[0].sourceId)

        // Chapter 107 - relative date "last week"
        assertEquals("Chapter 107", chapters[1].name)
        assertEquals(107f, chapters[1].number)
        assertNotNull("'last week' should parse to a date", chapters[1].uploadDate)

        // Chapter 106 - absolute date "Apr 4, 2026"
        assertEquals("Chapter 106", chapters[2].name)
        assertEquals(106f, chapters[2].number)
        assertNotNull("Absolute date should parse", chapters[2].uploadDate)

        // Chapter 105 - relative date "3 weeks ago"
        assertEquals("Chapter 105", chapters[3].name)
        assertEquals(105f, chapters[3].number)
        assertNotNull("'3 weeks ago' should parse to a date", chapters[3].uploadDate)
    }

    // =========================================================================
    // getChapterContent — manhwa pages
    // =========================================================================

    @Test
    fun `getChapterContent returns Pages with images in reading order`() = runTest {
        val html = """
            <html><body>
              <div data-page="0"><img src="https://cdn.asurascans.com/asura-images/chapters/eternally-regressing-knight/1/c4aabc.webp"/></div>
              <div data-page="1"><img src="https://cdn.asurascans.com/asura-images/chapters/eternally-regressing-knight/1/0327cb.webp"/></div>
              <div data-page="2"><img src="https://cdn.asurascans.com/asura-images/chapters/eternally-regressing-knight/1/827e65.webp"/></div>
              <div data-page="3"><img src="https://cdn.asurascans.com/asura-images/chapters/eternally-regressing-knight/1/e576cc.webp"/></div>
              <div data-page="4"><img src="https://cdn.asurascans.com/asura-images/chapters/eternally-regressing-knight/1/a509c9.webp"/></div>
            </body></html>
        """.trimIndent()
        val source = asuraScans(html)

        val chapter = com.opus.readerparser.domain.model.Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )
        val content = source.getChapterContent(chapter)

        assertTrue("Should be Pages", content is ChapterContent.Pages)
        val pages = (content as ChapterContent.Pages).imageUrls

        assertEquals(5, pages.size)
        assertTrue("All URLs should be absolute", pages.all { it.startsWith("https://") })
        assertTrue("Pages should contain CDN URLs", pages.all { it.contains("cdn.asurascans.com") })
        assertTrue(pages[0].contains("c4aabc.webp"))
        assertTrue(pages[4].contains("a509c9.webp"))
    }

    @Test
    fun `getChapterContent for fractional chapter does not request integer api and parses html`() = runTest {
        val chapterHtml = """
            <html><body>
              <div data-page="1"><img src="https://cdn.asurascans.com/page1.webp"/></div>
              <div data-page="2"><img src="https://cdn.asurascans.com/page2.webp"/></div>
            </body></html>
        """.trimIndent()
        val requestedUrls = mutableListOf<String>()
        val source = AsuraScans(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/12.5" -> respondHtml(chapterHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/12.5",
            name = "Chapter 12.5",
            number = 12.5f,
        )

        val content = source.getChapterContent(chapter)

        assertTrue(content is ChapterContent.Pages)
        assertEquals(
            listOf("https://cdn.asurascans.com/page1.webp", "https://cdn.asurascans.com/page2.webp"),
            (content as ChapterContent.Pages).imageUrls,
        )
        assertFalse(
            "Must not request integer chapter-12 API endpoint",
            requestedUrls.any { it.contains("chapter-12") || it.contains("api.asurascans.com") },
        )
        assertEquals(
            listOf("https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/12.5"),
            requestedUrls,
        )
    }

    @Test
    fun `getChapterContent for integer chapter requests api endpoint`() = runTest {
        val apiJson = """
            {
              "data": {
                "chapter": {
                  "pages": [
                    {"url": "https://cdn.asurascans.com/api-page1.webp"},
                    {"url": "https://cdn.asurascans.com/api-page2.webp"}
                  ]
                }
              }
            }
        """.trimIndent()
        val requestedUrls = mutableListOf<String>()
        val source = AsuraScans(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://api.asurascans.com/api/series/eternally-regressing-knight/chapters/chapter-1" -> respond(
                        content = apiJson,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )

        val content = source.getChapterContent(chapter)

        assertTrue(content is ChapterContent.Pages)
        assertEquals(
            listOf("https://cdn.asurascans.com/api-page1.webp", "https://cdn.asurascans.com/api-page2.webp"),
            (content as ChapterContent.Pages).imageUrls,
        )
        assertEquals(
            listOf("https://api.asurascans.com/api/series/eternally-regressing-knight/chapters/chapter-1"),
            requestedUrls,
        )
    }

    @Test
    fun `getChapterContent falls back to html when api returns empty pages`() = runTest {
        val apiEmptyJson = """{"data":{"chapter":{"pages":[]}}}"""
        val chapterHtml = """
            <html><body>
              <div data-page="1"><img src="https://cdn.asurascans.com/fallback-page1.webp"/></div>
            </body></html>
        """.trimIndent()
        val source = AsuraScans(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://api.asurascans.com/api/series/eternally-regressing-knight/chapters/chapter-1" -> respond(
                        content = apiEmptyJson,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json"),
                    )
                    "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1" -> respondHtml(chapterHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )

        val content = source.getChapterContent(chapter)

        assertTrue(content is ChapterContent.Pages)
        assertEquals(
            listOf("https://cdn.asurascans.com/fallback-page1.webp"),
            (content as ChapterContent.Pages).imageUrls,
        )
    }

    @Test
    fun `getChapterContent throws when api empty and html fallback has zero pages`() = runTest {
        val apiEmptyJson = """{"data":{"chapter":{"pages":[]}}}"""
        val chapterEmptyHtml = """<html><body><p>No pages here</p></body></html>"""
        val source = AsuraScans(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://api.asurascans.com/api/series/eternally-regressing-knight/chapters/chapter-1" -> respond(
                        content = apiEmptyJson,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json"),
                    )
                    "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1" -> respondHtml(chapterEmptyHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )

        try {
            source.getChapterContent(chapter)
            throw AssertionError("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals(
                "No pages found for chapter: https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
                e.message,
            )
        }
    }

    @Test
    fun `getChapterContent throws when api fails with 500 and html fallback has zero pages`() = runTest {
        val chapterEmptyHtml = """<html><body><p>No pages here</p></body></html>"""
        val source = AsuraScans(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://api.asurascans.com/api/series/eternally-regressing-knight/chapters/chapter-1" -> respond(
                        content = "Internal Server Error",
                        status = HttpStatusCode.InternalServerError,
                    )
                    "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1" -> respondHtml(chapterEmptyHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )

        try {
            source.getChapterContent(chapter)
            throw AssertionError("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals(
                "No pages found for chapter: https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
                e.message,
            )
        }
    }

    @Test
    fun `getChapterContent throws when api throws exception and html fallback has zero pages`() = runTest {
        val chapterEmptyHtml = """<html><body><p>No pages here</p></body></html>"""
        val source = AsuraScans(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://api.asurascans.com/api/series/eternally-regressing-knight/chapters/chapter-1" -> throw java.io.IOException("Network down")
                    "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1" -> respondHtml(chapterEmptyHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )

        try {
            source.getChapterContent(chapter)
            throw AssertionError("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals(
                "No pages found for chapter: https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
                e.message,
            )
        }
    }

    @Test
    fun `getChapterContent throws when fractional chapter has zero pages in html`() = runTest {
        val chapterEmptyHtml = """<html><body><p>No pages here</p></body></html>"""
        val source = AsuraScans(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/12.5" -> respondHtml(chapterEmptyHtml)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/12.5",
            name = "Chapter 12.5",
            number = 12.5f,
        )

        try {
            source.getChapterContent(chapter)
            throw AssertionError("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals(
                "No pages found for chapter: https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/12.5",
                e.message,
            )
        }
    }

    @Test
    fun `getChapterContent rethrows CancellationException from api request`() = runTest {
        val source = AsuraScans(
            mockHttpClient { request ->
                if (request.url.toString().contains("api.asurascans.com")) {
                    throw CancellationException("API cancelled")
                }
                respondHtml("<html></html>")
            }
        )

        val chapter = Chapter(
            seriesUrl = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe",
            sourceId = source.id,
            url = "https://asurascans.com/comics/eternally-regressing-knight-b6e039fe/chapter/1",
            name = "Chapter 1",
            number = 1f,
        )

        try {
            source.getChapterContent(chapter)
            throw AssertionError("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("API cancelled", e.message)
        }
    }

    // =========================================================================
    // Error paths — throws on missing required elements
    // =========================================================================

    @Test
    fun `seriesFromElement throws when cover link is missing`() = runTest {
        val html = """<div id="series-grid">
            <div class="series-card">
              <h3>No Cover Link Title</h3>
            </div>
          </div>""".trimIndent()
        val source = asuraScans(html)

        try {
            source.getPopular(1)
            throw AssertionError("Expected an exception but none was thrown")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("Series card missing cover link"))
        }
    }

    @Test
    fun `chapterFromElement throws when URL cannot be resolved`() = runTest {
        val html = """
            <html><body>
              <a data-astro-prefetch="hover" href="/comics/slug-b6e039fe/chapter/1">Chapter 1</a>
            </body></html>
        """.trimIndent()
        val source = asuraScans(html)
        // Invalid base URL with a space forces Jsoup's absUrl to fail resolution
        // and return "", which triggers the error inside chapterFromElement.
        val series = Series(
            sourceId = source.id,
            url = "not a url",
            title = "Test",
            type = ContentType.MANHWA,
        )

        try {
            source.getChapterList(series)
            throw AssertionError("Expected an exception but none was thrown")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("Chapter row missing valid URL"))
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun asuraScans(html: String): AsuraScans {
        val client = mockHttpClient { respondHtml(html) }
        return AsuraScans(client)
    }
}

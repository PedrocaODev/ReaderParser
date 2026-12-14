package com.opus.readerparser.sources.freewebnovel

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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Parser tests for [FreeWebNovel] using [mockHttpClient] + inline HTML snippets.
 */
class FreeWebNovelTest {

    private fun buildListingCard(
        slug: String,
        title: String,
        coverPath: String = "https://freewebnovel.com/files/article/image/1/100/100s.jpg",
        isFull: Boolean = false,
    ): String = """
        <div class="li-row"><div class="li"><div class="con">
          <div class="pic"><a href="/novel/$slug"><img src="$coverPath" alt="$title"/></a></div>
          <div class="txt">
            <h3 class="tit"><a href="/novel/$slug">$title</a></h3>
            ${if (isFull) """<span class="s2">Full</span>""" else ""}
          </div>
        </div></div></div>
    """.trimIndent()

    private val popularHtml: String by lazy {
        val cards = buildString {
            append(buildListingCard("invincible-novel", "Invincible", isFull = true))
            for (i in 2..50) {
                append(buildListingCard("novel-$i", "Novel $i", isFull = false))
            }
        }
        """<html><body><div class="ul-list1 ul-list1-2 ss-custom">$cards</div></body></html>"""
    }

    private val seriesHtml: String by lazy {
        val chapterRows = (1..876).joinToString("\n") { num ->
            val title = when (num) {
                1 -> "Chapter 1: Prologue [1]"
                876 -> "Chapter 876: Restless [3]"
                else -> "Chapter $num: Episode $num"
            }
            """<li><span class="glyphicon glyphicon-book right-5"></span><a href="/novel/advent-of-the-three-calamities/chapter-$num" title="$title" class="con">$title</a></li>"""
        }
        """
            <html><body>
              <div class="m-book1">
                <div class="pic"><img src="https://freewebnovel.com/files/article/image/9/900/900s.jpg" alt="Advent of the Three Calamities"/></div>
                <div class="txt">
                  <h1 class="tit">Advent of the Three Calamities</h1>
                  <div class="item"><a href="/author/Entrail_JI">Entrail_JI</a></div>
                  <div class="item">
                    <a href="/genre/Fantasy">Fantasy</a>
                    <a href="/genre/Romance">Romance</a>
                    <a href="/genre/Action">Action</a>
                    <a href="/genre/Comedy">Comedy</a>
                    <a href="/genre/Slice+of+Life">Slice of Life</a>
                  </div>
                  <div class="item"><span class="glyphicon-time"></span><div class="right"><span class="s1 s2"><a href="/status/ongoing">Ongoing</a></span></div></div>
                </div>
              </div>
              <div class="m-desc">
                <div class="txt"><div class="inner">
                  <p>Emotions are like a drug.</p>
                  <p>Second paragraph of the synopsis.</p>
                </div></div>
              </div>
              <ul id="idData">$chapterRows</ul>
            </body></html>
        """.trimIndent()
    }

    // =========================================================================
    // Identity
    // =========================================================================

    @Test
    fun `id is computed from name + lang + type`() = runTest {
        val source = freeWebNovel("<html></html>")

        assertEquals(
            computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            source.id,
        )
    }

    @Test
    fun `type is NOVEL`() = runTest {
        val source = freeWebNovel("<html></html>")
        assertEquals(ContentType.NOVEL, source.type)
    }

    @Test
    fun `name is FreeWebNovel`() = runTest {
        val source = freeWebNovel("<html></html>")
        assertEquals("FreeWebNovel", source.name)
    }

    @Test
    fun `lang is en`() = runTest {
        val source = freeWebNovel("<html></html>")
        assertEquals("en", source.lang)
    }

    @Test
    fun `baseUrl is freewebnovel dot com`() = runTest {
        val source = freeWebNovel("<html></html>")
        assertEquals("https://freewebnovel.com", source.baseUrl)
    }

    // =========================================================================
    // getPopular — most-popular listing
    // =========================================================================

    @Test
    fun `getPopular parses series cards from popular page`() = runTest {
        val source = freeWebNovel(popularHtml)

        val result = source.getPopular(1)

        assertEquals(50, result.series.size)

        val first = result.series[0]
        assertEquals("Invincible", first.title)
        assertEquals(source.id, first.sourceId)
        assertTrue(first.url.contains("/novel/invincible-novel"))
        assertNotNull(first.coverUrl)
        assertTrue(first.coverUrl!!.contains("files/article/image"))
        assertEquals(SeriesStatus.COMPLETED, first.status)

        // Second series should be UNKNOWN (no "Full" marker)
        assertEquals(SeriesStatus.UNKNOWN, result.series[1].status)
    }

    @Test
    fun `getPopular hasNextPage false when no pagination`() = runTest {
        val source = freeWebNovel(popularHtml)

        val result = source.getPopular(1)

        assertFalse("Popular page has no pagination", result.hasNextPage)
    }

    // =========================================================================
    // getLatest — latest-release listing
    // =========================================================================

    @Test
    fun `getLatest page 1 parses series and hasNextPage true`() = runTest {
        val cards = (1..20).joinToString("") { i -> buildListingCard("latest-novel-$i", "Latest Novel $i") }
        val html = """
            <html><body>
              <div class="ul-list1 ul-list1-2 ss-custom">$cards</div>
              <div class="pages"><a href="/sort/latest-release/2">&gt;&gt;</a></div>
            </body></html>
        """.trimIndent()
        val source = freeWebNovel(html)

        val result = source.getLatest(1)

        assertEquals(20, result.series.size)
        assertTrue("Latest fixture has >> pagination link", result.hasNextPage)

        val first = result.series[0]
        assertEquals(source.id, first.sourceId)
        assertNotNull(first.title)
        assertNotNull(first.coverUrl)
        assertTrue(first.url.contains("/novel/"))
    }

    @Test
    fun `getLatest page 1 and 2 request distinct urls and parse distinct content`() = runTest {
        val page1Html = """
            <html><body>
              <div class="ul-list1 ul-list1-2 ss-custom">
                <div class="li-row">
                  <div class="li"><div class="con">
                    <div class="pic"><a href="/novel/page-one"><img src="https://cdn.freewebnovel.com/page-one.jpg"/></a></div>
                    <div class="txt"><h3 class="tit"><a href="/novel/page-one">Page One</a></h3></div>
                  </div></div>
                </div>
              </div>
              <div class="pages"><a href="/sort/latest-release/2">&gt;&gt;</a></div>
            </body></html>
        """.trimIndent()
        val page2Html = """
            <html><body>
              <div class="ul-list1 ul-list1-2 ss-custom">
                <div class="li-row">
                  <div class="li"><div class="con">
                    <div class="pic"><a href="/novel/page-two"><img src="https://cdn.freewebnovel.com/page-two.jpg"/></a></div>
                    <div class="txt"><h3 class="tit"><a href="/novel/page-two">Page Two</a></h3></div>
                  </div></div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val requestedUrls = mutableListOf<String>()
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/sort/latest-release" -> respondHtml(page1Html)
                    "https://freewebnovel.com/sort/latest-release/2" -> respondHtml(page2Html)
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val page1 = source.getLatest(1)
        val page2 = source.getLatest(2)

        assertEquals(
            listOf(
                "https://freewebnovel.com/sort/latest-release",
                "https://freewebnovel.com/sort/latest-release/2",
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
    fun `getLatest last page returns hasNextPage false`() = runTest {
        val html = """
            <html><body>
              <div class="ul-list1 ul-list1-2 ss-custom">${buildListingCard("last-novel", "Last Novel")}</div>
              <div class="pages"><a href="javascript:void(0);">&gt;&gt;</a></div>
            </body></html>
        """.trimIndent()
        val source = freeWebNovel(html)

        val result = source.getLatest(693)

        assertTrue("Terminal page should have series", result.series.isNotEmpty())
        assertFalse("Terminal page should have no next page", result.hasNextPage)
    }

    // =========================================================================
    // search
    // =========================================================================

    @Test
    fun `search remains single-page across page 1 and page 2`() = runTest {
        val html = """
            <html><body>
              <div class="ul-list1 ul-list1-2 ss-custom">
                ${buildListingCard("shadow-slave", "Shadow Slave")}
                ${buildListingCard("shadow-hack", "Shadow Hack")}
              </div>
            </body></html>
        """.trimIndent()
        val requestedUrls = mutableListOf<String>()
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                respondHtml(html)
            }
        )

        val page1 = source.search("shadow", 1, FilterList())
        val page2 = source.search("shadow", 2, FilterList())

        assertEquals(
            listOf(
                "https://freewebnovel.com/search?keyword=shadow",
                "https://freewebnovel.com/search?keyword=shadow",
            ),
            requestedUrls,
        )
        assertTrue(page1.series.isNotEmpty())
        assertEquals(page1.series.map { it.title }, page2.series.map { it.title })
        assertFalse(page1.hasNextPage)
        assertFalse(page2.hasNextPage)
    }

    @Test
    fun `search with direct novel url fetches series details directly`() = runTest {
        val html = seriesHtml
        val requestedUrls = mutableListOf<String>()
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                respondHtml(html)
            }
        )

        val result = source.search("https://freewebnovel.com/novel/advent-of-the-three-calamities", 1, FilterList())

        assertEquals(
            listOf("https://freewebnovel.com/novel/advent-of-the-three-calamities"),
            requestedUrls,
        )
        assertEquals(1, result.series.size)
        assertFalse(result.hasNextPage)
        val series = result.series.single()
        assertEquals("Advent of the Three Calamities", series.title)
        assertEquals("Entrail_JI", series.author)
        assertEquals("https://freewebnovel.com/novel/advent-of-the-three-calamities", series.url)
    }

    // =========================================================================
    // getSeriesDetails
    // =========================================================================

    @Test
    fun `getSeriesDetails enriches with author description genres status cover`() = runTest {
        val source = freeWebNovel(seriesHtml)

        val input = Series(
            sourceId = source.id,
            url = "https://freewebnovel.com/novel/advent-of-the-three-calamities",
            title = "Advent of the Three Calamities",
            type = ContentType.NOVEL,
        )
        val result = source.getSeriesDetails(input)

        assertEquals("Entrail_JI", result.author)
        assertEquals("Advent of the Three Calamities", result.title) // preserved
        assertEquals(SeriesStatus.ONGOING, result.status)
        assertEquals(5, result.genres.size)
        assertTrue(result.genres.contains("Fantasy"))
        assertTrue(result.genres.contains("Romance"))
        assertTrue(result.genres.contains("Action"))
        assertTrue(result.genres.contains("Comedy"))
        assertTrue(result.genres.contains("Slice of Life"))
        assertNotNull("Description should be present", result.description)
        assertTrue(result.description!!.contains("Emotions are like a drug"))
        assertFalse("Description should not contain <p> tags", result.description!!.contains("<p>"))
        assertFalse("Description should not contain </p> tags", result.description!!.contains("</p>"))
        assertTrue("Description should contain double newlines between paragraphs", result.description!!.contains("\n\n"))
        assertNotNull("Cover URL should be present", result.coverUrl)
        assertTrue(result.coverUrl!!.contains("files/article/image"))
    }

    @Test
    fun `getSeriesDetails cleans multi-paragraph html description into plain text with double newlines`() = runTest {
        val html = """
            <html><body>
              <div class="m-desc">
                <h1 class="tit">Test Title</h1>
                <div class="txt">
                  <div class="inner">
                    <p>First paragraph with <span class="highlight">styled text</span> and <a href="/link">link</a>.</p>
                    <p>Second paragraph with &amp; entity and &quot;quotes&quot; and &#39;apostrophe&#39;.</p>
                    <p>Third paragraph.</p>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val source = freeWebNovel(html)
        val series = Series(
            sourceId = source.id,
            url = "https://freewebnovel.com/novel/test-desc",
            title = "Test Title",
            type = ContentType.NOVEL,
        )
        val result = source.getSeriesDetails(series)

        assertNotNull(result.description)
        assertFalse(result.description!!.contains("<p>"))
        assertFalse(result.description!!.contains("</p>"))
        assertFalse(result.description!!.contains("<span"))
        assertFalse(result.description!!.contains("<a"))
        val expected = "First paragraph with styled text and link.\n\nSecond paragraph with & entity and \"quotes\" and 'apostrophe'.\n\nThird paragraph."
        assertEquals(expected, result.description)
    }

    @Test
    fun `getSeriesDetails prefers extracted detail title`() = runTest {
        val source = freeWebNovel(seriesHtml)

        val result = source.getSeriesDetails(
            Series(source.id, "https://freewebnovel.com/novel/advent-of-the-three-calamities", "Listing title", type = ContentType.NOVEL),
        )

        assertEquals("Advent of the Three Calamities", result.title)
    }

    @Test
    fun `getSeriesDetails falls back to nonblank incoming title when detail title is blank`() = runTest {
        val source = freeWebNovel("<html><body><div class=\"m-desc\"></div></body></html>")

        val result = source.getSeriesDetails(
            Series(source.id, "https://freewebnovel.com/novel/test", "Listing title", type = ContentType.NOVEL),
        )

        assertEquals("Listing title", result.title)
    }

    @Test
    fun `getSeriesDetails does not use blank incoming title when detail title is blank`() = runTest {
        val source = freeWebNovel("<html><body><div class=\"m-desc\"></div></body></html>")

        val result = source.getSeriesDetails(
            Series(source.id, "https://freewebnovel.com/novel/test", "   ", type = ContentType.NOVEL),
        )

        assertEquals("", result.title)
    }

    @Test
    fun `getSeriesDetails returns COMPLETED status from completed series page`() = runTest {
        val html = """
            <html><body>
              <div class="m-book1">
                <div class="txt">
                  <h1 class="tit">Invincible</h1>
                  <div class="item"><a href="/author/Author">Author</a></div>
                  <div class="item"><span class="glyphicon-time"></span><div class="right"><span class="s1 s3"><a href="/status/completed">Completed</a></span></div></div>
                </div>
              </div>
              <div class="m-desc"><div class="txt"><div class="inner"><p>Completed series synopsis.</p></div></div></div>
            </body></html>
        """.trimIndent()
        val source = freeWebNovel(html)

        val input = Series(
            sourceId = source.id,
            url = "https://freewebnovel.com/novel/invincible-novel",
            title = "Invincible",
            type = ContentType.NOVEL,
        )
        val result = source.getSeriesDetails(input)

        // The completed series detail page uses .s1.s3 instead of .s1.s2
        assertEquals(SeriesStatus.COMPLETED, result.status)
        assertEquals("Invincible", result.title)
        assertNotNull(result.author)
        assertNotNull(result.description)
    }

    // =========================================================================
    // getChapterList
    // =========================================================================

    @Test
    fun `getChapterList parses 876 chapter rows from series detail`() = runTest {
        val source = freeWebNovel(seriesHtml)

        val series = Series(
            sourceId = source.id,
            url = "https://freewebnovel.com/novel/advent-of-the-three-calamities",
            title = "Advent of the Three Calamities",
            type = ContentType.NOVEL,
        )
        val chapters = source.getChapterList(series)

        assertEquals(876, chapters.size)

        // Chapter 1
        assertEquals("Chapter 1: Prologue [1]", chapters[0].name)
        assertEquals(1f, chapters[0].number)
        assertTrue(chapters[0].url.contains("/chapter-1"))
        assertEquals(series.url, chapters[0].seriesUrl)
        assertEquals(source.id, chapters[0].sourceId)

        // Chapter 876 (last)
        val last = chapters[875]
        assertEquals("Chapter 876: Restless [3]", last.name)
        assertEquals(876f, last.number)
        assertTrue(last.url.contains("/chapter-876"))

        // Middle chapter — should have null uploadDate (no dates in the list)
        assertNull(chapters[400].uploadDate)
    }

    @Test
    fun `getChapterList fetches AJAX pages when total chapters exceed page size`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li><li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-2\" title=\"Chapter 2: Two\" class=\"con\">Chapter 2: Two<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":3}"""
        val page2Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-2\" title=\"Chapter 2: Two (dup)\" class=\"con\">Chapter 2: Two (dup)<\/a><\/li><li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-3\" title=\"Chapter 3: Three\" class=\"con\">Chapter 3: Three<\/a><\/li>","page":2,"pageSize":200,"totalPage":2,"totalChapters":3}"""

        val requestedUrls = mutableListOf<String>()
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = page2Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200",
            ),
            requestedUrls,
        )
        assertEquals(3, chapters.size)
        assertEquals(listOf("Chapter 1: One", "Chapter 2: Two", "Chapter 3: Three"), chapters.map { it.name })
    }

    @Test
    fun `getChapterList falls back to page html when ajax page 1 is malformed`() = runTest {
        val page1Html = """
            <html><body>
              <ul class="ul-list5" id="idData">
                <li><span class="glyphicon glyphicon-book right-5"></span><a href="/novel/test-pagination/chapter-1" title="Chapter 1: One" class="con">Chapter 1: One</a></li>
                <li><span class="glyphicon glyphicon-book right-5"></span><a href="/novel/test-pagination/chapter-2" title="Chapter 2: Two" class="con">Chapter 2: Two</a></li>
              </ul>
            </body></html>
        """.trimIndent()

        val requestedUrls = mutableListOf<String>()
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when {
                    request.url.toString() == "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = "{}",
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> respondHtml(page1Html)
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-pagination",
            ),
            requestedUrls,
        )
        assertEquals(listOf("Chapter 1: One", "Chapter 2: Two"), chapters.map { it.name })
    }

    @Test
    fun `getChapterList stops when optional ajax page is malformed`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li><li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-2\" title=\"Chapter 2: Two\" class=\"con\">Chapter 2: Two<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":3}"""

        val requestedUrls = mutableListOf<String>()
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = "not-json",
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(2, chapters.size)
        assertEquals(listOf("Chapter 1: One", "Chapter 2: Two"), chapters.map { it.name })

        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200",
            ),
            requestedUrls,
        )
    }

    @Test
    fun `getChapterList returns partial chapters when continuation page request fails with 500`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = "Server error",
                        status = HttpStatusCode.InternalServerError,
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)
        assertEquals(listOf("Chapter 1: One"), chapters.map { it.name })
    }

    @Test
    fun `getChapterList returns partial chapters when continuation page has blank html`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val page2Json = """{"code":200,"html":"   ","page":2,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = page2Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)
        assertEquals(listOf("Chapter 1: One"), chapters.map { it.name })
    }

    @Test
    fun `getChapterList returns partial chapters when continuation page contains no new chapters`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val page2Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":2,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = page2Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)
        assertEquals(listOf("Chapter 1: One"), chapters.map { it.name })
    }

    @Test
    fun `getChapterList returns all chapters once across multiple valid ajax pages`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":3,"totalChapters":3}"""
        val page2Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One (dup)\" class=\"con\">Chapter 1: One (dup)<\/a><\/li><li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-2\" title=\"Chapter 2: Two\" class=\"con\">Chapter 2: Two<\/a><\/li>","page":2,"pageSize":200,"totalPage":3,"totalChapters":3}"""
        val page3Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-3\" title=\"Chapter 3: Three\" class=\"con\">Chapter 3: Three<\/a><\/li>","page":3,"pageSize":200,"totalPage":3,"totalChapters":3}"""

        val requestedUrls = mutableListOf<String>()
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = page2Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=3&pageSize=200" -> respond(
                        content = page3Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(3, chapters.size)
        assertEquals(
            listOf("Chapter 1: One", "Chapter 2: Two", "Chapter 3: Three"),
            chapters.map { it.name },
        )
        assertEquals(3, chapters.map { it.url }.toSet().size)
        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200",
                "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=3&pageSize=200",
            ),
            requestedUrls,
        )
    }

    @Test
    fun `getChapterList rethrows cancellation from optional ajax pages`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-pagination\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-pagination",
            title = "Test Pagination",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-pagination?ajax=chapters&page=2&pageSize=200" -> throw CancellationException("cancelled")
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        try {
            source.getChapterList(series)
            throw AssertionError("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }

    @Test
    fun `getChapterList retries transient 429 errors and recovers successfully`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-retry-429\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val page2Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-retry-429\/chapter-2\" title=\"Chapter 2: Two\" class=\"con\">Chapter 2: Two<\/a><\/li>","page":2,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val requestedUrls = mutableListOf<String>()
        var page2Attempts = 0
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-retry-429",
            title = "Test Retry 429",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-retry-429?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-retry-429?ajax=chapters&page=2&pageSize=200" -> {
                        page2Attempts++
                        if (page2Attempts == 1) {
                            respond(
                                content = "Too Many Requests",
                                status = HttpStatusCode.TooManyRequests,
                            )
                        } else {
                            respond(
                                content = page2Json,
                                status = HttpStatusCode.OK,
                                headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                            )
                        }
                    }
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(2, chapters.size)
        assertEquals(listOf("Chapter 1: One", "Chapter 2: Two"), chapters.map { it.name })
        assertEquals(2, page2Attempts)
        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-retry-429?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-429?ajax=chapters&page=2&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-429?ajax=chapters&page=2&pageSize=200",
            ),
            requestedUrls,
        )
    }

    @Test
    fun `getChapterList retries transient 503 errors and recovers successfully`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-retry-503\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val page2Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-retry-503\/chapter-2\" title=\"Chapter 2: Two\" class=\"con\">Chapter 2: Two<\/a><\/li>","page":2,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val requestedUrls = mutableListOf<String>()
        var page2Attempts = 0
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-retry-503",
            title = "Test Retry 503",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-retry-503?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-retry-503?ajax=chapters&page=2&pageSize=200" -> {
                        page2Attempts++
                        if (page2Attempts <= 2) {
                            respond(
                                content = "Service Unavailable",
                                status = HttpStatusCode.ServiceUnavailable,
                            )
                        } else {
                            respond(
                                content = page2Json,
                                status = HttpStatusCode.OK,
                                headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                            )
                        }
                    }
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(2, chapters.size)
        assertEquals(listOf("Chapter 1: One", "Chapter 2: Two"), chapters.map { it.name })
        assertEquals(3, page2Attempts)
        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-retry-503?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-503?ajax=chapters&page=2&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-503?ajax=chapters&page=2&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-503?ajax=chapters&page=2&pageSize=200",
            ),
            requestedUrls,
        )
    }

    @Test
    fun `getChapterList returns partial chapters when continuation page exceeds max retries on 429`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-retry-exhaust\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val requestedUrls = mutableListOf<String>()
        var page2Attempts = 0
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-retry-exhaust",
            title = "Test Retry Exhaust",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                requestedUrls += request.url.toString()
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-retry-exhaust?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-retry-exhaust?ajax=chapters&page=2&pageSize=200" -> {
                        page2Attempts++
                        respond(
                            content = "Too Many Requests",
                            status = HttpStatusCode.TooManyRequests,
                        )
                    }
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val chapters = source.getChapterList(series)

        assertEquals(1, chapters.size)
        assertEquals(listOf("Chapter 1: One"), chapters.map { it.name })
        assertEquals(3, page2Attempts)
        assertEquals(
            listOf(
                "https://freewebnovel.com/novel/test-retry-exhaust?ajax=chapters&page=1&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-exhaust?ajax=chapters&page=2&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-exhaust?ajax=chapters&page=2&pageSize=200",
                "https://freewebnovel.com/novel/test-retry-exhaust?ajax=chapters&page=2&pageSize=200",
            ),
            requestedUrls,
        )
    }

    @Test
    fun `fetchChapterListProgressive emits page 1 chapters immediately before remaining pages complete`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-prog\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val page2Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-prog\/chapter-2\" title=\"Chapter 2: Two\" class=\"con\">Chapter 2: Two<\/a><\/li>","page":2,"pageSize":200,"totalPage":2,"totalChapters":2}"""

        val page2Gate = CompletableDeferred<Unit>()
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-prog",
            title = "Test Prog",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-prog?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-prog?ajax=chapters&page=2&pageSize=200" -> {
                        page2Gate.await()
                        respond(
                            content = page2Json,
                            status = HttpStatusCode.OK,
                            headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                        )
                    }
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val emissions = CopyOnWriteArrayList<List<Chapter>>()
        val firstEmissionReceived = CompletableDeferred<Unit>()
        val collectJob = launch {
            source.fetchChapterListProgressive(series).collect {
                emissions.add(it)
                firstEmissionReceived.complete(Unit)
            }
        }

        firstEmissionReceived.await()

        assertEquals(1, emissions.size)
        assertEquals(listOf("Chapter 1: One"), emissions[0].map { it.name })
        assertFalse(collectJob.isCompleted)

        page2Gate.complete(Unit)
        collectJob.join()

        assertEquals(2, emissions.size)
        assertEquals(listOf("Chapter 1: One", "Chapter 2: Two"), emissions[1].map { it.name })
    }

    @Test
    fun `fetchChapterListProgressive sequentially pages with polite pacing and deduplicates chapters`() = runTest {
        val totalPage = 10
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-bound\/chapter-1\" title=\"Chapter 1: 1\" class=\"con\">Chapter 1: 1<\/a><\/li>","page":1,"pageSize":200,"totalPage":$totalPage,"totalChapters":$totalPage}"""

        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-bound",
            title = "Test Bound",
            type = ContentType.NOVEL,
        )

        val source = FreeWebNovel(
            mockHttpClient { request ->
                val url = request.url.toString()
                if (url == "https://freewebnovel.com/novel/test-bound?ajax=chapters&page=1&pageSize=200") {
                    respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                } else {
                    val pageMatch = Regex("""page=(\d+)""").find(url)
                    val page = pageMatch?.groupValues?.get(1)?.toInt() ?: error("No page in $url")

                    val current = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { currentMax -> maxOf(currentMax, current) }

                    // Shorter delays for higher pages so responses complete out of order
                    delay((12 - page) * 20L)

                    inFlight.decrementAndGet()

                    // Include duplicate of chapter-1 on page 3 and page 7 to verify deduplication
                    val dupHtml = if (page == 3 || page == 7) {
                        """<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-bound\/chapter-1\" title=\"Chapter 1: 1 (dup)\" class=\"con\">Chapter 1: 1 (dup)<\/a><\/li>"""
                    } else ""

                    val pageHtml = """$dupHtml<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-bound\/chapter-$page\" title=\"Chapter $page: $page\" class=\"con\">Chapter $page: $page<\/a><\/li>"""
                    val pageJson = """{"code":200,"html":"$pageHtml","page":$page,"pageSize":200,"totalPage":$totalPage,"totalChapters":$totalPage}"""

                    respond(
                        content = pageJson,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                }
            }
        )

        val emissions = source.fetchChapterListProgressive(series).toList()

        assertEquals(listOf("Chapter 1: 1"), emissions[0].map { it.name })

        // Check ascending order and deduplication
        val expectedNames = (1..10).map { "Chapter $it: $it" }
        assertEquals(expectedNames, emissions.last().map { it.name })
        assertEquals(10, emissions.last().size)

        // Concurrency bounded by sequential polite retrieval
        assertEquals(1, maxInFlight.get())
        assertEquals(0, inFlight.get())
    }

    @Test
    fun `fetchChapterListProgressive throws after emitting page 1 when continuation page fails`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-prog-fail\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-prog-fail",
            title = "Test Prog Fail",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-prog-fail?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-prog-fail?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = "Server Error",
                        status = HttpStatusCode.InternalServerError,
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val emissions = mutableListOf<List<Chapter>>()
        var thrown: Throwable? = null
        try {
            source.fetchChapterListProgressive(series).collect { emissions.add(it) }
        } catch (t: Throwable) {
            thrown = t
        }

        assertEquals(1, emissions.size)
        assertEquals(listOf("Chapter 1: One"), emissions[0].map { it.name })
        assertTrue("Expected continuation failure to throw", thrown != null)
    }

    @Test
    fun `fetchChapterListProgressive throws PartialChapterListException after emitting page 1 when continuation page has empty html`() = runTest {
        val page1Json = """{"code":200,"html":"<li><span class=\"glyphicon glyphicon-book right-5\"><\/span><a href=\"\/novel\/test-prog-empty\/chapter-1\" title=\"Chapter 1: One\" class=\"con\">Chapter 1: One<\/a><\/li>","page":1,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val emptyPage2Json = """{"code":200,"html":"","page":2,"pageSize":200,"totalPage":2,"totalChapters":2}"""
        val series = Series(
            sourceId = computeSourceId("FreeWebNovel", "en", ContentType.NOVEL),
            url = "https://freewebnovel.com/novel/test-prog-empty",
            title = "Test Prog Empty",
            type = ContentType.NOVEL,
        )
        val source = FreeWebNovel(
            mockHttpClient { request ->
                when (request.url.toString()) {
                    "https://freewebnovel.com/novel/test-prog-empty?ajax=chapters&page=1&pageSize=200" -> respond(
                        content = page1Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    "https://freewebnovel.com/novel/test-prog-empty?ajax=chapters&page=2&pageSize=200" -> respond(
                        content = emptyPage2Json,
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                    )
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        )

        val emissions = mutableListOf<List<Chapter>>()
        var thrown: Throwable? = null
        try {
            source.fetchChapterListProgressive(series).collect { emissions.add(it) }
        } catch (t: Throwable) {
            thrown = t
        }

        assertEquals(1, emissions.size)
        assertEquals(listOf("Chapter 1: One"), emissions[0].map { it.name })
        assertNotNull("Expected empty continuation page to throw PartialChapterListException", thrown)
        assertEquals("PartialChapterListException", thrown!!::class.simpleName)
        assertTrue(thrown is IllegalStateException)
        assertTrue(thrown.message?.contains("blank HTML") == true)

        // getChapterList catches PartialChapterListException and preserves page 1 in partialChapters
        val partialChapters = source.getChapterList(series)
        assertEquals(listOf("Chapter 1: One"), partialChapters.map { it.name })
    }

    // =========================================================================
    // getChapterContent — novel text
    // =========================================================================

    @Test
    fun `getChapterContent returns Text with cleaned chapter HTML`() = runTest {
        val html = """
            <html><body>
              <div id="article">
                <h4>Chapter 876: Restless [3]</h4>
                <div id="pf-123">Ad block</div>
                <p>Had I been careless, the elixir would not have worked.</p>
                <div id="bg-ssp-456">Ad block 2</div>
                <script>console.log("ad");</script>
                <subtxt>Watermark</subtxt>
              </div>
            </body></html>
        """.trimIndent()
        val source = freeWebNovel(html)

        val chapter = com.opus.readerparser.domain.model.Chapter(
            seriesUrl = "https://freewebnovel.com/novel/advent-of-the-three-calamities",
            sourceId = source.id,
            url = "https://freewebnovel.com/novel/advent-of-the-three-calamities/chapter-876",
            name = "Chapter 876: Restless [3]",
            number = 876f,
        )
        val content = source.getChapterContent(chapter)

        assertTrue("Should be Text", content is ChapterContent.Text)
        val text = (content as ChapterContent.Text).html

        // Title preserved
        assertTrue(text.contains("Chapter 876: Restless [3]"))

        // Paragraph content preserved
        assertTrue(text.contains("Had I been careless"))
        assertTrue(text.contains("elixir"))

        // Ad containers removed
        assertFalse("pf- ad divs should be removed", text.contains("pf-"))
        assertFalse("bg-ssp ad divs should be removed", text.contains("bg-ssp"))

        // Script tags removed
        assertFalse("Script tags should be removed", text.contains("<script"))

        // subtxt watermarks removed
        assertFalse("subtxt watermarks should be removed", text.contains("<subtxt"))
    }

    // =========================================================================
    // Error paths — throws on missing required elements
    // =========================================================================

    @Test
    fun `seriesFromElement throws when card missing title link`() = runTest {
        val html = """<div class="ul-list1 ul-list1-2 ss-custom">
            <div class="li-row">
              <div class="li">
                <div class="con">
                  <div class="pic"><a href="/novel/some-slug"><img src="x.jpg"/></a></div>
                  <div class="txt">
                    <div class="desc">No title here</div>
                  </div>
                </div>
              </div>
            </div>
          </div>""".trimIndent()
        val source = freeWebNovel(html)

        try {
            source.getPopular(1)
            throw AssertionError("Expected an exception but none was thrown")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("Series card missing title link"))
        }
    }

    @Test
    fun `chapterFromElement throws when URL cannot be resolved`() = runTest {
        val html = """
            <html><body>
              <ul id="idData">
                <li><a href="/chapter-1" class="con">Chapter 1: Bad URL</a></li>
              </ul>
            </body></html>
        """.trimIndent()
        val source = freeWebNovel(html)
        // A relative /chapter-1 path with an unparseable base URL
        // prevents Jsoup from resolving absUrl → returns ""
        val series = Series(
            sourceId = source.id,
            url = "not a valid url",
            title = "Test",
            type = ContentType.NOVEL,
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

    private fun freeWebNovel(html: String): FreeWebNovel {
        val client = mockHttpClient { request ->
            if (request.url.toString().contains("ajax=chapters")) {
                respond(
                    content = """{"code":200,"html":"","page":2,"pageSize":40,"totalPage":22,"totalChapters":876}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf("Content-Type", "application/json; charset=UTF-8"),
                )
            } else {
                respondHtml(html)
            }
        }
        return FreeWebNovel(client)
    }
}

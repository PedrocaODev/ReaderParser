package com.opus.readerparser.data.repository

import com.opus.readerparser.data.local.database.dao.ChapterDao
import com.opus.readerparser.data.local.database.entities.ChapterEntity
import com.opus.readerparser.data.local.database.mappers.toEntity
import com.opus.readerparser.core.util.SourceMetadataCache
import com.opus.readerparser.data.source.Source
import com.opus.readerparser.data.source.SourceRegistry
import com.opus.readerparser.core.util.computeSourceId
import com.opus.readerparser.domain.model.Chapter
import com.opus.readerparser.domain.model.ChapterContent
import com.opus.readerparser.domain.model.ContentType
import com.opus.readerparser.domain.model.FilterList
import com.opus.readerparser.domain.model.Series
import com.opus.readerparser.fakes.FakeDownloadStore
import com.opus.readerparser.fakes.FakeSource
import com.opus.readerparser.testutil.TestFixtures
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Tests for [ChapterRepositoryImpl] using hand-rolled fakes.
 *
 * Verifies that the repository correctly delegates to [SourceRegistry] for
 * network operations and to [ChapterDao] for persistence, and that source
 * exceptions propagate without being caught or wrapped.
 */
class ChapterRepositoryImplTest {

    // ---- Hand-rolled fake DAO (in-memory list) ----

    private class FakeChapterDao : ChapterDao {

        private val store = mutableListOf<ChapterEntity>()
        val upsertSnapshots = mutableListOf<List<ChapterEntity>>()

        override fun observeChapters(sourceId: Long, seriesUrl: String) =
            flowOf(store.filter { it.sourceId == sourceId && it.seriesUrl == seriesUrl })

        override suspend fun getByUrl(sourceId: Long, url: String): ChapterEntity? =
            store.find { it.sourceId == sourceId && it.url == url }

        override suspend fun upsertAll(chapters: List<ChapterEntity>) {
            chapters.forEach { chapter ->
                val idx = store.indexOfFirst {
                    it.sourceId == chapter.sourceId && it.url == chapter.url
                }
                if (idx >= 0) store[idx] = chapter else store.add(chapter)
            }
            upsertSnapshots.add(store.toList())
        }

        override suspend fun markRead(sourceId: Long, url: String, read: Boolean) {
            val idx = store.indexOfFirst { it.sourceId == sourceId && it.url == url }
            if (idx >= 0) {
                val current = store[idx]
                store[idx] = current.copy(
                    read = read,
                    progress = if (read) current.progress else 0.0f
                )
            }
        }

        override suspend fun markPreviousAsRead(sourceId: Long, seriesUrl: String, maxChapterNumber: Float) {
            store.indices.forEach { idx ->
                val ch = store[idx]
                if (ch.sourceId == sourceId && ch.seriesUrl == seriesUrl && ch.number <= maxChapterNumber) {
                    store[idx] = ch.copy(read = true)
                }
            }
        }

        override suspend fun markAllRead(sourceId: Long, seriesUrl: String, read: Boolean) {
            store.indices.forEach { idx ->
                val ch = store[idx]
                if (ch.sourceId == sourceId && ch.seriesUrl == seriesUrl) {
                    store[idx] = ch.copy(
                        read = read,
                        progress = if (read) ch.progress else 0.0f
                    )
                }
            }
        }

        override suspend fun setProgress(sourceId: Long, url: String, progress: Float) {
            val idx = store.indexOfFirst { it.sourceId == sourceId && it.url == url }
            if (idx >= 0) store[idx] = store[idx].copy(progress = progress)
        }

        override suspend fun markDownloaded(sourceId: Long, url: String, downloaded: Boolean) {
            val idx = store.indexOfFirst { it.sourceId == sourceId && it.url == url }
            if (idx >= 0) store[idx] = store[idx].copy(downloaded = downloaded)
        }

        override suspend fun getChaptersForSeries(sourceId: Long, seriesUrl: String): List<ChapterEntity> =
            store.filter { it.sourceId == sourceId && it.seriesUrl == seriesUrl }
                .sortedBy { it.number }

        override suspend fun deleteChapters(chapters: List<ChapterEntity>) {
            val toDeleteKeys = chapters.map { it.sourceId to it.url }.toSet()
            store.removeAll { (it.sourceId to it.url) in toDeleteKeys }
        }

        override suspend fun deleteBySeries(sourceId: Long, seriesUrl: String) {
            store.removeAll { it.sourceId == sourceId && it.seriesUrl == seriesUrl }
        }
    }

    // ---- Test fixtures ----

    private val fakeSource = FakeSource(name = "TestSource", lang = "en", type = ContentType.NOVEL)

    private val sourceRegistry = SourceRegistry(mapOf(fakeSource.id to fakeSource))

    private val fakeDao = FakeChapterDao()

    private val fakeDownloadStore = FakeDownloadStore()

    private val repository = chapterRepository()

    private val testSeries = TestFixtures.testSeries(sourceId = fakeSource.id)

    private val testChapter = TestFixtures.testChapter(
        seriesUrl = testSeries.url,
        sourceId = fakeSource.id,
    )

    private fun chapterRepository(
        registry: SourceRegistry = sourceRegistry,
        chapterListCache: SourceMetadataCache<List<Chapter>> = SourceMetadataCache(
            maxEntries = 20,
            ttlMs = TimeUnit.MINUTES.toMillis(2),
        ),
    ): ChapterRepositoryImpl = ChapterRepositoryImpl(registry, fakeDao, fakeDownloadStore, chapterListCache)

    private class FakeClock(startNanos: Long = 0L) {
        var nowNanos: Long = startNanos
            private set

        fun advanceMs(ms: Long) {
            nowNanos += TimeUnit.MILLISECONDS.toNanos(ms)
        }

        fun read(): Long = nowNanos
    }

    // -----------------------------------------------------------------
    // observeChapters
    // -----------------------------------------------------------------

    @Test
    fun `observeChapters emits chapters filtered by sourceId and seriesUrl`() = runTest {
        val chapter1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val chapter2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f)
        val otherSeriesChapter = testChapter.copy(
            url = "https://test.invalid/chapter/other",
            seriesUrl = "https://test.invalid/series/other",
        )
        fakeDao.upsertAll(listOf(chapter1.toEntity(), chapter2.toEntity(), otherSeriesChapter.toEntity()))

        val result = repository.observeChapters(testSeries).first()

        assertEquals(2, result.size)
        assertEquals(chapter1.url, result[0].chapter.url)
        assertEquals(chapter2.url, result[1].chapter.url)
    }

    @Test
    fun `observeChapters returns empty list when no chapters exist`() = runTest {
        val result = repository.observeChapters(testSeries).first()

        assertEquals(0, result.size)
    }

    @Test
    fun `observeChapters does not include chapters from different series`() = runTest {
        val otherSeriesChapter = testChapter.copy(
            url = "https://test.invalid/chapter/other",
            seriesUrl = "https://test.invalid/series/other",
        )
        fakeDao.upsertAll(listOf(otherSeriesChapter.toEntity()))

        val result = repository.observeChapters(testSeries).first()

        assertEquals(0, result.size)
    }

    // -----------------------------------------------------------------
    // refreshChapters
    // -----------------------------------------------------------------

    @Test
    fun `refreshChapters fetches chapter list from Source and upserts all to DAO`() = runTest {
        val remoteChapters = listOf(
            testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f),
            testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f),
        )
        fakeSource.chapterListResult = remoteChapters

        repository.refreshChapters(testSeries)

        assertEquals(listOf(testSeries), fakeSource.getChapterListCalls)

        val stored = repository.observeChapters(testSeries).first()
        assertEquals(2, stored.size)
        assertEquals(remoteChapters[0].url, stored[0].chapter.url)
        assertEquals(remoteChapters[1].url, stored[1].chapter.url)
    }

    @Test
    fun `refreshChapters returns cached result on second call`() = runTest {
        val remoteChapters = listOf(
            testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f),
        )
        fakeSource.chapterListResult = remoteChapters

        repository.refreshChapters(testSeries)
        fakeSource.chapterListResult = listOf(testChapter.copy(url = "https://test.invalid/chapter/changed", number = 2f))
        repository.refreshChapters(testSeries)

        assertEquals(listOf(testSeries), fakeSource.getChapterListCalls)
    }

    @Test
    fun `refreshChapters uses different cache entries for different series urls`() = runTest {
        val otherSeries = testSeries.copy(url = "https://test.invalid/series/other")
        val firstRemote = listOf(testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f))
        val secondRemote = listOf(testChapter.copy(seriesUrl = otherSeries.url, url = "https://test.invalid/chapter/2", number = 1f))

        fakeSource.chapterListResult = firstRemote
        repository.refreshChapters(testSeries)

        fakeSource.chapterListResult = secondRemote
        repository.refreshChapters(otherSeries)

        assertEquals(listOf(testSeries, otherSeries), fakeSource.getChapterListCalls)
    }

    @Test
    fun `refreshChapters does not cache empty remote lists`() = runTest {
        fakeSource.chapterListResult = emptyList()

        repository.refreshChapters(testSeries)
        fakeSource.chapterListResult = listOf(testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f))
        repository.refreshChapters(testSeries)

        assertEquals(listOf(testSeries, testSeries), fakeSource.getChapterListCalls)
    }

    @Test
    fun `refreshChapters re-fetches after cache expiry`() = runTest {
        val clock = FakeClock()
        val cache = SourceMetadataCache<List<Chapter>>(
            maxEntries = 20,
            ttlMs = 1,
            nowNanos = clock::read,
        )
        val repo = chapterRepository(chapterListCache = cache)
        val firstRemote = listOf(testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f))
        val secondRemote = listOf(testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f))

        fakeSource.chapterListResult = firstRemote
        repo.refreshChapters(testSeries)

        clock.advanceMs(2)
        fakeSource.chapterListResult = secondRemote
        repo.refreshChapters(testSeries)

        assertEquals(listOf(testSeries, testSeries), fakeSource.getChapterListCalls)
    }

    @Test
    fun `refreshChapters upserts empty list when Source returns no chapters`() = runTest {
        fakeSource.chapterListResult = emptyList()

        repository.refreshChapters(testSeries)

        val stored = repository.observeChapters(testSeries).first()
        assertEquals(0, stored.size)
    }

    // -----------------------------------------------------------------
    // getContent
    // -----------------------------------------------------------------

    @Test
    fun `getContent delegates to Source getChapterContent for novel`() = runTest {
        val expectedContent = TestFixtures.testTextContent(html = "<p>Hello</p>")
        fakeSource.chapterContentResult = expectedContent

        val result = repository.getContent(testChapter)

        assertEquals(expectedContent, result)
        assertEquals(listOf(testChapter), fakeSource.getChapterContentCalls)
    }

    @Test
    fun `getContent delegates to Source getChapterContent for manhwa`() = runTest {
        val manhwaSource = FakeSource(name = "ManhwaSource", lang = "en", type = ContentType.MANHWA)
        val manhwaRegistry = SourceRegistry(mapOf(manhwaSource.id to manhwaSource))
        val manhwaRepo = ChapterRepositoryImpl(manhwaRegistry, fakeDao, fakeDownloadStore)
        val manhwaChapter = testChapter.copy(sourceId = manhwaSource.id)
        val expectedContent = TestFixtures.testPagesContent(
            imageUrls = listOf("https://test.invalid/page/1.jpg", "https://test.invalid/page/2.jpg"),
        )
        manhwaSource.chapterContentResult = expectedContent

        val result = manhwaRepo.getContent(manhwaChapter)

        assertEquals(expectedContent, result)
        assertEquals(listOf(manhwaChapter), manhwaSource.getChapterContentCalls)
    }

    @Test
    fun `getContent returns cached content from DownloadStore when available`() = runTest {
        val cachedContent = TestFixtures.testTextContent(html = "<p>Cached content</p>")
        fakeDownloadStore.storedContent[testChapter] = cachedContent

        val result = repository.getContent(testChapter)

        assertEquals(cachedContent, result)
        // Source should NOT have been called
        assertEquals(emptyList<Chapter>(), fakeSource.getChapterContentCalls)
    }

    @Test
    fun `getContent falls back to Source when DownloadStore returns null`() = runTest {
        // DownloadStore is empty — no cached content
        val expectedContent = TestFixtures.testTextContent(html = "<p>Network content</p>")
        fakeSource.chapterContentResult = expectedContent

        val result = repository.getContent(testChapter)

        assertEquals(expectedContent, result)
        assertEquals(listOf(testChapter), fakeSource.getChapterContentCalls)
    }

    // -----------------------------------------------------------------
    // markRead
    // -----------------------------------------------------------------

    @Test
    fun `markRead delegates to DAO markRead with true`() = runTest {
        fakeDao.upsertAll(listOf(testChapter.toEntity()))

        repository.markRead(testChapter, read = true)

        val stored = fakeDao.getByUrl(testChapter.sourceId, testChapter.url)!!
        assertEquals(true, stored.read)
    }

    @Test
    fun `markRead delegates to DAO markRead with false`() = runTest {
        fakeDao.upsertAll(listOf(testChapter.toEntity().copy(read = true)))

        repository.markRead(testChapter, read = false)

        val stored = fakeDao.getByUrl(testChapter.sourceId, testChapter.url)!!
        assertEquals(false, stored.read)
    }

    @Test
    fun `markRead with true preserves existing progress`() = runTest {
        fakeDao.upsertAll(listOf(testChapter.toEntity().copy(read = false, progress = 0.5f)))

        repository.markRead(testChapter, read = true)

        val stored = fakeDao.getByUrl(testChapter.sourceId, testChapter.url)!!
        assertEquals(true, stored.read)
        assertEquals(0.5f, stored.progress, 0.001f)
    }

    @Test
    fun `markRead with false resets progress to 0`() = runTest {
        fakeDao.upsertAll(listOf(testChapter.toEntity().copy(read = true, progress = 0.8f)))

        repository.markRead(testChapter, read = false)

        val stored = fakeDao.getByUrl(testChapter.sourceId, testChapter.url)!!
        assertEquals(false, stored.read)
        assertEquals(0f, stored.progress, 0.001f)
    }

    // -----------------------------------------------------------------
    // markPreviousAsRead
    // -----------------------------------------------------------------

    @Test
    fun `markPreviousAsRead marks chapters with number up to targetChapterNumber as read`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f).toEntity().copy(read = false)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f).toEntity().copy(read = false)
        val ch3 = testChapter.copy(url = "https://test.invalid/chapter/3", number = 3f).toEntity().copy(read = false)
        val otherSeriesChapter = testChapter.copy(
            url = "https://test.invalid/chapter/other",
            seriesUrl = "https://test.invalid/series/other",
            number = 1f,
        ).toEntity().copy(read = false)

        fakeDao.upsertAll(listOf(ch1, ch2, ch3, otherSeriesChapter))

        repository.markPreviousAsRead(testSeries, targetChapterNumber = 2f)

        val stored1 = fakeDao.getByUrl(testSeries.sourceId, ch1.url)!!
        val stored2 = fakeDao.getByUrl(testSeries.sourceId, ch2.url)!!
        val stored3 = fakeDao.getByUrl(testSeries.sourceId, ch3.url)!!
        val storedOther = fakeDao.getByUrl(testSeries.sourceId, otherSeriesChapter.url)!!

        assertEquals(true, stored1.read)
        assertEquals(true, stored2.read)
        assertEquals(false, stored3.read)
        assertEquals(false, storedOther.read)
    }

    // -----------------------------------------------------------------
    // markAllRead
    // -----------------------------------------------------------------

    @Test
    fun `markAllRead with true marks all chapters as read and leaves other series untouched`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f).toEntity().copy(read = false, progress = 0.3f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f).toEntity().copy(read = false, progress = 0.6f)
        val otherSeriesChapter = testChapter.copy(
            url = "https://test.invalid/chapter/other",
            seriesUrl = "https://test.invalid/series/other",
            number = 1f,
        ).toEntity().copy(read = false)

        fakeDao.upsertAll(listOf(ch1, ch2, otherSeriesChapter))

        repository.markAllRead(testSeries, read = true)

        val stored1 = fakeDao.getByUrl(testSeries.sourceId, ch1.url)!!
        val stored2 = fakeDao.getByUrl(testSeries.sourceId, ch2.url)!!
        val storedOther = fakeDao.getByUrl(testSeries.sourceId, otherSeriesChapter.url)!!

        assertEquals(true, stored1.read)
        assertEquals(0.3f, stored1.progress, 0.001f)
        assertEquals(true, stored2.read)
        assertEquals(0.6f, stored2.progress, 0.001f)
        assertEquals(false, storedOther.read)
    }

    @Test
    fun `markAllRead with false marks all chapters as unread, resets progress to 0, and leaves other series untouched`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f).toEntity().copy(read = true, progress = 0.5f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f).toEntity().copy(read = true, progress = 1.0f)
        val otherSeriesChapter = testChapter.copy(
            url = "https://test.invalid/chapter/other",
            seriesUrl = "https://test.invalid/series/other",
            number = 1f,
        ).toEntity().copy(read = true, progress = 0.7f)

        fakeDao.upsertAll(listOf(ch1, ch2, otherSeriesChapter))

        repository.markAllRead(testSeries, read = false)

        val stored1 = fakeDao.getByUrl(testSeries.sourceId, ch1.url)!!
        val stored2 = fakeDao.getByUrl(testSeries.sourceId, ch2.url)!!
        val storedOther = fakeDao.getByUrl(testSeries.sourceId, otherSeriesChapter.url)!!

        assertEquals(false, stored1.read)
        assertEquals(0f, stored1.progress, 0.001f)
        assertEquals(false, stored2.read)
        assertEquals(0f, stored2.progress, 0.001f)
        assertEquals(true, storedOther.read)
        assertEquals(0.7f, storedOther.progress, 0.001f)
    }

    // -----------------------------------------------------------------
    // setProgress
    // -----------------------------------------------------------------

    @Test
    fun `setProgress delegates to DAO setProgress`() = runTest {
        fakeDao.upsertAll(listOf(testChapter.toEntity()))

        repository.setProgress(testChapter, 0.75f)

        val stored = fakeDao.getByUrl(testChapter.sourceId, testChapter.url)!!
        assertEquals(0.75f, stored.progress, 0.001f)
    }

    // -----------------------------------------------------------------
    // ChapterWithState.downloaded is always false
    // -----------------------------------------------------------------

    @Test
    fun `observeChapters maps downloaded to false from DAO`() = runTest {
        val entity = testChapter.toEntity().copy(downloaded = false)
        fakeDao.upsertAll(listOf(entity))

        val result = repository.observeChapters(testSeries).first()

        assertEquals(1, result.size)
        assertFalse(result[0].downloaded)
    }

    // -----------------------------------------------------------------
    // Error propagation: Source exceptions propagate without being caught
    // -----------------------------------------------------------------

    @Test
    fun `refreshChapters propagates Source exception`() = runTest {
        val throwingSource = object : Source {
            override val id: Long = computeSourceId("ThrowingSource", "en", ContentType.NOVEL)
            override val name = "ThrowingSource"
            override val lang = "en"
            override val baseUrl = "https://throwing.invalid"
            override val type = ContentType.NOVEL
            override suspend fun getPopular(page: Int) = error("not implemented")
            override suspend fun getLatest(page: Int) = error("not implemented")
            override suspend fun search(query: String, page: Int, filters: FilterList) =
                error("not implemented")
            override suspend fun getSeriesDetails(series: Series) = error("not implemented")
            override suspend fun getChapterList(series: Series): List<Chapter> =
                throw RuntimeException("Source error")
            override suspend fun getChapterContent(chapter: Chapter): ChapterContent =
                error("not implemented")
        }
        val throwingRegistry = SourceRegistry(mapOf(throwingSource.id to throwingSource))
        val throwingRepo = ChapterRepositoryImpl(throwingRegistry, fakeDao, fakeDownloadStore)
        val series = testSeries.copy(sourceId = throwingSource.id)

        try {
            throwingRepo.refreshChapters(series)
            fail("Expected RuntimeException to propagate")
        } catch (e: RuntimeException) {
            assertEquals("Source error", e.message)
        }
    }

    @Test
    fun `getContent propagates Source exception`() = runTest {
        val throwingSource = object : Source {
            override val id: Long = computeSourceId("ThrowingContentSource", "en", ContentType.NOVEL)
            override val name = "ThrowingContentSource"
            override val lang = "en"
            override val baseUrl = "https://throwing.invalid"
            override val type = ContentType.NOVEL
            override suspend fun getPopular(page: Int) = error("not implemented")
            override suspend fun getLatest(page: Int) = error("not implemented")
            override suspend fun search(query: String, page: Int, filters: FilterList) =
                error("not implemented")
            override suspend fun getSeriesDetails(series: Series) = error("not implemented")
            override suspend fun getChapterList(series: Series) = error("not implemented")
            override suspend fun getChapterContent(chapter: Chapter): ChapterContent =
                throw IllegalStateException("Content error")
        }
        val throwingRegistry = SourceRegistry(mapOf(throwingSource.id to throwingSource))
        val throwingRepo = ChapterRepositoryImpl(throwingRegistry, fakeDao, fakeDownloadStore)
        val chapter = testChapter.copy(sourceId = throwingSource.id)

        try {
            throwingRepo.getContent(chapter)
            fail("Expected IllegalStateException to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("Content error", e.message)
        }
    }

    @Test
    fun `refreshChapters throws for unknown sourceId`() = runTest {
        val unknownSeries = testSeries.copy(sourceId = 99999L)

        try {
            repository.refreshChapters(unknownSeries)
            fail("Expected an error for unknown source ID")
        } catch (_: Exception) {
            // Expected — SourceRegistry throws for unregistered IDs
        }
    }

    @Test
    fun `getContent throws for unknown sourceId`() = runTest {
        val unknownChapter = testChapter.copy(sourceId = 99999L)

        try {
            repository.getContent(unknownChapter)
            fail("Expected an error for unknown source ID")
        } catch (_: Exception) {
            // Expected — SourceRegistry throws for unregistered IDs
        }
    }

    // -----------------------------------------------------------------
    // refreshChapters — state preservation
    // -----------------------------------------------------------------

    @Test
    fun `refreshChapters preserves read state for existing chapters`() = runTest {
        // Seed local DB with a chapter that is read
        val localChapter = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        fakeDao.upsertAll(listOf(localChapter.toEntity().copy(read = true)))

        // Remote returns the same chapter
        fakeSource.chapterListResult = listOf(localChapter)

        repository.refreshChapters(testSeries)

        val stored = fakeDao.getByUrl(testSeries.sourceId, localChapter.url)!!
        assertEquals(true, stored.read)
    }

    @Test
    fun `refreshChapters preserves progress for existing chapters`() = runTest {
        val localChapter = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        fakeDao.upsertAll(listOf(localChapter.toEntity().copy(progress = 0.75f)))

        fakeSource.chapterListResult = listOf(localChapter)

        repository.refreshChapters(testSeries)

        val stored = fakeDao.getByUrl(testSeries.sourceId, localChapter.url)!!
        assertEquals(0.75f, stored.progress, 0.001f)
    }

    @Test
    fun `refreshChapters preserves downloaded flag for existing chapters`() = runTest {
        val localChapter = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        fakeDao.upsertAll(listOf(localChapter.toEntity().copy(downloaded = true)))

        fakeSource.chapterListResult = listOf(localChapter)

        repository.refreshChapters(testSeries)

        val stored = fakeDao.getByUrl(testSeries.sourceId, localChapter.url)!!
        assertEquals(true, stored.downloaded)
    }

    @Test
    fun `refreshChapters inserts new chapters with default state`() = runTest {
        // No local chapters exist
        val remoteChapter = testChapter.copy(url = "https://test.invalid/chapter/new", number = 1f)
        fakeSource.chapterListResult = listOf(remoteChapter)

        repository.refreshChapters(testSeries)

        val stored = fakeDao.getByUrl(testSeries.sourceId, remoteChapter.url)!!
        assertEquals(false, stored.read)
        assertEquals(0f, stored.progress, 0.001f)
        assertEquals(false, stored.downloaded)
    }

    @Test
    fun `refreshChapters removes stale chapters no longer in remote list`() = runTest {
        // Local has chapter 1 and chapter 2
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f)
        fakeDao.upsertAll(listOf(ch1.toEntity(), ch2.toEntity()))

        // Remote only returns chapter 1 (chapter 2 was removed from source)
        fakeSource.chapterListResult = listOf(ch1)

        repository.refreshChapters(testSeries)

        val stored1 = fakeDao.getByUrl(testSeries.sourceId, ch1.url)
        val stored2 = fakeDao.getByUrl(testSeries.sourceId, ch2.url)
        assertNotNull(stored1)
        assertNull(stored2)
    }

    @Test
    fun `refreshChapters atomically updates existing, removes stale, and inserts new chapters`() = runTest {
        val existingChapter = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val staleChapter = testChapter.copy(url = "https://test.invalid/chapter/stale", number = 2f)
        val newChapter = testChapter.copy(url = "https://test.invalid/chapter/new", number = 3f)

        fakeDao.upsertAll(
            listOf(
                existingChapter.toEntity().copy(read = true, progress = 0.5f, downloaded = true),
                staleChapter.toEntity(),
            ),
        )

        fakeSource.chapterListResult = listOf(existingChapter, newChapter)

        repository.refreshChapters(testSeries)

        val storedExisting = fakeDao.getByUrl(testSeries.sourceId, existingChapter.url)!!
        assertEquals(true, storedExisting.read)
        assertEquals(0.5f, storedExisting.progress, 0.001f)
        assertEquals(true, storedExisting.downloaded)

        val storedNew = fakeDao.getByUrl(testSeries.sourceId, newChapter.url)!!
        assertEquals(false, storedNew.read)
        assertEquals(0f, storedNew.progress, 0.001f)
        assertEquals(false, storedNew.downloaded)

        val storedStale = fakeDao.getByUrl(testSeries.sourceId, staleChapter.url)
        assertNull(storedStale)
    }

    @Test
    fun `refreshChapters preserves read progress and downloaded state when chapter URLs rotate but chapter numbers match`() = runTest {
        val old1 = testChapter.copy(url = "https://test.invalid/chapter/old-1", number = 1f)
            .toEntity().copy(read = true, progress = 0.6f, downloaded = true)
        val old2 = testChapter.copy(url = "https://test.invalid/chapter/old-2", number = 2f)
            .toEntity().copy(read = false, progress = 0.25f, downloaded = false)
        fakeDao.upsertAll(listOf(old1, old2))

        val new1 = testChapter.copy(url = "https://test.invalid/chapter/new-1", number = 1f)
        val new2 = testChapter.copy(url = "https://test.invalid/chapter/new-2", number = 2f)
        fakeSource.chapterListResult = listOf(new1, new2)

        repository.refreshChapters(testSeries)

        assertNull(fakeDao.getByUrl(testSeries.sourceId, old1.url))
        assertNull(fakeDao.getByUrl(testSeries.sourceId, old2.url))

        val storedNew1 = fakeDao.getByUrl(testSeries.sourceId, new1.url)
        assertNotNull(storedNew1)
        assertEquals(true, storedNew1!!.read)
        assertEquals(0.6f, storedNew1.progress, 0.001f)
        assertEquals(true, storedNew1.downloaded)

        val storedNew2 = fakeDao.getByUrl(testSeries.sourceId, new2.url)
        assertNotNull(storedNew2)
        assertEquals(false, storedNew2!!.read)
        assertEquals(0.25f, storedNew2.progress, 0.001f)
        assertEquals(false, storedNew2.downloaded)
    }

    @Test
    fun `refreshChapters does not merge state by number when number is negative or duplicate`() = runTest {
        val oldNeg = testChapter.copy(url = "https://test.invalid/chapter/old-neg", number = -1f)
            .toEntity().copy(read = true, progress = 0.8f, downloaded = true)
        val oldDupIncoming = testChapter.copy(url = "https://test.invalid/chapter/old-dup-5", number = 5f)
            .toEntity().copy(read = true, progress = 0.9f, downloaded = true)
        val oldDupExistingA = testChapter.copy(url = "https://test.invalid/chapter/old-dup-6a", number = 6f)
            .toEntity().copy(read = true, progress = 0.4f, downloaded = true)
        val oldDupExistingB = testChapter.copy(url = "https://test.invalid/chapter/old-dup-6b", number = 6f)
            .toEntity().copy(read = true, progress = 0.7f, downloaded = false)

        fakeDao.upsertAll(listOf(oldNeg, oldDupIncoming, oldDupExistingA, oldDupExistingB))

        val newNeg = testChapter.copy(url = "https://test.invalid/chapter/new-neg", number = -1f)
        val newDupIncomingA = testChapter.copy(url = "https://test.invalid/chapter/new-dup-5a", number = 5f)
        val newDupIncomingB = testChapter.copy(url = "https://test.invalid/chapter/new-dup-5b", number = 5f)
        val newDupExisting = testChapter.copy(url = "https://test.invalid/chapter/new-dup-6", number = 6f)

        fakeSource.chapterListResult = listOf(newNeg, newDupIncomingA, newDupIncomingB, newDupExisting)

        repository.refreshChapters(testSeries)

        assertNull(fakeDao.getByUrl(testSeries.sourceId, oldNeg.url))
        assertNull(fakeDao.getByUrl(testSeries.sourceId, oldDupIncoming.url))
        assertNull(fakeDao.getByUrl(testSeries.sourceId, oldDupExistingA.url))
        assertNull(fakeDao.getByUrl(testSeries.sourceId, oldDupExistingB.url))

        val storedNewNeg = fakeDao.getByUrl(testSeries.sourceId, newNeg.url)
        assertNotNull(storedNewNeg)
        assertEquals(false, storedNewNeg!!.read)
        assertEquals(0f, storedNewNeg.progress, 0.001f)
        assertEquals(false, storedNewNeg.downloaded)

        val storedNewDupIncomingA = fakeDao.getByUrl(testSeries.sourceId, newDupIncomingA.url)
        assertNotNull(storedNewDupIncomingA)
        assertEquals(false, storedNewDupIncomingA!!.read)
        assertEquals(0f, storedNewDupIncomingA.progress, 0.001f)
        assertEquals(false, storedNewDupIncomingA.downloaded)

        val storedNewDupIncomingB = fakeDao.getByUrl(testSeries.sourceId, newDupIncomingB.url)
        assertNotNull(storedNewDupIncomingB)
        assertEquals(false, storedNewDupIncomingB!!.read)
        assertEquals(0f, storedNewDupIncomingB.progress, 0.001f)
        assertEquals(false, storedNewDupIncomingB.downloaded)

        val storedNewDupExisting = fakeDao.getByUrl(testSeries.sourceId, newDupExisting.url)
        assertNotNull(storedNewDupExisting)
        assertEquals(false, storedNewDupExisting!!.read)
        assertEquals(0f, storedNewDupExisting.progress, 0.001f)
        assertEquals(false, storedNewDupExisting.downloaded)
    }

    @Test
    fun `refreshChapters does not delete existing local chapters or reset state when source returns empty list`() = runTest {
        val existing = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
            .toEntity().copy(read = true, progress = 0.5f, downloaded = true)
        fakeDao.upsertAll(listOf(existing))

        fakeSource.chapterListResult = emptyList()

        repository.refreshChapters(testSeries)

        val stored = fakeDao.getByUrl(testSeries.sourceId, existing.url)
        assertNotNull(stored)
        assertEquals(true, stored!!.read)
        assertEquals(0.5f, stored.progress, 0.001f)
        assertEquals(true, stored.downloaded)
    }

    @Test
    fun `refreshChapters persists initial page 1 emission and final complete emission while preserving chapter user state`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f)
        val ch3 = testChapter.copy(url = "https://test.invalid/chapter/3", number = 3f)
        val ch4 = testChapter.copy(url = "https://test.invalid/chapter/4", number = 4f)

        // Seed fakeDao with existing chapters having user state
        val existing1 = ch1.toEntity().copy(read = true, progress = 0.5f, downloaded = true)
        val existing3 = ch3.toEntity().copy(read = true, progress = 0.9f, downloaded = false)
        fakeDao.upsertAll(listOf(existing1, existing3))

        fakeDao.upsertSnapshots.clear()

        fakeSource.progressiveChapterEmissions = listOf(
            listOf(ch1, ch2),
            listOf(ch1, ch2, ch3, ch4),
        )

        repository.refreshChapters(testSeries)

        assertEquals(2, fakeDao.upsertSnapshots.size)

        // Snapshot 1: [ch1, ch2] upserted without deleting existing ch3
        val snap1 = fakeDao.upsertSnapshots[0]
        assertEquals(3, snap1.size)
        val snap1Ch1 = snap1.find { it.url == ch1.url }
        assertNotNull(snap1Ch1)
        assertEquals(true, snap1Ch1!!.read)
        assertEquals(0.5f, snap1Ch1.progress, 0.001f)
        assertEquals(true, snap1Ch1.downloaded)
        val snap1Ch2 = snap1.find { it.url == ch2.url }
        assertNotNull(snap1Ch2)
        assertEquals(false, snap1Ch2!!.read)
        assertEquals(0f, snap1Ch2.progress, 0.001f)
        assertEquals(false, snap1Ch2.downloaded)
        val snap1Ch3 = snap1.find { it.url == ch3.url }
        assertNotNull(snap1Ch3)
        assertEquals(true, snap1Ch3!!.read)
        assertEquals(0.9f, snap1Ch3.progress, 0.001f)

        // Snapshot 2: [ch1, ch2, ch3, ch4] with both ch1 and ch3 user state preserved
        val snap2 = fakeDao.upsertSnapshots[1]
        assertEquals(4, snap2.size)
        val snap2Ch1 = snap2.find { it.url == ch1.url }
        assertNotNull(snap2Ch1)
        assertEquals(true, snap2Ch1!!.read)
        assertEquals(0.5f, snap2Ch1.progress, 0.001f)
        assertEquals(true, snap2Ch1.downloaded)
        val snap2Ch3 = snap2.find { it.url == ch3.url }
        assertNotNull(snap2Ch3)
        assertEquals(true, snap2Ch3!!.read)
        assertEquals(0.9f, snap2Ch3.progress, 0.001f)
        assertEquals(false, snap2Ch3.downloaded)

        // Final DAO state
        val finalCh1 = fakeDao.getByUrl(testSeries.sourceId, ch1.url)
        assertNotNull(finalCh1)
        assertEquals(true, finalCh1!!.read)
        assertEquals(0.5f, finalCh1.progress, 0.001f)
        assertEquals(true, finalCh1.downloaded)

        val finalCh3 = fakeDao.getByUrl(testSeries.sourceId, ch3.url)
        assertNotNull(finalCh3)
        assertEquals(true, finalCh3!!.read)
        assertEquals(0.9f, finalCh3.progress, 0.001f)
        assertEquals(false, finalCh3.downloaded)
    }

    @Test
    fun `refreshChapters reconciles stale deletions only after complete progressive emission`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f)
        val ch3 = testChapter.copy(url = "https://test.invalid/chapter/3", number = 3f)
        val stale = testChapter.copy(url = "https://test.invalid/chapter/stale", number = 99f)

        fakeDao.upsertAll(
            listOf(
                ch1.toEntity().copy(read = true),
                ch3.toEntity().copy(read = true, progress = 0.8f),
                stale.toEntity().copy(read = true),
            )
        )
        fakeDao.upsertSnapshots.clear()

        fakeSource.progressiveChapterEmissions = listOf(
            listOf(ch1, ch2),
            listOf(ch1, ch2, ch3),
        )

        repository.refreshChapters(testSeries)

        // During page 1 emission, neither ch3 nor stale should be deleted yet
        val afterPage1Urls = fakeDao.upsertSnapshots[0].map { it.url }.toSet()
        assertEquals(setOf(ch1.url, ch2.url, ch3.url, stale.url), afterPage1Urls)

        // After complete emission, stale is deleted while ch1..ch3 remain with user state
        val finalChapters = fakeDao.getChaptersForSeries(testSeries.sourceId, testSeries.url)
        assertEquals(listOf(ch1.url, ch2.url, ch3.url), finalChapters.map { it.url })
        assertEquals(true, finalChapters.first { it.url == ch3.url }.read)
        assertEquals(0.8f, finalChapters.first { it.url == ch3.url }.progress, 0.001f)
    }

    @Test
    fun `refreshChapters preserves chapters beyond page 1 and does not cache when continuation fails`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f)
        val ch3 = testChapter.copy(url = "https://test.invalid/chapter/3", number = 3f)

        fakeDao.upsertAll(
            listOf(
                ch1.toEntity().copy(read = true),
                ch3.toEntity().copy(read = true, progress = 0.7f, downloaded = true),
            )
        )

        var fetchAttempts = 0
        val failingContinuationSource = object : FakeSource(name = "TestSource", lang = "en", type = ContentType.NOVEL) {
            override fun fetchChapterListProgressive(series: Series) = kotlinx.coroutines.flow.flow {
                fetchAttempts++
                emit(listOf(ch1, ch2))
                if (fetchAttempts == 1) {
                    throw IllegalStateException("Continuation page 2 failed")
                }
                emit(listOf(ch1, ch2, ch3))
            }
        }
        val repo = chapterRepository(
            registry = SourceRegistry(mapOf(failingContinuationSource.id to failingContinuationSource)),
        )

        var failure: Throwable? = null
        try {
            repo.refreshChapters(testSeries)
        } catch (t: IllegalStateException) {
            failure = t
        }
        assertNotNull(failure)

        // ch3 beyond page 1 must still exist with its user state intact
        val storedAfterFailure = fakeDao.getChaptersForSeries(testSeries.sourceId, testSeries.url)
        assertEquals(listOf(ch1.url, ch2.url, ch3.url), storedAfterFailure.map { it.url })
        val storedCh3 = storedAfterFailure.first { it.url == ch3.url }
        assertEquals(true, storedCh3.read)
        assertEquals(0.7f, storedCh3.progress, 0.001f)
        assertEquals(true, storedCh3.downloaded)

        // Truncated list must not be cached: second call must hit the source again
        repo.refreshChapters(testSeries)
        assertEquals(2, fetchAttempts)
    }

    @Test
    fun `refreshChapters preserves chapters beyond page 1 and does not cache on early cancellation`() = runTest {
        val ch1 = testChapter.copy(url = "https://test.invalid/chapter/1", number = 1f)
        val ch2 = testChapter.copy(url = "https://test.invalid/chapter/2", number = 2f)
        val ch3 = testChapter.copy(url = "https://test.invalid/chapter/3", number = 3f)

        fakeDao.upsertAll(
            listOf(
                ch1.toEntity().copy(read = true),
                ch3.toEntity().copy(read = true, progress = 0.6f),
            )
        )

        val page1Persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val page2Gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var fetchAttempts = 0
        val gatedSource = object : FakeSource(name = "TestSource", lang = "en", type = ContentType.NOVEL) {
            override fun fetchChapterListProgressive(series: Series) = kotlinx.coroutines.flow.flow {
                fetchAttempts++
                emit(listOf(ch1, ch2))
                if (fetchAttempts == 1) {
                    page1Persisted.complete(Unit)
                    page2Gate.await()
                }
                emit(listOf(ch1, ch2, ch3))
            }
        }
        val repo = chapterRepository(
            registry = SourceRegistry(mapOf(gatedSource.id to gatedSource)),
        )

        val job = launch {
            repo.refreshChapters(testSeries)
        }
        page1Persisted.await()
        kotlinx.coroutines.yield()
        job.cancel()
        job.join()

        val storedAfterCancel = fakeDao.getChaptersForSeries(testSeries.sourceId, testSeries.url)
        assertEquals(listOf(ch1.url, ch2.url, ch3.url), storedAfterCancel.map { it.url })
        assertEquals(true, storedAfterCancel.first { it.url == ch3.url }.read)
        assertEquals(0.6f, storedAfterCancel.first { it.url == ch3.url }.progress, 0.001f)

        // Truncated list must not be cached: subsequent refresh must hit source again
        repo.refreshChapters(testSeries)
        assertEquals(2, fetchAttempts)
    }
}

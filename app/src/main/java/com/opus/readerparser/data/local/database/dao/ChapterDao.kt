package com.opus.readerparser.data.local.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.opus.readerparser.data.local.database.entities.ChapterEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChapterDao {

    @Query("SELECT * FROM chapters WHERE sourceId = :sourceId AND seriesUrl = :seriesUrl ORDER BY number ASC")
    fun observeChapters(sourceId: Long, seriesUrl: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE sourceId = :sourceId AND url = :url")
    suspend fun getByUrl(sourceId: Long, url: String): ChapterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chapters: List<ChapterEntity>)

    @Delete
    suspend fun deleteChapters(chapters: List<ChapterEntity>)

    @Transaction
    suspend fun upsertChaptersForSeries(
        sourceId: Long,
        seriesUrl: String,
        remoteChapters: List<ChapterEntity>,
    ) {
        if (remoteChapters.isEmpty()) return

        val existing = getChaptersForSeries(sourceId, seriesUrl)
        val merged = mergeChaptersWithExistingState(existing, remoteChapters)
        upsertAll(merged)
    }

    @Transaction
    suspend fun deleteStaleChaptersForSeries(
        sourceId: Long,
        seriesUrl: String,
        activeUrls: Set<String>,
    ) {
        if (activeUrls.isEmpty()) return

        val toDelete = getChaptersForSeries(sourceId, seriesUrl).filter { it.url !in activeUrls }
        if (toDelete.isNotEmpty()) {
            deleteChapters(toDelete)
        }
    }

    @Transaction
    suspend fun replaceChaptersForSeries(
        sourceId: Long,
        seriesUrl: String,
        remoteChapters: List<ChapterEntity>,
    ) {
        if (remoteChapters.isEmpty()) return

        val existing = getChaptersForSeries(sourceId, seriesUrl)
        val remoteUrls = remoteChapters.map { it.url }.toSet()
        val merged = mergeChaptersWithExistingState(existing, remoteChapters)

        val toDelete = existing.filter { it.url !in remoteUrls }
        if (toDelete.isNotEmpty()) {
            deleteChapters(toDelete)
        }

        upsertAll(merged)
    }

    private fun mergeChaptersWithExistingState(
        existing: List<ChapterEntity>,
        remoteChapters: List<ChapterEntity>,
    ): List<ChapterEntity> {
        val existingByUrl = existing.associateBy { it.url }
        val remoteUrls = remoteChapters.map { it.url }.toSet()

        val unmatchedExistingByNumber = existing
            .filter { it.url !in remoteUrls && it.number >= 0f }
            .groupBy { it.number }
            .mapValues { (_, list) -> list.singleOrNull() }
            .filterValues { it != null }
            .mapValues { it.value!! }

        val unmatchedIncomingNumberCounts = remoteChapters
            .filter { it.url !in existingByUrl && it.number >= 0f }
            .groupingBy { it.number }
            .eachCount()

        return remoteChapters.map { entity ->
            val prev = existingByUrl[entity.url]
                ?: if (entity.number >= 0f && unmatchedIncomingNumberCounts[entity.number] == 1) {
                    unmatchedExistingByNumber[entity.number]
                } else {
                    null
                }
            if (prev != null) {
                entity.copy(
                    read = prev.read,
                    progress = prev.progress,
                    downloaded = prev.downloaded,
                )
            } else {
                entity
            }
        }
    }

    @Query("UPDATE chapters SET read = :read, progress = CASE WHEN :read THEN progress ELSE 0.0 END WHERE sourceId = :sourceId AND url = :url")
    suspend fun markRead(sourceId: Long, url: String, read: Boolean)

    @Query("UPDATE chapters SET read = 1 WHERE sourceId = :sourceId AND seriesUrl = :seriesUrl AND number <= :maxChapterNumber")
    suspend fun markPreviousAsRead(sourceId: Long, seriesUrl: String, maxChapterNumber: Float)

    @Query("UPDATE chapters SET read = :read, progress = CASE WHEN :read THEN progress ELSE 0.0 END WHERE sourceId = :sourceId AND seriesUrl = :seriesUrl")
    suspend fun markAllRead(sourceId: Long, seriesUrl: String, read: Boolean)

    @Query("UPDATE chapters SET progress = :progress WHERE sourceId = :sourceId AND url = :url")
    suspend fun setProgress(sourceId: Long, url: String, progress: Float)

    @Query("UPDATE chapters SET downloaded = :downloaded WHERE sourceId = :sourceId AND url = :url")
    suspend fun markDownloaded(sourceId: Long, url: String, downloaded: Boolean)

    /** One-shot counterpart to [observeChapters]; returns the current list without subscribing to updates. */
    @Query("SELECT * FROM chapters WHERE sourceId = :sourceId AND seriesUrl = :seriesUrl ORDER BY number ASC")
    suspend fun getChaptersForSeries(sourceId: Long, seriesUrl: String): List<ChapterEntity>

    @Query("DELETE FROM chapters WHERE sourceId = :sourceId AND seriesUrl = :seriesUrl")
    suspend fun deleteBySeries(sourceId: Long, seriesUrl: String)
}

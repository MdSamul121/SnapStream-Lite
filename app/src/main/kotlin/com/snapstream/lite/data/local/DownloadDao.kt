package com.snapstream.lite.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Query("SELECT * FROM downloads ORDER BY created_at DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING', 'PAUSED', 'MUXING') ORDER BY created_at DESC")
    fun observeActive(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status = 'COMPLETED' ORDER BY completed_at DESC")
    fun observeCompleted(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDownload(download: DownloadEntity)

    @Update
    suspend fun updateDownload(download: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, error_message = :error WHERE id = :id")
    suspend fun updateStatus(id: String, status: DownloadStatus, error: String? = null)

    @Query("UPDATE downloads SET downloaded_bytes = :downloadedBytes, total_bytes = :totalBytes WHERE id = :id")
    suspend fun updateProgress(id: String, downloadedBytes: Long, totalBytes: Long)

    @Query("SELECT id FROM downloads WHERE status IN ('PAUSED', 'FAILED', 'QUEUED') ORDER BY created_at ASC")
    suspend fun getPausedAndFailedIds(): List<String>

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    // Chunk operations for multi-thread resume
    @Query("SELECT * FROM download_chunks WHERE download_id = :downloadId ORDER BY chunk_index ASC")
    suspend fun getChunks(downloadId: String): List<ChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<ChunkEntity>)

    @Query("UPDATE download_chunks SET current_byte = :currentByte, is_finished = :isFinished WHERE chunk_id = :chunkId")
    suspend fun updateChunkProgress(chunkId: Long, currentByte: Long, isFinished: Boolean)

    @Query("DELETE FROM download_chunks WHERE download_id = :downloadId")
    suspend fun deleteChunks(downloadId: String)
}

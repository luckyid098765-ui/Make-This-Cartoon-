package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface VideoHistoryDao {
    @Query("SELECT * FROM video_history ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<VideoHistoryEntity>>

    @Query("SELECT * FROM video_history ORDER BY updatedAtMs DESC")
    suspend fun getAllOnce(): List<VideoHistoryEntity>

    @Query("SELECT * FROM video_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): VideoHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: VideoHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<VideoHistoryEntity>)

    @Query("UPDATE video_history SET localFileUri = :localUri, localDisplayName = :displayName WHERE id = :jobId")
    suspend fun updateLocalDownload(jobId: String, localUri: String, displayName: String)

    @Query("UPDATE video_history SET status = :status, fileVerified = 0, downloadUrl = NULL, errorCode = :errorCode, errorMessage = :errorMessage WHERE id = :jobId")
    suspend fun markExpired(jobId: String, status: String, errorCode: String, errorMessage: String)

    @Query("DELETE FROM video_history WHERE id = :jobId")
    suspend fun deleteById(jobId: String)
}

package com.snapstream.lite.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "download_chunks",
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["download_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["download_id"])]
)
data class ChunkEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "chunk_id")
    val chunkId: Long = 0L,
    @ColumnInfo(name = "download_id")
    val downloadId: String,
    @ColumnInfo(name = "chunk_index")
    val chunkIndex: Int,
    @ColumnInfo(name = "start_byte")
    val startByte: Long,
    @ColumnInfo(name = "end_byte")
    val endByte: Long,
    @ColumnInfo(name = "current_byte")
    val currentByte: Long,
    @ColumnInfo(name = "is_finished")
    val isFinished: Boolean = false
)

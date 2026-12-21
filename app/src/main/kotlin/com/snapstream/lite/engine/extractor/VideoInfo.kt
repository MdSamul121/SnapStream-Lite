package com.snapstream.lite.engine.extractor

data class StreamOption(
    val id: String,
    val url: String,
    val audioUrl: String? = null,
    val qualityLabel: String,
    val mimeType: String,
    val bitrate: Int = 0,
    val isAudioOnly: Boolean = false,
    val requiresMuxing: Boolean = false,
    val contentLength: Long = 0L
)

data class ExtractedVideo(
    val sourceUrl: String,
    val title: String,
    val uploader: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    val platform: String,
    val videoOptions: List<StreamOption>,
    val audioOptions: List<StreamOption>
)

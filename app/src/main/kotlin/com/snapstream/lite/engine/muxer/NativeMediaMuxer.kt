package com.snapstream.lite.engine.muxer

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * Zero-bloat on-device video + audio muxer using Android's native MediaExtractor & MediaMuxer.
 * Avoids bundling a 20+ MB FFmpeg binary while remuxing MP4/M4A at hardware speed.
 */
object NativeMediaMuxer {

    private const val BUFFER_SIZE = 512 * 1024 // 512 KB reusable buffer

    suspend fun mux(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()
            var muxer: MediaMuxer? = null

            try {
                videoExtractor.setDataSource(videoFile.absolutePath)
                audioExtractor.setDataSource(audioFile.absolutePath)

                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                val videoTrackIdx = selectTrack(videoExtractor, "video/")
                val audioTrackIdx = selectTrack(audioExtractor, "audio/")

                if (videoTrackIdx < 0) error("No video track found in ${videoFile.name}")
                if (audioTrackIdx < 0) error("No audio track found in ${audioFile.name}")

                val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
                val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

                val muxerVideoTrack = muxer.addTrack(videoFormat)
                val muxerAudioTrack = muxer.addTrack(audioFormat)

                muxer.start()

                val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
                val bufferInfo = MediaCodec.BufferInfo()

                copyTrackSamples(videoExtractor, muxer, muxerVideoTrack, buffer, bufferInfo)
                copyTrackSamples(audioExtractor, muxer, muxerAudioTrack, buffer, bufferInfo)

                outputFile
            } finally {
                runCatching { muxer?.stop() }
                runCatching { muxer?.release() }
                runCatching { videoExtractor.release() }
                runCatching { audioExtractor.release() }
            }
        }
    }

    private fun selectTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) {
                extractor.selectTrack(i)
                return i
            }
        }
        return -1
    }

    private fun copyTrackSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxerTrackIndex: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        while (true) {
            bufferInfo.offset = 0
            bufferInfo.size = extractor.readSampleData(buffer, 0)
            if (bufferInfo.size < 0) {
                bufferInfo.size = 0
                break
            }
            bufferInfo.presentationTimeUs = extractor.sampleTime
            bufferInfo.flags = extractor.sampleFlags
            muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
            extractor.advance()
        }
    }
}

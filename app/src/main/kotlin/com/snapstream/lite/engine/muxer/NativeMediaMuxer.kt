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

    private const val MIN_BUFFER_SIZE = 1024 * 1024 // 1 MB minimum reusable buffer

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

                val videoMax = if (videoFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                } else 0
                val audioMax = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                } else 0
                val bufferSize = maxOf(MIN_BUFFER_SIZE, videoMax, audioMax)

                val buffer = ByteBuffer.allocateDirect(bufferSize)
                val bufferInfo = MediaCodec.BufferInfo()

                val videoSamples = copyTrackSamples(videoExtractor, muxer, muxerVideoTrack, buffer, bufferInfo)
                val audioSamples = copyTrackSamples(audioExtractor, muxer, muxerAudioTrack, buffer, bufferInfo)
                if (videoSamples == 0 || audioSamples == 0) {
                    error("Muxing produced empty track (video=$videoSamples, audio=$audioSamples)")
                }

                muxer.stop()
                outputFile
            } catch (t: Throwable) {
                runCatching { if (outputFile.exists()) outputFile.delete() }
                throw t
            } finally {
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
    ): Int {
        var sampleCount = 0
        while (true) {
            buffer.clear()
            bufferInfo.offset = 0
            bufferInfo.size = extractor.readSampleData(buffer, 0)
            if (bufferInfo.size < 0) {
                bufferInfo.size = 0
                break
            }
            bufferInfo.presentationTimeUs = extractor.sampleTime
            bufferInfo.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                MediaCodec.BUFFER_FLAG_KEY_FRAME
            } else {
                0
            }
            muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
            sampleCount++
            extractor.advance()
        }
        return sampleCount
    }
}

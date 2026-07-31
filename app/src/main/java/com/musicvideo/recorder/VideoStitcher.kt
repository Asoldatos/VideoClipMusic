package com.musicvideo.recorder

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Stitches multiple video-only MP4 segments (recorded back-to-back while the
 * user paused/resumed the reference track) into one continuous video, then
 * lays the chosen audio file on top of the whole thing.
 *
 * No ffmpeg / NDK dependency: everything is done with the platform
 * MediaExtractor / MediaCodec / MediaMuxer APIs so the project builds with
 * plain Gradle on GitHub Actions.
 */
object VideoStitcher {

    private const val ASSUMED_FRAME_DURATION_US = 33_333L // ~30fps fallback gap between segments
    private const val BUFFER_SIZE = 4 * 1024 * 1024

    /**
     * Concatenates the video track of each segment (in order) into a single
     * video-only MP4. Segments must share the same codec/format (true here
     * since they all come from the same Recorder/Quality configuration).
     */
    fun concatenateVideos(segments: List<File>, output: File) {
        if (segments.isEmpty()) throw IllegalArgumentException("No segments to stitch")

        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var outVideoTrack = -1
        var muxerStarted = false
        var timeOffsetUs = 0L
        val bufferInfo = MediaCodec.BufferInfo()
        val buffer = ByteBuffer.allocate(BUFFER_SIZE)

        try {
            for (segment in segments) {
                val extractor = MediaExtractor()
                extractor.setDataSource(segment.absolutePath)

                var videoTrackIndex = -1
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        videoTrackIndex = i
                        if (!muxerStarted) {
                            outVideoTrack = muxer.addTrack(format)
                            muxer.start()
                            muxerStarted = true
                        }
                        break
                    }
                }

                if (videoTrackIndex == -1) {
                    extractor.release()
                    continue
                }

                extractor.selectTrack(videoTrackIndex)

                var lastSampleTimeUs = 0L
                while (true) {
                    buffer.clear()
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break

                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = extractor.sampleTime + timeOffsetUs
                    bufferInfo.flags = extractor.sampleFlags

                    muxer.writeSampleData(outVideoTrack, buffer, bufferInfo)

                    lastSampleTimeUs = extractor.sampleTime
                    extractor.advance()
                }

                timeOffsetUs += lastSampleTimeUs + ASSUMED_FRAME_DURATION_US
                extractor.release()
            }
        } finally {
            muxer.stop()
            muxer.release()
        }
    }

    /**
     * Takes the (video-only) concatenated file, adds the user-chosen audio
     * track (transcoding to AAC first if it isn't already AAC, since MP4
     * requires AAC for direct-copy muxing), and writes the final MP4.
     */
    fun muxAudioOntoVideo(context: Context, videoFile: File, audioUri: Uri, output: File) {
        val workDir = output.parentFile ?: throw IllegalStateException("No output directory")

        val audioSourceFile = prepareAacSource(context, audioUri, workDir)

        val videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
        val audioExtractor = MediaExtractor().apply { setDataSource(audioSourceFile.absolutePath) }

        var videoTrackIndex = -1
        var videoFormat: MediaFormat? = null
        for (i in 0 until videoExtractor.trackCount) {
            val format = videoExtractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                videoTrackIndex = i
                videoFormat = format
                break
            }
        }

        var audioTrackIndex = -1
        var audioFormat: MediaFormat? = null
        for (i in 0 until audioExtractor.trackCount) {
            val format = audioExtractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                audioTrackIndex = i
                audioFormat = format
                break
            }
        }

        require(videoTrackIndex >= 0 && videoFormat != null) { "No video track found in stitched clip" }
        require(audioTrackIndex >= 0 && audioFormat != null) { "No audio track found after processing audio file" }

        videoExtractor.selectTrack(videoTrackIndex)
        audioExtractor.selectTrack(audioTrackIndex)

        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val outVideoTrack = muxer.addTrack(videoFormat)
        val outAudioTrack = muxer.addTrack(audioFormat)
        muxer.start()

        val bufferInfo = MediaCodec.BufferInfo()
        val buffer = ByteBuffer.allocate(BUFFER_SIZE)

        var videoDurationUs = 0L
        try {
            // Copy every video sample, tracking the final timestamp so we know
            // when to stop writing audio (video length wins the final duration).
            while (true) {
                buffer.clear()
                val size = videoExtractor.readSampleData(buffer, 0)
                if (size < 0) break

                bufferInfo.offset = 0
                bufferInfo.size = size
                bufferInfo.presentationTimeUs = videoExtractor.sampleTime
                bufferInfo.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(outVideoTrack, buffer, bufferInfo)

                videoDurationUs = maxOf(videoDurationUs, videoExtractor.sampleTime)
                videoExtractor.advance()
            }

            while (true) {
                buffer.clear()
                val size = audioExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                val pts = audioExtractor.sampleTime
                if (pts > videoDurationUs) break

                bufferInfo.offset = 0
                bufferInfo.size = size
                bufferInfo.presentationTimeUs = pts
                bufferInfo.flags = audioExtractor.sampleFlags
                muxer.writeSampleData(outAudioTrack, buffer, bufferInfo)

                audioExtractor.advance()
            }
        } finally {
            muxer.stop()
            muxer.release()
            videoExtractor.release()
            audioExtractor.release()
            if (audioSourceFile != File(audioSourceFile.absolutePath) || true) {
                // Clean up temp file if we created one during transcode/copy.
                if (audioSourceFile.name.startsWith("_mvr_")) audioSourceFile.delete()
            }
        }
    }

    /**
     * Ensures we have a local file containing AAC audio that MediaExtractor
     * can hand straight to MediaMuxer. If the source is already AAC we just
     * copy the raw bytes locally (MediaExtractor needs a local path/fd for
     * reliable seeking); otherwise we transcode via MediaCodec.
     */
    private fun prepareAacSource(context: Context, audioUri: Uri, workDir: File): File {
        val probe = MediaExtractor()
        probe.setDataSource(context, audioUri, null)
        var mime: String? = null
        for (i in 0 until probe.trackCount) {
            val format = probe.getTrackFormat(i)
            val m = format.getString(MediaFormat.KEY_MIME)
            if (m?.startsWith("audio/") == true) {
                mime = m
                break
            }
        }
        probe.release()

        return if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
            val raw = File(workDir, "_mvr_src_audio_${System.currentTimeMillis()}.m4a")
            copyUriToFile(context, audioUri, raw)
            raw
        } else {
            val transcoded = File(workDir, "_mvr_transcoded_audio_${System.currentTimeMillis()}.m4a")
            AudioTranscoder.transcodeToAac(context, audioUri, transcoded)
            transcoded
        }
    }

    private fun copyUriToFile(context: Context, uri: Uri, dest: File) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("Could not open audio file")
    }
}

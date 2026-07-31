package com.musicvideo.recorder

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File

/**
 * Decodes an arbitrary audio file (mp3, wav, ogg, flac, aac, etc. — whatever
 * the device's MediaCodec supports) and re-encodes it as AAC/M4A, since
 * MediaMuxer's MP4 output only accepts AAC audio for direct sample copying.
 */
object AudioTranscoder {

    private const val TIMEOUT_US = 10_000L
    private const val DEFAULT_BIT_RATE = 192_000

    fun transcodeToAac(context: Context, srcUri: Uri, outFile: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, srcUri, null)

        var trackIndex = -1
        var inputFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                trackIndex = i
                inputFormat = format
                break
            }
        }
        require(trackIndex >= 0 && inputFormat != null) { "No audio track found in selected file" }
        extractor.selectTrack(trackIndex)

        val inputMime = inputFormat.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE))
            inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
        val channelCount = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
            inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2

        val decoder = MediaCodec.createDecoderByType(inputMime)
        decoder.configure(inputFormat, null, null, 0)
        decoder.start()

        val encoderFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, DEFAULT_BIT_RATE)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        var muxer: MediaMuxer? = null
        var muxerAudioTrack = -1
        var muxerStarted = false

        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone) {
                // 1) Feed compressed samples into the decoder.
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = decoder.getInputBuffer(inIndex)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            decoder.queueInputBuffer(inIndex, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                // 2) Drain decoded PCM and feed it straight into the encoder.
                var draining = true
                while (draining) {
                    val outIndex = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    if (outIndex >= 0) {
                        val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (bufferInfo.size > 0) {
                            val decodedBuf = decoder.getOutputBuffer(outIndex)
                            if (decodedBuf != null) {
                                val encInIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                                if (encInIndex >= 0) {
                                    val encInBuf = encoder.getInputBuffer(encInIndex)!!
                                    encInBuf.clear()
                                    decodedBuf.position(bufferInfo.offset)
                                    decodedBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    encInBuf.put(decodedBuf)
                                    encoder.queueInputBuffer(
                                        encInIndex, 0, bufferInfo.size,
                                        bufferInfo.presentationTimeUs, 0
                                    )
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if (isEos) {
                            val encInIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                            if (encInIndex >= 0) {
                                encoder.queueInputBuffer(encInIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                            draining = false
                        }
                    } else {
                        draining = false
                    }
                }

                // 3) Drain encoded AAC and write it to the muxer.
                var encoding = true
                while (encoding) {
                    val outIndex = encoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIndex >= 0 -> {
                            val encodedBuf = encoder.getOutputBuffer(outIndex)!!
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0 && muxerStarted) {
                                encodedBuf.position(bufferInfo.offset)
                                encodedBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer?.writeSampleData(muxerAudioTrack, encodedBuf, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                                encoding = false
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                            muxerAudioTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        else -> encoding = false
                    }
                }
            }
        } finally {
            try { decoder.stop() } catch (_: Exception) {}
            decoder.release()
            try { encoder.stop() } catch (_: Exception) {}
            encoder.release()
            extractor.release()
            muxer?.stop()
            muxer?.release()
        }
    }
}

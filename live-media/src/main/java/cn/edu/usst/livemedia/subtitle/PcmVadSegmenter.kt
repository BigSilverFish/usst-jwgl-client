package cn.edu.usst.livemedia.subtitle

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object PcmVadSegmenter {

    data class SpeechSegment(
        val index: Int,
        val startSample: Int,
        val endSample: Int,
        val startMs: Long,
        val endMs: Long,
        val pcm: ShortArray
    )

    data class SegmentBounds(
        val index: Int,
        val startSample: Int,
        val endSample: Int,
        val startMs: Long,
        val endMs: Long
    )

    fun computeRms(samples: ShortArray, start: Int = 0, end: Int = samples.size): Double {
        val len = end - start
        if (len <= 0) return 0.0
        var sumSq = 0.0
        for (i in start until end) {
            val norm = samples[i] / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / len)
    }

    fun encodeWavFromInt16(samples: ShortArray, sampleRate: Int = 16000): ByteArray {
        val dataBytes = samples.size * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        buf.putInt(36 + dataBytes)
        buf.put(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))
        buf.put(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        buf.putInt(dataBytes)
        for (s in samples) buf.putShort(s)
        return buf.array()
    }

    fun computeSegmentsFromFrameRms(
        frameRms: FloatArray,
        totalSamples: Int,
        frameSamples: Int,
        sampleRate: Int = 16000,
        frameMs: Int = 30,
        minRmsThreshold: Double = 0.011,
        noiseMultiplier: Double = 2.8,
        maxAdaptiveThreshold: Double = 0.06,
        preRollMs: Int = 200,
        silenceHangoverMs: Int = 750,
        trailingPadMs: Int = 240,
        minSpeechMs: Int = 450,
        maxSegmentMs: Int = 15000,
        splitSearchWindowMs: Int = 3500,
        mergeGapMs: Long = 500L
    ): List<SegmentBounds> {
        if (frameRms.isEmpty() || totalSamples <= 0) return emptyList()
        val frameCount = frameRms.size

        // Pass 1: 15th-percentile RMS estimates lecture hall noise floor
        val sortedRms = frameRms.copyOf().apply { sort() }
        val p15Index = min(sortedRms.size - 1, (sortedRms.size * 0.15).toInt())
        val noiseFloor = sortedRms[p15Index].toDouble()
        val threshold = min(maxAdaptiveThreshold, max(minRmsThreshold, noiseFloor * noiseMultiplier))

        val preRollFrames = max(0, (preRollMs.toDouble() / frameMs).roundToInt())
        val hangoverFrames = max(1, (silenceHangoverMs.toDouble() / frameMs).roundToInt())
        val trailingPadFrames = max(1, (trailingPadMs.toDouble() / frameMs).roundToInt())
        val maxFrames = max(1, (maxSegmentMs.toDouble() / frameMs).roundToInt())
        val splitWindowFrames = max(
            1,
            min(max(1, maxFrames - 1), (splitSearchWindowMs.toDouble() / frameMs).roundToInt())
        )

        val rawBounds = mutableListOf<SegmentBounds>()
        var prevEndFrame = 0

        fun emitSegment(startFrame: Int, endFrame: Int) {
            val clampedStartFrame = max(prevEndFrame, startFrame)
            val clampedEndFrame = min(frameCount, endFrame)
            if (clampedEndFrame <= clampedStartFrame) return

            // Reject brief impulse knocks (< 5 strongly voiced frames ≈ 150ms)
            var strongFrames = 0
            for (k in clampedStartFrame until clampedEndFrame) {
                if (frameRms[k] >= threshold * 1.15) strongFrames++
            }
            if (strongFrames < 5) return

            val startSample = clampedStartFrame * frameSamples
            val endSample = min(totalSamples, clampedEndFrame * frameSamples)
            val durationMs = ((endSample - startSample).toDouble() / sampleRate) * 1000.0
            if (durationMs < minSpeechMs) return
            rawBounds.add(
                SegmentBounds(
                    index = rawBounds.size,
                    startSample = startSample,
                    endSample = endSample,
                    startMs = ((startSample.toDouble() / sampleRate) * 1000.0).roundToInt().toLong(),
                    endMs = ((endSample.toDouble() / sampleRate) * 1000.0).roundToInt().toLong()
                )
            )
            prevEndFrame = clampedEndFrame
        }

        // Pass 2: silence hangover + energy-valley splitting, trimming dead silent tails
        var inSpeech = false
        var segStartFrame = 0
        var lastVoicedFrame = 0

        for (f in 0 until frameCount) {
            val isVoiced = frameRms[f] >= threshold
            if (!inSpeech) {
                if (isVoiced) {
                    inSpeech = true
                    segStartFrame = max(prevEndFrame, f - preRollFrames)
                    lastVoicedFrame = f
                }
                continue
            }
            if (isVoiced) lastVoicedFrame = f

            if (!isVoiced && f - lastVoicedFrame >= hangoverFrames) {
                emitSegment(segStartFrame, min(frameCount, lastVoicedFrame + trailingPadFrames + 1))
                inSpeech = false
                continue
            }

            if (f - segStartFrame + 1 >= maxFrames) {
                val searchStart = max(segStartFrame + 1, f - splitWindowFrames + 1)
                var minFrame = f
                var minVal = Float.POSITIVE_INFINITY
                for (k in searchStart..f) {
                    if (frameRms[k] < minVal) {
                        minVal = frameRms[k]
                        minFrame = k
                    }
                }
                val splitFrame = if (minFrame > segStartFrame) {
                    minFrame
                } else {
                    min(f, segStartFrame + maxFrames / 2)
                }
                emitSegment(segStartFrame, splitFrame)
                segStartFrame = splitFrame
                lastVoicedFrame = max(segStartFrame, lastVoicedFrame)
            }
        }

        if (inSpeech) {
            emitSegment(segStartFrame, min(frameCount, lastVoicedFrame + trailingPadFrames + 1))
        }

        // Pass 3: merge adjacent short fragments separated by brief pauses
        val merged = mutableListOf<SegmentBounds>()
        for (seg in rawBounds) {
            if (merged.isEmpty()) {
                merged.add(seg)
                continue
            }
            val prev = merged.last()
            val gapMs = seg.startMs - prev.endMs
            val prevDurMs = prev.endMs - prev.startMs
            val curDurMs = seg.endMs - seg.startMs
            val totalDurMs = seg.endMs - prev.startMs
            if (gapMs <= mergeGapMs && totalDurMs <= maxSegmentMs && (prevDurMs < 1800L || curDurMs < 1800L)) {
                merged[merged.lastIndex] = prev.copy(
                    endSample = seg.endSample,
                    endMs = seg.endMs
                )
            } else {
                merged.add(seg.copy(index = merged.size))
            }
        }
        return merged.mapIndexed { idx, s -> s.copy(index = idx) }
    }

    fun segmentOfflinePcm16(
        pcm16: ShortArray,
        sampleRate: Int = 16000,
        frameMs: Int = 30
    ): List<SpeechSegment> {
        if (pcm16.isEmpty()) return emptyList()
        val totalSamples = pcm16.size
        val frameSamples = max(1, ((sampleRate * frameMs) / 1000.0).roundToInt())
        val frameCount = ceil(totalSamples.toDouble() / frameSamples).toInt()
        val frameRms = FloatArray(frameCount) { f ->
            val start = f * frameSamples
            val end = min(totalSamples, start + frameSamples)
            computeRms(pcm16, start, end).toFloat()
        }
        val bounds = computeSegmentsFromFrameRms(frameRms, totalSamples, frameSamples, sampleRate, frameMs)
        return bounds.map { b ->
            SpeechSegment(
                index = b.index,
                startSample = b.startSample,
                endSample = b.endSample,
                startMs = b.startMs,
                endMs = b.endMs,
                pcm = pcm16.copyOfRange(b.startSample, b.endSample)
            )
        }
    }

    class EnergyVadChunker(
        private val sampleRate: Int = 16000,
        private val rmsThreshold: Double = 0.012,
        private val adaptiveNoiseFloor: Boolean = true,
        private val minSpeechMs: Long = 350L,
        private val silenceHangoverMs: Long = 450L,
        private val maxChunkMs: Long = 6500L,
        private val preRollMs: Long = 250L
    ) {
        private var noiseFloor: Double? = null
        private var inSpeech = false
        private var speechStartMs = 0L
        private var lastVoicedMs = 0L
        private val activeChunks = mutableListOf<ShortArray>()
        private var activeSampleCount = 0
        private val preRollChunks = ArrayDeque<ShortArray>()
        private var preRollSamples = 0
        private var segIndex = 0

        private fun getEffectiveThreshold(rms: Double): Double {
            if (!adaptiveNoiseFloor) return rmsThreshold
            if (noiseFloor == null && !inSpeech && rms <= rmsThreshold * 4.0) {
                noiseFloor = rms
            }
            val nf = noiseFloor ?: return rmsThreshold
            return max(rmsThreshold, nf * 2.4)
        }

        fun push(int16Chunk: ShortArray, nowMs: Long): List<SpeechSegment> {
            if (int16Chunk.isEmpty()) return emptyList()
            val emitted = mutableListOf<SpeechSegment>()
            val rms = computeRms(int16Chunk)
            val threshold = getEffectiveThreshold(rms)
            val isVoiced = rms >= threshold
            val chunkMs = ((int16Chunk.size.toDouble() / sampleRate) * 1000.0).toLong()

            if (!inSpeech) {
                if (isVoiced) {
                    inSpeech = true
                    speechStartMs = max(0L, nowMs - ((preRollSamples.toDouble() / sampleRate) * 1000.0).toLong())
                    lastVoicedMs = nowMs
                    activeChunks.clear()
                    activeChunks.addAll(preRollChunks)
                    activeChunks.add(int16Chunk)
                    activeSampleCount = preRollSamples + int16Chunk.size
                    preRollChunks.clear()
                    preRollSamples = 0
                } else {
                    if (adaptiveNoiseFloor) {
                        noiseFloor = noiseFloor?.let { it * 0.9 + rms * 0.1 } ?: rms
                    }
                    pushPreRoll(int16Chunk)
                }
                return emitted
            }

            activeChunks.add(int16Chunk)
            activeSampleCount += int16Chunk.size
            if (isVoiced) lastVoicedMs = nowMs

            val activeDurationMs = ((activeSampleCount.toDouble() / sampleRate) * 1000.0).toLong()
            val silenceMs = nowMs - lastVoicedMs + if (isVoiced) 0L else chunkMs
            if (activeDurationMs >= maxChunkMs || (!isVoiced && silenceMs >= silenceHangoverMs)) {
                finalizeActive(nowMs)?.let { emitted.add(it) }
            }
            return emitted
        }

        fun flush(nowMs: Long): SpeechSegment? = if (inSpeech) finalizeActive(nowMs) else null

        private fun pushPreRoll(chunk: ShortArray) {
            val maxSamples = ((preRollMs / 1000.0) * sampleRate).roundToInt()
            preRollChunks.addLast(chunk)
            preRollSamples += chunk.size
            while (preRollSamples > maxSamples && preRollChunks.size > 1) {
                val dropped = preRollChunks.removeFirst()
                preRollSamples -= dropped.size
            }
        }

        private fun finalizeActive(nowMs: Long): SpeechSegment? {
            val pcm = ShortArray(activeSampleCount)
            var off = 0
            for (c in activeChunks) {
                System.arraycopy(c, 0, pcm, off, c.size)
                off += c.size
            }
            val durationMs = ((pcm.size.toDouble() / sampleRate) * 1000.0).toLong()
            val start = speechStartMs
            val end = max(start, nowMs)
            inSpeech = false
            activeChunks.clear()
            activeSampleCount = 0

            if (durationMs < minSpeechMs) return null
            return SpeechSegment(
                index = segIndex++,
                startSample = 0,
                endSample = pcm.size,
                startMs = start,
                endMs = end,
                pcm = pcm
            )
        }
    }
}

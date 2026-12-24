package io.github.anki5widget.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import io.github.anki5widget.data.AccentPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Single-channel studio English pronouncer designed for Android / HarmonyOS multi-speaker tablets.
 *
 * Key engineering fixes:
 * 1. Downloads 160kbps 44.1kHz studio human pronunciation (US / UK) with per-word download locks.
 * 2. Decodes MP3 to native 48kHz Stereo 16-bit PCM with a 160ms silent hardware warm-up lead-in
 *    and plays via AudioTrack, completely eliminating the ~60ms multi-speaker AFE/DSP wake-up
 *    channel delay & opening-syllable stutter on HarmonyOS/Android tablets.
 * 3. Strictly enforces single active playback via monotonic generation tokens & debounce.
 */
object WordSpeaker {
    private const val TARGET_SAMPLE_RATE = 48000
    private const val LEAD_IN_SILENCE_MS = 160
    private const val TAIL_SILENCE_MS = 80

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playerLock = Any()
    private val downloadLocks = ConcurrentHashMap<String, Any>()
    private val generation = AtomicLong(0L)

    @Volatile
    private var activeSpeakJob: Job? = null

    @Volatile
    private var lastSpokenWord: String = ""

    @Volatile
    private var lastSpeakElapsedMs: Long = 0L

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var pendingTts: Triple<Long, String, AccentPreset>? = null

    @Volatile
    private var focusRequest: AudioFocusRequest? = null

    fun speak(context: Context, rawWord: String, accent: AccentPreset, forceReplay: Boolean = false) {
        val word = sanitizeQuery(rawWord)
        if (word.isBlank()) return
        val appCtx = context.applicationContext

        val now = SystemClock.elapsedRealtime()
        synchronized(playerLock) {
            if (!forceReplay && word.equals(lastSpokenWord, ignoreCase = true) && now - lastSpeakElapsedMs < 350L) {
                return
            }
            lastSpokenWord = word
            lastSpeakElapsedMs = now

            val myGen = generation.incrementAndGet()
            activeSpeakJob?.cancel()
            pendingTts = null
            stopActiveAudioLocked(appCtx)

            activeSpeakJob = scope.launch {
                val cached = ensureAudioFile(appCtx, word, accent)
                if (generation.get() != myGen) return@launch

                if (cached != null) {
                    // Primary path: decode to 48kHz Stereo PCM + 160ms silent lead-in via AudioTrack
                    val pcm = runCatching { decodeMp3To48kStereoPcm(cached) }.getOrNull()
                    if (generation.get() != myGen) return@launch

                    if (pcm != null && pcm.isNotEmpty()) {
                        val played = playPcmIfCurrent(appCtx, pcm, myGen)
                        if (played || generation.get() != myGen) return@launch
                    }

                    // Secondary fallback: standard MediaPlayer
                    val playedMp = playMp3FallbackIfCurrent(appCtx, cached, myGen)
                    if (playedMp || generation.get() != myGen) return@launch
                }

                // Offline fallback: Android system TTS
                if (generation.get() == myGen) {
                    speakViaTtsIfCurrent(appCtx, word, accent, myGen)
                }
            }
        }
    }

    fun prefetch(context: Context, words: List<String>, accent: AccentPreset) {
        val appCtx = context.applicationContext
        val targets = words.map { sanitizeQuery(it) }.filter { it.isNotBlank() }.distinct().take(8)
        if (targets.isEmpty()) return

        scope.launch {
            for (word in targets) {
                runCatching { ensureAudioFile(appCtx, word, accent) }
            }
        }
    }

    private fun ensureAudioFile(context: Context, word: String, accent: AccentPreset): File? {
        val cacheDir = File(context.cacheDir, "pronunciation_hq").apply { if (!exists()) mkdirs() }
        val safeKey = "${accent.id}_${word.lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "_")}"
        val targetFile = File(cacheDir, "$safeKey.mp3")

        val keyLock = downloadLocks.computeIfAbsent(safeKey) { Any() }
        synchronized(keyLock) {
            if (targetFile.exists() && targetFile.length() > 2048L) {
                return targetFile
            }

            val lower = word.lowercase(Locale.US)
            val urls = buildList {
                if (lower.matches(Regex("^[a-z]{2,}$"))) {
                    val c1 = lower.substring(0, 1)
                    val c2 = lower.substring(0, 2)
                    val region = if (accent == AccentPreset.UK) "uk" else "us"
                    add("https://media-audio1.baydn.com/$region/$c1/$c2/${lower}_v3.mp3")
                }
                if (lower.matches(Regex("^[a-z-]+$"))) {
                    val gRegion = if (accent == AccentPreset.UK) "gb" else "us"
                    add("https://ssl.gstatic.com/dictionary/static/sounds/20200429/${lower}--_${gRegion}_1.mp3")
                }
                val encoded = URLEncoder.encode(word, "UTF-8")
                add("https://dict.youdao.com/dictvoice?audio=$encoded&type=${accent.youdaoType}")
            }

            for (url in urls) {
                val downloaded = downloadToFile(url, targetFile)
                if (downloaded != null) return downloaded
            }
            return null
        }
    }

    private fun downloadToFile(urlStr: String, dest: File): File? {
        var conn: HttpURLConnection? = null
        val tmp = File(dest.parentFile, "${dest.name}.${System.nanoTime()}.tmp")
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 3500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Anki5Widget")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val contentType = conn.contentType.orEmpty().lowercase(Locale.US)
            if (contentType.contains("text/html")) return null

            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output)
                }
            }
            if (tmp.length() <= 2048L) {
                tmp.delete()
                return null
            }
            if (dest.exists()) dest.delete()
            if (tmp.renameTo(dest)) dest else null
        } catch (_: Throwable) {
            tmp.delete()
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Decodes MP3 into native 48kHz Stereo 16-bit PCM with a 160ms digital silence lead-in
     * and 80ms trailing silence so tablet multi-speaker AFE & spatial DSP settle completely
     * before the first speech phoneme begins.
     */
    private fun decodeMp3To48kStereoPcm(file: File): ShortArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)

            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            val rawBytes = ByteArrayOutputStream(64 * 1024)
            val bufInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufInfo, 10_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufInfo.size > 0) {
                            outBuf.position(bufInfo.offset)
                            outBuf.limit(bufInfo.offset + bufInfo.size)
                            val chunk = ByteArray(bufInfo.size)
                            outBuf.get(chunk)
                            rawBytes.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }

                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }

            val pcmBytes = rawBytes.toByteArray()
            if (pcmBytes.size < 512) return null

            val totalSamples = pcmBytes.size / 2
            val srcShorts = ShortArray(totalSamples)
            ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(srcShorts)

            // Mix down to clean centered mono first (guarantees L == R, zero inter-channel phase drift)
            val srcFrames = totalSamples / srcChannels.coerceAtLeast(1)
            val mono = ShortArray(srcFrames)
            if (srcChannels == 1) {
                System.arraycopy(srcShorts, 0, mono, 0, srcFrames)
            } else {
                for (f in 0 until srcFrames) {
                    var sum = 0
                    val base = f * srcChannels
                    for (c in 0 until srcChannels) {
                        sum += srcShorts[base + c].toInt()
                    }
                    mono[f] = (sum / srcChannels).coerceIn(-32768, 32767).toShort()
                }
            }

            // Linear resample to native 48,000 Hz so AudioFlinger needs zero resampling
            val dstFrames = ((srcFrames.toLong() * TARGET_SAMPLE_RATE) / srcRate.coerceAtLeast(8000)).toInt()
            if (dstFrames <= 0) return null

            val leadInFrames = (TARGET_SAMPLE_RATE * LEAD_IN_SILENCE_MS) / 1000
            val tailFrames = (TARGET_SAMPLE_RATE * TAIL_SILENCE_MS) / 1000
            val outStereo = ShortArray((leadInFrames + dstFrames + tailFrames) * 2)

            val ratio = srcFrames.toDouble() / dstFrames.toDouble()
            val fadeFrames = minOf(200, dstFrames / 8) // ~4ms gentle fade-in to eliminate any click

            for (i in 0 until dstFrames) {
                val srcPos = i * ratio
                val idx0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
                val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
                val frac = srcPos - idx0
                var sample = mono[idx0] * (1.0 - frac) + mono[idx1] * frac
                if (i < fadeFrames) {
                    sample *= (i.toDouble() / fadeFrames.toDouble())
                }
                val s = sample.toInt().coerceIn(-32768, 32767).toShort()
                val outIdx = (leadInFrames + i) * 2
                outStereo[outIdx] = s     // Left
                outStereo[outIdx + 1] = s // Right (bit-identical centered stereo)
            }
            return outStereo
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun playPcmIfCurrent(context: Context, stereoPcm: ShortArray, myGen: Long): Boolean {
        val track: AudioTrack
        synchronized(playerLock) {
            if (generation.get() != myGen) return false
            stopActiveAudioLocked(context)
            requestSpeechFocus(context)

            val bufferBytes = stereoPcm.size * 2
            val minBuf = AudioTrack.getMinBufferSize(
                TARGET_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(TARGET_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build()

            track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(bufferBytes, minBuf))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
            } catch (_: Throwable) {
                abandonSpeechFocus(context)
                return false
            }

            val written = track.write(stereoPcm, 0, stereoPcm.size)
            if (written <= 0 || generation.get() != myGen) {
                runCatching { track.release() }
                abandonSpeechFocus(context)
                return false
            }

            activeAudioTrack = track
            track.play()
        }

        // Wait cleanly for playback completion (or interruption by a newer tap) on this IO coroutine
        val durationMs = ((stereoPcm.size / 2L) * 1000L / TARGET_SAMPLE_RATE) + 120L
        val deadline = SystemClock.elapsedRealtime() + durationMs
        while (SystemClock.elapsedRealtime() < deadline && generation.get() == myGen) {
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                break
            }
        }

        synchronized(playerLock) {
            if (activeAudioTrack === track) {
                activeAudioTrack = null
                runCatching { track.stop() }
                runCatching { track.release() }
                abandonSpeechFocus(context)
            }
        }
        return true
    }

    private fun playMp3FallbackIfCurrent(context: Context, file: File, myGen: Long): Boolean {
        return synchronized(playerLock) {
            if (generation.get() != myGen) return false
            try {
                stopActiveAudioLocked(context)
                requestSpeechFocus(context)

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                val mp = MediaPlayer().apply {
                    setAudioAttributes(attrs)
                    setDataSource(file.absolutePath)
                    setOnCompletionListener { finished ->
                        synchronized(playerLock) {
                            if (mediaPlayer === finished) {
                                mediaPlayer = null
                                abandonSpeechFocus(context)
                            }
                        }
                        runCatching { finished.release() }
                    }
                    setOnErrorListener { errored, _, _ ->
                        synchronized(playerLock) {
                            if (mediaPlayer === errored) {
                                mediaPlayer = null
                                abandonSpeechFocus(context)
                            }
                        }
                        runCatching { errored.release() }
                        true
                    }
                    prepare()
                    if (generation.get() != myGen) {
                        release()
                        return false
                    }
                    start()
                }
                mediaPlayer = mp
                true
            } catch (_: Throwable) {
                abandonSpeechFocus(context)
                false
            }
        }
    }

    private fun speakViaTtsIfCurrent(context: Context, word: String, accent: AccentPreset, myGen: Long) {
        synchronized(playerLock) {
            if (generation.get() != myGen) return
            stopActiveAudioLocked(context)
            requestSpeechFocus(context)

            val locale = if (accent == AccentPreset.UK) Locale.UK else Locale.US
            val engine = tts
            if (engine != null && ttsReady) {
                engine.language = locale
                engine.setSpeechRate(0.95f)
                engine.speak(word, TextToSpeech.QUEUE_FLUSH, null, "anki5_$myGen")
                return
            }

            pendingTts = Triple(myGen, word, accent)
            if (engine == null) {
                tts = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        synchronized(playerLock) {
                            ttsReady = true
                            val queued = pendingTts
                            pendingTts = null
                            if (queued != null && generation.get() == queued.first && activeAudioTrack == null && mediaPlayer == null) {
                                val loc = if (queued.third == AccentPreset.UK) Locale.UK else Locale.US
                                tts?.language = loc
                                tts?.setSpeechRate(0.95f)
                                tts?.speak(queued.second, TextToSpeech.QUEUE_FLUSH, null, "anki5_${queued.first}")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun stopActiveAudioLocked(context: Context) {
        activeAudioTrack?.let { tr ->
            runCatching { tr.stop() }
            runCatching { tr.release() }
            activeAudioTrack = null
        }
        mediaPlayer?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
            mediaPlayer = null
        }
        runCatching { tts?.stop() }
        abandonSpeechFocus(context)
    }

    private fun requestSpeechFocus(context: Context) {
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            }
        }
    }

    private fun abandonSpeechFocus(context: Context) {
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                focusRequest = null
            }
        }
    }

    private fun sanitizeQuery(raw: String): String {
        return raw
            .replace(Regex("/[^/]+/"), " ")
            .replace(Regex("\\[[^\\]]+\\]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(64)
    }
}

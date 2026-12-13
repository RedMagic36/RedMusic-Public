/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
/**
 * Music Recognition Feature
 * 
 * This feature is based on the original MusicRecognizer project by Aleksey Saenko.
 * Original project: https://github.com/aleksey-saenko/MusicRecognizer
 * 
 * Special thanks to Aleksey Saenko for the music recognition implementation.
 */

package com.music.bitchord.recognition

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
// import Shazam
// import RecognitionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Service for recognizing music using audio fingerprinting.
 * Records audio from the microphone, or what the phone itself is playing (see
 * [PlaybackCapture]), generates a Shazam-compatible fingerprint, and sends it
 * to the Shazam API for recognition.
 */
object MusicRecognitionService {
    
    // Recording parameters
    private const val RECORDING_SAMPLE_RATE = 44100
    private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
    private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    // Recording duration: 10 seconds for better recognition accuracy
    // Original MusicRecognizer uses: 3s -> 6s -> 9s -> 10s fallback
    // We use 10s directly to match the fallback duration for maximum compatibility
    private const val RECORDING_DURATION_MS = 10000L
    
    private val _recognitionStatus = MutableStateFlow<RecognitionStatus>(RecognitionStatus.Ready)
    val recognitionStatus: StateFlow<RecognitionStatus> = _recognitionStatus.asStateFlow()
    
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var recognitionJob: Job? = null

    /**
     * One recording of the phone at a time, from its service's start to its
     * stop: a new one waits for the last one to be let go, so that letting go
     * can't stop the service the new one has just started.
     */
    private val captureLock = Mutex()

    fun startRecognizing(context: Context) {
        recognitionJob?.cancel()
        val appContext = context.applicationContext
        recognitionJob = serviceScope.launch {
            recognize(appContext)
        }
    }

    /**
     * Listens to what this phone is playing instead of the room, through the
     * consent the listener has just given: [resultCode] and [data] are the
     * system's answer to [PlaybackCapture.consentIntent].
     */
    fun startRecognizingPhone(context: Context, resultCode: Int, data: Intent) {
        recognitionJob?.cancel()
        val appContext = context.applicationContext
        recognitionJob = serviceScope.launch {
            recognize(appContext, Consent(resultCode, data))
        }
    }

    /** The system's answer to the consent screen, for one recording of the phone. */
    private class Consent(val resultCode: Int, val data: Intent)

    fun stopRecognizing() {
        recognitionJob?.cancel()
        recognitionJob = null
        reset()
    }
    
    fun hasRecordPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context, 
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
    
    /**
     * Start the music recognition process.
     * Records audio, generates fingerprint, and queries Shazam API.
     */
    suspend fun recognize(context: Context): RecognitionStatus = recognize(context, consent = null)

    /** As above, recording the phone rather than the microphone when given a [consent]. */
    @SuppressLint("MissingPermission")
    private suspend fun recognize(context: Context, consent: Consent?): RecognitionStatus = withContext(Dispatchers.IO) {
        // Recording the phone needs the microphone permission as well.
        if (!hasRecordPermission(context)) {
            // Published as well as returned: the sheet draws what this flow
            // says, and a status left at Ready reads as "listening".
            return@withContext RecognitionStatus.Error("Microphone permission not granted")
                .also { _recognitionStatus.value = it }
        }
        
        _recognitionStatus.value = RecognitionStatus.Listening(phone = consent != null)
        
        try {
            // Step 1: Record audio. An empty recording of the phone is said
            // to be one, rather than sent off to come back as no match: then
            // nothing was playing, or the app playing doesn't allow its sound
            // to be recorded, and the microphone is the way left.
            val audioData = if (consent != null) {
                val heard = recordPhone(context, consent)
                if (!isActive) return@withContext _recognitionStatus.value
                if (heard == null || PlaybackCapture.isSilent(heard)) {
                    _recognitionStatus.value = RecognitionStatus.NothingHeard
                    return@withContext _recognitionStatus.value
                }
                heard
            } else {
                recordAudio()
            }
            if (!isActive) return@withContext _recognitionStatus.value
            
            _recognitionStatus.value = RecognitionStatus.Processing
            
            // Step 2: Convert to mono if needed and resample to 16kHz
            val decodedAudio = DecodedAudio(
                data = audioData,
                channelCount = 1,
                sampleRate = RECORDING_SAMPLE_RATE,
                pcmEncoding = AUDIO_FORMAT
            )
            
            val resampledAudio = AudioResampler.resample(
                decodedAudio, 
                VibraSignature.REQUIRED_SAMPLE_RATE
            ).getOrElse { error ->
                if (isActive) {
                    _recognitionStatus.value = RecognitionStatus.Error("Failed to resample audio: ${error.message}")
                }
                return@withContext _recognitionStatus.value
            }
            if (!isActive) return@withContext _recognitionStatus.value
            
            // Verify format
            require(
                resampledAudio.channelCount == 1 &&
                resampledAudio.sampleRate == VibraSignature.REQUIRED_SAMPLE_RATE &&
                resampledAudio.pcmEncoding == AudioFormat.ENCODING_PCM_16BIT &&
                ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN &&
                resampledAudio.data.isNotEmpty() && 
                resampledAudio.data.size % 2 == 0
            ) { "Invalid audio format for fingerprint generation" }
            
            // Step 3: Generate fingerprint using native library
            val signature = try {
                VibraSignature.fromI16(resampledAudio.data)
            } catch (e: Exception) {
                if (isActive) {
                    _recognitionStatus.value = RecognitionStatus.Error("Failed to generate fingerprint: ${e.message}")
                }
                return@withContext _recognitionStatus.value
            }
            if (!isActive) return@withContext _recognitionStatus.value
            
            // Step 4: Send to Shazam API
            val sampleDurationMs = (resampledAudio.data.size / 2) * 1000L / VibraSignature.REQUIRED_SAMPLE_RATE
            
            val result = Shazam.recognize(signature, sampleDurationMs)
            if (!isActive) return@withContext _recognitionStatus.value
            
            result.fold(
                onSuccess = { recognitionResult ->
                    if (isActive) {
                        _recognitionStatus.value = RecognitionStatus.Success(recognitionResult)
                    }
                },
                onFailure = { error ->
                    if (isActive) {
                        val message = error.message ?: "Unknown error"
                        _recognitionStatus.value = if (message.contains("No match", ignoreCase = true)) {
                            RecognitionStatus.NoMatch("No matches found. Try again with clearer audio.")
                        } else {
                            RecognitionStatus.Error(message)
                        }
                    }
                }
            )
            
            _recognitionStatus.value
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isActive) {
                _recognitionStatus.value = RecognitionStatus.Error(e.message ?: "Recognition failed")
            }
            _recognitionStatus.value
        }
    }
    
    @SuppressLint("MissingPermission")
    private suspend fun recordAudio(): ByteArray = withContext(Dispatchers.IO) {
        val bufferSize = AudioRecord.getMinBufferSize(
            RECORDING_SAMPLE_RATE, 
            CHANNEL_CONFIG, 
            AUDIO_FORMAT
        )
        
        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            RECORDING_SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        )
        
        val outputStream = ByteArrayOutputStream()
        val buffer = ByteArray(bufferSize)
        val startTime = System.currentTimeMillis()
        
        try {
            audioRecord.startRecording()
            
            while (System.currentTimeMillis() - startTime < RECORDING_DURATION_MS && isActive) {
                val bytesRead = audioRecord.read(buffer, 0, bufferSize)
                if (bytesRead > 0) {
                    outputStream.write(buffer, 0, bytesRead)
                }
            }
        } finally {
            try {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
                audioRecord.release()
            } catch (_: Exception) {}
        }
        
        outputStream.toByteArray()
    }
    
    /**
     * Ten seconds of what the phone is playing, or null where Android wouldn't
     * allow it. Cut short, with what came through so far, if the listener
     * stops the sharing from the status bar.
     *
     * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
     */
    @SuppressLint("MissingPermission")
    private suspend fun recordPhone(context: Context, consent: Consent): ByteArray? = captureLock.withLock {
        withContext(Dispatchers.IO) {
            val ended = AtomicBoolean(false)
            val callback = object : MediaProjection.Callback() {
                override fun onStop() = ended.set(true)
            }
            var projection: MediaProjection? = null
            var recorder: AudioRecord? = null
            try {
                val granted = PlaybackCaptureService.project(context, consent.resultCode, consent.data)
                    ?: return@withContext null
                projection = granted
                granted.registerCallback(callback, Handler(Looper.getMainLooper()))

                val bufferSize = AudioRecord.getMinBufferSize(
                    RECORDING_SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT
                )
                // Music, games, and players that don't say what they are:
                // calls, alarms and the like stay out of it.
                val capture = AudioPlaybackCaptureConfiguration.Builder(granted)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val audioRecord = AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(capture)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AUDIO_FORMAT)
                            .setSampleRate(RECORDING_SAMPLE_RATE)
                            .setChannelMask(CHANNEL_CONFIG)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize * 2)
                    .build()
                recorder = audioRecord
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) return@withContext null
                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    return@withContext null
                }

                val outputStream = ByteArrayOutputStream()
                val buffer = ByteArray(bufferSize)
                val startTime = SystemClock.elapsedRealtime()
                // Reads that don't wait: with nothing playing, a waiting read
                // could hold on past the ten seconds.
                while (isActive && !ended.get() &&
                    SystemClock.elapsedRealtime() - startTime < RECORDING_DURATION_MS
                ) {
                    val bytesRead = audioRecord.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                    when {
                        bytesRead > 0 -> outputStream.write(buffer, 0, bytesRead)
                        bytesRead == 0 -> delay(10)
                        // The recording went with the projection.
                        else -> break
                    }
                }
                outputStream.toByteArray()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                recorder?.let {
                    runCatching { it.stop() }
                    runCatching { it.release() }
                }
                projection?.let {
                    runCatching { it.unregisterCallback(callback) }
                    runCatching { it.stop() }
                }
                PlaybackCaptureService.stop(context)
            }
        }
    }

    /**
     * Back to the resting state. The recorder is not touched from here: it
     * belongs to the recording coroutine, which stops and releases it itself
     * once its cancelled read returns. Releasing it from this thread while
     * that read was still in progress is a crash inside the platform.
     */
    fun reset() {
        _recognitionStatus.value = RecognitionStatus.Ready
    }
}

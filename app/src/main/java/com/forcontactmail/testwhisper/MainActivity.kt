package com.forcontactmail.testwhisper

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.security.MessageDigest
import kotlin.math.sqrt

private const val SAMPLE_RATE = 16_000
private const val MODEL_NAME = "ggml-base.bin"
private const val MODEL_ASSET_PATH = "whisper/$MODEL_NAME"
private const val MODEL_SHA1 = "465707469ff3a37a2b9b8d8f89f2f99de7299dac"
private const val TARGET_PHRASE =
    "The reference letter lay between Maya’s elbow and a cup of cold tea"
private const val REQUEST_MICROPHONE = 1

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var listenButton: Button
    @Volatile private var busy = false
    @Volatile private var recordingAudio = false
    @Volatile private var stopRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (24 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 16f }
        result = TextView(this).apply {
            textSize = 22f
            text = "Recognized text will appear here."
        }
        listenButton = Button(this).apply {
            text = "Recognize phrase"
            setOnClickListener {
                if (recordingAudio) requestStopRecording() else requestAndRecognize()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(TextView(this@MainActivity).apply {
                text = "Whisper offline speech recognition"
                textSize = 24f
            })
            addView(TextView(this@MainActivity).apply {
                text = TARGET_PHRASE
                textSize = 18f
                setPadding(0, padding, 0, padding)
            })
            addView(listenButton)
            addView(status.apply { setPadding(0, padding, 0, padding) })
            addView(result)
        })
        status.text = "Whisper Base is bundled in the app (about 142 MiB)."
    }

    private fun requestAndRecognize() {
        if (busy) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
            return
        }
        busy = true
        stopRequested = false
        listenButton.text = "Preparing…"
        listenButton.isEnabled = false
        result.text = ""
        status.text = "Preparing the Whisper model…"
        Thread({ recognize() }, "whisper-recognition").start()
    }

    private fun requestStopRecording() {
        stopRequested = true
        listenButton.isEnabled = false
        status.text = "Finishing recording…"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        ) {
            requestAndRecognize()
        } else if (requestCode == REQUEST_MICROPHONE) {
            status.text = "Microphone permission is required."
        }
    }

    private fun recognize() {
        val engine = WhisperEngine()
        var recorder: AudioRecord? = null
        try {
            val modelPath = installModel()
            engine.loadModel(modelPath)
            runOnUiThread { status.text = "Listening — say the phrase." }
            val audio = recordAudio { activeRecorder ->
                recorder = activeRecorder
            }
            runOnUiThread {
                listenButton.text = "Recognize phrase"
                listenButton.isEnabled = false
                status.text = "Transcribing locally with Whisper…"
            }
            val text = engine.transcribe(audio)
            runOnUiThread {
                result.text = text.ifBlank { "No speech recognized." }
                status.text = "Recognition complete."
            }
        } catch (error: Exception) {
            runOnUiThread { status.text = error.message ?: "Whisper recognition failed." }
        } finally {
            recorder?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
                it.release()
            }
            engine.close()
            busy = false
            recordingAudio = false
            runOnUiThread {
                listenButton.text = "Recognize phrase"
                listenButton.isEnabled = true
            }
        }
    }

    private fun recordAudio(onRecorderReady: (AudioRecord) -> Unit): FloatArray {
        val minimumBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimumBuffer > 0) { "Could not initialize the microphone." }
        val activeRecorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minimumBuffer, 4_096),
        )
        onRecorderReady(activeRecorder)
        check(activeRecorder.state == AudioRecord.STATE_INITIALIZED) {
            "Could not initialize the microphone."
        }
        activeRecorder.startRecording()
        recordingAudio = true
        runOnUiThread {
            listenButton.text = "Stop"
            listenButton.isEnabled = true
            status.text = "Listening — say the phrase, then tap Stop or pause."
        }
        try {
            val buffer = ShortArray(2_048)
            val samples = ArrayList<Float>(SAMPLE_RATE * MAX_RECORDING_SECONDS)
            var speechDetected = false
            var silenceSamples = 0
            val stopAfterSilence = SAMPLE_RATE * SILENCE_SECONDS
            val maxSamples = SAMPLE_RATE * MAX_RECORDING_SECONDS
            while (samples.size < maxSamples && !stopRequested) {
                val count = activeRecorder.read(buffer, 0, buffer.size)
                check(count > 0) { "Could not read audio from the microphone." }
                var squareSum = 0.0
                for (index in 0 until count) {
                    val sample = buffer[index]
                    samples.add(sample / Short.MAX_VALUE.toFloat())
                    squareSum += sample.toDouble() * sample
                }
                val rms = sqrt(squareSum / count)
                if (rms >= SPEECH_RMS_THRESHOLD) {
                    speechDetected = true
                    silenceSamples = 0
                } else if (speechDetected) {
                    silenceSamples += count
                    if (silenceSamples >= stopAfterSilence) break
                }
            }
            check(speechDetected) { "No speech detected. Please try again." }
            activeRecorder.stop()
            while (samples.lastOrNull() == 0f) samples.removeAt(samples.lastIndex)
            return samples.toFloatArray()
        } finally {
            recordingAudio = false
            if (activeRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                activeRecorder.stop()
            }
        }
    }

    private fun installModel(): String {
        val target = File(filesDir, MODEL_NAME)
        if (target.isFile && sha1(target) == MODEL_SHA1) return target.absolutePath
        runOnUiThread { status.text = "Preparing the bundled Whisper Base model…" }
        val temporary = File(filesDir, "$MODEL_NAME.part")
        try {
            assets.open(MODEL_ASSET_PATH).use { input ->
                temporary.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            check(temporary.length() >= MINIMUM_MODEL_BYTES && sha1(temporary) == MODEL_SHA1) {
                "The bundled Whisper Base model failed its integrity check."
            }
            if (target.exists()) check(target.delete()) {
                "Could not replace the existing Whisper model."
            }
            check(temporary.renameTo(target)) { "Could not install the Whisper model." }
            return target.absolutePath
        } finally {
            temporary.delete()
        }
    }

    private fun sha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private companion object {
        const val MAX_RECORDING_SECONDS = 20
        const val SILENCE_SECONDS = 2
        const val SPEECH_RMS_THRESHOLD = 600.0
        const val MINIMUM_MODEL_BYTES = 140L * 1024 * 1024
    }
}

private class WhisperEngine : AutoCloseable {
    private var contextHandle = 0L

    fun loadModel(modelPath: String) {
        System.loadLibrary("test_whisper")
        contextHandle = nativeLoadModel(modelPath)
        check(contextHandle != 0L) { "Could not load the Whisper model." }
    }

    fun transcribe(audio: FloatArray): String =
        checkNotNull(nativeTranscribe(contextHandle, audio, "en", TARGET_PHRASE)).trim()

    override fun close() {
        if (contextHandle != 0L) {
            nativeFreeModel(contextHandle)
            contextHandle = 0L
        }
    }

    private external fun nativeLoadModel(modelPath: String): Long
    private external fun nativeFreeModel(contextHandle: Long)
    private external fun nativeTranscribe(
        contextHandle: Long,
        audio: FloatArray,
        language: String,
        initialPrompt: String,
    ): String?
}

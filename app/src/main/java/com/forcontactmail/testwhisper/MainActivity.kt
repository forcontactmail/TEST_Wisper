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
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.sqrt

private const val SAMPLE_RATE = 16_000
private const val MODEL_NAME = "ggml-tiny.bin"
private const val MODEL_URL =
    "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin?download=true"
private const val MODEL_SHA1 = "bd577a113a864445d4c299885e0cb97d4ba92b5f"
private const val TARGET_PHRASE =
    "The reference letter lay between Maya’s elbow and a cup of cold tea"
private const val REQUEST_MICROPHONE = 1

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var listenButton: Button
    @Volatile private var busy = false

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
            setOnClickListener { requestAndRecognize() }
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
        status.text = "The Whisper model downloads on first use (about 75 MB)."
    }

    private fun requestAndRecognize() {
        if (busy) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
            return
        }
        busy = true
        listenButton.isEnabled = false
        result.text = ""
        status.text = "Preparing the Whisper model…"
        Thread({ recognize() }, "whisper-recognition").start()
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
            runOnUiThread { status.text = "Transcribing locally with Whisper…" }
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
            runOnUiThread { listenButton.isEnabled = true }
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
        val buffer = ShortArray(2_048)
        val samples = ArrayList<Float>(SAMPLE_RATE * MAX_RECORDING_SECONDS)
        var speechDetected = false
        var silenceSamples = 0
        val stopAfterSilence = SAMPLE_RATE * SILENCE_SECONDS
        val maxSamples = SAMPLE_RATE * MAX_RECORDING_SECONDS
        while (samples.size < maxSamples) {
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
    }

    private fun installModel(): String {
        val target = File(filesDir, MODEL_NAME)
        if (target.isFile && sha1(target) == MODEL_SHA1) return target.absolutePath
        runOnUiThread { status.text = "Downloading the Whisper model…" }
        val temporary = File(filesDir, "$MODEL_NAME.part")
        try {
            val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 60_000
                connection.instanceFollowRedirects = true
                check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                    "Model download failed (HTTP ${connection.responseCode})."
                }
                connection.inputStream.use { input ->
                    temporary.outputStream().buffered().use { output -> input.copyTo(output) }
                }
            } finally {
                connection.disconnect()
            }
            check(temporary.length() >= MINIMUM_MODEL_BYTES && sha1(temporary) == MODEL_SHA1) {
                "The downloaded Whisper model failed its integrity check."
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
        const val MAX_RECORDING_SECONDS = 12
        const val SILENCE_SECONDS = 1
        const val SPEECH_RMS_THRESHOLD = 600.0
        const val MINIMUM_MODEL_BYTES = 70L * 1024 * 1024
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

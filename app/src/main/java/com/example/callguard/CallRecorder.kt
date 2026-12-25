package com.example.callguard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Experimental call audio recorder using public Android MediaRecorder APIs.
 * Note: Android restricts direct cellular downlink capture for third-party apps;
 * capture quality and two-way audio availability vary by device and OS version.
 *
 * Privacy: filenames never contain phone numbers.
 */
object CallRecorder {

    private var recorder: MediaRecorder? = null
    private var activeFile: File? = null
    private var activeCallId: String? = null
    private var startTimestamp = 0L

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _currentFile = MutableStateFlow<File?>(null)
    val currentFile: StateFlow<File?> = _currentFile.asStateFlow()

    private val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    @Synchronized
    fun startRecording(context: Context, callId: String? = null): Boolean {
        if (_isRecording.value) return true

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            CallStateLogger.log("RECORD", "Cannot start recording: RECORD_AUDIO permission missing")
            return false
        }

        var localRecorder: MediaRecorder? = null
        var file: File? = null
        try {
            val dir = context.getExternalFilesDir("CallRecordings") ?: context.filesDir
            if (!dir.exists() && !dir.mkdirs()) {
                CallStateLogger.log("RECORD", "Failed to create recordings directory")
                return false
            }

            // Privacy: never include phone numbers in recording filenames.
            val shortId = (callId ?: UUID.randomUUID().toString()).take(8).replace(Regex("[^0-9a-zA-Z]"), "")
            val fileName = "Call_${dateFormat.format(Date())}_$shortId.m4a"
            file = File(dir, fileName)

            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            localRecorder = mr

            // Prefer VOICE_COMMUNICATION for calls, fallback to MIC.
            try {
                mr.setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            } catch (_: Exception) {
                mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            }

            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(128000)
            mr.setAudioSamplingRate(44100)
            mr.setOutputFile(file.absolutePath)

            mr.prepare()
            mr.start()

            recorder = mr
            activeFile = file
            activeCallId = callId
            startTimestamp = System.currentTimeMillis()

            _isRecording.value = true
            _currentFile.value = file

            CallStateLogger.log("RECORD", "Recording started: $fileName")
            return true
        } catch (e: Exception) {
            CallStateLogger.log("RECORD", "Recording failed to start: ${e.javaClass.simpleName}")
            try {
                localRecorder?.reset()
                localRecorder?.release()
            } catch (_: Exception) {}
            try {
                if (file != null && file.exists() && file.length() == 0L) {
                    file.delete()
                }
            } catch (_: Exception) {}
            recorder = null
            activeFile = null
            activeCallId = null
            _isRecording.value = false
            _currentFile.value = null
            return false
        }
    }

    /** Stops recording only if [callId] owns the active recording session. */
    @Synchronized
    fun stopRecordingForCall(callId: String): File? {
        if (activeCallId != null && activeCallId != callId) {
            return null
        }
        return stopRecording()
    }

    @Synchronized
    fun stopRecording(): File? {
        if (!_isRecording.value && recorder == null) return null

        val saved = activeFile
        try {
            recorder?.stop()
        } catch (e: Exception) {
            CallStateLogger.debug("RECORD", "Exception stopping MediaRecorder: ${e.javaClass.simpleName}")
        } finally {
            try {
                recorder?.reset()
                recorder?.release()
            } catch (_: Exception) {}
            recorder = null
            activeCallId = null
            activeFile = null
            _isRecording.value = false
            _currentFile.value = null
        }

        if (saved != null && saved.exists()) {
            CallStateLogger.log("RECORD", "Recording saved (${saved.length()} bytes): ${saved.name}")
        }
        return saved
    }

    fun getRecordingDurationSeconds(): Long {
        if (!_isRecording.value) return 0L
        return ((System.currentTimeMillis() - startTimestamp) / 1000L).coerceAtLeast(0L)
    }
}

package com.mohammed.callrecorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.CallLog
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File

class RecorderService : Service() {

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var incoming = false
    private var number = ""
    private var startTime = 0L
    private var wasSpeaker = false
    private var speakerChanged = false
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())

    private var sources: List<Int> = emptyList()
    private var srcIdx = 0
    private var ampSum = 0
    private var ticks = 0

    private val watchdog = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            try { ampSum += r.maxAmplitude } catch (_: Exception) {}
            ticks++
            if (ticks >= 8) {
                if (ampSum == 0 && srcIdx + 1 < sources.size) {
                    // المصدر صامت (محجوب من النظام) -> جرّب المصدر التالي
                    releaseRecorder()
                    startFrom(srcIdx + 1)
                    ticks = 0
                    ampSum = 0
                } else return
            }
            if (recorder != null) handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        incoming = intent?.getBooleanExtra("incoming", false) ?: false
        number = intent?.getStringExtra("number") ?: ""
        goForeground()
        if (recorder == null) startRecording()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("rec", "تسجيل المكالمات", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = NotificationCompat.Builder(this, "rec")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("جارٍ تسجيل المكالمة")
            .setContentText("اضغط لفتح مسجل المكالمات")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    private fun startRecording() {
        startTime = System.currentTimeMillis()
        val dir = RecStore.dir(this)
        val dirTag = if (incoming) "in" else "out"
        val num = cleanNumber(number).ifEmpty { "unknown" }
        file = File(dir, "call_${startTime}_${dirTag}_$num.m4a")

        sources = when (Prefs.source(this)) {
            1 -> listOf(MediaRecorder.AudioSource.VOICE_CALL, MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            2 -> listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            3 -> listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            4 -> listOf(MediaRecorder.AudioSource.MIC)
            else -> listOf(MediaRecorder.AudioSource.VOICE_CALL,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        }

        setupSpeaker()

        if (startFrom(0)) {
            ticks = 0
            ampSum = 0
            handler.postDelayed(watchdog, 500)
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "callrecorder:rec")
                wakeLock?.acquire(3 * 60 * 60 * 1000L)
            } catch (_: Exception) {}
        }
    }

    private fun startFrom(idx: Int): Boolean {
        var i = idx
        while (i < sources.size) {
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            try {
                r.setAudioSource(sources[i])
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(128000)
                r.setAudioSamplingRate(44100)
                r.setAudioChannels(1)
                r.setOutputFile(file!!.absolutePath)
                r.prepare()
                r.start()
                recorder = r
                srcIdx = i
                return true
            } catch (e: Exception) {
                try { r.release() } catch (_: Exception) {}
                i++
            }
        }
        return false
    }

    private fun releaseRecorder() {
        recorder?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        recorder = null
    }

    private fun setupSpeaker() {
        if (!Prefs.speaker(this)) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            wasSpeaker = am.isSpeakerphoneOn
            speakerChanged = true
            handler.postDelayed({
                try {
                    am.isSpeakerphoneOn = true
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
                    am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, (max * 0.85).toInt(), 0)
                } catch (_: Exception) {}
            }, 1200)
        } catch (_: Exception) {}
    }

    private fun stopRecording() {
        handler.removeCallbacksAndMessages(null)
        releaseRecorder()
        if (speakerChanged) {
            try {
                (getSystemService(Context.AUDIO_SERVICE) as AudioManager).isSpeakerphoneOn = wasSpeaker
            } catch (_: Exception) {}
            speakerChanged = false
        }
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        wakeLock = null

        val f = file
        file = null
        if (f != null && f.exists()) {
            if (f.length() < 3000) f.delete()
            else Thread { finalizeFile(f) }.start()
        }
    }

    // يصحّح الرقم واتجاه المكالمة من سجل المكالمات ثم يعيد تسمية الملف
    private fun finalizeFile(f: File) {
        var num = number
        var inc = incoming
        try {
            Thread.sleep(2000)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG)
                == PackageManager.PERMISSION_GRANTED
            ) {
                contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                    null, null, CallLog.Calls.DATE + " DESC"
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getString(0) ?: ""
                        val t = c.getInt(1)
                        val d = c.getLong(2)
                        if (d >= startTime - 60_000) {
                            if (n.isNotEmpty()) num = n
                            if (t == CallLog.Calls.OUTGOING_TYPE) inc = false
                            else if (t == CallLog.Calls.INCOMING_TYPE) inc = true
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        val dirTag = if (inc) "in" else "out"
        val clean = cleanNumber(num).ifEmpty { "unknown" }
        val target = File(f.parentFile, "call_${startTime}_${dirTag}_$clean.m4a")
        if (target.path != f.path && !target.exists()) f.renameTo(target)
    }
}

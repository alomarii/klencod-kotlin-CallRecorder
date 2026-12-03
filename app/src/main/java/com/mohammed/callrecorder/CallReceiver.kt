package com.mohammed.callrecorder

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

class CallReceiver : BroadcastReceiver() {

    companion object {
        private var last = 0 // 0 idle, 1 ringing, 2 offhook
        private var incoming = false
        private var number = ""
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val s = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val num = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        if (!num.isNullOrEmpty()) number = num

        val state = when (s) {
            TelephonyManager.EXTRA_STATE_RINGING -> 1
            TelephonyManager.EXTRA_STATE_OFFHOOK -> 2
            else -> 0
        }

        when (state) {
            1 -> incoming = true
            2 -> if (last != 2) {
                if (last != 1) incoming = false
                startRecording(ctx)
            }
            0 -> {
                if (last == 2) ctx.stopService(Intent(ctx, RecorderService::class.java))
                incoming = false
                number = ""
            }
        }
        last = state
    }

    private fun startRecording(ctx: Context) {
        if (!Prefs.autoRecord(ctx)) return
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val i = Intent(ctx, RecorderService::class.java)
            .putExtra("incoming", incoming)
            .putExtra("number", number)
        try {
            ContextCompat.startForegroundService(ctx, i)
        } catch (_: Exception) {
        }
    }
}

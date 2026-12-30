package com.example.equalizer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        val title = TextView(this).apply {
            text = "AboGad EQ"
            textSize = 24f
        }

        val presetsText = TextView(this).apply {
            text = loadPresetNames()
            setPadding(0, 24, 0, 36)
        }

        val startBtn = Button(this).apply {
            text = "Start Equalizer Service"
            setOnClickListener {
                val intent = Intent(this@MainActivity, EqualizerService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
        }

        val stopBtn = Button(this).apply {
            text = "Stop Service"
            setOnClickListener {
                stopService(Intent(this@MainActivity, EqualizerService::class.java))
            }
        }

        root.addView(title)
        root.addView(presetsText)
        root.addView(startBtn)
        root.addView(stopBtn)
        setContentView(root)
    }

    private fun loadPresetNames(): String {
        return try {
            val raw = assets.open("eq_presets.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("presets")
            val names = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                names.add(arr.getJSONObject(i).optString("name"))
            }
            "Presets: " + names.joinToString(", ")
        } catch (e: Exception) {
            "Presets: default"
        }
    }

    class EqualizerService : Service() {
        private var equalizer: Equalizer? = null
        private var dynamics: DynamicsProcessing? = null

        override fun onCreate() {
            super.onCreate()
            startForeground(1, buildNotification())
            setupAudioEffects()
        }

        private fun setupAudioEffects() {
            try {
                equalizer = Equalizer(0, 0).apply { enabled = true }
            } catch (_: Exception) {
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        1,
                        true, 3,
                        true, 3,
                        true, 3,
                        false
                    ).build()
                    dynamics = DynamicsProcessing(0, 0, config).apply { enabled = true }
                } catch (_: Exception) {
                }
            }
        }

        private fun buildNotification(): Notification {
            val channelId = "abogad_eq_channel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    "AboGad Equalizer",
                    NotificationManager.IMPORTANCE_LOW
                )
                val manager = getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(channel)
            }

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }

            return builder
                .setContentTitle("AboGad EQ Active")
                .setContentText("Audio equalizer running in background")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }

        override fun onDestroy() {
            equalizer?.release()
            dynamics?.release()
            super.onDestroy()
        }

        override fun onBind(intent: Intent?): IBinder? = null
    }
}

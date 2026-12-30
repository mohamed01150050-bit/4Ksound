package com.example.equalizer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private val frequencies = listOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")
    private val bandsDb = FloatArray(5) { 0f }

    private var gamingPreset = floatArrayOf(-2f, 1f, 4f, 6f, 4f)
    private var musicPreset = floatArrayOf(4f, 2f, 0f, 3f, 5f)
    private var flatPreset = floatArrayOf(0f, 0f, 0f, 0f, 0f)

    private lateinit var statusText: TextView
    private val seekBars = mutableListOf<SeekBar>()
    private val labels = mutableListOf<TextView>()

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STATE_CHANGED) {
                val running = intent.getBooleanExtra(EXTRA_RUNNING, false)
                val preset = intent.getStringExtra(EXTRA_PRESET_NAME) ?: "Custom"
                statusText.text = if (running) "Active in Background: $preset" else "Stopped"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        loadAssetsPresets()
        loadPreset("custom", flatPreset)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }

        statusText = TextView(this).apply { text = "Starting Service..." }
        root.addView(statusText)

        frequencies.forEachIndexed { index, freq ->
            val rowLabel = TextView(this).apply { text = "$freq: ${bandsDb[index]} dB" }
            val seekBar = SeekBar(this).apply {
                max = 24
                progress = (bandsDb[index] + 12f).toInt().coerceIn(0, 24)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        val gain = (value - 12).toFloat()
                        bandsDb[index] = gain
                        rowLabel.text = "$freq: $gain dB"
                        if (fromUser) {
                            sendBandsToService("Custom", bandsDb)
                            savePreset("custom", bandsDb)
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            labels.add(rowLabel)
            seekBars.add(seekBar)
            root.addView(rowLabel)
            root.addView(seekBar)
        }

        fun applyPreset(name: String, values: FloatArray) {
            values.copyInto(bandsDb)
            bandsDb.forEachIndexed { i, gain ->
                labels[i].text = "${frequencies[i]}: $gain dB"
                seekBars[i].progress = (gain + 12f).toInt().coerceIn(0, 24)
            }
            savePreset("custom", bandsDb)
            sendBandsToService(name, bandsDb)
        }

        root.addView(Button(this).apply {
            text = "Gaming (Footsteps & Clarity)"
            setOnClickListener { applyPreset("Gaming", gamingPreset) }
        })
        root.addView(Button(this).apply {
            text = "Music (Bass & Vocals)"
            setOnClickListener { applyPreset("Music", musicPreset) }
        })
        root.addView(Button(this).apply {
            text = "Flat / Reset"
            setOnClickListener { applyPreset("Flat", flatPreset) }
        })
        root.addView(Button(this).apply {
            text = "Stop Background EQ"
            setOnClickListener {
                stopService(Intent(this@MainActivity, EqualizerService::class.java))
                statusText.text = "Stopped"
            }
        })

        setContentView(root)
        sendBandsToService("Custom", bandsDb)
    }

    private fun loadAssetsPresets() {
        try {
            val jsonText = assets.open("eq_presets.json").bufferedReader().use { it.readText() }
            val obj = JSONObject(jsonText)
            gamingPreset = parseArray(obj.optJSONArray("gaming"), gamingPreset)
            musicPreset = parseArray(obj.optJSONArray("music"), musicPreset)
            flatPreset = parseArray(obj.optJSONArray("flat"), flatPreset)
        } catch (_: Exception) {
        }
    }

    private fun parseArray(arr: JSONArray?, fallback: FloatArray): FloatArray {
        if (arr == null || arr.length() != fallback.size) return fallback
        return FloatArray(fallback.size) { i -> arr.optDouble(i, fallback[i].toDouble()).toFloat() }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stateReceiver, filter)
        }
    }

    override fun onStop() {
        unregisterReceiver(stateReceiver)
        super.onStop()
    }

    private fun sendBandsToService(presetName: String, values: FloatArray) {
        val intent = Intent(this, EqualizerService::class.java).apply {
            action = ACTION_UPDATE_EQ
            putExtra(EXTRA_PRESET_NAME, presetName)
            putExtra(EXTRA_BANDS, values)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun savePreset(name: String, values: FloatArray) {
        getSharedPreferences("eq_presets", Context.MODE_PRIVATE)
            .edit()
            .putString(name, values.joinToString(","))
            .apply()
    }

    private fun loadPreset(name: String, fallback: FloatArray) {
        val raw = getSharedPreferences("eq_presets", Context.MODE_PRIVATE).getString(name, null)
        val parsed = raw?.split(",")?.mapNotNull { it.toFloatOrNull() }
        if (parsed != null && parsed.size == bandsDb.size) {
            parsed.toFloatArray().copyInto(bandsDb)
        } else {
            fallback.copyInto(bandsDb)
        }
    }

    class EqualizerService : Service() {

        private var dynamics: DynamicsProcessing? = null
        private var legacyEq: Equalizer? = null
        private val cutoffs = floatArrayOf(120f, 450f, 1800f, 7000f, 20000f)
        private var currentBands = FloatArray(5) { 0f }
        private var currentPreset = "Custom"

        override fun onCreate() {
            super.onCreate()
            createChannel()
            startAsForeground(currentPreset)
            initAudioEffect(audioSessionId = 0)
        }

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            if (intent?.action == ACTION_STOP_EQ) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            val bands = intent?.getFloatArrayExtra(EXTRA_BANDS)
            currentPreset = intent?.getStringExtra(EXTRA_PRESET_NAME) ?: currentPreset
            if (bands != null && bands.size == currentBands.size) {
                currentBands = bands.copyOf()
                applyAllBands(currentBands)
            }

            startAsForeground(currentPreset)
            broadcastState(running = true, presetName = currentPreset)
            return START_STICKY
        }

        private fun startAsForeground(presetName: String) {
            val notification = buildNotification(presetName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }

        private fun buildNotification(presetName: String): Notification {
            val openIntent = Intent(this, MainActivity::class.java)
            val openPending = PendingIntent.getActivity(
                this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val stopIntent = Intent(this, EqualizerService::class.java).apply { action = ACTION_STOP_EQ }
            val stopPending = PendingIntent.getService(
                this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            return NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("AboGad EQ Active")
                .setContentText("Preset: $presetName")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(openPending)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
                .setOngoing(true)
                .build()
        }

        private fun createChannel() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = getSystemService(NotificationManager::class.java)
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Equalizer Background Service",
                    NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }
        }

        private fun initAudioEffect(audioSessionId: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val preEqConfig = DynamicsProcessing.Eq.Builder(true, true, currentBands.size).apply {
                    for (i in currentBands.indices) {
                        setBand(i, DynamicsProcessing.EqBand(true, cutoffs[i], 0f))
                    }
                }.build()

                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    1,
                    true, currentBands.size,
                    false, 0,
                    false, 0,
                    false
                ).setPreEqByChannelIndex(0, preEqConfig).build()

                dynamics = DynamicsProcessing(0, audioSessionId, config).apply { enabled = true }
            } else {
                legacyEq = Equalizer(0, audioSessionId).apply { enabled = true }
            }
        }

        private fun applyAllBands(values: FloatArray) {
            values.forEachIndexed { index, gainDb ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val band = dynamics?.getPreEqBandByChannelIndex(0, index)
                    band?.gain = gainDb
                    if (band != null) {
                        dynamics?.setPreEqBandAllChannelsTo(index, band)
                    }
                } else {
                    legacyEq?.let { eq ->
                        val range = eq.bandLevelRange
                        val level = (gainDb * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                        eq.setBandLevel(index.toShort(), level.toShort())
                    }
                }
            }
        }

        private fun broadcastState(running: Boolean, presetName: String) {
            sendBroadcast(Intent(ACTION_STATE_CHANGED).apply {
                setPackage(packageName)
                putExtra(EXTRA_RUNNING, running)
                putExtra(EXTRA_PRESET_NAME, presetName)
            })
        }

        override fun onDestroy() {
            broadcastState(running = false, presetName = currentPreset)
            dynamics?.release()
            legacyEq?.release()
            super.onDestroy()
        }

        override fun onBind(intent: Intent?): IBinder? = null
    }

    companion object {
        private const val CHANNEL_ID = "eq_service_channel"
        private const val NOTIF_ID = 1001
        private const val ACTION_UPDATE_EQ = "com.example.equalizer.UPDATE_EQ"
        private const val ACTION_STOP_EQ = "com.example.equalizer.STOP_EQ"
        private const val ACTION_STATE_CHANGED = "com.example.equalizer.STATE_CHANGED"
        private const val EXTRA_BANDS = "extra_bands"
        private const val EXTRA_PRESET_NAME = "extra_preset_name"
        private const val EXTRA_RUNNING = "extra_running"
    }
}

package com.example.equalizer

import android.Manifest
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

data class EqPreset10(
    val name: String,
    val bandsDb: List<Float>,
    val isCustom: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private val bandLabels = listOf(
        "31", "62", "125", "250", "500",
        "1k", "2k", "4k", "8k", "16k"
    )

    // Strict 4-color palette: Black, White, Yellow, Green
    private val colorBlack = Color.parseColor("#000000")
    private val colorSurface = Color.parseColor("#111111")
    private val colorWhite = Color.parseColor("#FFFFFF")
    private val colorYellow = Color.parseColor("#FACC15")
    private val colorGreen = Color.parseColor("#22C55E")

    private lateinit var statusText: TextView
    private lateinit var presetSpinner: Spinner
    private lateinit var dropdownArrow: TextView
    private lateinit var deleteCustomBtn: Button
    private lateinit var presetsGridContainer: LinearLayout
    private val seekBars = mutableListOf<SeekBar>()
    private val valueTexts = mutableListOf<TextView>()
    private val presetButtons = mutableListOf<Pair<String, Button>>()

    private var activePresetName: String? = null
    private var isUpdatingUi = false
    private var presets: MutableList<EqPreset10> = mutableListOf()

    private var bassStrength: Int = 500
    private var virtualizerStrength: Int = 350
    private var loudnessGainMb: Int = 600

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        presets = loadAllPresets().toMutableList()
        val prefs = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
        val savedBands = loadSavedBands() ?: presets.firstOrNull()?.bandsDb ?: List(10) { 0f }
        activePresetName = prefs.getString("active_preset", presets.firstOrNull()?.name)
        bassStrength = prefs.getInt("fx_bass", 500)
        virtualizerStrength = prefs.getInt("fx_virt", 350)
        loudnessGainMb = prefs.getInt("fx_loud", 600)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(34), dp(8), dp(12))
            setBackgroundColor(colorBlack)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Top section (~half screen): Header + Controls + FX + Spinner + Preset Grid
        val topSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val title = TextView(this).apply {
            text = "AboGad EQ"
            textSize = 20f
            setTextColor(colorWhite)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        statusText = TextView(this).apply {
            text = "Ready"
            textSize = 12f
            setTextColor(colorGreen)
            setPadding(dp(12), 0, dp(4), 0)
        }

        headerRow.addView(title)
        headerRow.addView(statusText)

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply { bottomMargin = dp(8) }
        }

        fun miniBtn(label: String, fill: Int, stroke: Int, textCol: Int, marginEndDp: Int = 6, onClick: () -> Unit) =
            Button(this).apply {
                text = label
                textSize = 12f
                isAllCaps = false
                setPadding(dp(4), 0, dp(4), 0)
                background = pillDrawable(fill, stroke)
                setTextColor(textCol)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(marginEndDp)
                }
                setOnClickListener { onClick() }
            }

        controlsRow.addView(miniBtn("Start", colorGreen, colorGreen, colorBlack) {
            sendEqStateToService(startServiceFirst = true)
        })
        controlsRow.addView(miniBtn("Save", colorSurface, colorYellow, colorYellow) {
            showSavePresetDialog()
        })
        controlsRow.addView(miniBtn("Reset", colorSurface, colorWhite, colorWhite) {
            val flat = List(10) { 0f }
            activePresetName = "Flat"
            prefs.edit().putString("active_preset", "Flat").apply()
            applyBandsToUi(flat)
            saveBands(flat)
            refreshPresetControls()
            sendEqStateToService(startServiceFirst = true)
        })
        controlsRow.addView(miniBtn("Stop", colorSurface, colorYellow, colorYellow, 0) {
            val stopIntent = Intent(this@MainActivity, EqualizerService::class.java).apply {
                action = EqualizerService.ACTION_STOP_EQ
            }
            try {
                startService(stopIntent)
            } catch (_: Exception) {
            }
            stopService(Intent(this@MainActivity, EqualizerService::class.java))
            statusText.text = "Stopped"
            statusText.setTextColor(colorYellow)
        })

        // Extra Audio Effects toggles (Bass / 3D / Boost)
        val fxRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(34)
            ).apply { bottomMargin = dp(8) }
        }

        lateinit var bassBtn: Button
        lateinit var virtBtn: Button
        lateinit var loudBtn: Button

        fun styleFxBtn(btn: Button, active: Boolean) {
            if (active) {
                btn.background = pillDrawable(colorYellow, colorYellow)
                btn.setTextColor(colorBlack)
            } else {
                btn.background = pillDrawable(colorSurface, colorWhite)
                btn.setTextColor(colorWhite)
            }
        }

        fun persistAndApplyFx() {
            prefs.edit()
                .putInt("fx_bass", bassStrength)
                .putInt("fx_virt", virtualizerStrength)
                .putInt("fx_loud", loudnessGainMb)
                .apply()
            sendEqStateToService(startServiceFirst = false)
        }

        bassBtn = Button(this).apply {
            isAllCaps = false
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(6)
            }
            fun sync() {
                text = if (bassStrength > 0) "Bass: ${bassStrength / 10}%" else "Bass: Off"
                styleFxBtn(this, bassStrength > 0)
            }
            sync()
            setOnClickListener {
                bassStrength = when (bassStrength) {
                    0 -> 500
                    500 -> 1000
                    else -> 0
                }
                sync()
                persistAndApplyFx()
            }
        }

        virtBtn = Button(this).apply {
            isAllCaps = false
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(6)
            }
            fun sync() {
                text = if (virtualizerStrength > 0) "3D: ${virtualizerStrength / 10}%" else "3D: Off"
                styleFxBtn(this, virtualizerStrength > 0)
            }
            sync()
            setOnClickListener {
                virtualizerStrength = when (virtualizerStrength) {
                    0 -> 350
                    350 -> 800
                    else -> 0
                }
                sync()
                persistAndApplyFx()
            }
        }

        loudBtn = Button(this).apply {
            isAllCaps = false
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            fun sync() {
                text = if (loudnessGainMb > 0) "Boost: +${loudnessGainMb / 100}dB" else "Boost: Off"
                styleFxBtn(this, loudnessGainMb > 0)
            }
            sync()
            setOnClickListener {
                loudnessGainMb = when (loudnessGainMb) {
                    0 -> 600
                    600 -> 1200
                    else -> 0
                }
                sync()
                persistAndApplyFx()
            }
        }

        fxRow.addView(bassBtn)
        fxRow.addView(virtBtn)
        fxRow.addView(loudBtn)

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
            background = cardDrawable(colorSurface, colorYellow)
            setPadding(dp(10), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply { bottomMargin = dp(8) }
        }

        presetSpinner = Spinner(this).apply {
            background = null
            setPopupBackgroundDrawable(ColorDrawable(colorSurface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        dropdownArrow = TextView(this).apply {
            text = "▾"
            textSize = 16f
            setTextColor(colorYellow)
            setPadding(dp(4), 0, dp(8), 0)
        }

        deleteCustomBtn = Button(this).apply {
            text = "حذف"
            textSize = 11f
            isAllCaps = false
            background = pillDrawable(colorBlack, colorYellow)
            setTextColor(colorYellow)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(30))
            setOnClickListener {
                val selected = presets.find { it.name == activePresetName }
                if (selected != null && selected.isCustom && selected.name != "Custom") {
                    confirmDeleteCustomPreset(selected.name)
                }
            }
        }

        presetRow.addView(presetSpinner)
        presetRow.addView(dropdownArrow)
        presetRow.addView(deleteCustomBtn)

        val presetsScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        presetsGridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        presetsScroll.addView(presetsGridContainer)

        topSection.addView(headerRow)
        topSection.addView(controlsRow)
        topSection.addView(fxRow)
        topSection.addView(presetRow)
        topSection.addView(presetsScroll)

        // Bottom section (~half screen): 10 Wide Vertical Equalizer Sliders
        val eqContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = cardDrawable(colorSurface, colorWhite)
            setPadding(dp(1), dp(8), dp(1), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1.05f
            )
        }

        for (i in bandLabels.indices) {
            val bandColor = if (i < 4) colorYellow else colorGreen

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                )
            }

            val initialDb = savedBands.getOrElse(i) { 0f }

            val upBtn = Button(this).apply {
                text = "▲"
                textSize = 10f
                setPadding(0, 0, 0, 0)
                background = pillDrawable(colorBlack, bandColor)
                setTextColor(bandColor)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                    bottomMargin = dp(4)
                }
                setOnClickListener { stepBand(i, +0.5f) }
            }

            val valTv = TextView(this).apply {
                text = formatDb(initialDb)
                textSize = 9.5f
                gravity = Gravity.CENTER
                setIncludeFontPadding(false)
                setTextColor(colorWhite)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(18)
                ).apply { bottomMargin = dp(4) }
            }

            val sliderHolder = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val sb = SeekBar(this).apply {
                max = 240
                progress = dbToProgress(initialDb)
                rotation = -90f
                progressDrawable = wideVerticalTrackDrawable(bandColor)
                thumb = wideThumbDrawable(colorWhite, bandColor)
                thumbTintList = ColorStateList.valueOf(colorWhite)
                splitTrack = false
                layoutParams = FrameLayout.LayoutParams(
                    dp(210),
                    dp(76),
                    Gravity.CENTER
                )
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser || isUpdatingUi) return
                        val db = progressToDb(progress)
                        valTv.text = formatDb(db)
                        val current = currentBandsFromUi()
                        saveBands(current)
                        savePersonalCustomBands(current)
                        sendEqStateToService(startServiceFirst = false)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }

            sliderHolder.addView(sb)

            val downBtn = Button(this).apply {
                text = "▼"
                textSize = 10f
                setPadding(0, 0, 0, 0)
                background = pillDrawable(colorBlack, bandColor)
                setTextColor(bandColor)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(4)
                }
                setOnClickListener { stepBand(i, -0.5f) }
            }

            val labelTv = TextView(this).apply {
                text = bandLabels[i]
                textSize = 10f
                gravity = Gravity.CENTER
                setIncludeFontPadding(false)
                setTextColor(colorWhite)
            }

            col.addView(upBtn)
            col.addView(valTv)
            col.addView(sliderHolder)
            col.addView(downBtn)
            col.addView(labelTv)

            valueTexts.add(valTv)
            seekBars.add(sb)
            eqContainer.addView(col)
        }

        root.addView(topSection)
        root.addView(eqContainer)

        setContentView(root)
        refreshPresetControls()
    }

    private fun wideVerticalTrackDrawable(activeColor: Int): LayerDrawable {
        val bgTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6).toFloat()
            setColor(colorBlack)
            setSize(-1, dp(12))
        }
        val fgTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6).toFloat()
            setColor(activeColor)
            setSize(-1, dp(12))
        }
        val clipFg = android.graphics.drawable.ClipDrawable(
            fgTrack,
            Gravity.START,
            android.graphics.drawable.ClipDrawable.HORIZONTAL
        )
        return LayerDrawable(arrayOf(bgTrack, clipFg)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    private fun wideThumbDrawable(fillColor: Int, strokeColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
        setStroke(dp(2), strokeColor)
        setSize(dp(26), dp(26))
    }

    private fun refreshPresetControls() {
        refreshSpinner()
        rebuildPresetGrid()
    }

    private fun refreshSpinner() {
        isUpdatingUi = true
        val names = presets.map { if (it.isCustom) "${it.name} ★" else it.name }
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(colorWhite)
                v.textSize = 14f
                return v
            }
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getDropDownView(position, convertView, parent) as TextView
                v.setBackgroundColor(colorSurface)
                v.setTextColor(colorWhite)
                v.setPadding(dp(12), dp(10), dp(12), dp(10))
                return v
            }
        }
        presetSpinner.adapter = adapter
        val idx = presets.indexOfFirst { it.name == activePresetName }.coerceAtLeast(0)
        presetSpinner.setSelection(idx, false)

        val hasExtraPresets = presets.any { it.isCustom && it.name != "Custom" }
        dropdownArrow.visibility = if (hasExtraPresets || presets.size > 1) View.VISIBLE else View.GONE

        val currentPreset = presets.getOrNull(idx)
        deleteCustomBtn.visibility =
            if (currentPreset != null && currentPreset.isCustom && currentPreset.name != "Custom") View.VISIBLE else View.GONE

        presetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val preset = presets.getOrNull(position) ?: return
                deleteCustomBtn.visibility =
                    if (preset.isCustom && preset.name != "Custom") View.VISIBLE else View.GONE
                if (isUpdatingUi) return
                selectPreset(preset)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        isUpdatingUi = false
    }

    private fun rebuildPresetGrid() {
        presetsGridContainer.removeAllViews()
        presetButtons.clear()

        var currentRow: LinearLayout? = null
        presets.forEachIndexed { index, preset ->
            if (index % 2 == 0) {
                currentRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }
                presetsGridContainer.addView(currentRow)
            }

            val btn = Button(this).apply {
                text = if (preset.isCustom) "${preset.name} ★" else preset.name
                isAllCaps = false
                textSize = 12f
                maxLines = 1
                setPadding(dp(8), dp(2), dp(8), dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    dp(34),
                    1f
                ).apply {
                    if (index % 2 == 0) marginEnd = dp(6)
                }
                setOnClickListener { selectPreset(preset) }
                if (preset.isCustom && preset.name != "Custom") {
                    setOnLongClickListener {
                        confirmDeleteCustomPreset(preset.name)
                        true
                    }
                }
            }
            presetButtons.add(preset.name to btn)
            currentRow?.addView(btn)
        }
        refreshPresetButtonStyles()
    }

    private fun refreshPresetButtonStyles() {
        presetButtons.forEach { (name, btn) ->
            if (name == activePresetName) {
                btn.background = pillDrawable(colorGreen, colorGreen)
                btn.setTextColor(colorBlack)
            } else {
                btn.background = pillDrawable(colorSurface, colorWhite)
                btn.setTextColor(colorWhite)
            }
        }
    }

    private fun selectPreset(preset: EqPreset10) {
        activePresetName = preset.name
        getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .edit().putString("active_preset", preset.name).apply()
        applyBandsToUi(preset.bandsDb)
        saveBands(preset.bandsDb)
        refreshSpinner()
        refreshPresetButtonStyles()
        sendEqStateToService(startServiceFirst = true)
    }

    private fun confirmDeleteCustomPreset(name: String) {
        AlertDialog.Builder(this)
            .setTitle("حذف البروفيل")
            .setMessage("تحذف \"$name\"؟")
            .setPositiveButton("حذف") { _, _ ->
                presets.removeAll { it.isCustom && it.name == name }
                saveCustomPresets(presets.filter { it.isCustom && it.name != "Custom" })
                if (activePresetName == name) {
                    activePresetName = presets.firstOrNull()?.name
                    getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
                        .edit().putString("active_preset", activePresetName).apply()
                }
                refreshPresetControls()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun stepBand(index: Int, deltaDb: Float) {
        val currentDb = progressToDb(seekBars[index].progress)
        val nextDb = (currentDb + deltaDb).coerceIn(-12f, 12f)
        isUpdatingUi = true
        seekBars[index].progress = dbToProgress(nextDb)
        valueTexts[index].text = formatDb(nextDb)
        isUpdatingUi = false

        val current = currentBandsFromUi()
        saveBands(current)
        savePersonalCustomBands(current)
        sendEqStateToService(startServiceFirst = false)
    }

    private fun savePersonalCustomBands(bands: FloatArray) {
        val list = bands.toList()
        getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .edit().putString("custom_bands_csv", list.joinToString(",") { formatDb(it) })
            .putString("active_preset", "Custom")
            .apply()

        val idx = presets.indexOfFirst { it.name == "Custom" }
        val customPreset = EqPreset10("Custom", list, isCustom = true)
        if (idx >= 0) {
            presets[idx] = customPreset
        } else {
            presets.add(0, customPreset)
        }
        if (activePresetName != "Custom") {
            activePresetName = "Custom"
            refreshPresetControls()
        } else {
            refreshPresetButtonStyles()
        }
    }

    private fun showSavePresetDialog() {
        val input = EditText(this).apply {
            hint = "مثال: سماعتي - رومات"
            setTextColor(colorWhite)
            setHintTextColor(colorYellow)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        AlertDialog.Builder(this)
            .setTitle("حفظ بروفيل جديد")
            .setMessage("اكتب الاسم اللي تحبه للإعدادات الحالية:")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "My EQ" }
                val bands = currentBandsFromUi().toList()
                val existingIndex = presets.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                val newPreset = EqPreset10(name, bands, isCustom = true)
                if (existingIndex >= 0) {
                    presets[existingIndex] = newPreset
                } else {
                    presets.add(0, newPreset)
                }
                saveCustomPresets(presets.filter { it.isCustom && it.name != "Custom" })
                activePresetName = name
                getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
                    .edit().putString("active_preset", name).apply()
                saveBands(bands)
                refreshPresetControls()
                sendEqStateToService(startServiceFirst = true)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun pillDrawable(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = 999f
        setStroke(dp(1), stroke)
    }

    private fun cardDrawable(fill: Int, accent: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), accent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    private fun currentBandsFromUi(): FloatArray =
        FloatArray(bandLabels.size) { i -> progressToDb(seekBars[i].progress) }

    private fun applyBandsToUi(bands: List<Float>) {
        isUpdatingUi = true
        for (i in bandLabels.indices) {
            val db = bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
            seekBars[i].progress = dbToProgress(db)
            valueTexts[i].text = formatDb(db)
        }
        isUpdatingUi = false
    }

    private fun sendEqStateToService(startServiceFirst: Boolean) {
        val bands = currentBandsFromUi()
        val intent = Intent(this, EqualizerService::class.java).apply {
            action = EqualizerService.ACTION_APPLY_EQ
            putExtra(EqualizerService.EXTRA_BANDS_DB, bands)
            putExtra(EqualizerService.EXTRA_BASS_STRENGTH, bassStrength)
            putExtra(EqualizerService.EXTRA_VIRTUALIZER_STRENGTH, virtualizerStrength)
            putExtra(EqualizerService.EXTRA_LOUDNESS_GAIN_MB, loudnessGainMb)
        }

        if (startServiceFirst) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            statusText.text = "Applied"
            statusText.setTextColor(colorGreen)
        } else {
            try {
                startService(intent)
                statusText.text = "Custom"
                statusText.setTextColor(colorYellow)
            } catch (_: Exception) {
                statusText.text = "Start first"
                statusText.setTextColor(colorYellow)
            }
        }
    }

    private fun saveBands(bands: List<Float>) {
        getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .edit().putString("bands_csv", bands.joinToString(",") { formatDb(it) }).apply()
    }

    private fun saveBands(bands: FloatArray) = saveBands(bands.toList())

    private fun loadSavedBands(): List<Float>? {
        val csv = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .getString("bands_csv", null) ?: return null
        val parts = csv.split(",")
        if (parts.size != bandLabels.size) return null
        return parts.mapNotNull { it.toFloatOrNull() }.takeIf { it.size == bandLabels.size }
    }

    private fun saveCustomPresets(customs: List<EqPreset10>) {
        val arr = JSONArray()
        customs.forEach { preset ->
            val obj = JSONObject().apply {
                put("name", preset.name)
                put("bandsDb", JSONArray(preset.bandsDb))
            }
            arr.put(obj)
        }
        getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .edit().putString("custom_presets_json", arr.toString()).apply()
    }

    private fun loadCustomPresets(): List<EqPreset10> {
        val prefs = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
        val list = mutableListOf<EqPreset10>()

        val customCsv = prefs.getString("custom_bands_csv", null)
        if (customCsv != null) {
            val parts = customCsv.split(",")
            val bands = parts.mapNotNull { it.toFloatOrNull() }
            if (bands.size == bandLabels.size) {
                list.add(EqPreset10("Custom", bands, isCustom = true))
            }
        }

        val raw = prefs.getString("custom_presets_json", null) ?: return list
        return try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "Custom ${i + 1}")
                val bandsArr = obj.optJSONArray("bandsDb") ?: continue
                val bands = List(bandLabels.size) { idx -> bandsArr.optDouble(idx, 0.0).toFloat() }
                if (!name.equals("Custom", ignoreCase = true)) {
                    list.add(EqPreset10(name, bands, isCustom = true))
                }
            }
            list
        } catch (_: Exception) {
            list
        }
    }

    private fun loadAllPresets(): List<EqPreset10> {
        val defaults = defaultPresets()
        val base = try {
            val raw = assets.open("eq_presets.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("presets")
            val list = mutableListOf<EqPreset10>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "Preset ${i + 1}")
                val bandsArr = obj.optJSONArray("bandsDb")
                val bands = if (bandsArr != null && bandsArr.length() == bandLabels.size) {
                    List(bandLabels.size) { idx -> bandsArr.optDouble(idx, 0.0).toFloat() }
                } else {
                    List(bandLabels.size) { 0f }
                }
                list.add(EqPreset10(name, bands, isCustom = false))
            }
            if (list.isEmpty()) {
                defaults
            } else {
                val existingNames = list.map { it.name.lowercase() }.toSet()
                list + defaults.filter { it.name.lowercase() !in existingNames }
            }
        } catch (_: Exception) {
            defaults
        }
        return loadCustomPresets() + base
    }

    private fun defaultPresets() = listOf(
        EqPreset10("Flat", List(10) { 0f }),
        EqPreset10("PUBG Footsteps", listOf(1f, 2f, 1.5f, 0f, 2.5f, 4.5f, 5.5f, 6f, 5f, 3.5f)),
        EqPreset10("Cinema Warm", listOf(5f, 4.5f, 3f, 1.5f, 0.5f, 0f, 0.5f, 1.5f, 2f, 1.5f)),
        EqPreset10("Bass Boost", listOf(7.5f, 6.5f, 5f, 3f, 1f, 0f, 0.5f, 1f, 1.5f, 1f)),
        EqPreset10("Vocal Clarity", listOf(-2f, -1.5f, 0f, 2f, 4.5f, 5.5f, 5f, 3.5f, 2f, 1f)),
        EqPreset10("Rock", listOf(4.5f, 3.5f, 1.5f, -0.5f, -1f, 1f, 3f, 4.5f, 5f, 4.5f)),
        EqPreset10("Night Mode", listOf(2f, 1.5f, 0.5f, 0f, 1.5f, 2f, 1f, -1f, -2.5f, -3.5f)),
        EqPreset10("Treble Crisp", listOf(-2.5f, -1.5f, -0.5f, 0f, 1f, 2.5f, 4f, 5.5f, 6.5f, 7f)),
        EqPreset10("PUBG Pro", listOf(-2f, -1f, 0f, 0.5f, 2.5f, 4.5f, 6f, 7f, 6f, 4f)),
        EqPreset10("Gunfire & Direction", listOf(-3f, -2f, -0.5f, 1f, 3f, 5f, 6.5f, 7.5f, 7f, 5.5f)),
        EqPreset10("eFootball Stadium", listOf(4f, 4.5f, 5f, 4f, 2.5f, 3.5f, 4f, 3f, 2f, 1.5f)),
        EqPreset10("Sub-Bass Punch", listOf(9.5f, 8.5f, 5.5f, 2f, 0f, -0.5f, 0.5f, 1.5f, 2f, 1.5f)),
        EqPreset10("Hip-Hop / Trap", listOf(8f, 7f, 4f, 1f, -0.5f, 1f, 2.5f, 4.5f, 5.5f, 4f)),
        EqPreset10("EDM / Club", listOf(7f, 6f, 3.5f, 0f, -1.5f, 0.5f, 3f, 5f, 6f, 5.5f)),
        EqPreset10("Acoustic / Unplugged", listOf(2f, 2.5f, 2f, 1.5f, 2.5f, 3f, 3.5f, 3f, 2.5f, 2f)),
        EqPreset10("Jazz / Lounge", listOf(3f, 2.5f, 1.5f, 2f, 2.5f, 2f, 2.5f, 3f, 3.5f, 3f)),
        EqPreset10("Classical / Orchestra", listOf(3.5f, 3f, 2f, 1f, 1.5f, 2f, 2.5f, 3.5f, 4.5f, 4f)),
        EqPreset10("Pop / Radio", listOf(2.5f, 3f, 2f, 1f, 2.5f, 4f, 4.5f, 4f, 3.5f, 3f)),
        EqPreset10("Match / Commentary", listOf(-2f, -1.5f, 0f, 2.5f, 5f, 6.5f, 6f, 4f, 1.5f, -1f)),
        EqPreset10("Dialogue Boost", listOf(-3f, -2f, -0.5f, 2f, 4.5f, 6f, 6.5f, 5f, 2.5f, 0.5f)),
        EqPreset10("Action Cinema", listOf(8f, 7f, 4.5f, 1.5f, 1f, 2.5f, 3.5f, 4.5f, 5f, 3.5f)),
        EqPreset10("Late Night Soft", listOf(1.5f, 1f, 0.5f, 0f, 1f, 1.5f, 0.5f, -2f, -4f, -5.5f)),
        EqPreset10("Lo-Fi Chill", listOf(4f, 3.5f, 2.5f, 1.5f, 1f, 0.5f, -0.5f, -1.5f, -2.5f, -3.5f))
    )

    private fun dbToProgress(db: Float): Int = ((db.coerceIn(-12f, 12f) + 12f) * 10f).toInt()
    private fun progressToDb(progress: Int): Float = (progress / 10f) - 12f
    private fun formatDb(db: Float): String = String.format("%.1f", db)

    class EqualizerService : Service() {
        private var equalizer: Equalizer? = null
        private var dynamics: DynamicsProcessing? = null
        private var bassBoost: BassBoost? = null
        private var virtualizer: Virtualizer? = null
        private var loudnessEnhancer: LoudnessEnhancer? = null

        private var currentBands = FloatArray(10) { 0f }
        private var currentBass = 500
        private var currentVirt = 350
        private var currentLoud = 600
        private var receiverRegistered = false

        private val mainHandler = Handler(Looper.getMainLooper())
        private val rebindRunnable = Runnable {
            releaseAudioEffects()
            setupAudioEffects()
            applyEqBands(currentBands)
            applyExtraEffects(currentBass, currentVirt, currentLoud)
        }

        private val bandFreqsHz = intArrayOf(
            31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000
        )

        private val routeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                if (
                    action == AudioManager.ACTION_AUDIO_BECOMING_NOISY ||
                    action == Intent.ACTION_HEADSET_PLUG ||
                    action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ||
                    action == "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED"
                ) {
                    scheduleRebind()
                }
            }
        }

        private fun scheduleRebind() {
            mainHandler.removeCallbacks(rebindRunnable)
            mainHandler.postDelayed(rebindRunnable, 700L)
        }

        override fun onCreate() {
            super.onCreate()
            startForeground(1, buildNotification())
            registerRouteReceiver()
            setupAudioEffects()
        }

        private fun registerRouteReceiver() {
            if (receiverRegistered) return
            try {
                val filter = IntentFilter().apply {
                    addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                    addAction(Intent.ACTION_HEADSET_PLUG)
                    addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                    addAction("android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(routeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(routeReceiver, filter)
                }
                receiverRegistered = true
            } catch (_: Exception) {
                receiverRegistered = false
            }
        }

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            if (intent?.action == ACTION_STOP_EQ) {
                mainHandler.removeCallbacks(rebindRunnable)
                releaseAudioEffects()
                @Suppress("DEPRECATION")
                stopForeground(true)
                stopSelf()
                return START_NOT_STICKY
            }

            val bands = intent?.getFloatArrayExtra(EXTRA_BANDS_DB)
            if (bands != null && bands.size == bandFreqsHz.size) {
                currentBands = bands
            }
            currentBass = intent?.getIntExtra(EXTRA_BASS_STRENGTH, currentBass) ?: currentBass
            currentVirt = intent?.getIntExtra(EXTRA_VIRTUALIZER_STRENGTH, currentVirt) ?: currentVirt
            currentLoud = intent?.getIntExtra(EXTRA_LOUDNESS_GAIN_MB, currentLoud) ?: currentLoud

            if (equalizer == null && bassBoost == null && virtualizer == null && loudnessEnhancer == null) {
                setupAudioEffects()
            }
            applyEqBands(currentBands)
            applyExtraEffects(currentBass, currentVirt, currentLoud)
            return START_STICKY
        }

        private fun setupAudioEffects() {
            try {
                equalizer = Equalizer(0, 0).apply { enabled = true }
            } catch (_: Exception) {
                equalizer = null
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
                    dynamics = null
                }
            }

            try {
                bassBoost = BassBoost(0, 0).apply { enabled = true }
            } catch (_: Exception) {
                bassBoost = null
            }

            try {
                virtualizer = Virtualizer(0, 0).apply { enabled = true }
            } catch (_: Exception) {
                virtualizer = null
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                try {
                    loudnessEnhancer = LoudnessEnhancer(0).apply { enabled = true }
                } catch (_: Exception) {
                    loudnessEnhancer = null
                }
            }
        }

        private fun applyExtraEffects(bass: Int, virt: Int, loud: Int) {
            try {
                bassBoost?.let {
                    it.enabled = bass > 0
                    if (bass > 0 && it.strengthSupported) {
                        it.setStrength(bass.coerceIn(0, 1000).toShort())
                    }
                }
            } catch (_: Exception) {
            }

            try {
                virtualizer?.let {
                    it.enabled = virt > 0
                    if (virt > 0 && it.strengthSupported) {
                        it.setStrength(virt.coerceIn(0, 1000).toShort())
                    }
                }
            } catch (_: Exception) {
            }

            try {
                loudnessEnhancer?.let {
                    it.enabled = loud > 0
                    if (loud > 0) {
                        it.setTargetGain(loud.coerceIn(0, 2000))
                    }
                }
            } catch (_: Exception) {
            }
        }

        private fun applyEqBands(bandsDb: FloatArray) {
            val eq = equalizer ?: return
            try {
                val hwBands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minLevel = range[0].toInt()
                val maxLevel = range[1].toInt()

                for (i in 0 until hwBands) {
                    val hwFreqHz = eq.getCenterFreq(i.toShort()) / 1000
                    var nearestIdx = 0
                    var bestDiff = Int.MAX_VALUE
                    for (j in bandFreqsHz.indices) {
                        val diff = kotlin.math.abs(hwFreqHz - bandFreqsHz[j])
                        if (diff < bestDiff) {
                            bestDiff = diff
                            nearestIdx = j
                        }
                    }
                    val targetDb = bandsDb[nearestIdx]
                    val levelMb = (targetDb * 100f).toInt().coerceIn(minLevel, maxLevel)
                    eq.setBandLevel(i.toShort(), levelMb.toShort())
                }
                eq.enabled = true
            } catch (_: Exception) {
            }
        }

        private fun releaseAudioEffects() {
            try { equalizer?.enabled = false } catch (_: Exception) {}
            try { dynamics?.enabled = false } catch (_: Exception) {}
            try { bassBoost?.enabled = false } catch (_: Exception) {}
            try { virtualizer?.enabled = false } catch (_: Exception) {}
            try { loudnessEnhancer?.enabled = false } catch (_: Exception) {}

            try { equalizer?.release() } catch (_: Exception) {}
            try { dynamics?.release() } catch (_: Exception) {}
            try { bassBoost?.release() } catch (_: Exception) {}
            try { virtualizer?.release() } catch (_: Exception) {}
            try { loudnessEnhancer?.release() } catch (_: Exception) {}

            equalizer = null
            dynamics = null
            bassBoost = null
            virtualizer = null
            loudnessEnhancer = null
        }

        private fun buildNotification(): Notification {
            val channelId = "abogad_eq_channel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    "AboGad Equalizer",
                    NotificationManager.IMPORTANCE_LOW
                )
                getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            }

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }

            return builder
                .setContentTitle("AboGad EQ Active")
                .setContentText("10-band audio equalizer running")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }

        override fun onDestroy() {
            mainHandler.removeCallbacks(rebindRunnable)
            if (receiverRegistered) {
                try {
                    unregisterReceiver(routeReceiver)
                } catch (_: Exception) {
                }
                receiverRegistered = false
            }
            releaseAudioEffects()
            super.onDestroy()
        }

        override fun onBind(intent: Intent?): IBinder? = null

        companion object {
            const val ACTION_APPLY_EQ = "com.example.equalizer.APPLY_EQ"
            const val ACTION_STOP_EQ = "com.example.equalizer.ACTION_STOP_EQ"
            const val EXTRA_BANDS_DB = "extra_bands_db"
            const val EXTRA_BASS_STRENGTH = "extra_bass_strength"
            const val EXTRA_VIRTUALIZER_STRENGTH = "extra_virtualizer_strength"
            const val EXTRA_LOUDNESS_GAIN_MB = "extra_loudness_gain_mb"
        }
    }
}

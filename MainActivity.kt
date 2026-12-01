package com.commander.aimascot

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var config: AppConfig
    private lateinit var modelManager: ModelStorageManager
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var txtOverlayStatus: TextView
    private lateinit var txtAccessibilityStatus: TextView
    private lateinit var btnToggleOverlay: Button

    private lateinit var spinnerModels: Spinner
    private lateinit var seekArmSpread: SeekBar
    private lateinit var seekZoom: SeekBar
    private lateinit var seekOffsetY: SeekBar
    private lateinit var seekMotionScale: SeekBar
    private lateinit var txtArmSpreadLabel: TextView
    private lateinit var txtZoomLabel: TextView
    private lateinit var txtOffsetYLabel: TextView
    private lateinit var txtMotionScaleLabel: TextView

    private lateinit var spinnerPersonas: Spinner
    private lateinit var txtPersonaSummary: TextView

    private lateinit var spinnerAiMode: Spinner
    private lateinit var editGeminiKey: EditText
    private lateinit var editGeminiModel: EditText
    private lateinit var editMuseUrl: EditText
    private lateinit var editMuseToken: EditText
    private lateinit var checkMuseImages: CheckBox

    private var modelsList: List<ModelEntry> = emptyList()
    private var personasList: MutableList<Persona> = mutableListOf()
    private var suppressSpinnerEvents = false

    private val aiModeKeys = listOf("auto", "gemini", "muse")
    private val aiModeLabels = listOf(
        "自動使い分け（画面=Gemini / 雑談=Muse）",
        "Gemini APIのみ",
        "Museのみ（Tailscale等）"
    )

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                importModelUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        config = AppConfig(this)
        modelManager = ModelStorageManager(this)

        bindViews()
        setupPermissionButtons()
        setupModelSection()
        setupPersonaSection()
        setupAiSection()
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusUi()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        txtOverlayStatus = findViewById(R.id.txtOverlayStatus)
        txtAccessibilityStatus = findViewById(R.id.txtAccessibilityStatus)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)

        spinnerModels = findViewById(R.id.spinnerModels)
        seekArmSpread = findViewById(R.id.seekArmSpread)
        seekZoom = findViewById(R.id.seekZoom)
        seekOffsetY = findViewById(R.id.seekOffsetY)
        seekMotionScale = findViewById(R.id.seekMotionScale)
        txtArmSpreadLabel = findViewById(R.id.txtArmSpreadLabel)
        txtZoomLabel = findViewById(R.id.txtZoomLabel)
        txtOffsetYLabel = findViewById(R.id.txtOffsetYLabel)
        txtMotionScaleLabel = findViewById(R.id.txtMotionScaleLabel)

        spinnerPersonas = findViewById(R.id.spinnerPersonas)
        txtPersonaSummary = findViewById(R.id.txtPersonaSummary)

        spinnerAiMode = findViewById(R.id.spinnerAiMode)
        editGeminiKey = findViewById(R.id.editGeminiKey)
        editGeminiModel = findViewById(R.id.editGeminiModel)
        editMuseUrl = findViewById(R.id.editMuseUrl)
        editMuseToken = findViewById(R.id.editMuseToken)
        checkMuseImages = findViewById(R.id.checkMuseImages)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupPermissionButtons() {
        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnGrantAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(
                this,
                "「AI 3Dマスコット 画面読み取り」を探してオンにしてください",
                Toast.LENGTH_LONG
            ).show()
        }

        btnToggleOverlay.setOnClickListener {
            if (MascotOverlayService.isRunning) {
                stopService(Intent(this, MascotOverlayService::class.java))
                btnToggleOverlay.postDelayed({ refreshStatusUi() }, 250)
            } else {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "先に「重ねて表示」を許可してください", Toast.LENGTH_SHORT).show()
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                    return@setOnClickListener
                }
                val svcIntent = Intent(this, MascotOverlayService::class.java)
                ContextCompat.startForegroundService(this, svcIntent)
                btnToggleOverlay.postDelayed({ refreshStatusUi() }, 350)
            }
        }
    }

    private fun refreshStatusUi() {
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = MascotAccessibilityService.isEnabled()

        txtOverlayStatus.text = if (overlayOk) "重ねて表示: 許可済み (OK)" else "重ねて表示: 未許可"
        txtAccessibilityStatus.text = if (accOk) "画面読み取り: 有効 (OK)" else "画面読み取り: 未設定（タップで有効化）"
        btnToggleOverlay.text = if (MascotOverlayService.isRunning) {
            "マスコット常駐を停止する"
        } else {
            "画面に3Dマスコットを表示する"
        }
    }

    private fun setupModelSection() {
        reloadModelsSpinner()

        findViewById<Button>(R.id.btnImportModel).setOnClickListener {
            filePickerLauncher.launch(arrayOf("*/*"))
        }

        spinnerModels.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (suppressSpinnerEvents || pos !in modelsList.indices) return
                val selected = modelsList[pos]
                if (selected.id != config.activeModelId) {
                    config.activeModelId = selected.id
                    loadCalibrationSlidersForModel(selected.id)
                    notifyOverlay(reloadModel = true)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                saveCalibrationFromSliders()
                notifyOverlay(reloadModel = false)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        seekArmSpread.setOnSeekBarChangeListener(seekListener)
        seekZoom.setOnSeekBarChangeListener(seekListener)
        seekOffsetY.setOnSeekBarChangeListener(seekListener)
        seekMotionScale.setOnSeekBarChangeListener(seekListener)
    }

    private fun reloadModelsSpinner() {
        suppressSpinnerEvents = true
        modelsList = modelManager.listModels()
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            modelsList.map { it.name }
        )
        spinnerModels.adapter = adapter
        val idx = modelsList.indexOfFirst { it.id == config.activeModelId }.coerceAtLeast(0)
        spinnerModels.setSelection(idx)
        loadCalibrationSlidersForModel(modelsList[idx].id)
        suppressSpinnerEvents = false
    }

    private fun loadCalibrationSlidersForModel(modelId: String) {
        val cal = config.getCalibration(modelId)
        seekArmSpread.progress = (cal.armSpreadDeg + 40f).toInt().coerceIn(0, 80)
        seekZoom.progress = ((cal.zoom - 0.5f) * 100f).toInt().coerceIn(0, 120)
        seekOffsetY.progress = ((cal.offsetY + 0.5f) * 100f).toInt().coerceIn(0, 100)
        seekMotionScale.progress = (cal.motionScale * 100f).toInt().coerceIn(0, 150)
        updateCalibrationLabels(cal)
    }

    private fun saveCalibrationFromSliders() {
        val cal = ModelCalibration(
            armSpreadDeg = (seekArmSpread.progress - 40).toFloat(),
            zoom = 0.5f + seekZoom.progress / 100f,
            offsetY = (seekOffsetY.progress - 50) / 100f,
            motionScale = seekMotionScale.progress / 100f
        )
        config.saveCalibration(config.activeModelId, cal)
        updateCalibrationLabels(cal)
    }

    private fun updateCalibrationLabels(cal: ModelCalibration) {
        txtArmSpreadLabel.text = "腕の開き微調整（ドレス・衣装干渉防止）: ${cal.armSpreadDeg.toInt()}°"
        txtZoomLabel.text = "カメラズーム: ${(cal.zoom * 100).toInt()}%"
        txtOffsetYLabel.text = "上下位置: ${String.format("%.2f", cal.offsetY)}"
        txtMotionScaleLabel.text = "動きの大きさ: ${(cal.motionScale * 100).toInt()}%"
    }

    private fun importModelUri(uri: Uri) {
        Toast.makeText(this, "モデルを取り込んでいます...", Toast.LENGTH_SHORT).show()
        uiScope.launch {
            try {
                val entry = withContext(Dispatchers.IO) {
                    modelManager.importModelFromUri(uri)
                }
                config.activeModelId = entry.id
                reloadModelsSpinner()
                notifyOverlay(reloadModel = true)
                Toast.makeText(this@MainActivity, "「${entry.name}」を追加しました！", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "読込エラー: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setupPersonaSection() {
        reloadPersonasSpinner()

        spinnerPersonas.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (suppressSpinnerEvents || pos !in personasList.indices) return
                val selected = personasList[pos]
                config.activePersonaId = selected.id
                updatePersonaSummary(selected)
                notifyOverlay(reloadModel = false)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<Button>(R.id.btnEditPersona).setOnClickListener {
            showPersonaDialog(config.getActivePersona())
        }

        findViewById<Button>(R.id.btnAddPersona).setOnClickListener {
            showPersonaDialog(null)
        }
    }

    private fun reloadPersonasSpinner() {
        suppressSpinnerEvents = true
        personasList = config.getPersonas()
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            personasList.map { "${it.name} [${AppConfig.motionLabel(it.motionStyle)}]" }
        )
        spinnerPersonas.adapter = adapter
        val idx = personasList.indexOfFirst { it.id == config.activePersonaId }.coerceAtLeast(0)
        spinnerPersonas.setSelection(idx)
        updatePersonaSummary(personasList[idx])
        suppressSpinnerEvents = false
    }

    private fun updatePersonaSummary(p: Persona) {
        txtPersonaSummary.text =
            "呼び方: ${p.userCall} / 一人称: ${p.firstPerson} / 動き: ${AppConfig.motionLabel(p.motionStyle)}\n口調: ${p.systemPrompt}"
    }

    private fun showPersonaDialog(editing: Persona?) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_persona, null)
        val editName = dialogView.findViewById<EditText>(R.id.editPersonaName)
        val editUserCall = dialogView.findViewById<EditText>(R.id.editPersonaUserCall)
        val editFirstPerson = dialogView.findViewById<EditText>(R.id.editPersonaFirstPerson)
        val spinnerStyle = dialogView.findViewById<Spinner>(R.id.spinnerMotionStyle)
        val editPrompt = dialogView.findViewById<EditText>(R.id.editPersonaPrompt)

        spinnerStyle.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            AppConfig.MOTION_STYLE_LABELS
        )

        if (editing != null) {
            editName.setText(editing.name)
            editUserCall.setText(editing.userCall)
            editFirstPerson.setText(editing.firstPerson)
            editPrompt.setText(editing.systemPrompt)
            val sIdx = AppConfig.MOTION_STYLE_KEYS.indexOf(editing.motionStyle).coerceAtLeast(0)
            spinnerStyle.setSelection(sIdx)
        } else {
            editUserCall.setText("指揮官")
            editFirstPerson.setText("私")
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (editing == null) "新しいキャラを作成" else "キャラ設定を編集")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val name = editName.text.toString().trim().ifEmpty { "マイキャラ" }
                val userCall = editUserCall.text.toString().trim().ifEmpty { "指揮官" }
                val firstPerson = editFirstPerson.text.toString().trim().ifEmpty { "私" }
                val styleKey = AppConfig.MOTION_STYLE_KEYS[spinnerStyle.selectedItemPosition]
                val prompt = editPrompt.text.toString().trim().ifEmpty { "親しみやすく丁寧に話してください。" }

                val list = config.getPersonas()
                val newItem = Persona(
                    id = editing?.id ?: ("p_" + UUID.randomUUID().toString().substring(0, 8)),
                    name = name,
                    userCall = userCall,
                    firstPerson = firstPerson,
                    motionStyle = styleKey,
                    systemPrompt = prompt
                )
                val updated = if (editing != null) {
                    list.map { if (it.id == editing.id) newItem else it }
                } else {
                    list + newItem
                }
                config.savePersonas(updated)
                config.activePersonaId = newItem.id
                reloadPersonasSpinner()
                notifyOverlay(reloadModel = false)
            }
            .setNegativeButton("キャンセル", null)

        if (editing != null && personasList.size > 1) {
            builder.setNeutralButton("削除") { _, _ ->
                val filtered = config.getPersonas().filter { it.id != editing.id }
                config.savePersonas(filtered)
                config.activePersonaId = filtered.first().id
                reloadPersonasSpinner()
                notifyOverlay(reloadModel = false)
            }
        }
        builder.show()
    }

    private fun setupAiSection() {
        spinnerAiMode.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            aiModeLabels
        )
        val idx = aiModeKeys.indexOf(config.aiRoutingMode).coerceAtLeast(0)
        spinnerAiMode.setSelection(idx)

        editGeminiKey.setText(config.geminiApiKey)
        editGeminiModel.setText(config.geminiModel)
        editMuseUrl.setText(config.museUrl)
        editMuseToken.setText(config.museToken)
        checkMuseImages.isChecked = config.museSupportsImages

        findViewById<Button>(R.id.btnSaveAiConfig).setOnClickListener {
            config.aiRoutingMode = aiModeKeys[spinnerAiMode.selectedItemPosition]
            config.geminiApiKey = editGeminiKey.text.toString()
            config.geminiModel = editGeminiModel.text.toString()
            config.museUrl = editMuseUrl.text.toString()
            config.museToken = editMuseToken.text.toString()
            config.museSupportsImages = checkMuseImages.isChecked
            Toast.makeText(this, "AI設定を保存しました！", Toast.LENGTH_SHORT).show()
            notifyOverlay(reloadModel = false)
        }
    }

    private fun notifyOverlay(reloadModel: Boolean) {
        val svc = MascotOverlayService.activeInstance
        if (svc != null) {
            svc.applyCurrentSettingsToWebView(reloadModel = reloadModel)
        }
    }
}

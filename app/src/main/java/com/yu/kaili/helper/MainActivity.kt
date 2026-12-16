package com.yu.kaili.helper

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var btnModeAdvanced: Button
    private lateinit var btnModeNormal: Button
    private lateinit var btnModeHorn: Button
    private lateinit var btnAccessibility: Button
    private lateinit var btnOverlay: Button
    private lateinit var tvLog: TextView
    private lateinit var swQueue6: Switch
    private lateinit var swFullQueue: Switch
    private lateinit var swEatDrumstick: Switch
    private lateinit var swAutoHeal: Switch
    private lateinit var swRandomOffset: Switch
    private lateinit var swTargetCount: Switch
    private lateinit var etTargetCount: EditText

    private lateinit var btnToggleEditor: Button
    private lateinit var layoutEditorContent: LinearLayout
    private lateinit var spStepSelector: Spinner
    private lateinit var tvStepModeHint: TextView
    private lateinit var swStepEnabled: Switch
    private lateinit var etStepDelay: EditText
    private lateinit var etStepThreshold: EditText
    private lateinit var etStepKeyword: EditText
    private lateinit var etStepRoi: EditText
    private var stepList: List<StepConfig> = emptyList()
    private var isEditorExpanded = false
    private var currentMode = ScriptMode.ADVANCED

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("DATA", result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        } else {
            Toast.makeText(this, "未授予录屏权限", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnModeAdvanced = findViewById(R.id.btnModeAdvanced)
        btnModeNormal = findViewById(R.id.btnModeNormal)
        btnModeHorn = findViewById(R.id.btnModeHorn)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnOverlay = findViewById(R.id.btnOverlay)
        tvLog = findViewById(R.id.tvLog)
        swQueue6 = findViewById(R.id.swQueue6)
        swFullQueue = findViewById(R.id.swFullQueue)
        swEatDrumstick = findViewById(R.id.swEatDrumstick)
        swAutoHeal = findViewById(R.id.swAutoHeal)
        swRandomOffset = findViewById(R.id.swRandomOffset)
        swTargetCount = findViewById(R.id.swTargetCount)
        etTargetCount = findViewById(R.id.etTargetCount)

        btnToggleEditor = findViewById(R.id.btnToggleEditor)
        layoutEditorContent = findViewById(R.id.layoutEditorContent)
        spStepSelector = findViewById(R.id.spStepSelector)
        tvStepModeHint = findViewById(R.id.tvStepModeHint)
        swStepEnabled = findViewById(R.id.swStepEnabled)
        etStepDelay = findViewById(R.id.etStepDelay)
        etStepThreshold = findViewById(R.id.etStepThreshold)
        etStepKeyword = findViewById(R.id.etStepKeyword)
        etStepRoi = findViewById(R.id.etStepRoi)

        val toggleAction = View.OnClickListener {
            isEditorExpanded = !isEditorExpanded
            layoutEditorContent.visibility = if (isEditorExpanded) View.VISIBLE else View.GONE
            btnToggleEditor.text = if (isEditorExpanded) "收起 ▲" else "展开 ▼"
        }
        btnToggleEditor.setOnClickListener(toggleAction)
        findViewById<View>(R.id.layoutEditorHeader).setOnClickListener(toggleAction)

        findViewById<Button>(R.id.btnFloatEditor).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请先点击第2步授予悬浮窗权限！", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val svc = ScreenCaptureService.instance
            if (svc == null) {
                Toast.makeText(this, "请先点击下方【3.启动程序】后再打开编辑悬浮窗", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            syncCurrentConfig()
            val opened = svc.toggleEditorOverlay()
            Toast.makeText(this, if (opened) "已打开步骤编辑悬浮窗" else "已关闭步骤编辑悬浮窗", Toast.LENGTH_SHORT).show()
        }

        tvLog.movementMethod = ScrollingMovementMethod()
        tvLog.setOnTouchListener { v, _ ->
            v.parent.requestDisallowInterceptTouchEvent(true)
            false
        }

        setupModeSwitcher()
        setupGlobalSwitchSync()
        setupStepEditor()

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnMustRead).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(RemoteConfigManager.getMustReadTitle(this))
                .setMessage(RemoteConfigManager.getMustReadText(this))
                .setPositiveButton("我知道了", null)
                .show()
        }

        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "悬浮窗权限已开启", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnStartCapture).setOnClickListener {
            if (AutoClickAccessibilityService.instance == null) {
                Toast.makeText(this, "无障碍未连接！请点第1步关闭再重开一次", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请先点击第2步授予悬浮窗权限！", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            syncCurrentConfig()
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
            } else {
                mpm.createScreenCaptureIntent()
            }
            projectionLauncher.launch(captureIntent)
        }

        ScreenCaptureService.logListener = { msg -> appendLog(msg) }
        checkRemoteConfigAndUpdate()
    }

    private fun checkRemoteConfigAndUpdate() {
        CoroutineScope(Dispatchers.IO).launch {
            val res = RemoteConfigManager.fetchAndApply(applicationContext)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                if (res.success) {
                    val stepTip = if (res.stepsUpdated) "，已同步最新步骤参数" else ""
                    appendLog("[云端同步] 公告与配置已更新(${res.sourceName} · v${res.configVersion})$stepTip")
                    if (res.stepsUpdated) {
                        reloadStepSpinner()
                    }
                    if (res.hasNewAppVersion) {
                        val builder = AlertDialog.Builder(this@MainActivity)
                            .setTitle(res.updateTitle)
                            .setMessage(res.updateLog)
                            .setCancelable(!res.forceUpdate)
                            .setPositiveButton("前往下载更新") { _, _ ->
                                try {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.downloadUrl)))
                                } catch (_: Exception) {
                                    Toast.makeText(this@MainActivity, "无法打开下载链接", Toast.LENGTH_SHORT).show()
                                }
                            }
                        if (!res.forceUpdate) {
                            builder.setNegativeButton("稍后再说", null)
                        }
                        builder.show()
                    }
                } else {
                    appendLog("[云端同步] 未连上云端配置，当前使用本地内置公告与参数")
                }
            }
        }
    }

    private fun setupModeSwitcher() {
        btnModeAdvanced.setOnClickListener {
            if (currentMode != ScriptMode.ADVANCED) {
                val fromHorn = (currentMode == ScriptMode.HORN)
                currentMode = ScriptMode.ADVANCED
                if (fromHorn) {
                    swEatDrumstick.isChecked = true
                    swAutoHeal.isChecked = true
                }
                refreshModeUi()
                appendLog("[切换模式] 已切换至：高级感染体")
            }
        }
        btnModeNormal.setOnClickListener {
            if (currentMode != ScriptMode.NORMAL) {
                val fromHorn = (currentMode == ScriptMode.HORN)
                currentMode = ScriptMode.NORMAL
                if (fromHorn) {
                    swEatDrumstick.isChecked = true
                    swAutoHeal.isChecked = true
                }
                refreshModeUi()
                appendLog("[切换模式] 已切换至：普通感染体")
            }
        }
        btnModeHorn.setOnClickListener {
            if (currentMode != ScriptMode.HORN) {
                currentMode = ScriptMode.HORN
                swEatDrumstick.isChecked = false
                swAutoHeal.isChecked = false
                refreshModeUi()
                appendLog("[切换模式] 已切换至：刷号角（已默认关闭啃鸡腿与自动治疗）")
            }
        }
        updateModeButtonsStyle()
    }

    private fun updateModeButtonsStyle() {
        val activeBg = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.btn_primary))
        val inactiveBg = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
        val activeText = Color.WHITE
        val inactiveText = Color.parseColor("#334155")

        fun applyStyle(btn: Button, active: Boolean) {
            btn.backgroundTintList = if (active) activeBg else inactiveBg
            btn.setTextColor(if (active) activeText else inactiveText)
        }
        applyStyle(btnModeAdvanced, currentMode == ScriptMode.ADVANCED)
        applyStyle(btnModeNormal, currentMode == ScriptMode.NORMAL)
        applyStyle(btnModeHorn, currentMode == ScriptMode.HORN)
    }

    private fun refreshModeUi() {
        updateModeButtonsStyle()
        syncCurrentConfig()
        reloadStepSpinner()
    }

    private fun setupGlobalSwitchSync() {
        val listener = CompoundButton.OnCheckedChangeListener { _, _ ->
            syncCurrentConfig()
            updateStepModeHint(StepConfigManager.selectedTestStep)
        }
        swQueue6.setOnCheckedChangeListener(listener)
        swFullQueue.setOnCheckedChangeListener(listener)
        swEatDrumstick.setOnCheckedChangeListener(listener)
        swAutoHeal.setOnCheckedChangeListener(listener)
        swRandomOffset.setOnCheckedChangeListener(listener)
        swTargetCount.setOnCheckedChangeListener(listener)
        etTargetCount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                syncCurrentConfig()
            }
        })
        syncCurrentConfig()
    }

    private fun syncCurrentConfig() {
        val parsedTarget = etTargetCount.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 10
        ScreenCaptureService.currentConfig = BotConfig(
            mode = currentMode,
            queueMax6 = swQueue6.isChecked,
            fullQueue = swFullQueue.isChecked,
            eatDrumstick = swEatDrumstick.isChecked,
            autoHeal = swAutoHeal.isChecked,
            randomOffset = swRandomOffset.isChecked,
            enableTargetCount = swTargetCount.isChecked,
            targetCount = parsedTarget
        )
    }

    private fun updateStepModeHint(stepNum: Int) {
        val cfg = ScreenCaptureService.currentConfig
        val modeTag = when (cfg.mode) {
            ScriptMode.ADVANCED -> "高级感染体"
            ScriptMode.NORMAL -> "普通感染体"
            ScriptMode.HORN -> "刷号角"
        }
        val hint = when (cfg.mode) {
            ScriptMode.NORMAL -> when (stepNum) {
                1 -> "[$modeTag] 全设备识图点击放大镜图标"
                5 -> if (cfg.queueMax6) "[$modeTag] 已开【队列上限为6】，挂机时跳过本步" else "[$modeTag] 识别【行军队列】弹窗并关闭返回"
                6 -> if (cfg.fullQueue) "[$modeTag] 满队列滚动发车，挂机时跳过选凯莉" else "[$modeTag] 省体力用凯莉，正常选择凯莉队伍"
                7 -> if (cfg.fullQueue) "[$modeTag] 满队列滚动发车 → 跳过凯莉头像，直接识别出征" else "[$modeTag] 省体力用凯莉 → 校验头像(满15次返回重启)"
                in 8..10 -> if (!cfg.eatDrumstick) "[$modeTag] 日常刷体/体力清空为止，挂机时跳过步骤 08-10" else "[$modeTag] 自动补体力已开启（蓝色+使用），补完自动再出征"
                in 11..15 -> if (!cfg.autoHeal) "[$modeTag] 自动治疗已关闭，挂机时跳过最后5步治疗" else "[$modeTag] 自动治疗已开启，正常执行治疗步骤"
                else -> "[$modeTag] 修改参数后点保存即实时生效"
            }
            ScriptMode.HORN -> when (stepNum) {
                1 -> "[$modeTag] OCR识别底部【背包】按钮"
                2 -> "[$modeTag] 全屏识图点击号角图标"
                3 -> "[$modeTag] 识图点击蓝色【使用】按钮（5% 20% 95% 80%）"
                6 -> if (cfg.queueMax6) "[$modeTag] 已开【队列上限为6】，挂机时跳过本步" else "[$modeTag] 识别【行军队列】弹窗并关闭返回"
                7 -> if (cfg.fullQueue) "[$modeTag] 满队列滚动发车，挂机时跳过选凯莉" else "[$modeTag] 省体力用凯莉，正常选择凯莉队伍"
                8 -> if (cfg.fullQueue) "[$modeTag] 满队列滚动发车 → 跳过凯莉头像，直接识别出征" else "[$modeTag] 省体力用凯莉 → 校验凯莉头像(满10次返回重启)"
                in 9..11 -> if (!cfg.eatDrumstick) "[$modeTag] 默认关闭啃鸡腿，挂机时跳过步骤 09-11" else "[$modeTag] 自动补体力已开启（蓝色+使用），补完自动再出征"
                in 12..16 -> if (!cfg.autoHeal) "[$modeTag] 默认关闭自动治疗，挂机时跳过步骤 12-16" else "[$modeTag] 自动治疗已开启，正常执行治疗步骤"
                else -> "[$modeTag] 修改参数后点保存即实时生效"
            }
            ScriptMode.ADVANCED -> when (stepNum) {
                1 -> "[$modeTag] 全设备识图点击放大镜图标"
                6 -> if (cfg.queueMax6) "[$modeTag] 已开【队列上限为6】，挂机时跳过本步" else "[$modeTag] 识别【行军队列】弹窗并关闭返回"
                7 -> if (cfg.fullQueue) "[$modeTag] 满队列滚动发车，挂机时跳过选凯莉" else "[$modeTag] 省体力用凯莉，正常选择凯莉队伍"
                8, 14 -> if (cfg.fullQueue) "[$modeTag] 满队列滚动发车 → 跳过凯莉头像，直接识别出征" else "[$modeTag] 省体力用凯莉 → 校验凯莉头像(满10次重启)"
                in 11..16 -> if (!cfg.eatDrumstick) "[$modeTag] 日常刷体/体力清空为止，挂机时跳过步骤 11-16" else "[$modeTag] 自动补体力已开启（蓝色+使用），正常执行啃鸡腿"
                in 17..21 -> if (!cfg.autoHeal) "[$modeTag] 自动治疗已关闭，挂机时跳过最后5步治疗" else "[$modeTag] 自动治疗已开启，正常执行治疗步骤"
                else -> "[$modeTag] 修改参数后点保存即实时生效"
            }
        }
        tvStepModeHint.text = hint
    }

    private fun reloadStepSpinner() {
        stepList = StepConfigManager.loadAll(this, currentMode)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, stepList.map { it.name })
        spStepSelector.adapter = adapter
        spStepSelector.setSelection(0)
        StepConfigManager.selectedTestStep = stepList[0].stepNum
        bindStepToEditor(stepList[0])
        updateStepModeHint(stepList[0].stepNum)
    }

    private fun setupStepEditor() {
        reloadStepSpinner()

        spStepSelector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position !in stepList.indices) return
                val sc = stepList[position]
                StepConfigManager.selectedTestStep = sc.stepNum
                bindStepToEditor(sc)
                updateStepModeHint(sc.stepNum)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<Button>(R.id.btnSaveStep).setOnClickListener {
            val pos = spStepSelector.selectedItemPosition
            if (pos !in stepList.indices) return@setOnClickListener
            val cur = stepList[pos]
            val updated = cur.copy(
                enabled = swStepEnabled.isChecked,
                preDelaySec = etStepDelay.text.toString().toDoubleOrNull() ?: cur.preDelaySec,
                threshold = (etStepThreshold.text.toString().toDoubleOrNull() ?: cur.threshold).coerceIn(0.40, 0.98),
                keyword = etStepKeyword.text.toString().trim(),
                roi = etStepRoi.text.toString().trim()
            )
            StepConfigManager.saveStep(this, updated, currentMode)
            stepList = StepConfigManager.loadAll(this, currentMode)
            val tag = when (currentMode) { ScriptMode.ADVANCED -> "高级"; ScriptMode.NORMAL -> "普通"; ScriptMode.HORN -> "刷号角" }
            appendLog("[已保存-$tag] ${updated.name}: 等待=${updated.preDelaySec}s, 阈值=${updated.threshold}")
            Toast.makeText(this, "已即时生效（无需重启或重编译）", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnResetSteps).setOnClickListener {
            stepList = StepConfigManager.resetMode(this, currentMode)
            val pos = spStepSelector.selectedItemPosition.coerceIn(0, stepList.lastIndex)
            bindStepToEditor(stepList[pos])
            updateStepModeHint(stepList[pos].stepNum)
            val tag = when (currentMode) { ScriptMode.ADVANCED -> "高级感染体"; ScriptMode.NORMAL -> "普通感染体"; ScriptMode.HORN -> "刷号角" }
            appendLog("[重置] 已恢复【$tag】默认参数")
            Toast.makeText(this, "已恢复当前模式默认参数", Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindStepToEditor(sc: StepConfig) {
        swStepEnabled.isChecked = sc.enabled
        etStepDelay.setText(sc.preDelaySec.toString())
        etStepThreshold.setText(sc.threshold.toString())
        etStepKeyword.setText(sc.keyword)
        etStepRoi.setText(sc.roi)
    }

    override fun onResume() {
        super.onResume()
        val accReady = AutoClickAccessibilityService.instance != null
        btnAccessibility.text = if (accReady) "1. 无障碍点击服务 [已连接]" else "1. 开启无障碍点击服务 [未连接]"
        val ovReady = Settings.canDrawOverlays(this)
        btnOverlay.text = if (ovReady) "2. 悬浮窗显示权限 [已授予]" else "2. 授予悬浮窗显示权限 [未授予]"
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            if (tvLog.lineCount > 200) {
                val text = tvLog.text.toString()
                tvLog.text = text.substring(text.length / 2)
            }
            tvLog.append("$msg\n")
            tvLog.post {
                val layout = tvLog.layout ?: return@post
                val scrollY = layout.getLineTop(tvLog.lineCount) - tvLog.height + tvLog.totalPaddingTop + tvLog.totalPaddingBottom
                if (scrollY > 0) {
                    tvLog.scrollTo(0, scrollY)
                }
            }
        }
    }
}

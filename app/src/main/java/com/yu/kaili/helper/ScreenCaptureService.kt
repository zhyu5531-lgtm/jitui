package com.yu.kaili.helper

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastFrameTimeMs: Long = 0L
    private var screenWidthPx: Int = 1440

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var editorOverlayView: View? = null
    private var tvEditorResultRef: TextView? = null
    private var engine: KailiScriptEngine? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var latestBitmap: Bitmap? = null

    companion object {
        @Volatile
        var instance: ScreenCaptureService? = null
        @Volatile
        var currentConfig = BotConfig()
        var logListener: ((String) -> Unit)? = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        try {
            startForegroundNotification()
            val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
            val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent?.getParcelableExtra("DATA", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent?.getParcelableExtra("DATA")
            }

            if (resultCode == Activity.RESULT_OK && data != null) {
                setupMediaProjection(resultCode, data)
                showFloatingOverlay()
                logListener?.invoke("[成功] 录屏(10fps)与悬浮窗已就绪，可点【开始】挂机或【单步测】调试。")
            } else {
                stopSelf()
            }
        } catch (e: Throwable) {
            logListener?.invoke("[启动异常] ${e.javaClass.simpleName}: ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "kaili_capture_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "开炮感染体助手识别服务", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("悬浮窗运行中，支持一键挂机与实时单步测试")
            .setSmallIcon(R.drawable.ic_launcher)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1001, notification)
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopSelf() }
            }
        }, mainHandler)

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val screenW = metrics.widthPixels.coerceAtLeast(1)
        val screenH = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi
        screenWidthPx = screenW

        captureThread = HandlerThread("KailiCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameTimeMs < 100L && latestBitmap != null) {
                    return@setOnImageAvailableListener
                }
                lastFrameTimeMs = now

                val plane = img.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * screenW
                val rawW = screenW + rowPadding / pixelStride
                val bmp = Bitmap.createBitmap(rawW, screenH, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(bmp, 0, 0, minOf(screenW, bmp.width), minOf(screenH, bmp.height))
                if (bmp != cropped) bmp.recycle()
                latestBitmap = cropped
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, captureHandler)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "KailiScreenCapture",
            screenW, screenH, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, captureHandler
        )
    }

    private fun makePillBg(colorInt: Int, radiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(colorInt)
        }
    }

    private fun computeUnit(): Float {
        return when {
            screenWidthPx <= 800 -> (screenWidthPx / 1800f).coerceAtLeast(0.42f)
            screenWidthPx <= 1150 -> screenWidthPx / 1650f
            else -> (screenWidthPx / 1450f).coerceAtMost(1.15f)
        }
    }

    private fun overlayLayoutFlag(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun showFloatingOverlay() {
        if (overlayView != null) return
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val themedContext = ContextThemeWrapper(
            this,
            com.google.android.material.R.style.Theme_MaterialComponents_Light_NoActionBar
        )
        val view = LayoutInflater.from(themedContext).inflate(R.layout.floating_panel, null)
        val tvStatus = view.findViewById<TextView>(R.id.tvFloatStatus)
        val btnToggle = view.findViewById<Button>(R.id.btnFloatToggle)
        val btnClose = view.findViewById<Button>(R.id.btnFloatClose)

        val unit = computeUnit()

        view.background = makePillBg(Color.parseColor("#660F172A"), 18f * unit)
        val rootPad = (16 * unit).toInt().coerceAtLeast(8)
        view.setPadding(rootPad, rootPad, rootPad, rootPad)

        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_PX, (32f * unit).coerceAtLeast(14f))
        tvStatus.maxWidth = (420 * unit).toInt().coerceAtLeast(190)

        val btnRow = btnToggle.parent as LinearLayout
        val rowLp = btnRow.layoutParams as LinearLayout.LayoutParams
        rowLp.topMargin = (10 * unit).toInt().coerceAtLeast(6)
        btnRow.layoutParams = rowLp

        val btnRadius = 11f * unit
        fun styleBtn(btn: Button, colorInt: Int, widthPx: Float, marginStartPx: Float) {
            btn.backgroundTintList = null
            btn.background = makePillBg(colorInt, btnRadius)
            btn.alpha = 0.88f
            btn.minWidth = 0
            btn.minimumWidth = 0
            btn.minHeight = 0
            btn.minimumHeight = 0
            btn.setPadding(0, 0, 0, 0)
            btn.gravity = Gravity.CENTER
            btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, (28f * unit).coerceAtLeast(13f))
            val lp = btn.layoutParams as LinearLayout.LayoutParams
            lp.width = (widthPx * unit).toInt().coerceAtLeast(62)
            lp.height = (68 * unit).toInt().coerceAtLeast(34)
            lp.marginStart = (marginStartPx * unit).toInt()
            btn.layoutParams = lp
        }

        val startColor = ContextCompat.getColor(this, R.color.btn_start)
        val stopColor = ContextCompat.getColor(this, R.color.btn_stop)
        val closeColor = Color.parseColor("#475569")

        styleBtn(btnToggle, startColor, 140f, 0f)
        styleBtn(btnClose, closeColor, 118f, 12f)

        engine = KailiScriptEngine(
            context = this,
            screenProvider = { latestBitmap },
            configProvider = { currentConfig },
            statusCallback = { stepMsg, marchCount ->
                mainHandler.post {
                    val cfg = currentConfig
                    val countLabel = if (cfg.enableTargetCount && cfg.targetCount > 0) {
                        "发车${marchCount}/${cfg.targetCount}"
                    } else {
                        "发车${marchCount}"
                    }
                    tvStatus.text = "$stepMsg · $countLabel"
                    tvEditorResultRef?.text = stepMsg
                    logListener?.invoke("[$countLabel] $stepMsg")
                }
            },
            onAutoStop = {
                mainHandler.post {
                    btnToggle.text = "开始"
                    btnToggle.background = makePillBg(startColor, btnRadius)
                }
            }
        )

        btnToggle.setOnClickListener {
            val eng = engine ?: return@setOnClickListener
            if (eng.isRunning) {
                eng.stop()
                btnToggle.text = "开始"
                btnToggle.background = makePillBg(startColor, btnRadius)
            } else {
                if (AutoClickAccessibilityService.instance == null) {
                    tvStatus.text = "无障碍未连接!"
                    return@setOnClickListener
                }
                eng.start()
                btnToggle.text = "暂停"
                btnToggle.background = makePillBg(stopColor, btnRadius)
            }
        }

        btnClose.setOnClickListener {
            engine?.stop()
            stopSelf()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutFlag(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (14 * unit).toInt()
            y = (16 * unit).toInt()
        }

        view.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - touchX).toInt()
                        params.y = initialY + (event.rawY - touchY).toInt()
                        windowManager?.updateViewLayout(view, params)
                        return true
                    }
                }
                return false
            }
        })

        overlayView = view
        windowManager?.addView(view, params)
    }

    fun toggleEditorOverlay(): Boolean {
        return if (editorOverlayView != null) {
            hideEditorOverlay()
            false
        } else {
            showEditorOverlay()
            true
        }
    }

    fun hideEditorOverlay() {
        mainHandler.post {
            editorOverlayView?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
            editorOverlayView = null
            tvEditorResultRef = null
        }
    }

    private fun showEditorOverlay() {
        mainHandler.post {
            if (editorOverlayView != null) return@post
            if (windowManager == null) {
                windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            }
            val themedContext = ContextThemeWrapper(
                this,
                com.google.android.material.R.style.Theme_MaterialComponents_Light_NoActionBar
            )
            val view = LayoutInflater.from(themedContext).inflate(R.layout.floating_editor, null)
            val unit = computeUnit()

            view.background = makePillBg(Color.parseColor("#D90F172A"), 18f * unit)
            val pad = (14 * unit).toInt().coerceAtLeast(8)
            view.setPadding(pad, pad, pad, pad)

            val dragHeader = view.findViewById<View>(R.id.editorDragHeader)
            val tvTitle = view.findViewById<TextView>(R.id.tvEdTitle)
            val btnCloseTop = view.findViewById<Button>(R.id.btnEdCloseTop)
            val btnPrev = view.findViewById<Button>(R.id.btnEdPrev)
            val btnNext = view.findViewById<Button>(R.id.btnEdNext)
            val tvStepName = view.findViewById<TextView>(R.id.tvEdStepName)
            val swEnabled = view.findViewById<Switch>(R.id.swEdEnabled)
            val etDelay = view.findViewById<EditText>(R.id.etEdDelay)
            val etThreshold = view.findViewById<EditText>(R.id.etEdThreshold)
            val etKeyword = view.findViewById<EditText>(R.id.etEdKeyword)
            val etRoi = view.findViewById<EditText>(R.id.etEdRoi)
            val tvResult = view.findViewById<TextView>(R.id.tvEdResult)
            val btnSave = view.findViewById<Button>(R.id.btnEdSave)
            val btnTest = view.findViewById<Button>(R.id.btnEdTest)
            val btnClose = view.findViewById<Button>(R.id.btnEdClose)
            tvEditorResultRef = tvResult

            val btnR = 10f * unit
            fun styleEdBtn(btn: Button, colorHex: String, fixedW: Float? = null, fixedH: Float = 54f) {
                btn.backgroundTintList = null
                btn.background = makePillBg(Color.parseColor(colorHex), btnR)
                btn.minWidth = 0
                btn.minimumWidth = 0
                btn.minHeight = 0
                btn.minimumHeight = 0
                btn.setPadding(0, 0, 0, 0)
                btn.gravity = Gravity.CENTER
                btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, (24f * unit).coerceAtLeast(12f))
                val lp = btn.layoutParams as LinearLayout.LayoutParams
                if (fixedW != null) lp.width = (fixedW * unit).toInt().coerceAtLeast(36)
                lp.height = (fixedH * unit).toInt().coerceAtLeast(28)
                btn.layoutParams = lp
            }

            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, (26f * unit).coerceAtLeast(13f))
            tvStepName.setTextSize(TypedValue.COMPLEX_UNIT_PX, (25f * unit).coerceAtLeast(12f))
            tvResult.setTextSize(TypedValue.COMPLEX_UNIT_PX, (22f * unit).coerceAtLeast(11f))
            styleEdBtn(btnCloseTop, "#475569", 54f, 44f)
            styleEdBtn(btnPrev, "#334155", 56f, 48f)
            styleEdBtn(btnNext, "#334155", 56f, 48f)
            styleEdBtn(btnSave, "#2563EB", null, 58f)
            styleEdBtn(btnTest, "#EA580C", null, 58f)
            styleEdBtn(btnClose, "#475569", null, 58f)

            var steps = StepConfigManager.loadAll(this, currentConfig.mode)
            var curIdx = steps.indexOfFirst { it.stepNum == StepConfigManager.selectedTestStep }.let { if (it >= 0) it else 0 }

            fun bindCurrentStep() {
                steps = StepConfigManager.loadAll(this, currentConfig.mode)
                if (curIdx !in steps.indices) curIdx = 0
                val cfg = steps[curIdx]
                StepConfigManager.selectedTestStep = cfg.stepNum
                val modeTag = when (currentConfig.mode) {
                    ScriptMode.ADVANCED -> "高级"
                    ScriptMode.NORMAL -> "普通"
                    ScriptMode.HORN -> "刷号角"
                }
                tvTitle.text = "步骤编辑悬浮窗 [$modeTag] (拖动)"
                tvStepName.text = cfg.name
                swEnabled.isChecked = cfg.enabled
                etDelay.setText(cfg.preDelaySec.toString())
                etThreshold.setText(cfg.threshold.toString())
                etKeyword.setText(cfg.keyword)
                etRoi.setText(cfg.roi)
            }

            fun saveCurrentStep(): StepConfig {
                val orig = steps[curIdx]
                val updated = orig.copy(
                    enabled = swEnabled.isChecked,
                    preDelaySec = etDelay.text.toString().toDoubleOrNull() ?: orig.preDelaySec,
                    threshold = (etThreshold.text.toString().toDoubleOrNull() ?: orig.threshold).coerceIn(0.45, 0.99),
                    keyword = etKeyword.text.toString().trim(),
                    roi = etRoi.text.toString().trim()
                )
                StepConfigManager.saveStep(this, updated, currentConfig.mode)
                steps = StepConfigManager.loadAll(this, currentConfig.mode)
                return updated
            }

            bindCurrentStep()

            btnPrev.setOnClickListener {
                curIdx = if (curIdx > 0) curIdx - 1 else steps.lastIndex
                bindCurrentStep()
            }
            btnNext.setOnClickListener {
                curIdx = if (curIdx < steps.lastIndex) curIdx + 1 else 0
                bindCurrentStep()
            }
            btnSave.setOnClickListener {
                val saved = saveCurrentStep()
                tvResult.text = "已保存：${saved.name}"
                logListener?.invoke("[悬浮编辑] 已保存 ${saved.name} ROI=${saved.roi}")
            }
            btnTest.setOnClickListener {
                val saved = saveCurrentStep()
                val eng = engine
                if (eng == null) {
                    tvResult.text = "录屏引擎未就绪"
                } else {
                    tvResult.text = "正在单步测：${saved.name}..."
                    eng.testSingleStep(saved.stepNum)
                }
            }
            btnCloseTop.setOnClickListener { hideEditorOverlay() }
            btnClose.setOnClickListener { hideEditorOverlay() }

            val panelWidth = (screenWidthPx * 0.78f).toInt().coerceIn(320, 760)
            val params = WindowManager.LayoutParams(
                panelWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayLayoutFlag(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = (160 * unit).toInt().coerceAtLeast(80)
            }

            dragHeader.setOnTouchListener(object : View.OnTouchListener {
                private var initialX = 0
                private var initialY = 0
                private var touchX = 0f
                private var touchY = 0f

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            initialX = params.x
                            initialY = params.y
                            touchX = event.rawX
                            touchY = event.rawY
                            return true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            params.x = initialX + (event.rawX - touchX).toInt()
                            params.y = initialY + (event.rawY - touchY).toInt()
                            windowManager?.updateViewLayout(view, params)
                            return true
                        }
                    }
                    return false
                }
            })

            editorOverlayView = view
            windowManager?.addView(view, params)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        engine?.stop()
        overlayView?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        overlayView = null
        editorOverlayView?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        editorOverlayView = null
        tvEditorResultRef = null
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
    }
}

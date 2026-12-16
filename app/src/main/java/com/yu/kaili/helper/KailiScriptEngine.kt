package com.yu.kaili.helper

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random

data class BotConfig(
    val mode: ScriptMode = ScriptMode.ADVANCED,
    val queueMax6: Boolean = false,
    val fullQueue: Boolean = false,
    val eatDrumstick: Boolean = true,
    val autoHeal: Boolean = true,
    val randomOffset: Boolean = true,
    val enableTargetCount: Boolean = false,
    val targetCount: Int = 10
)

class KailiScriptEngine(
    private val context: Context,
    private val screenProvider: () -> Bitmap?,
    private val configProvider: () -> BotConfig,
    private val statusCallback: (String, Int) -> Unit,
    private val onAutoStop: (() -> Unit)? = null
) {
    private val matcher = ImageMatcher(context)
    private val ocr = TextRecognizerHelper()
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    var isRunning = false
        private set
    var loopCount = 0
        private set
    var successMarchCount = 0
        private set
    private var lastTapCountInCycle = 0
    private var consecutiveIdleCycles = 0
    private var lastSelfCheckMarchCount = 0
    private var lastSelfCheckTimeMs = 0L

    fun start() {
        if (isRunning) return
        val initCfg = configProvider()
        if (initCfg.enableTargetCount && initCfg.targetCount > 0 && successMarchCount >= initCfg.targetCount) {
            successMarchCount = 0
        }
        isRunning = true
        job = scope.launch {
            val modeName = when (initCfg.mode) {
                ScriptMode.ADVANCED -> "高级感染体"
                ScriptMode.NORMAL -> "普通感染体"
                ScriptMode.HORN -> "刷号角"
            }
            lastSelfCheckMarchCount = successMarchCount
            lastSelfCheckTimeMs = System.currentTimeMillis()
            consecutiveIdleCycles = 0
            statusCallback("启动[$modeName]...", successMarchCount)
            delay(1000)
            while (isActive && isRunning) {
                try {
                    val cfg = configProvider()
                    if (cfg.enableTargetCount && cfg.targetCount > 0 && successMarchCount >= cfg.targetCount) {
                        statusCallback("已达目标次数(${successMarchCount}/${cfg.targetCount})，自动终止", successMarchCount)
                        isRunning = false
                        onAutoStop?.invoke()
                        break
                    }
                    val rt = RemoteConfigManager.getRuntimeSettings(context)
                    // 定期自检：默认关闭，仅当 app_config.json 中 enablePeriodicSelfCheck=true 时启用
                    if (rt.enablePeriodicSelfCheck) {
                        val nowMs = System.currentTimeMillis()
                        val marchInterval = rt.periodicSelfCheckMarches.coerceAtLeast(1)
                        val timeIntervalMs = rt.periodicSelfCheckMinutes.coerceAtLeast(1) * 60_000L
                        if ((successMarchCount - lastSelfCheckMarchCount >= marchInterval) || (nowMs - lastSelfCheckTimeMs >= timeIntervalMs)) {
                            lastSelfCheckMarchCount = successMarchCount
                            lastSelfCheckTimeMs = nowMs
                            runPeriodicSelfCheck(cfg)
                        }
                    }

                    lastTapCountInCycle = 0
                    when (cfg.mode) {
                        ScriptMode.NORMAL -> runNormalCycle(cfg)
                        ScriptMode.ADVANCED -> runAdvancedCycle(cfg)
                        ScriptMode.HORN -> runHornCycle(cfg)
                    }
                    loopCount++
                    if (!isRunning) break

                    if (rt.enableIdleRecovery) {
                        if (lastTapCountInCycle == 0) {
                            consecutiveIdleCycles++
                            val maxIdle = rt.idleRecoveryCycles.coerceAtLeast(1)
                            if (consecutiveIdleCycles >= maxIdle) {
                                runAntiStuckRecovery(cfg, "连续空转脱困")
                                consecutiveIdleCycles = 0
                            }
                        } else {
                            consecutiveIdleCycles = 0
                        }
                    } else {
                        consecutiveIdleCycles = 0
                    }
                } catch (e: CancellationException) {
                    break
                } catch (e: Exception) {
                    statusCallback("异常: ${e.message}", successMarchCount)
                    delay(1000)
                }
            }
            statusCallback("已暂停", successMarchCount)
        }
    }

    fun stop() {
        isRunning = false
        job?.cancel()
        statusCallback("已停止", successMarchCount)
    }

    /** 记录一次成功发车；若已开启次数上限并达到目标次数，则自动终止程序 */
    private fun recordSuccessfulMarch(config: BotConfig, label: String): Boolean {
        successMarchCount++
        if (config.enableTargetCount && config.targetCount > 0 && successMarchCount >= config.targetCount) {
            statusCallback("已达目标次数(${successMarchCount}/${config.targetCount})，自动终止", successMarchCount)
            isRunning = false
            onAutoStop?.invoke()
            return true
        }
        statusCallback(label, successMarchCount)
        return false
    }

    /** 三重兜底识别出征按钮（全相对坐标，适配手机/平板/模拟器） */
    private suspend fun findAndClickMarchButton(bmp: Bitmap, sc: StepConfig, config: BotConfig): TextMatch? {
        val roi = sc.roi.ifBlank { "25% 90% 75% 100%" }
        val kw = sc.keyword.ifBlank { "出征" }
        val scale = ScreenAdapter.uiScale(bmp.width, bmp.height)

        var m = ocr.findTextInRegion(bmp, kw, roi, AnchorH.CENTER, AnchorV.BOTTOM)
        if (m == null && kw != "出") {
            m = ocr.findTextInRegion(bmp, "出", roi, AnchorH.CENTER, AnchorV.BOTTOM)
        }
        if (m != null) {
            tapPoint(m.x, m.y, config)
            return m
        }

        val mTimer = ocr.findTextInRegion(bmp, "00:", "25% 90% 75% 98%", AnchorH.CENTER, AnchorV.BOTTOM)
        if (mTimer != null) {
            val tx = mTimer.x
            val ty = (mTimer.y + 40.0 * scale).roundToInt().coerceIn(0, bmp.height - 1)
            tapPoint(tx, ty, config)
            return TextMatch(tx, ty, "倒计时兜底(${mTimer.matchedText})")
        }

        val mArrive = ocr.findTextInRegion(bmp, "到达", "70% 90% 100% 100%", AnchorH.CENTER, AnchorV.BOTTOM)
        if (mArrive != null) {
            val tx = bmp.width / 2
            val ty = (mArrive.y + 24.0 * scale).roundToInt().coerceIn(0, bmp.height - 1)
            tapPoint(tx, ty, config)
            return TextMatch(tx, ty, "到达兜底")
        }

        return null
    }

    /** 识别蓝色「使用」按钮（先识别OCR“使用”且排除“购买”，再校验文字周围区域为强蓝色，绝不误点黄色购买按钮） */
    private suspend fun findBlueUseButton(bmp: Bitmap, sc: StepConfig): Pair<TextMatch?, Double> {
        val roi = sc.roi.ifBlank { "50% 25% 85% 50%" }
        val kw = sc.keyword.ifBlank { "使用" }.let { if (it.startsWith("#")) "使用" else it }
        val simPct = (sc.threshold * 100).roundToInt().coerceIn(45, 95)
        val candidates = ocr.findAllTextMatchesInRegion(bmp, kw, "购买", roi, AnchorH.CENTER, AnchorV.CENTER)
        var bestRatio = 0.0
        for (cand in candidates) {
            val ratio = matcher.blueRatioAroundPoint(bmp, cand.x, cand.y, "#5691cb", simPct, strictBlueGuard = true)
            if (ratio > bestRatio) bestRatio = ratio
            if (ratio >= 0.18) {
                return Pair(cand, ratio)
            }
        }
        return Pair(null, bestRatio)
    }

    /** 悬浮窗单步实时测试：自动识别当前是高级还是普通模式 */
    fun testSingleStep(stepNum: Int) {
        scope.launch {
            val config = configProvider()
            val bmp = screenProvider()
            if (bmp == null) {
                statusCallback("测试失败: 未获取到画面", successMarchCount)
                return@launch
            }
            val msg = when (config.mode) {
                ScriptMode.NORMAL -> testNormalStep(bmp, stepNum, config)
                ScriptMode.ADVANCED -> testAdvancedStep(bmp, stepNum, config)
                ScriptMode.HORN -> testHornStep(bmp, stepNum, config)
            }
            statusCallback(msg, successMarchCount)
        }
    }

    private suspend fun testNormalStep(bmp: Bitmap, stepNum: Int, config: BotConfig): String {
        val sc = StepConfigManager.get(context, stepNum, ScriptMode.NORMAL)
        return when (stepNum) {
            1 -> testMagnifier(bmp, sc, config)
            2 -> testImgPair(bmp, "normal_step02_cond.png", "normal_step02_click.png", sc, config, AnchorH.CENTER, AnchorV.CENTER)
            3 -> testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            4 -> testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.CENTER)
            5 -> testQueuePopup(bmp, sc, config, "05")
            6 -> {
                val prefix = if (config.fullQueue) "[全队列跳过] " else ""
                prefix + testImgPair(bmp, "step07_选择凯莉队伍_cond.png", "step07_选择凯莉队伍_click.png", sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            }
            7 -> testMarchStep(bmp, 7, "step08_出征_cond.jpg", sc, config)
            8 -> {
                val prefix = if (!config.eatDrumstick) "[日常刷体] " else ""
                val (mUse, blueRatio) = findBlueUseButton(bmp, sc)
                val pctStr = String.format(Locale.US, "%.0f%%", blueRatio * 100.0)
                if (mUse != null) {
                    tapPoint(mUse.x, mUse.y, config)
                    "${prefix}测08命中: ${mUse.matchedText}(蓝$pctStr)"
                } else "${prefix}测08未中蓝[使用](蓝$pctStr)"
            }
            9 -> {
                val prefix = if (!config.eatDrumstick) "[日常清体力] " else ""
                val mTxt = ocr.findMultiplierTextInRegion(bmp, sc.keyword.ifBlank { "x1" }, sc.roi.ifBlank { "40% 30% 70% 40%" }, AnchorH.CENTER, AnchorV.CENTER)
                if (mTxt != null) {
                    tapPoint(mTxt.x, mTxt.y, config)
                    "${prefix}测09命中补满: ${mTxt.matchedText}"
                } else "${prefix}测09未识别到 x+数字"
            }
            10 -> (if (!config.eatDrumstick) "[日常清体力] " else "") + testImgPair(bmp, "step13_退出界面_cond.png", "step13_退出界面_click.png", sc, config, AnchorH.RIGHT, AnchorV.TOP)
            11 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testImgPair(bmp, "step17_治疗_cond.png", "step17_治疗_click.png", sc, config, AnchorH.RIGHT, AnchorV.CENTER)
            12 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testFreeHeal(bmp, sc, config, "12")
            13, 14 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            15 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testImgPair(bmp, "step21_退出治疗_cond.png", "step21_退出治疗_click.png", sc, config, AnchorH.RIGHT, AnchorV.TOP)
            else -> "未知普通步骤 $stepNum"
        }
    }

    private suspend fun testAdvancedStep(bmp: Bitmap, stepNum: Int, config: BotConfig): String {
        val sc = StepConfigManager.get(context, stepNum, ScriptMode.ADVANCED)
        return when (stepNum) {
            1 -> testMagnifier(bmp, sc, config)
            2 -> testImgPair(bmp, "step02_点击高级感染体_cond.jpg", "step02_点击高级感染体_click.jpg", sc, config, AnchorH.CENTER, AnchorV.CENTER)
            3 -> testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            4 -> {
                val mImg = matcher.findTemplateDetailed(bmp, "step04_集结感染体_cond.png", 1440, sc.roi.ifBlank { "30% 20% 70% 100%" }, sc.threshold, AnchorH.CENTER, AnchorV.CENTER)
                val mTxt = ocr.findTextInRegion(bmp, sc.keyword.ifBlank { "集结" }, sc.roi, AnchorH.CENTER, AnchorV.CENTER)
                val sStr = String.format(Locale.US, "%.2f", mImg?.score ?: 0.0)
                if (mImg != null && mImg.matched && mTxt != null) {
                    tapPoint(mTxt.x, mTxt.y, config)
                    "测04命中: 图=$sStr OCR=${mTxt.matchedText}"
                } else {
                    "测04未中: 图=$sStr(阈${sc.threshold}) OCR=${mTxt?.matchedText ?: "无"}"
                }
            }
            5 -> testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.CENTER)
            6 -> testQueuePopup(bmp, sc, config, "06")
            7 -> {
                val prefix = if (config.fullQueue) "[全队列跳过] " else ""
                prefix + testImgPair(bmp, "step07_选择凯莉队伍_cond.png", "step07_选择凯莉队伍_click.png", sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            }
            8 -> testMarchStep(bmp, 8, "step08_出征_cond.jpg", sc, config)
            9 -> testImgPair(bmp, "step09_判定撞车_cond.png", "step09_判定撞车_click.png", sc, config, AnchorH.CENTER, AnchorV.CENTER)
            10 -> testImgPair(bmp, "step10_返回重启_cond.png", "step10_返回重启_click.png", sc, config, AnchorH.LEFT, AnchorV.BOTTOM)
            11 -> {
                val prefix = if (!config.eatDrumstick) "[日常刷体] " else ""
                val (mUse, blueRatio) = findBlueUseButton(bmp, sc)
                val pctStr = String.format(Locale.US, "%.0f%%", blueRatio * 100.0)
                if (mUse != null) {
                    tapPoint(mUse.x, mUse.y, config)
                    "${prefix}测11命中: ${mUse.matchedText}(蓝$pctStr)"
                } else "${prefix}测11未中蓝[使用](蓝$pctStr)"
            }
            12 -> {
                val prefix = if (!config.eatDrumstick) "[日常清体力] " else ""
                val mTxt = ocr.findMultiplierTextInRegion(bmp, sc.keyword.ifBlank { "x1" }, sc.roi.ifBlank { "40% 30% 70% 40%" }, AnchorH.CENTER, AnchorV.CENTER)
                if (mTxt != null) {
                    tapPoint(mTxt.x, mTxt.y, config)
                    "${prefix}测12命中补满: ${mTxt.matchedText}"
                } else "${prefix}测12未识别到 x+数字"
            }
            13 -> (if (!config.eatDrumstick) "[日常清体力] " else "") + testImgPair(bmp, "step13_退出界面_cond.png", "step13_退出界面_click.png", sc, config, AnchorH.RIGHT, AnchorV.TOP)
            14 -> (if (!config.eatDrumstick) "[日常清体力] " else "") + testMarchStep(bmp, 14, "step14_出征_cond.jpg", sc, config)
            15 -> (if (!config.eatDrumstick) "[日常清体力] " else "") + testImgPair(bmp, "step15_判定撞车_cond.png", "step15_判定撞车_click.png", sc, config, AnchorH.CENTER, AnchorV.CENTER)
            16 -> (if (!config.eatDrumstick) "[日常清体力] " else "") + testImgPair(bmp, "step16_返回重启_cond.png", "step16_返回重启_click.png", sc, config, AnchorH.LEFT, AnchorV.BOTTOM)
            17 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testImgPair(bmp, "step17_治疗_cond.png", "step17_治疗_click.png", sc, config, AnchorH.RIGHT, AnchorV.CENTER)
            18 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testFreeHeal(bmp, sc, config, "18")
            19, 20 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            21 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testImgPair(bmp, "step21_退出治疗_cond.png", "step21_退出治疗_click.png", sc, config, AnchorH.RIGHT, AnchorV.TOP)
            else -> "未知高级步骤 $stepNum"
        }
    }

    private suspend fun testHornStep(bmp: Bitmap, stepNum: Int, config: BotConfig): String {
        val sc = StepConfigManager.get(context, stepNum, ScriptMode.HORN)
        return when (stepNum) {
            1 -> testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            2 -> {
                val m = matcher.findTemplateDetailed(bmp, "horn_step02_horn.png", 1440, sc.roi.ifBlank { null }, sc.threshold, AnchorH.CENTER, AnchorV.CENTER, extraWideScales = true)
                val sStr = String.format(Locale.US, "%.2f", m?.score ?: 0.0)
                if (m != null && m.matched) {
                    tapPoint(m.x, m.y, config)
                    "测02号角命中: 分=$sStr"
                } else "测02号角未中: 分=$sStr(阈${sc.threshold})"
            }
            3 -> {
                val m = matcher.findTemplateDetailed(bmp, "horn_step03_use.png", 1440, sc.roi.ifBlank { "5% 20% 95% 80%" }, sc.threshold, AnchorH.CENTER, AnchorV.CENTER, extraWideScales = true)
                val sStr = String.format(Locale.US, "%.2f", m?.score ?: 0.0)
                if (m != null && m.matched) {
                    tapPoint(m.x, m.y, config)
                    "测03使用命中: 分=$sStr"
                } else "测03使用未中: 分=$sStr(阈${sc.threshold})"
            }
            4 -> {
                val mImg = matcher.findTemplateDetailed(bmp, "step04_集结感染体_cond.png", 1440, sc.roi.ifBlank { "30% 20% 70% 100%" }, sc.threshold, AnchorH.CENTER, AnchorV.CENTER)
                val mTxt = ocr.findTextInRegion(bmp, sc.keyword.ifBlank { "集结" }, sc.roi.ifBlank { "30% 20% 70% 100%" }, AnchorH.CENTER, AnchorV.CENTER)
                val sStr = String.format(Locale.US, "%.2f", mImg?.score ?: 0.0)
                if (mImg != null && mImg.matched && mTxt != null) {
                    tapPoint(mTxt.x, mTxt.y, config)
                    "测04命中: 图=$sStr OCR=${mTxt.matchedText}"
                } else {
                    "测04未中: 图=$sStr(阈${sc.threshold}) OCR=${mTxt?.matchedText ?: "无"}"
                }
            }
            5 -> testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.CENTER)
            6 -> testQueuePopup(bmp, sc, config, "06")
            7 -> {
                val prefix = if (config.fullQueue) "[全队列跳过] " else ""
                prefix + testImgPair(bmp, "step07_选择凯莉队伍_cond.png", "step07_选择凯莉队伍_click.png", sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            }
            8 -> testMarchStep(bmp, 8, "step08_出征_cond.jpg", sc, config)
            9 -> {
                val prefix = if (!config.eatDrumstick) "[关闭啃鸡腿] " else ""
                val (mUse, blueRatio) = findBlueUseButton(bmp, sc)
                val pctStr = String.format(Locale.US, "%.0f%%", blueRatio * 100.0)
                if (mUse != null) {
                    tapPoint(mUse.x, mUse.y, config)
                    "${prefix}测09命中: ${mUse.matchedText}(蓝$pctStr)"
                } else "${prefix}测09未中蓝[使用](蓝$pctStr)"
            }
            10 -> {
                val prefix = if (!config.eatDrumstick) "[关闭啃鸡腿] " else ""
                val mTxt = ocr.findMultiplierTextInRegion(bmp, sc.keyword.ifBlank { "x1" }, sc.roi.ifBlank { "40% 30% 70% 40%" }, AnchorH.CENTER, AnchorV.CENTER)
                if (mTxt != null) {
                    tapPoint(mTxt.x, mTxt.y, config)
                    "${prefix}测10命中补满: ${mTxt.matchedText}"
                } else "${prefix}测10未识别到 x+数字"
            }
            11 -> (if (!config.eatDrumstick) "[关闭啃鸡腿] " else "") + testImgPair(bmp, "step13_退出界面_cond.png", "step13_退出界面_click.png", sc, config, AnchorH.RIGHT, AnchorV.TOP)
            12 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testImgPair(bmp, "step17_治疗_cond.png", "step17_治疗_click.png", sc, config, AnchorH.RIGHT, AnchorV.CENTER)
            13 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testFreeHeal(bmp, sc, config, "13")
            14, 15 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testOcrOnly(bmp, sc, config, AnchorH.CENTER, AnchorV.BOTTOM)
            16 -> (if (!config.autoHeal) "[关闭治疗] " else "") + testImgPair(bmp, "step21_退出治疗_cond.png", "step21_退出治疗_click.png", sc, config, AnchorH.RIGHT, AnchorV.TOP)
            else -> "未知刷号角步骤 $stepNum"
        }
    }

    private fun testMagnifier(bmp: Bitmap, sc: StepConfig, config: BotConfig): String {
        val m = matcher.findTemplateDetailed(
            bmp, "step01_点击放大镜_cond.png", 900, sc.roi.ifBlank { "0% 30% 20% 80%" },
            sc.threshold, AnchorH.LEFT, AnchorV.CENTER, extraWideScales = true
        )
        val sStr = String.format(Locale.US, "%.2f", m?.score ?: 0.0)
        return if (m != null && m.matched) {
            tapPoint(m.x, m.y, config)
            "测01放大镜命中: 分=$sStr"
        } else "测01放大镜未中: 分=$sStr(阈${sc.threshold})"
    }

    private suspend fun testQueuePopup(bmp: Bitmap, sc: StepConfig, config: BotConfig, tag: String): String {
        val prefix = if (config.queueMax6) "[6队列跳过] " else ""
        val mTitle = ocr.findTextInRegion(bmp, sc.keyword.ifBlank { "行军队列" }, "20% 24% 80% 42%", AnchorH.CENTER, AnchorV.CENTER)
        val mImg = matcher.findTemplateDetailed(bmp, "step06_判定队列_cond.png", 1440, sc.roi, sc.threshold, AnchorH.CENTER, AnchorV.CENTER)
        val sStr = String.format(Locale.US, "%.2f", mImg?.score ?: 0.0)
        return if (mTitle != null && mImg != null && mImg.matched) {
            tapPoint(mImg.x, mImg.y, config)
            "${prefix}测${tag}命中满队列! 图=$sStr"
        } else "${prefix}测${tag}未触发(正常): 图=$sStr 弹窗=${mTitle?.matchedText ?: "无"}"
    }

    private fun testFreeHeal(bmp: Bitmap, sc: StepConfig, config: BotConfig, tag: String): String {
        val mImg = matcher.findTemplateDetailed(bmp, "step18_免费治疗_cond.png", 1440, sc.roi, sc.threshold, AnchorH.CENTER, AnchorV.BOTTOM)
        val sStr = String.format(Locale.US, "%.2f", mImg?.score ?: 0.0)
        return if (mImg != null && mImg.matched) {
            tapPoint(mImg.x, mImg.y, config)
            "测${tag}命中: 图=$sStr"
        } else "测${tag}未中: 图=$sStr(阈${sc.threshold})"
    }

    private suspend fun testMarchStep(
        bmp: Bitmap, stepNum: Int, avatarFile: String, sc: StepConfig, config: BotConfig
    ): String {
        val tag = String.format(Locale.US, "%02d", stepNum)
        return if (config.fullQueue) {
            val m = findAndClickMarchButton(bmp, sc, config)
            if (m != null) "测${tag}(全队列)命中: ${m.matchedText}"
            else "测${tag}(全队列)未中: 未识别到出征"
        } else {
            val mImg = matcher.findTemplateDetailed(bmp, avatarFile, 1440, "4% 13.6% 95.8% 39.8%", sc.threshold, AnchorH.CENTER, AnchorV.TOP)
            val sStr = String.format(Locale.US, "%.2f", mImg?.score ?: 0.0)
            if (mImg != null && mImg.matched) {
                val m = findAndClickMarchButton(bmp, sc, config)
                if (m != null) "测${tag}(省体力)命中: 头像=$sStr ${m.matchedText}"
                else "测${tag}(省体力)未中: 头像=$sStr 出征=无"
            } else "测${tag}(省体力)未中: 头像=$sStr(阈${sc.threshold})"
        }
    }

    private fun testImgPair(
        bmp: Bitmap, condF: String, clickF: String, sc: StepConfig, cfg: BotConfig,
        anchorH: AnchorH, anchorV: AnchorV
    ): String {
        val m = matcher.findTemplateDetailed(bmp, condF, 1440, sc.roi, sc.threshold, anchorH, anchorV)
        val sStr = String.format(Locale.US, "%.2f", m?.score ?: 0.0)
        return if (m != null && m.matched) {
            val mClick = matcher.findTemplate(bmp, clickF, 1440, sc.roi, sc.threshold, anchorH, anchorV) ?: m
            tapPoint(mClick.x, mClick.y, cfg)
            "测${sc.stepNum}命中: 分=$sStr"
        } else "测${sc.stepNum}未中: 分=$sStr(阈${sc.threshold})"
    }

    private suspend fun testOcrOnly(
        bmp: Bitmap, sc: StepConfig, cfg: BotConfig,
        anchorH: AnchorH, anchorV: AnchorV
    ): String {
        val m = ocr.findTextInRegion(bmp, sc.keyword, sc.roi, anchorH, anchorV)
        return if (m != null) {
            tapPoint(m.x, m.y, cfg)
            "测${sc.stepNum}命中: ${m.matchedText}"
        } else "测${sc.stepNum}未识别到[${sc.keyword}]"
    }

    private suspend fun waitBeforeStep(seconds: Double, config: BotConfig) {
        if (seconds <= 0.0) return
        val baseMs = (seconds * 1000).toLong()
        val extra = if (config.randomOffset) Random.nextLong(30L, 120L) else 0L
        delay(baseMs + extra)
    }

    private fun tapPoint(x: Int, y: Int, config: BotConfig) {
        lastTapCountInCycle++
        AutoClickAccessibilityService.instance?.performTap(x, y, config.randomOffset)
    }

    /** 撞车弹窗双保险：先识图，未中则用 OCR 兜底识别「确定 / 确认」 */
    private suspend fun clickCrashPopupStep(
        sc: StepConfig,
        condImg: String,
        clickImg: String,
        config: BotConfig
    ): Boolean {
        if (!sc.enabled) return false
        waitBeforeStep(sc.preDelaySec, config)
        val bmp = screenProvider() ?: return false
        val roi = sc.roi.ifBlank { "10% 45% 60% 70%" }
        val mCond = matcher.findTemplate(bmp, condImg, 1440, roi, sc.threshold, AnchorH.CENTER, AnchorV.CENTER)
        if (mCond != null) {
            val mClick = matcher.findTemplate(bmp, clickImg, 1440, roi, sc.threshold, AnchorH.CENTER, AnchorV.CENTER) ?: mCond
            statusCallback(sc.name, successMarchCount)
            tapPoint(mClick.x, mClick.y, config)
            return true
        }
        val mOcr = ocr.findTextInRegion(bmp, "确定", "15% 45% 85% 75%", AnchorH.CENTER, AnchorV.CENTER)
            ?: ocr.findTextInRegion(bmp, "确认", "15% 45% 85% 75%", AnchorH.CENTER, AnchorV.CENTER)
        if (mOcr != null) {
            statusCallback("${sc.name}(OCR:${mOcr.matchedText})", successMarchCount)
            tapPoint(mOcr.x, mOcr.y, config)
            return true
        }
        return false
    }

    /** 定期自检（每5次成功发车或每5分钟）：若未处于世界大地图则自动触发脱困 */
    private suspend fun runPeriodicSelfCheck(config: BotConfig) {
        val bmp = screenProvider() ?: return
        val s1 = StepConfigManager.get(context, 1, ScriptMode.ADVANCED)
        val hasMagnifier = matcher.findTemplate(
            bmp, "step01_点击放大镜_cond.png", 900,
            s1.roi.ifBlank { "0% 30% 20% 80%" }, s1.threshold,
            AnchorH.LEFT, AnchorV.CENTER, extraWideScales = true
        ) != null
        if (hasMagnifier) {
            statusCallback("定期自检正常(大地图)", successMarchCount)
        } else {
            runAntiStuckRecovery(config, "定期自检脱困")
        }
    }

    /** 若当前界面存在左下角返回箭头（编队页/聊天页通用），直接点击返回大地图 */
    private suspend fun tryClickReturnArrow(config: BotConfig, reason: String): Boolean {
        val bmp = screenProvider() ?: return false
        val mRet = matcher.findTemplate(bmp, "step10_返回重启_cond.png", 1440, "0% 70% 25% 100%", 0.82, AnchorH.LEFT, AnchorV.BOTTOM)
        if (mRet != null) {
            statusCallback("$reason: 点返回箭头", successMarchCount)
            tapPoint(mRet.x, mRet.y, config)
            waitBeforeStep(0.6, config)
            return true
        }
        return false
    }

    /** 全局防卡死脱困：退出聊天 / 关撞车弹窗 / 点返回或叉号 / 兜底点击原初放大镜安全位置(7.2%, 52.7%) */
    private suspend fun runAntiStuckRecovery(config: BotConfig, reason: String) {
        val bmp = screenProvider() ?: return
        val rt = RemoteConfigManager.getRuntimeSettings(context)
        val recWait = rt.recoveryWaitSec.coerceIn(0.2, 5.0)

        // 1. 检测是否误进聊天界面（“发送”按钮位于右侧中下部 70%~100% x, 70%~90% y）
        val mSend = ocr.findTextInRegion(bmp, "发送", "70% 70% 100% 90%", AnchorH.RIGHT, AnchorV.BOTTOM)
        if (mSend != null) {
            val mChatRet = matcher.findTemplate(bmp, "step10_返回重启_cond.png", 1440, "0% 70% 25% 100%", 0.80, AnchorH.LEFT, AnchorV.BOTTOM)
            if (mChatRet != null) {
                statusCallback("$reason: 点左下返回退出聊天", successMarchCount)
                tapPoint(mChatRet.x, mChatRet.y, config)
            } else {
                // 聊天页左下角返回箭头固定相对位兜底，避免误触发系统退出游戏弹窗
                val chatRetPt = ScreenAdapter.mapPoint(130.0, 2340.0, bmp.width, bmp.height, AnchorH.LEFT, AnchorV.BOTTOM)
                statusCallback("$reason: 坐标点返回退出聊天", successMarchCount)
                tapPoint(chatRetPt.first, chatRetPt.second, config)
            }
            waitBeforeStep(recWait, config)
            return
        }

        // 2. 检测弹窗（默认 OCR 纯文字识别“取消”，避免误点确定消耗资源）
        val popupKw = rt.recoveryPopupKeyword.ifBlank { "取消" }
        val mPopup = ocr.findTextInRegion(bmp, popupKw, "15% 45% 85% 75%", AnchorH.CENTER, AnchorV.CENTER)
        if (mPopup != null) {
            statusCallback("$reason: 点弹窗(${mPopup.matchedText})", successMarchCount)
            tapPoint(mPopup.x, mPopup.y, config)
            waitBeforeStep(recWait, config)
            return
        }

        // 3. 检测左下角返回箭头（编队页/聊天页等通用）或右上角关闭叉号
        val mRet = matcher.findTemplate(bmp, "step10_返回重启_cond.png", 1440, "0% 70% 25% 100%", 0.82, AnchorH.LEFT, AnchorV.BOTTOM)
        if (mRet != null) {
            statusCallback("$reason: 点返回箭头", successMarchCount)
            tapPoint(mRet.x, mRet.y, config)
            waitBeforeStep(recWait, config)
            return
        }
        val mClose = matcher.findTemplate(bmp, "step13_退出界面_cond.png", 1440, "80% 0% 100% 35%", 0.82, AnchorH.RIGHT, AnchorV.TOP)
            ?: matcher.findTemplate(bmp, "step21_退出治疗_cond.png", 1440, "80% 0% 100% 50%", 0.82, AnchorH.RIGHT, AnchorV.TOP)
        if (mClose != null) {
            statusCallback("$reason: 点右上关闭", successMarchCount)
            tapPoint(mClose.x, mClose.y, config)
            waitBeforeStep(recWait, config)
            return
        }

        // 4. 其余步骤均无效时，直接点击原初第一步放大镜安全位置（可在 app_config.json 中调整）
        val safePt = ScreenAdapter.mapPoint(rt.safeSpotX, rt.safeSpotY, bmp.width, bmp.height, AnchorH.LEFT, AnchorV.CENTER)
        statusCallback("$reason: 兜底点放大镜安全位", successMarchCount)
        tapPoint(safePt.first, safePt.second, config)
        waitBeforeStep(recWait, config)
    }

    private suspend fun clickTextStep(
        sc: StepConfig, config: BotConfig,
        anchorH: AnchorH = AnchorH.CENTER, anchorV: AnchorV = AnchorV.CENTER
    ): Boolean {
        if (!sc.enabled) return false
        waitBeforeStep(sc.preDelaySec, config)
        val bmp = screenProvider() ?: return false
        val match = ocr.findTextInRegion(bmp, sc.keyword, sc.roi, anchorH, anchorV)
        if (match != null) {
            statusCallback("${sc.name} (${match.matchedText})", successMarchCount)
            tapPoint(match.x, match.y, config)
            return true
        }
        return false
    }

    private suspend fun clickImageStep(
        sc: StepConfig,
        condFile: String,
        clickFile: String,
        clickRoiOverride: String? = null,
        config: BotConfig,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER
    ): Boolean {
        if (!sc.enabled) return false
        waitBeforeStep(sc.preDelaySec, config)
        val bmp = screenProvider() ?: return false
        val mCond = matcher.findTemplate(bmp, condFile, 1440, sc.roi, sc.threshold, anchorH, anchorV)
        if (mCond != null) {
            val mClick = matcher.findTemplate(bmp, clickFile, 1440, clickRoiOverride ?: sc.roi, sc.threshold, anchorH, anchorV) ?: mCond
            statusCallback(sc.name, successMarchCount)
            tapPoint(mClick.x, mClick.y, config)
            return true
        }
        return false
    }

    // ==================== 普通感染体 15 步流程 ====================
    private suspend fun runNormalCycle(config: BotConfig) {
        var step7RetryCount = 0

        // N01: 识图点击放大镜
        val s1 = StepConfigManager.get(context, 1, ScriptMode.NORMAL)
        if (s1.enabled) {
            waitBeforeStep(s1.preDelaySec, config)
            val bmp1 = screenProvider()
            if (bmp1 != null) {
                val m1 = matcher.findTemplate(
                    bmp1, "step01_点击放大镜_cond.png", 900,
                    s1.roi.ifBlank { "0% 30% 20% 80%" }, s1.threshold,
                    AnchorH.LEFT, AnchorV.CENTER, extraWideScales = true
                )
                if (m1 != null) {
                    statusCallback(s1.name, successMarchCount)
                    tapPoint(m1.x, m1.y, config)
                }
            }
        }

        // N02: 选择普通感染体
        clickImageStep(StepConfigManager.get(context, 2, ScriptMode.NORMAL), "normal_step02_cond.png", "normal_step02_click.png", null, config, AnchorH.CENTER, AnchorV.CENTER)

        // N03 & N04: 搜索 -> 攻击感染体（04 失败时返回 03 重试，单次循环最多 3 次）
        val s3 = StepConfigManager.get(context, 3, ScriptMode.NORMAL)
        val s4 = StepConfigManager.get(context, 4, ScriptMode.NORMAL)
        var step4RetryCount = 0
        while (isRunning) {
            clickTextStep(s3, config, AnchorH.CENTER, AnchorV.BOTTOM)
            if (!s4.enabled) break

            val hit4 = clickTextStep(s4, config, AnchorH.CENTER, AnchorV.CENTER)
            if (hit4) {
                break
            } else {
                val maxS4 = RemoteConfigManager.getRuntimeSettings(context).step4MaxRetries.coerceIn(0, 10)
                step4RetryCount++
                if (step4RetryCount <= maxS4) {
                    statusCallback("04 未找到攻击，回03重试 ($step4RetryCount/$maxS4)", successMarchCount)
                    continue
                } else {
                    statusCallback("04 重试${maxS4}次失败，回01重启", successMarchCount)
                    return
                }
            }
        }

        // N05: 判定队列 (防误触)
        val s5 = StepConfigManager.get(context, 5, ScriptMode.NORMAL)
        if (!config.queueMax6 && s5.enabled) {
            waitBeforeStep(s5.preDelaySec, config)
            val bmp5 = screenProvider()
            if (bmp5 != null) {
                val hasQueueTitle = ocr.findTextInRegion(bmp5, s5.keyword.ifBlank { "行军队列" }, "20% 24% 80% 42%", AnchorH.CENTER, AnchorV.CENTER) != null
                val mClose = if (hasQueueTitle) {
                    matcher.findTemplate(bmp5, "step06_判定队列_cond.png", 1440, s5.roi, s5.threshold, AnchorH.CENTER, AnchorV.CENTER)
                } else null
                if (hasQueueTitle && mClose != null) {
                    val mClick = matcher.findTemplate(bmp5, "step06_判定队列_click.png", 1440, s5.roi, s5.threshold, AnchorH.CENTER, AnchorV.CENTER) ?: mClose
                    statusCallback("05 确认满队列，关闭返回", successMarchCount)
                    tapPoint(mClick.x, mClick.y, config)
                    waitBeforeStep(1.0, config)
                    return
                }
            }
        }

        // N06 & N07: 选凯莉 + 出征（6、7 来回选择限制 15 次后返回重启）
        val s6 = StepConfigManager.get(context, 6, ScriptMode.NORMAL)
        val s7 = StepConfigManager.get(context, 7, ScriptMode.NORMAL)
        var firstMarched = false
        if (!config.fullQueue) {
            while (isRunning) {
                val picked = clickImageStep(s6, "step07_选择凯莉队伍_cond.png", "step07_选择凯莉队伍_click.png", "0% 70% 100% 90%", config, AnchorH.CENTER, AnchorV.BOTTOM)
                if (!picked) {
                    tryClickReturnArrow(config, "06 未找到凯莉编队")
                    return
                }

                if (s7.enabled) {
                    waitBeforeStep(s7.preDelaySec, config)
                    val bmp7 = screenProvider() ?: return
                    val hasKaili = matcher.findTemplate(bmp7, "step08_出征_cond.jpg", 1440, "4% 13.6% 95.8% 39.8%", s7.threshold, AnchorH.CENTER, AnchorV.TOP) != null
                    if (hasKaili) {
                        val m7 = findAndClickMarchButton(bmp7, s7, config)
                        if (m7 != null) {
                            firstMarched = true
                            statusCallback("07 出征 (${m7.matchedText})", successMarchCount)
                        } else {
                            statusCallback("07 头像命中但未识别到出征", successMarchCount)
                            tryClickReturnArrow(config, "07 未识别到出征")
                            return
                        }
                        break
                    } else {
                        step7RetryCount++
                        if (step7RetryCount <= 15) {
                            statusCallback("07 非凯莉，回06重选 ($step7RetryCount/15)", successMarchCount)
                            continue
                        } else {
                            statusCallback("07 满15次，返回重启", successMarchCount)
                            val retBmp = screenProvider()
                            if (retBmp != null) {
                                val mRet = matcher.findTemplate(retBmp, "step10_返回重启_cond.png", 1440, "0% 70% 20% 100%", 0.80, AnchorH.LEFT, AnchorV.BOTTOM)
                                if (mRet != null) tapPoint(mRet.x, mRet.y, config)
                            }
                            waitBeforeStep(0.5, config)
                            return
                        }
                    }
                } else break
            }
        } else {
            if (s7.enabled) {
                waitBeforeStep(s7.preDelaySec, config)
                var clicked7: TextMatch? = null
                for (attempt in 1..3) {
                    val bmp7 = screenProvider() ?: break
                    clicked7 = findAndClickMarchButton(bmp7, s7, config)
                    if (clicked7 != null) break
                    if (attempt < 3) delay(400)
                }
                if (clicked7 != null) {
                    firstMarched = true
                    statusCallback("07 全队列出征 (${clicked7.matchedText})", successMarchCount)
                } else {
                    statusCallback("07 未找到出征，返回重启", successMarchCount)
                    tryClickReturnArrow(config, "07 全队列未找到出征")
                    return
                }
            }
        }

        // N08 ~ N10: 啃鸡腿（开启=自动补体力并再点一次出征；关闭=日常刷体/体力清空为止）
        val s8 = StepConfigManager.get(context, 8, ScriptMode.NORMAL)
        if (config.eatDrumstick) {
            if (s8.enabled) {
                waitBeforeStep(s8.preDelaySec, config)
                val bmp8 = screenProvider() ?: return
                val (mUse8, _) = findBlueUseButton(bmp8, s8)
                if (mUse8 != null) {
                    // 弹出了补体力弹窗，说明 07 未实际发车，先补体力再出征
                    statusCallback("${s8.name} (${mUse8.matchedText})", successMarchCount)
                    tapPoint(mUse8.x, mUse8.y, config)
                } else {
                    if (firstMarched) {
                        recordSuccessfulMarch(config, "出征成功 +1")
                    }
                    return
                }
            }

            val s9 = StepConfigManager.get(context, 9, ScriptMode.NORMAL)
            if (s9.enabled) {
                waitBeforeStep(s9.preDelaySec, config)
                val bmp9 = screenProvider()
                if (bmp9 != null) {
                    val m9 = ocr.findMultiplierTextInRegion(bmp9, s9.keyword.ifBlank { "x1" }, s9.roi.ifBlank { "40% 30% 70% 40%" }, AnchorH.CENTER, AnchorV.CENTER)
                    if (m9 != null) {
                        statusCallback("${s9.name} (${m9.matchedText})", successMarchCount)
                        tapPoint(m9.x, m9.y, config)
                    }
                }
            }
            if (clickImageStep(StepConfigManager.get(context, 10, ScriptMode.NORMAL), "step13_退出界面_cond.png", "step13_退出界面_click.png", null, config, AnchorH.RIGHT, AnchorV.TOP)) {
                if (s7.enabled) {
                    waitBeforeStep(1.0, config)
                    val bmpRe = screenProvider()
                    if (bmpRe != null) {
                        val canMarch = config.fullQueue ||
                            matcher.findTemplate(bmpRe, "step08_出征_cond.jpg", 1440, "4% 13.6% 95.8% 39.8%", s7.threshold, AnchorH.CENTER, AnchorV.TOP) != null
                        if (canMarch) {
                            val mRe = findAndClickMarchButton(bmpRe, s7, config)
                            if (mRe != null) {
                                if (recordSuccessfulMarch(config, "07 补体力再出征成功 (${mRe.matchedText})")) return
                            }
                        }
                    }
                }
            }
        } else if (firstMarched) {
            waitBeforeStep(0.5, config)
            val bmpChk = screenProvider()
            val poppedStamina = if (bmpChk != null) findBlueUseButton(bmpChk, s8).first != null else false
            if (!poppedStamina) {
                if (recordSuccessfulMarch(config, "出征成功 +1")) return
            }
        }

        // N11 ~ N15: 治疗流程（受自动治疗开关控制）
        if (config.autoHeal) {
            clickImageStep(StepConfigManager.get(context, 11, ScriptMode.NORMAL), "step17_治疗_cond.png", "step17_治疗_click.png", "70% 50% 100% 100%", config, AnchorH.RIGHT, AnchorV.CENTER)

            val s12 = StepConfigManager.get(context, 12, ScriptMode.NORMAL)
            if (s12.enabled) {
                waitBeforeStep(s12.preDelaySec, config)
                val bmp12 = screenProvider()
                if (bmp12 != null) {
                    val m12 = matcher.findTemplate(bmp12, "step18_免费治疗_cond.png", 1440, s12.roi, s12.threshold, AnchorH.CENTER, AnchorV.BOTTOM)
                    if (m12 != null) {
                        statusCallback(s12.name, successMarchCount)
                        tapPoint(m12.x, m12.y, config)
                    }
                }
            }

            clickTextStep(StepConfigManager.get(context, 13, ScriptMode.NORMAL), config, AnchorH.CENTER, AnchorV.BOTTOM)
            clickTextStep(StepConfigManager.get(context, 14, ScriptMode.NORMAL), config, AnchorH.CENTER, AnchorV.BOTTOM)
            clickImageStep(StepConfigManager.get(context, 15, ScriptMode.NORMAL), "step21_退出治疗_cond.png", "step21_退出治疗_click.png", null, config, AnchorH.RIGHT, AnchorV.TOP)
        }
    }

    // ==================== 高级感染体 21 步流程 ====================
    private suspend fun runAdvancedCycle(config: BotConfig) {
        var step8RetryCount = 0

        val s1 = StepConfigManager.get(context, 1, ScriptMode.ADVANCED)
        if (s1.enabled) {
            waitBeforeStep(s1.preDelaySec, config)
            val bmp1 = screenProvider()
            if (bmp1 != null) {
                val m1 = matcher.findTemplate(
                    bmp1, "step01_点击放大镜_cond.png", 900,
                    s1.roi.ifBlank { "0% 30% 20% 80%" }, s1.threshold,
                    AnchorH.LEFT, AnchorV.CENTER, extraWideScales = true
                )
                if (m1 != null) {
                    statusCallback(s1.name, successMarchCount)
                    tapPoint(m1.x, m1.y, config)
                }
            }
        }

        clickImageStep(StepConfigManager.get(context, 2, ScriptMode.ADVANCED), "step02_点击高级感染体_cond.jpg", "step02_点击高级感染体_click.jpg", null, config, AnchorH.CENTER, AnchorV.CENTER)
        // A03 & A04: 搜索 -> 集结感染体（04 找不到图/字时返回 03 重试，单次循环最多 3 次）
        val s3 = StepConfigManager.get(context, 3, ScriptMode.ADVANCED)
        val s4 = StepConfigManager.get(context, 4, ScriptMode.ADVANCED)
        var step4RetryCount = 0
        while (isRunning) {
            clickTextStep(s3, config, AnchorH.CENTER, AnchorV.BOTTOM)
            if (!s4.enabled) break

            waitBeforeStep(s4.preDelaySec, config)
            val bmp4 = screenProvider() ?: return
            val hasImg4 = matcher.findTemplate(
                bmp4, "step04_集结感染体_cond.png", 1440,
                s4.roi.ifBlank { "30% 20% 70% 100%" }, s4.threshold,
                AnchorH.CENTER, AnchorV.CENTER
            ) != null
            val match4 = if (hasImg4) {
                ocr.findTextInRegion(bmp4, s4.keyword.ifBlank { "集结" }, s4.roi, AnchorH.CENTER, AnchorV.CENTER)
            } else null

            if (hasImg4 && match4 != null) {
                statusCallback("${s4.name} (${match4.matchedText})", successMarchCount)
                tapPoint(match4.x, match4.y, config)
                break
            } else {
                val maxS4 = RemoteConfigManager.getRuntimeSettings(context).step4MaxRetries.coerceIn(0, 10)
                step4RetryCount++
                if (step4RetryCount <= maxS4) {
                    statusCallback("04 未找到集结，回03重试 ($step4RetryCount/$maxS4)", successMarchCount)
                    continue
                } else {
                    statusCallback("04 重试${maxS4}次失败，回01重启", successMarchCount)
                    return
                }
            }
        }

        clickTextStep(StepConfigManager.get(context, 5, ScriptMode.ADVANCED), config, AnchorH.CENTER, AnchorV.CENTER)

        val s6 = StepConfigManager.get(context, 6, ScriptMode.ADVANCED)
        if (!config.queueMax6 && s6.enabled) {
            waitBeforeStep(s6.preDelaySec, config)
            val bmp6 = screenProvider()
            if (bmp6 != null) {
                val hasQueueTitle = ocr.findTextInRegion(bmp6, s6.keyword.ifBlank { "行军队列" }, "20% 24% 80% 42%", AnchorH.CENTER, AnchorV.CENTER) != null
                val mClose = if (hasQueueTitle) {
                    matcher.findTemplate(bmp6, "step06_判定队列_cond.png", 1440, s6.roi, s6.threshold, AnchorH.CENTER, AnchorV.CENTER)
                } else null

                if (hasQueueTitle && mClose != null) {
                    val mClick = matcher.findTemplate(bmp6, "step06_判定队列_click.png", 1440, s6.roi, s6.threshold, AnchorH.CENTER, AnchorV.CENTER) ?: mClose
                    statusCallback("06 确认满队列，关闭返回", successMarchCount)
                    tapPoint(mClick.x, mClick.y, config)
                    waitBeforeStep(1.0, config)
                    return
                }
            }
        }

        val s7 = StepConfigManager.get(context, 7, ScriptMode.ADVANCED)
        val s8 = StepConfigManager.get(context, 8, ScriptMode.ADVANCED)
        var firstMarched = false
        if (!config.fullQueue) {
            while (isRunning) {
                val picked = clickImageStep(s7, "step07_选择凯莉队伍_cond.png", "step07_选择凯莉队伍_click.png", "0% 70% 100% 90%", config, AnchorH.CENTER, AnchorV.BOTTOM)
                if (!picked) {
                    tryClickReturnArrow(config, "07 未找到凯莉编队")
                    return
                }

                if (s8.enabled) {
                    waitBeforeStep(s8.preDelaySec, config)
                    val bmp8 = screenProvider() ?: return
                    val hasKaili = matcher.findTemplate(bmp8, "step08_出征_cond.jpg", 1440, "4% 13.6% 95.8% 39.8%", s8.threshold, AnchorH.CENTER, AnchorV.TOP) != null
                    if (hasKaili) {
                        val m8 = findAndClickMarchButton(bmp8, s8, config)
                        if (m8 != null) {
                            firstMarched = true
                            statusCallback("08 出征 (${m8.matchedText})", successMarchCount)
                        } else {
                            statusCallback("08 头像命中但未识别到出征", successMarchCount)
                            tryClickReturnArrow(config, "08 未识别到出征")
                            return
                        }
                        break
                    } else {
                        step8RetryCount++
                        if (step8RetryCount <= 10) {
                            statusCallback("08 非凯莉，回07重选 ($step8RetryCount/10)", successMarchCount)
                            continue
                        } else {
                            statusCallback("08 满10次，进入返回重启", successMarchCount)
                            break
                        }
                    }
                } else break
            }
        } else {
            if (s8.enabled) {
                waitBeforeStep(s8.preDelaySec, config)
                var clicked8: TextMatch? = null
                for (attempt in 1..3) {
                    val bmp8 = screenProvider() ?: break
                    clicked8 = findAndClickMarchButton(bmp8, s8, config)
                    if (clicked8 != null) break
                    if (attempt < 3) delay(400)
                }
                if (clicked8 != null) {
                    firstMarched = true
                    statusCallback("08 全队列出征 (${clicked8.matchedText})", successMarchCount)
                } else {
                    statusCallback("08 未找到出征，返回重启", successMarchCount)
                    tryClickReturnArrow(config, "08 全队列未找到出征")
                    return
                }
            }
        }

        val hitCrash9 = clickCrashPopupStep(StepConfigManager.get(context, 9, ScriptMode.ADVANCED), "step09_判定撞车_cond.png", "step09_判定撞车_click.png", config)
        val hitRet10 = clickImageStep(StepConfigManager.get(context, 10, ScriptMode.ADVANCED), "step10_返回重启_cond.png", "step10_返回重启_click.png", null, config, AnchorH.LEFT, AnchorV.BOTTOM)
        if (hitCrash9 || hitRet10) {
            firstMarched = false
            if (hitRet10) {
                statusCallback("撞车返回重启(不计发车)", successMarchCount)
                waitBeforeStep(0.5, config)
                return
            }
        }

        val s11 = StepConfigManager.get(context, 11, ScriptMode.ADVANCED)
        if (config.eatDrumstick) {
            if (s11.enabled) {
                waitBeforeStep(s11.preDelaySec, config)
                val bmp11 = screenProvider() ?: return
                val (mUse11, _) = findBlueUseButton(bmp11, s11)
                if (mUse11 != null) {
                    // 弹出了补体力弹窗，说明 08 未实际发车，先补体力再出征
                    statusCallback("${s11.name} (${mUse11.matchedText})", successMarchCount)
                    tapPoint(mUse11.x, mUse11.y, config)
                } else {
                    if (firstMarched) {
                        recordSuccessfulMarch(config, "出征成功 +1")
                    }
                    return
                }
            }

            val s12 = StepConfigManager.get(context, 12, ScriptMode.ADVANCED)
            if (s12.enabled) {
                waitBeforeStep(s12.preDelaySec, config)
                val bmp12 = screenProvider()
                if (bmp12 != null) {
                    val m12 = ocr.findMultiplierTextInRegion(bmp12, s12.keyword.ifBlank { "x1" }, s12.roi.ifBlank { "40% 30% 70% 40%" }, AnchorH.CENTER, AnchorV.CENTER)
                    if (m12 != null) {
                        statusCallback("${s12.name} (${m12.matchedText})", successMarchCount)
                        tapPoint(m12.x, m12.y, config)
                    }
                }
            }
            clickImageStep(StepConfigManager.get(context, 13, ScriptMode.ADVANCED), "step13_退出界面_cond.png", "step13_退出界面_click.png", null, config, AnchorH.RIGHT, AnchorV.TOP)

            val s14 = StepConfigManager.get(context, 14, ScriptMode.ADVANCED)
            var secondMarched = false
            if (s14.enabled) {
                waitBeforeStep(s14.preDelaySec, config)
                if (!config.fullQueue) {
                    val bmp14 = screenProvider() ?: return
                    val hasKaili14 = matcher.findTemplate(bmp14, "step14_出征_cond.jpg", 1440, "4% 13.6% 95.8% 39.8%", s14.threshold, AnchorH.CENTER, AnchorV.TOP) != null
                    if (hasKaili14) {
                        val m14 = findAndClickMarchButton(bmp14, s14, config)
                        if (m14 != null) {
                            secondMarched = true
                            statusCallback("14 再次出征 (${m14.matchedText})", successMarchCount)
                        }
                    }
                } else {
                    var clicked14: TextMatch? = null
                    for (attempt in 1..3) {
                        val bmp14 = screenProvider() ?: break
                        clicked14 = findAndClickMarchButton(bmp14, s14, config)
                        if (clicked14 != null) break
                        if (attempt < 3) delay(400)
                    }
                    if (clicked14 != null) {
                        secondMarched = true
                        statusCallback("14 全队列再出征 (${clicked14.matchedText})", successMarchCount)
                    } else {
                        statusCallback("14 未找到出征，返回重启", successMarchCount)
                        tryClickReturnArrow(config, "14 全队列未找到出征")
                        return
                    }
                }
            }

            val hitCrash15 = clickCrashPopupStep(StepConfigManager.get(context, 15, ScriptMode.ADVANCED), "step15_判定撞车_cond.png", "step15_判定撞车_click.png", config)
            val hitRet16 = clickImageStep(StepConfigManager.get(context, 16, ScriptMode.ADVANCED), "step16_返回重启_cond.png", "step16_返回重启_click.png", null, config, AnchorH.LEFT, AnchorV.BOTTOM)
            if (hitCrash15 || hitRet16) {
                secondMarched = false
                if (hitRet16) {
                    statusCallback("撞车返回重启(不计发车)", successMarchCount)
                    waitBeforeStep(1.0, config)
                    return
                }
            }
            if (secondMarched) {
                if (recordSuccessfulMarch(config, "补体力再出征成功 +1")) return
            }
        } else if (firstMarched) {
            waitBeforeStep(0.5, config)
            val bmpChk = screenProvider()
            val poppedStamina = if (bmpChk != null) findBlueUseButton(bmpChk, s11).first != null else false
            if (!poppedStamina) {
                if (recordSuccessfulMarch(config, "出征成功 +1")) return
            }
        }

        if (config.autoHeal) {
            clickImageStep(StepConfigManager.get(context, 17, ScriptMode.ADVANCED), "step17_治疗_cond.png", "step17_治疗_click.png", "70% 50% 100% 100%", config, AnchorH.RIGHT, AnchorV.CENTER)

            val s18 = StepConfigManager.get(context, 18, ScriptMode.ADVANCED)
            if (s18.enabled) {
                waitBeforeStep(s18.preDelaySec, config)
                val bmp18 = screenProvider()
                if (bmp18 != null) {
                    val m18 = matcher.findTemplate(bmp18, "step18_免费治疗_cond.png", 1440, s18.roi, s18.threshold, AnchorH.CENTER, AnchorV.BOTTOM)
                    if (m18 != null) {
                        statusCallback(s18.name, successMarchCount)
                        tapPoint(m18.x, m18.y, config)
                    }
                }
            }

            clickTextStep(StepConfigManager.get(context, 19, ScriptMode.ADVANCED), config, AnchorH.CENTER, AnchorV.BOTTOM)
            clickTextStep(StepConfigManager.get(context, 20, ScriptMode.ADVANCED), config, AnchorH.CENTER, AnchorV.BOTTOM)
            clickImageStep(StepConfigManager.get(context, 21, ScriptMode.ADVANCED), "step21_退出治疗_cond.png", "step21_退出治疗_click.png", null, config, AnchorH.RIGHT, AnchorV.TOP)
        }
    }

    // ==================== 刷号角 16 步流程 ====================
    private suspend fun runHornCycle(config: BotConfig) {
        var step8RetryCount = 0

        // H01: 点击文字「背包」 (0% 70% 100% 100%)
        clickTextStep(StepConfigManager.get(context, 1, ScriptMode.HORN), config, AnchorH.CENTER, AnchorV.BOTTOM)

        // H02: 识图点击号角 (不限区域)
        val s2 = StepConfigManager.get(context, 2, ScriptMode.HORN)
        if (s2.enabled) {
            waitBeforeStep(s2.preDelaySec, config)
            val bmp2 = screenProvider()
            if (bmp2 != null) {
                val m2 = matcher.findTemplate(
                    bmp2, "horn_step02_horn.png", 1440,
                    s2.roi.ifBlank { null }, s2.threshold,
                    AnchorH.CENTER, AnchorV.CENTER, extraWideScales = true
                )
                if (m2 != null) {
                    statusCallback(s2.name, successMarchCount)
                    tapPoint(m2.x, m2.y, config)
                }
            }
        }

        // H03 & H04: 识图点击「使用」(5% 20% 95% 80%) -> 集结感染体（04 找不到时回 03 重试，最多 step4MaxRetries 次）
        val s3 = StepConfigManager.get(context, 3, ScriptMode.HORN)
        val s4 = StepConfigManager.get(context, 4, ScriptMode.HORN)
        var step4RetryCount = 0
        while (isRunning) {
            if (s3.enabled) {
                waitBeforeStep(s3.preDelaySec, config)
                val bmp3 = screenProvider()
                if (bmp3 != null) {
                    val m3 = matcher.findTemplate(
                        bmp3, "horn_step03_use.png", 1440,
                        s3.roi.ifBlank { "5% 20% 95% 80%" }, s3.threshold,
                        AnchorH.CENTER, AnchorV.CENTER, extraWideScales = true
                    )
                    if (m3 != null) {
                        statusCallback(s3.name, successMarchCount)
                        tapPoint(m3.x, m3.y, config)
                    }
                }
            }
            if (!s4.enabled) break

            waitBeforeStep(s4.preDelaySec, config)
            val bmp4 = screenProvider() ?: return
            val roi4 = s4.roi.ifBlank { "30% 20% 70% 100%" }
            val hasImg4 = matcher.findTemplate(
                bmp4, "step04_集结感染体_cond.png", 1440,
                roi4, s4.threshold, AnchorH.CENTER, AnchorV.CENTER
            ) != null
            val match4 = if (hasImg4) {
                ocr.findTextInRegion(bmp4, s4.keyword.ifBlank { "集结" }, roi4, AnchorH.CENTER, AnchorV.CENTER)
            } else null

            if (hasImg4 && match4 != null) {
                statusCallback("${s4.name} (${match4.matchedText})", successMarchCount)
                tapPoint(match4.x, match4.y, config)
                break
            } else {
                val maxS4 = RemoteConfigManager.getRuntimeSettings(context).step4MaxRetries.coerceIn(0, 10)
                step4RetryCount++
                if (step4RetryCount <= maxS4) {
                    statusCallback("04 未找到集结，回03重试 ($step4RetryCount/$maxS4)", successMarchCount)
                    continue
                } else {
                    statusCallback("04 重试${maxS4}次失败，回01重启", successMarchCount)
                    return
                }
            }
        }

        // H05: 发起集结 (OCR)
        clickTextStep(StepConfigManager.get(context, 5, ScriptMode.HORN), config, AnchorH.CENTER, AnchorV.CENTER)

        // H06: 判定满队列
        val s6 = StepConfigManager.get(context, 6, ScriptMode.HORN)
        if (!config.queueMax6 && s6.enabled) {
            waitBeforeStep(s6.preDelaySec, config)
            val bmp6 = screenProvider()
            if (bmp6 != null) {
                val hasQueueTitle = ocr.findTextInRegion(bmp6, s6.keyword.ifBlank { "行军队列" }, "20% 24% 80% 42%", AnchorH.CENTER, AnchorV.CENTER) != null
                val mClose = if (hasQueueTitle) {
                    matcher.findTemplate(bmp6, "step06_判定队列_cond.png", 1440, s6.roi, s6.threshold, AnchorH.CENTER, AnchorV.CENTER)
                } else null
                if (hasQueueTitle && mClose != null) {
                    val mClick = matcher.findTemplate(bmp6, "step06_判定队列_click.png", 1440, s6.roi, s6.threshold, AnchorH.CENTER, AnchorV.CENTER) ?: mClose
                    statusCallback("06 确认满队列，关闭返回", successMarchCount)
                    tapPoint(mClick.x, mClick.y, config)
                    waitBeforeStep(1.0, config)
                    return
                }
            }
        }

        // H07 & H08: 选凯莉 + 出征（与高级感染体一致，不判定撞车）
        val s7 = StepConfigManager.get(context, 7, ScriptMode.HORN)
        val s8 = StepConfigManager.get(context, 8, ScriptMode.HORN)
        var firstMarched = false
        if (!config.fullQueue) {
            while (isRunning) {
                val picked = clickImageStep(s7, "step07_选择凯莉队伍_cond.png", "step07_选择凯莉队伍_click.png", "0% 70% 100% 90%", config, AnchorH.CENTER, AnchorV.BOTTOM)
                if (!picked) {
                    tryClickReturnArrow(config, "07 未找到凯莉编队")
                    return
                }

                if (s8.enabled) {
                    waitBeforeStep(s8.preDelaySec, config)
                    val bmp8 = screenProvider() ?: return
                    val hasKaili = matcher.findTemplate(bmp8, "step08_出征_cond.jpg", 1440, "4% 13.6% 95.8% 39.8%", s8.threshold, AnchorH.CENTER, AnchorV.TOP) != null
                    if (hasKaili) {
                        val m8 = findAndClickMarchButton(bmp8, s8, config)
                        if (m8 != null) {
                            firstMarched = true
                            statusCallback("08 出征 (${m8.matchedText})", successMarchCount)
                        } else {
                            statusCallback("08 头像命中但未识别到出征", successMarchCount)
                            tryClickReturnArrow(config, "08 未识别到出征")
                            return
                        }
                        break
                    } else {
                        step8RetryCount++
                        if (step8RetryCount <= 10) {
                            statusCallback("08 非凯莉，回07重选 ($step8RetryCount/10)", successMarchCount)
                            continue
                        } else {
                            statusCallback("08 满10次，返回重启", successMarchCount)
                            tryClickReturnArrow(config, "08 重选满10次")
                            return
                        }
                    }
                } else break
            }
        } else {
            if (s8.enabled) {
                waitBeforeStep(s8.preDelaySec, config)
                var clicked8: TextMatch? = null
                for (attempt in 1..3) {
                    val bmp8 = screenProvider() ?: break
                    clicked8 = findAndClickMarchButton(bmp8, s8, config)
                    if (clicked8 != null) break
                    if (attempt < 3) delay(400)
                }
                if (clicked8 != null) {
                    firstMarched = true
                    statusCallback("08 全队列出征 (${clicked8.matchedText})", successMarchCount)
                } else {
                    statusCallback("08 未找到出征，返回重启", successMarchCount)
                    tryClickReturnArrow(config, "08 全队列未找到出征")
                    return
                }
            }
        }

        // H09 ~ H11: 啃鸡腿流程（与普通感染体一致，默认关闭啃鸡腿）
        val s9 = StepConfigManager.get(context, 9, ScriptMode.HORN)
        if (config.eatDrumstick) {
            if (s9.enabled) {
                waitBeforeStep(s9.preDelaySec, config)
                val bmp9 = screenProvider() ?: return
                val (mUse9, _) = findBlueUseButton(bmp9, s9)
                if (mUse9 != null) {
                    statusCallback("${s9.name} (${mUse9.matchedText})", successMarchCount)
                    tapPoint(mUse9.x, mUse9.y, config)
                } else {
                    if (firstMarched) {
                        recordSuccessfulMarch(config, "出征成功 +1")
                    }
                    return
                }
            }

            val s10 = StepConfigManager.get(context, 10, ScriptMode.HORN)
            if (s10.enabled) {
                waitBeforeStep(s10.preDelaySec, config)
                val bmp10 = screenProvider()
                if (bmp10 != null) {
                    val m10 = ocr.findMultiplierTextInRegion(bmp10, s10.keyword.ifBlank { "x1" }, s10.roi.ifBlank { "40% 30% 70% 40%" }, AnchorH.CENTER, AnchorV.CENTER)
                    if (m10 != null) {
                        statusCallback("${s10.name} (${m10.matchedText})", successMarchCount)
                        tapPoint(m10.x, m10.y, config)
                    }
                }
            }

            if (clickImageStep(StepConfigManager.get(context, 11, ScriptMode.HORN), "step13_退出界面_cond.png", "step13_退出界面_click.png", null, config, AnchorH.RIGHT, AnchorV.TOP)) {
                if (s8.enabled) {
                    waitBeforeStep(1.0, config)
                    val bmpRe = screenProvider()
                    if (bmpRe != null) {
                        val canMarch = config.fullQueue ||
                            matcher.findTemplate(bmpRe, "step08_出征_cond.jpg", 1440, "4% 13.6% 95.8% 39.8%", s8.threshold, AnchorH.CENTER, AnchorV.TOP) != null
                        if (canMarch) {
                            val mRe = findAndClickMarchButton(bmpRe, s8, config)
                            if (mRe != null) {
                                if (recordSuccessfulMarch(config, "08 补体力再出征成功 (${mRe.matchedText})")) return
                            }
                        }
                    }
                }
            }
        } else if (firstMarched) {
            waitBeforeStep(0.5, config)
            val bmpChk = screenProvider()
            val poppedStamina = if (bmpChk != null) findBlueUseButton(bmpChk, s9).first != null else false
            if (!poppedStamina) {
                if (recordSuccessfulMarch(config, "出征成功 +1")) return
            }
        }

        // H12 ~ H16: 治疗流程（默认关闭，受自动治疗开关控制）
        if (config.autoHeal) {
            clickImageStep(StepConfigManager.get(context, 12, ScriptMode.HORN), "step17_治疗_cond.png", "step17_治疗_click.png", "70% 50% 100% 100%", config, AnchorH.RIGHT, AnchorV.CENTER)

            val s13 = StepConfigManager.get(context, 13, ScriptMode.HORN)
            if (s13.enabled) {
                waitBeforeStep(s13.preDelaySec, config)
                val bmp13 = screenProvider()
                if (bmp13 != null) {
                    val m13 = matcher.findTemplate(bmp13, "step18_免费治疗_cond.png", 1440, s13.roi, s13.threshold, AnchorH.CENTER, AnchorV.BOTTOM)
                    if (m13 != null) {
                        statusCallback(s13.name, successMarchCount)
                        tapPoint(m13.x, m13.y, config)
                    }
                }
            }

            clickTextStep(StepConfigManager.get(context, 14, ScriptMode.HORN), config, AnchorH.CENTER, AnchorV.BOTTOM)
            clickTextStep(StepConfigManager.get(context, 15, ScriptMode.HORN), config, AnchorH.CENTER, AnchorV.BOTTOM)
            clickImageStep(StepConfigManager.get(context, 16, ScriptMode.HORN), "step21_退出治疗_cond.png", "step21_退出治疗_click.png", null, config, AnchorH.RIGHT, AnchorV.TOP)
        }
    }
}

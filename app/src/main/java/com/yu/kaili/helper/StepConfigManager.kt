package com.yu.kaili.helper

import android.content.Context
import org.json.JSONObject

enum class ScriptMode {
    ADVANCED,
    NORMAL,
    HORN
}

data class StepConfig(
    val stepNum: Int,
    val name: String,
    var enabled: Boolean = true,
    var preDelaySec: Double = 0.5,
    var threshold: Double = 0.80,
    var keyword: String = "",
    var roi: String = ""
)

object StepConfigManager {
    private const val PREF_NAME = "kaili_step_configs_release_v1_1"
    var selectedTestStep: Int = 1

    private val advancedDefaults = listOf(
        StepConfig(1, "01 点击放大镜(识图)", true, 0.5, 0.78, "", "0% 30% 20% 80%"),
        StepConfig(2, "02 点击高级感染体", true, 0.5, 0.78, "", "0% 50% 100% 80%"),
        StepConfig(3, "03 搜索感染体(OCR)", true, 0.5, 0.80, "搜索", "60% 80% 100% 100%"),
        StepConfig(4, "04 集结感染体(图+OCR)", true, 2.0, 0.80, "集结", "30% 20% 70% 100%"),
        StepConfig(5, "05 发起集结(OCR)", true, 0.5, 0.80, "发起集结", "25% 60% 75% 75%"),
        StepConfig(6, "06 判定队列(防误触)", true, 0.5, 0.82, "行军队列", "75% 25% 100% 40%"),
        StepConfig(7, "07 选择凯莉队伍", true, 0.5, 0.84, "", "0% 70% 100% 90%"),
        StepConfig(8, "08 出征(随模式切换)", true, 1.5, 0.80, "出征", "25% 90% 75% 100%"),
        StepConfig(9, "09 判定撞车", true, 1.0, 0.82, "", "10% 45% 60% 70%"),
        StepConfig(10, "10 返回重启", true, 0.5, 0.85, "", "0% 70% 20% 100%"),
        StepConfig(11, "11 使用鸡腿(蓝+使用)", true, 1.0, 0.65, "使用", "50% 25% 85% 50%"),
        StepConfig(12, "12 补满鸡腿(OCR)", true, 1.0, 0.80, "x1", "40% 30% 70% 40%"),
        StepConfig(13, "13 退出界面", true, 0.5, 0.82, "", "80% 0% 100% 30%"),
        StepConfig(14, "14 补体力再出征", true, 1.0, 0.80, "出征", "0% 70% 100% 90%"),
        StepConfig(15, "15 判定撞车", true, 1.0, 0.82, "", "10% 45% 60% 70%"),
        StepConfig(16, "16 返回重启", true, 0.5, 0.85, "", "0% 70% 20% 100%"),
        StepConfig(17, "17 点击治疗", true, 0.5, 0.78, "", "70% 50% 100% 100%"),
        StepConfig(18, "18 免费治疗", true, 0.5, 0.84, "", "25% 50% 90% 90%"),
        StepConfig(19, "19 超额度治疗(OCR)", true, 1.0, 0.80, "治疗", "45% 55% 100% 100%"),
        StepConfig(20, "20 军团互助(OCR)", true, 1.0, 0.80, "军团互助", "45% 55% 100% 100%"),
        StepConfig(21, "21 退出治疗", true, 0.5, 0.82, "", "80% 2% 100% 50%")
    )

    private val normalDefaults = listOf(
        StepConfig(1, "01 点击放大镜(识图)", true, 0.5, 0.78, "", "0% 30% 20% 80%"),
        StepConfig(2, "02 选择普通感染体", true, 0.5, 0.78, "", "0% 50% 100% 80%"),
        StepConfig(3, "03 搜索感染体(OCR)", true, 0.5, 0.80, "搜索", "53% 85% 100% 100%"),
        StepConfig(4, "04 攻击感染体(OCR)", true, 1.0, 0.80, "攻击", "30% 20% 70% 100%"),
        StepConfig(5, "05 判定队列(防误触)", true, 0.5, 0.82, "行军队列", "75% 25% 100% 40%"),
        StepConfig(6, "06 选择凯莉队伍", true, 0.5, 0.84, "", "0% 70% 100% 90%"),
        StepConfig(7, "07 出征(15次重选/随模式)", true, 1.5, 0.80, "出征", "25% 90% 75% 100%"),
        StepConfig(8, "08 使用鸡腿(蓝+使用)", true, 1.0, 0.65, "使用", "50% 25% 85% 50%"),
        StepConfig(9, "09 补满鸡腿(OCR)", true, 1.0, 0.80, "x1", "40% 30% 70% 40%"),
        StepConfig(10, "10 退出界面(回07再出征)", true, 0.5, 0.82, "", "80% 0% 100% 30%"),
        StepConfig(11, "11 点击治疗", true, 0.5, 0.78, "", "70% 50% 100% 100%"),
        StepConfig(12, "12 免费治疗", true, 0.5, 0.84, "", "25% 50% 90% 90%"),
        StepConfig(13, "13 超额度治疗(OCR)", true, 1.0, 0.80, "治疗", "45% 55% 100% 100%"),
        StepConfig(14, "14 军团互助(OCR)", true, 1.0, 0.80, "军团互助", "45% 55% 100% 100%"),
        StepConfig(15, "15 退出治疗", true, 0.5, 0.82, "", "80% 2% 100% 50%")
    )

    private val hornDefaults = listOf(
        StepConfig(1, "01 点击背包(OCR)", true, 0.5, 0.80, "背包", "0% 70% 100% 100%"),
        StepConfig(2, "02 点击号角(识图)", true, 0.8, 0.78, "", ""),
        StepConfig(3, "03 点击使用(识图)", true, 0.8, 0.78, "", "5% 20% 95% 80%"),
        StepConfig(4, "04 集结感染体(图+OCR)", true, 2.0, 0.80, "集结", "30% 20% 70% 100%"),
        StepConfig(5, "05 发起集结(OCR)", true, 0.5, 0.80, "发起集结", "25% 60% 75% 75%"),
        StepConfig(6, "06 判定队列(防误触)", true, 0.5, 0.82, "行军队列", "75% 25% 100% 40%"),
        StepConfig(7, "07 选择凯莉队伍", true, 0.5, 0.84, "", "0% 70% 100% 90%"),
        StepConfig(8, "08 出征(随模式切换)", true, 1.5, 0.80, "出征", "25% 90% 75% 100%"),
        StepConfig(9, "09 使用鸡腿(蓝+使用)", true, 1.0, 0.65, "使用", "50% 25% 85% 50%"),
        StepConfig(10, "10 补满鸡腿(OCR)", true, 1.0, 0.80, "x1", "40% 30% 70% 40%"),
        StepConfig(11, "11 退出界面(回08再出征)", true, 0.5, 0.82, "", "80% 0% 100% 30%"),
        StepConfig(12, "12 点击治疗", true, 0.5, 0.78, "", "70% 50% 100% 100%"),
        StepConfig(13, "13 免费治疗", true, 0.5, 0.84, "", "25% 50% 90% 90%"),
        StepConfig(14, "14 超额度治疗(OCR)", true, 1.0, 0.80, "治疗", "45% 55% 100% 100%"),
        StepConfig(15, "15 军团互助(OCR)", true, 1.0, 0.80, "军团互助", "45% 55% 100% 100%"),
        StepConfig(16, "16 退出治疗", true, 0.5, 0.82, "", "80% 2% 100% 50%")
    )

    private val advMap = mutableMapOf<Int, StepConfig>()
    private val normMap = mutableMapOf<Int, StepConfig>()
    private val hornMap = mutableMapOf<Int, StepConfig>()

    private fun prefix(mode: ScriptMode) = when (mode) {
        ScriptMode.ADVANCED -> "adv_step_"
        ScriptMode.NORMAL -> "norm_step_"
        ScriptMode.HORN -> "horn_step_"
    }

    private fun defaults(mode: ScriptMode) = when (mode) {
        ScriptMode.ADVANCED -> advancedDefaults
        ScriptMode.NORMAL -> normalDefaults
        ScriptMode.HORN -> hornDefaults
    }

    private fun mapFor(mode: ScriptMode) = when (mode) {
        ScriptMode.ADVANCED -> advMap
        ScriptMode.NORMAL -> normMap
        ScriptMode.HORN -> hornMap
    }

    fun loadAll(context: Context, mode: ScriptMode): List<StepConfig> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val map = mapFor(mode)
        val defs = defaults(mode)
        val pfx = prefix(mode)
        map.clear()
        for (def in defs) {
            val savedJson = prefs.getString("$pfx${def.stepNum}", null)
            val cfg = if (savedJson != null) {
                try {
                    val obj = JSONObject(savedJson)
                    StepConfig(
                        stepNum = def.stepNum,
                        name = def.name,
                        enabled = obj.optBoolean("enabled", def.enabled),
                        preDelaySec = obj.optDouble("preDelaySec", def.preDelaySec),
                        threshold = obj.optDouble("threshold", def.threshold),
                        keyword = obj.optString("keyword", def.keyword),
                        roi = obj.optString("roi", def.roi)
                    )
                } catch (_: Exception) {
                    def.copy()
                }
            } else {
                def.copy()
            }
            map[def.stepNum] = cfg
        }
        return defs.map { map[it.stepNum]!! }
    }

    fun get(context: Context, stepNum: Int, mode: ScriptMode): StepConfig {
        val map = mapFor(mode)
        if (map.isEmpty()) loadAll(context, mode)
        return map[stepNum] ?: defaults(mode).first { it.stepNum == stepNum }.copy()
    }

    fun saveStep(context: Context, cfg: StepConfig, mode: ScriptMode) {
        mapFor(mode)[cfg.stepNum] = cfg
        val obj = JSONObject().apply {
            put("enabled", cfg.enabled)
            put("preDelaySec", cfg.preDelaySec)
            put("threshold", cfg.threshold)
            put("keyword", cfg.keyword)
            put("roi", cfg.roi)
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("${prefix(mode)}${cfg.stepNum}", obj.toString())
            .apply()
    }

    fun resetMode(context: Context, mode: ScriptMode): List<StepConfig> {
        val editor = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
        val pfx = prefix(mode)
        for (def in defaults(mode)) {
            editor.remove("$pfx${def.stepNum}")
        }
        editor.apply()
        return loadAll(context, mode)
    }
}

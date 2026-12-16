package com.yu.kaili.helper

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class RuntimeSettings(
    val tapDurationMinMs: Long = 120L,
    val tapDurationMaxMs: Long = 180L,
    val tapDurationFixedMs: Long = 140L,
    val tapMicroMovePx: Int = 1,
    val enableIdleRecovery: Boolean = true,
    val idleRecoveryCycles: Int = 2,
    val enablePeriodicSelfCheck: Boolean = false,
    val periodicSelfCheckMarches: Int = 5,
    val periodicSelfCheckMinutes: Int = 5,
    val step4MaxRetries: Int = 3,
    val recoveryWaitSec: Double = 0.8,
    val safeSpotX: Double = 104.0,
    val safeSpotY: Double = 1349.0,
    val recoveryPopupKeyword: String = "取消"
)

data class RemoteSyncResult(
    val success: Boolean,
    val sourceName: String = "",
    val configVersion: Int = 0,
    val stepsUpdated: Boolean = false,
    val hasNewAppVersion: Boolean = false,
    val latestVersionName: String = "",
    val updateTitle: String = "",
    val updateLog: String = "",
    val downloadUrl: String = "",
    val forceUpdate: Boolean = false
)

object RemoteConfigManager {
    private const val PREF_NAME = "kaili_remote_config_v1"
    private const val KEY_MUST_READ_TITLE = "must_read_title"
    private const val KEY_MUST_READ_TEXT = "must_read_text"
    private const val KEY_APPLIED_CFG_VER = "applied_cfg_ver"
    private const val KEY_RUNTIME_SETTINGS = "runtime_settings_json"

    const val DEFAULT_MUST_READ_TITLE = "使用前必看！！"
    const val DEFAULT_MUST_READ_TEXT =
        "1、本APP可以运行在各种分辨率的设备上，实测模拟器720p及以上可以稳定运行，电脑模拟器推荐使用雷电模拟器且游戏强烈建议从官网https://docoi.cc/下载。APP运行时需保证主界面正处于世界的大地图界面，且app悬浮窗最好位于屏幕最上面避免悬浮窗对屏幕抓取的影响\n\n" +
        "2、必须！！必须！！提前在编队内设置一个凯莉头像的编队，程序就是选取这个凯莉编队发车的。使用凯莉发车且打开自动跟车时，必须！！保证自动跟车是编队跟车且编队内不包含凯莉队伍的英雄，不然程序发车时可能只有凯莉而没有另外的英雄\n\n" +
        "3、程序无法自动选择高级感染体等级！！！请提前！！设置好默认打的难度，国战期间降低等级避免灵车\n\n" +
        "4、以作者所在48服星宿团的国战期间开车人数和跟车人数基准是单凯莉挂机24小时7500体力。6队列估计24小时能刷58000体力\n\n" +
        "5、其中单凯莉刷鸡腿速率只取决于上车速度：如果每次1分钟就能满，均值1小时30只540体力，如果每次满不了需要等三分钟，那就是1小时15只270体。\n\n" +
        "6、本APP基于脚本运行，不可避免的处于灰色地带。此APP仅限于交流使用，严禁各种商业行为，严禁在各大平台传播和讨论本APP，严禁在任何官方渠道提及本产品，如果因为本产品和相关内容导致了您的各种损失请您自行承担\n\n" +
        "7、本APP一切版权和解释权归：48服 799 所有，如有问题可以游戏内私信或者微信找我。"

    // 多个国内直连加速源 + GitHub 原生源自动容灾切换
    private val CONFIG_MIRRORS = listOf(
        Pair("镜像1", "https://gh-proxy.com/https://raw.githubusercontent.com/zhyu5531-lgtm/jitui/main/app_config.json"),
        Pair("镜像2", "https://fastly.jsdelivr.net/gh/zhyu5531-lgtm/jitui@main/app_config.json"),
        Pair("GitHub", "https://raw.githubusercontent.com/zhyu5531-lgtm/jitui/main/app_config.json")
    )

    fun getMustReadTitle(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_MUST_READ_TITLE, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MUST_READ_TITLE
    }

    fun getMustReadText(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_MUST_READ_TEXT, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MUST_READ_TEXT
    }

    fun getRuntimeSettings(context: Context): RuntimeSettings {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RUNTIME_SETTINGS, null) ?: return RuntimeSettings()
        return try {
            val o = JSONObject(raw)
            RuntimeSettings(
                tapDurationMinMs = o.optLong("tapDurationMinMs", 120L).coerceIn(30L, 1000L),
                tapDurationMaxMs = o.optLong("tapDurationMaxMs", 180L).coerceIn(30L, 1500L),
                tapDurationFixedMs = o.optLong("tapDurationFixedMs", 140L).coerceIn(30L, 1500L),
                tapMicroMovePx = o.optInt("tapMicroMovePx", 1).coerceIn(0, 5),
                enableIdleRecovery = o.optBoolean("enableIdleRecovery", true),
                idleRecoveryCycles = o.optInt("idleRecoveryCycles", 2).coerceIn(1, 20),
                enablePeriodicSelfCheck = o.optBoolean("enablePeriodicSelfCheck", false),
                periodicSelfCheckMarches = o.optInt("periodicSelfCheckMarches", 5).coerceIn(1, 100),
                periodicSelfCheckMinutes = o.optInt("periodicSelfCheckMinutes", 5).coerceIn(1, 120),
                step4MaxRetries = o.optInt("step4MaxRetries", 3).coerceIn(0, 10),
                recoveryWaitSec = o.optDouble("recoveryWaitSec", 0.8).coerceIn(0.2, 5.0),
                safeSpotX = o.optDouble("safeSpotX", 104.0).coerceIn(0.0, 1440.0),
                safeSpotY = o.optDouble("safeSpotY", 1349.0).coerceIn(0.0, 2560.0),
                recoveryPopupKeyword = o.optString("recoveryPopupKeyword", "取消").ifBlank { "取消" }
            )
        } catch (_: Exception) {
            RuntimeSettings()
        }
    }

    fun getCurrentVersionCode(context: Context): Int {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pInfo.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pInfo.versionCode
            }
        } catch (_: Exception) {
            1
        }
    }

    fun fetchAndApply(context: Context): RemoteSyncResult {
        val ts = System.currentTimeMillis()
        for ((name, baseUrl) in CONFIG_MIRRORS) {
            val jsonStr = httpGet("$baseUrl?t=$ts") ?: continue
            val obj = try {
                JSONObject(jsonStr)
            } catch (_: Exception) {
                continue
            }

            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()

            // 1. 热更新「使用前必看」公告与运行参数（按压时长、自检与脱困开关）
            val remoteTitle = obj.optString("mustReadTitle", "").trim()
            val remoteText = obj.optString("mustReadText", "").trim()
            if (remoteTitle.isNotEmpty()) editor.putString(KEY_MUST_READ_TITLE, remoteTitle)
            if (remoteText.isNotEmpty()) editor.putString(KEY_MUST_READ_TEXT, remoteText)
            val runtimeObj = obj.optJSONObject("runtimeSettings")
            if (runtimeObj != null) {
                editor.putString(KEY_RUNTIME_SETTINGS, runtimeObj.toString())
            }

            // 2. 按 configVersion 热更新步骤参数（仅当云端版本高于本地已应用版本时覆盖）
            val remoteCfgVer = obj.optInt("configVersion", 0)
            val appliedCfgVer = prefs.getInt(KEY_APPLIED_CFG_VER, 0)
            var stepsUpdated = false
            if (remoteCfgVer > appliedCfgVer) {
                val advArr = obj.optJSONArray("advancedSteps")
                if (advArr != null && applyStepOverrides(context, advArr, ScriptMode.ADVANCED)) {
                    stepsUpdated = true
                }
                val normArr = obj.optJSONArray("normalSteps")
                if (normArr != null && applyStepOverrides(context, normArr, ScriptMode.NORMAL)) {
                    stepsUpdated = true
                }
                val hornArr = obj.optJSONArray("hornSteps")
                if (hornArr != null && applyStepOverrides(context, hornArr, ScriptMode.HORN)) {
                    stepsUpdated = true
                }
                editor.putInt(KEY_APPLIED_CFG_VER, remoteCfgVer)
            }
            editor.apply()

            // 3. 检测大版本 APK 更新
            val currentCode = getCurrentVersionCode(context)
            val latestCode = obj.optInt("latestVersionCode", currentCode)
            val latestName = obj.optString("latestVersionName", "")
            val updateTitle = obj.optString("updateTitle", "发现新版本 $latestName").ifBlank { "发现新版本 $latestName" }
            val updateLog = obj.optString("updateLog", "已发布新版本，建议更新以体验最新功能。")
            val downloadUrl = obj.optString("downloadUrl", "").trim()
            val forceUpdate = obj.optBoolean("forceUpdate", false)

            return RemoteSyncResult(
                success = true,
                sourceName = name,
                configVersion = remoteCfgVer,
                stepsUpdated = stepsUpdated,
                hasNewAppVersion = (latestCode > currentCode && downloadUrl.isNotEmpty()),
                latestVersionName = latestName,
                updateTitle = updateTitle,
                updateLog = updateLog,
                downloadUrl = downloadUrl,
                forceUpdate = forceUpdate
            )
        }
        return RemoteSyncResult(success = false)
    }

    private fun applyStepOverrides(context: Context, arr: JSONArray, mode: ScriptMode): Boolean {
        var changed = false
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val stepNum = item.optInt("stepNum", -1)
            if (stepNum <= 0) continue
            val existing = try {
                StepConfigManager.get(context, stepNum, mode)
            } catch (_: Exception) {
                continue
            }
            val updated = existing.copy(
                enabled = if (item.has("enabled")) item.optBoolean("enabled", existing.enabled) else existing.enabled,
                preDelaySec = if (item.has("preDelaySec")) item.optDouble("preDelaySec", existing.preDelaySec) else existing.preDelaySec,
                threshold = if (item.has("threshold")) item.optDouble("threshold", existing.threshold).coerceIn(0.45, 0.99) else existing.threshold,
                keyword = if (item.has("keyword")) item.optString("keyword", existing.keyword) else existing.keyword,
                roi = if (item.has("roi")) item.optString("roi", existing.roi) else existing.roi
            )
            StepConfigManager.saveStep(context, updated, mode)
            changed = true
        }
        return changed
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "KailiHelper-Android")
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

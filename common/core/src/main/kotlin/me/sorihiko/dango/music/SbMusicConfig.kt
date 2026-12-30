package me.sorihiko.dango.music

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import me.sorihiko.dango.DangoMusic
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * SBmusic-MC 配置文件（保存在 config/dangomusic/sbmusic.json，凭证不随整合包导出）。
 * 默认直连 SBmusic 服务端 API（https://m.dnjcz.cn），可选本地桌面端联动模式。
 */
object SbMusicConfig {
    enum class Mode(val key: String, val label: String) {
        API("api", "直连 SBmusic 服务端"),
        DESKTOP("desktop", "桌面端联动");

        companion object {
            fun fromKey(k: String?): Mode =
                values().firstOrNull { it.key.equals(k, ignoreCase = true) } ?: API
        }
    }

    const val DEFAULT_SERVER_URL = "https://m.dnjcz.cn"
    const val DEFAULT_DESKTOP_BRIDGE_URL = "http://127.0.0.1:28765"

    @Volatile var mode: Mode = Mode.API
    @Volatile var serverUrl: String = DEFAULT_SERVER_URL
    @Volatile var desktopBridgeUrl: String = DEFAULT_DESKTOP_BRIDGE_URL
    @Volatile var token: String = ""
    @Volatile var userName: String = ""
    @Volatile var userNickname: String = ""
    @Volatile var preferredQuality: String = "320k"
    @Volatile var miniHudLyrics: Boolean = false
    @Volatile var reportListeningStats: Boolean = true
    @Volatile var shareCodeAutoButton: Boolean = true
    /** 更新渠道：stable（稳定版，默认）/ beta（实验版） */
    @Volatile var updateChannel: String = "stable"
    /** 自动下载更新（默认关闭） */
    @Volatile var autoUpdate: Boolean = false
    /** 发现新版本时提示（默认开启） */
    @Volatile var notifyUpdate: Boolean = true
    /** 音量标准化（防止上一首很大声、下一首很小声，默认开启） */
    @Volatile var volumeNormalize: Boolean = true
    /** 音量级别：low（低）/ normal（标准）/ high（高） */
    @Volatile var volumeLevel: String = "normal"

    fun volumeLevelMultiplier(): Float = when (volumeLevel) {
        "low" -> 0.68f
        "high" -> 1.32f
        else -> 1.0f
    }

    private var loaded = false

    private fun configFile(): File = DangoMusic.instance.clientDir.resolve("sbmusic.json").toFile()
    private fun tokenFile(): File = DangoMusic.instance.credentialDir.resolve("sbmusic-token.txt").toFile()

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        try {
            val f = configFile()
            if (f.isFile) {
                val o = JsonParser().parse(f.readText(StandardCharsets.UTF_8)) as? JsonObject
                if (o != null) {
                    o.get("mode")?.takeIf { it.isJsonPrimitive }?.asString?.let { mode = Mode.fromKey(it) }
                    o.get("serverUrl")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        serverUrl = it.trimEnd('/')
                    }
                    o.get("desktopBridgeUrl")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        desktopBridgeUrl = it.trimEnd('/')
                    }
                    o.get("userName")?.takeIf { it.isJsonPrimitive }?.asString?.let { userName = it }
                    o.get("userNickname")?.takeIf { it.isJsonPrimitive }?.asString?.let { userNickname = it }
                    o.get("preferredQuality")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }?.let {
                        preferredQuality = it
                    }
                    o.get("miniHudLyrics")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { miniHudLyrics = it }
                    o.get("reportListeningStats")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { reportListeningStats = it }
                    o.get("shareCodeAutoButton")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { shareCodeAutoButton = it }
                    o.get("updateChannel")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()?.let {
                        updateChannel = if (it == "beta") "beta" else "stable"
                    }
                    o.get("autoUpdate")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { autoUpdate = it }
                    o.get("notifyUpdate")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { notifyUpdate = it }
                    o.get("volumeNormalize")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { volumeNormalize = it }
                    o.get("volumeLevel")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()?.let {
                        volumeLevel = when (it) { "low", "high" -> it; else -> "normal" }
                    }
                }
            }
        } catch (e: Exception) {
            DangoLogger.warn("SBmusic config load failed: {}", e.toString())
        }
        try {
            val tf = tokenFile()
            if (tf.isFile) {
                token = tf.readText(StandardCharsets.UTF_8).trim()
            }
        } catch (e: Exception) {
            DangoLogger.warn("SBmusic token load failed: {}", e.toString())
        }
    }

    @Synchronized
    fun save() {
        try {
            val f = configFile()
            f.parentFile?.mkdirs()
            val o = JsonObject().apply {
                addProperty("mode", mode.key)
                addProperty("serverUrl", serverUrl.trimEnd('/'))
                addProperty("desktopBridgeUrl", desktopBridgeUrl.trimEnd('/'))
                addProperty("userName", userName)
                addProperty("userNickname", userNickname)
                addProperty("preferredQuality", preferredQuality)
                addProperty("miniHudLyrics", miniHudLyrics)
                addProperty("reportListeningStats", reportListeningStats)
                addProperty("shareCodeAutoButton", shareCodeAutoButton)
                addProperty("updateChannel", if (updateChannel == "beta") "beta" else "stable")
                addProperty("autoUpdate", autoUpdate)
                addProperty("notifyUpdate", notifyUpdate)
                addProperty("volumeNormalize", volumeNormalize)
                addProperty("volumeLevel", when (volumeLevel) { "low", "high" -> volumeLevel; else -> "normal" })
            }
            f.writeText(o.toString(), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            DangoLogger.warn("SBmusic config save failed: {}", e.toString())
        }
        try {
            val tf = tokenFile()
            tf.parentFile?.mkdirs()
            if (token.isNotBlank()) tf.writeText(token.trim(), StandardCharsets.UTF_8)
            else if (tf.exists()) tf.delete()
        } catch (e: Exception) {
            DangoLogger.warn("SBmusic token save failed: {}", e.toString())
        }
    }

    fun displayName(): String = userNickname.ifBlank { userName }.ifBlank { "未登录" }

    fun apiBase(): String = serverUrl.trimEnd('/').ifEmpty { DEFAULT_SERVER_URL }

    fun absoluteUrl(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        return if (s.startsWith("http://") || s.startsWith("https://")) s
        else apiBase() + (if (s.startsWith("/")) s else "/$s")
    }
}

package me.sorihiko.dango.music

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SBmusic-MC 双渠道免登录自动更新器：
 * - 渠道：stable（稳定版，默认）/ beta（实验版）
 * - 默认策略：autoUpdate = false（关闭自动下载），notifyUpdate = true（开启提示更新）
 * - 下载到 mods/ 目录（先写 .tmp 再原子重命名），退出游戏时自动清理旧 Jar
 */
object SbMusicUpdater {
    private val buildProps: java.util.Properties by lazy {
        java.util.Properties().apply {
            try {
                SbMusicUpdater::class.java.classLoader
                    ?.getResourceAsStream("dangomusic-build.properties")
                    ?.use { load(it) }
            } catch (_: Throwable) {}
        }
    }

    val CURRENT_VERSION: String
        get() {
            val raw = buildProps.getProperty("version")?.trim().orEmpty()
            if (raw.isEmpty()) return "V0.1.0"
            return if (raw.startsWith("V", ignoreCase = true)) raw.uppercase() else "V$raw"
        }

    val CURRENT_BUILD: Int
        get() = buildProps.getProperty("build")?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 1

    const val PLATFORM = "mc-fabric"

    enum class Status { IDLE, CHECKING, UP_TO_DATE, UPDATE_AVAILABLE, DOWNLOADING, READY_TO_RESTART, ERROR }

    data class ReleaseInfo(
        val channel: String,
        val available: Boolean,
        val version: String,
        val build: Int,
        val changelog: String,
        val filename: String,
        val sizeMB: String,
        val downloadUrl: String,
        val force: Boolean,
    )

    @Volatile var status: Status = Status.IDLE
        private set
    @Volatile var latest: ReleaseInfo? = null
        private set
    @Volatile var message: String = ""
        private set
    @Volatile var progress: Float = 0f
        private set
    @Volatile var pendingJarFile: File? = null
        private set

    /** 本次启动尚未弹给玩家的聊天提示（显示后清空） */
    @Volatile var unreadNotice: String? = null

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SBmusic-Updater").apply { isDaemon = true }
    }
    private val checking = AtomicBoolean(false)
    private val downloading = AtomicBoolean(false)
    private val hookInstalled = AtomicBoolean(false)

    /** 定位当前 mod 所在的 Jar 文件（开发环境下返回 null） */
    private fun currentModJar(): File? = try {
        val codeSource = SbMusicUpdater::class.java.protectionDomain?.codeSource?.location ?: return null
        val f = File(codeSource.toURI())
        if (f.isFile && f.name.endsWith(".jar", ignoreCase = true)) f else null
    } catch (_: Exception) {
        null
    }

    /** 定位 mods 目录（优先当前 Jar 所在目录，其次反射读取 Fabric gameDir/mods） */
    private fun modsDir(): File {
        val cur = currentModJar()
        if (cur?.parentFile != null && cur.parentFile.name.equals("mods", ignoreCase = true)) {
            return cur.parentFile
        }
        try {
            val loaderCls = Class.forName("net.fabricmc.loader.api.FabricLoader")
            val inst = loaderCls.getMethod("getInstance").invoke(null)
            val gameDir = loaderCls.getMethod("getGameDir").invoke(inst) as? java.nio.file.Path
            if (gameDir != null) {
                return gameDir.resolve("mods").toFile().apply { mkdirs() }
            }
        } catch (_: Throwable) {
        }
        return File("mods").apply { mkdirs() }
    }

    /** 异步检查更新（免登录，绝不阻塞游戏启动） */
    @JvmStatic
    @JvmOverloads
    fun checkAsync(manual: Boolean = false) {
        if (!checking.compareAndSet(false, true)) return
        status = Status.CHECKING
        message = "正在检查更新..."
        worker.execute {
            try {
                SbMusicConfig.load()
                val channel = if (SbMusicConfig.updateChannel == "beta") "beta" else "stable"
                val urlStr = "${SbMusicConfig.apiBase()}/api/app/version?platform=$PLATFORM&channel=$channel"
                val conn = (URI.create(urlStr).toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "SBmusic-MC/$CURRENT_VERSION")
                }
                val code = conn.responseCode
                val text = try {
                    (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                } finally {
                    conn.disconnect()
                }
                if (code !in 200..299 || text.isBlank()) {
                    status = Status.ERROR
                    message = if (manual) "检查更新失败 (HTTP $code)" else ""
                    return@execute
                }
                val o = JsonParser().parse(text) as? JsonObject ?: return@execute
                if (o.get("ok")?.asBoolean != true) {
                    status = Status.UP_TO_DATE
                    message = if (manual) "当前已是最新版本 ($CURRENT_VERSION)" else ""
                    return@execute
                }
                val available = o.get("available")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
                val remoteVersion = o.get("version")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val remoteBuild = o.get("build")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                val changelog = o.get("changelog")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val filename = o.get("filename")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val sizeMB = o.get("sizeMB")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val rawUrl = o.get("url")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val force = o.get("force")?.takeIf { it.isJsonPrimitive }?.asBoolean == true

                val info = ReleaseInfo(
                    channel = channel,
                    available = available,
                    version = remoteVersion,
                    build = remoteBuild,
                    changelog = changelog,
                    filename = filename,
                    sizeMB = sizeMB,
                    downloadUrl = SbMusicConfig.absoluteUrl(rawUrl),
                    force = force,
                )
                latest = info

                if (!available || remoteBuild <= CURRENT_BUILD || info.downloadUrl.isBlank()) {
                    status = Status.UP_TO_DATE
                    message = if (manual) "当前已是最新版本 ($CURRENT_VERSION · ${if (channel == "beta") "实验版" else "稳定版"})" else ""
                    return@execute
                }

                status = Status.UPDATE_AVAILABLE
                val chLabel = if (channel == "beta") "实验版" else "稳定版"
                message = "发现新版本 $remoteVersion ($chLabel)" + if (sizeMB.isNotBlank()) " · ${sizeMB}MB" else ""
                if (SbMusicConfig.notifyUpdate || manual) {
                    unreadNotice = "§b[SBmusic-MC] §f发现新版本 §a$remoteVersion §7($chLabel)" +
                        (if (sizeMB.isNotBlank()) " §7${sizeMB}MB" else "") +
                        (if (SbMusicConfig.autoUpdate) "，正在后台自动下载..." else "，输入 §e/sbmusic update §f或打开设置即可下载更新")
                }
                if (SbMusicConfig.autoUpdate) {
                    downloadAsync(info)
                }
            } catch (e: Exception) {
                status = Status.ERROR
                message = if (manual) "检查更新异常：${e.javaClass.simpleName}" else ""
                DangoLogger.warn("SBmusic-MC update check failed: {}", e.toString())
            } finally {
                checking.set(false)
            }
        }
    }

    /** 异步下载更新 Jar 到 mods/ 目录，并在退出游戏时自动清理旧 Jar */
    @JvmStatic
    @JvmOverloads
    fun downloadAsync(target: ReleaseInfo? = latest) {
        val info = target ?: return
        if (!info.available || info.downloadUrl.isBlank()) {
            message = "当前渠道暂无可下载的安装包"
            return
        }
        if (!downloading.compareAndSet(false, true)) return
        status = Status.DOWNLOADING
        progress = 0f
        message = "正在下载 ${info.version}..."
        worker.execute {
            try {
                val dir = modsDir()
                dir.mkdirs()
                val safeName = info.filename.ifBlank { "SBmusic-MC-${info.version}+26.3-fabric.jar" }
                    .replace(Regex("""[\\/:*?"<>|]"""), "_")
                val dest = File(dir, safeName)
                val tmp = File(dir, "$safeName.tmp")

                val conn = (URI.create(info.downloadUrl).toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "SBmusic-MC/$CURRENT_VERSION")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    status = Status.ERROR
                    message = "下载失败 (HTTP $code)"
                    return@execute
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (total > 0) {
                                progress = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            }
                        }
                    }
                }
                conn.disconnect()

                if (tmp.length() < 10_000L) {
                    tmp.delete()
                    status = Status.ERROR
                    message = "下载的安装包异常（文件过小）"
                    return@execute
                }

                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
                pendingJarFile = dest
                progress = 1f
                status = Status.READY_TO_RESTART
                message = "新版本 ${info.version} 已下载完成，重启游戏后生效"
                unreadNotice = "§b[SBmusic-MC] §a新版本 ${info.version} 已下载到 mods/，重启游戏即可生效！"
                installShutdownCleanup(dest)
            } catch (e: Exception) {
                status = Status.ERROR
                message = "下载更新失败：${e.javaClass.simpleName}"
                DangoLogger.warn("SBmusic-MC update download failed: {}", e.toString())
            } finally {
                downloading.set(false)
            }
        }
    }

    /** 退出游戏时清理旧版本 Jar（Windows 使用 UTF-16LE Base64 PowerShell 命令，完全免疫中文路径） */
    private fun installShutdownCleanup(newJar: File) {
        if (!hookInstalled.compareAndSet(false, true)) return
        val oldJar = currentModJar() ?: return
        if (oldJar.canonicalPath == newJar.canonicalPath) return
        Runtime.getRuntime().addShutdownHook(Thread {
            try {
                if (oldJar.exists() && !oldJar.delete()) {
                    val isWin = System.getProperty("os.name").orEmpty().lowercase().contains("win")
                    if (isWin) {
                        val escapedPath = oldJar.absolutePath.replace("'", "''")
                        val ps = "Start-Sleep -Seconds 2; Remove-Item -LiteralPath '$escapedPath' -Force -ErrorAction SilentlyContinue"
                        val encoded = java.util.Base64.getEncoder().encodeToString(ps.toByteArray(Charsets.UTF_16LE))
                        ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-EncodedCommand", encoded).start()
                    } else {
                        oldJar.deleteOnExit()
                    }
                }
            } catch (_: Exception) {
            }
        })
    }

    fun clearNotice() {
        unreadNotice = null
    }
}

package me.sorihiko.dango.music

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * SBmusic 服务端 REST API 客户端。
 * 仅使用 HTTP API 与 SBmusic 服务端通信，不包含任何敏感密钥。
 */
object SbMusicApi {
    const val UNIFIED_PLAYLIST_ID = -900_001L
    const val LOCAL_FAV_PLAYLIST_ID = -900_002L
    const val DAILY_SELF_PLAYLIST_ID = -900_010L
    const val DAILY_NETEASE_PLAYLIST_ID = -900_011L
    const val DAILY_KUGOU_PLAYLIST_ID = -900_012L
    const val DAILY_QISHUI_PLAYLIST_ID = -900_013L

    private val SHARE_URL_PATTERN = Pattern.compile("""(?:https?://[^\s/]+/)?\?share=([A-Za-z0-9]{4,24})""")
    private val SHARE_CODE_PATTERN = Pattern.compile("""^[A-Za-z0-9]{6,12}$""")

    /** 缓存每首歌完整的 SBmusic sources JSON，播放解析时可直接传给 /api/track/resolve 进行多源回退 */
    private val sourceCache = ConcurrentHashMap<String, JsonArray>()

    /** 分享歌单/单曲的虚拟歌单 ID 映射 */
    private val shareCodeByPlaylistId = ConcurrentHashMap<Long, String>()
    private val dynamicSharePlaylists = ConcurrentHashMap<String, List<NeteaseTrack>>()

    private fun enc(s: String): String = URLEncoder.encode(s, StandardCharsets.UTF_8.name())

    /** 从任意输入文本中提取 SBmusic 分享码（支持完整链接如 https://m.dnjcz.cn/?share=32KIfrgl 或纯码 32KIfrgl） */
    @JvmStatic
    fun extractShareCode(input: String?): String? {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val m = SHARE_URL_PATTERN.matcher(raw)
        if (m.find()) return m.group(1)
        if (SHARE_CODE_PATTERN.matcher(raw).matches()) return raw
        return null
    }

    /** 在聊天文本中查找分享码或分享链接，返回 (分享码, 原文片段) */
    @JvmStatic
    fun findShareInChat(text: String?): Pair<String, String>? {
        val raw = text.orEmpty()
        if (raw.isBlank()) return null
        val m = SHARE_URL_PATTERN.matcher(raw)
        if (m.find()) return m.group(1) to m.group(0)
        return null
    }

    private fun requestJson(
        method: String,
        path: String,
        body: JsonObject? = null,
        baseUrl: String = SbMusicConfig.apiBase(),
        timeoutMs: Int = 12_000,
    ): JsonObject? {
        SbMusicConfig.load()
        val fullUrl = baseUrl.trimEnd('/') + if (path.startsWith("/")) path else "/$path"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 8_000
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "SBmusic-MC/1.0")
                val token = SbMusicConfig.token
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (text.isBlank()) return null
            val el = JsonParser().parse(text)
            if (el.isJsonObject) el.asJsonObject else null
        } catch (e: Exception) {
            DangoLogger.warn("SBmusic HTTP {} {} failed: {}", method, path, e.toString())
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun getString(o: JsonObject?, key: String): String {
        val e = o?.get(key) ?: return ""
        return if (e.isJsonNull || !e.isJsonPrimitive) "" else e.asString
    }

    private fun getLong(o: JsonObject?, key: String): Long {
        val e = o?.get(key) ?: return 0L
        if (e.isJsonNull || !e.isJsonPrimitive) return 0L
        return try { e.asLong } catch (_: Exception) { 0L }
    }

    /** 将 SBmusic 服务端返回的曲目对象转换为 NeteaseTrack（保留多源信息供解析与歌词使用） */
    fun parseTrack(raw: JsonObject): NeteaseTrack? {
        val title = getString(raw, "title").ifEmpty { getString(raw, "name") }
        if (title.isBlank()) return null
        val artistRaw = getString(raw, "artist").ifEmpty { "未知歌手" }
        val artists = artistRaw.split("/", "、").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(artistRaw) }
        val album = getString(raw, "album")
        val coverRaw = getString(raw, "cover")
        val cover = if (coverRaw.startsWith("/")) SbMusicConfig.absoluteUrl(coverRaw) else coverRaw
        val durationSec = getLong(raw, "duration")
        val durationMs = if (durationSec > 10_000L) durationSec else durationSec * 1000L

        val sourcesEl = raw.get("sources")
        val sources = if (sourcesEl != null && sourcesEl.isJsonArray) sourcesEl.asJsonArray else JsonArray()
        val firstSource = sources.firstOrNull { it.isJsonObject }?.asJsonObject
        val provider = getString(firstSource, "provider").ifEmpty { getString(raw, "provider") }
        val songId = getString(firstSource, "songId").ifEmpty { getString(raw, "songId") }

        val nativeId = getString(raw, "id").ifEmpty {
            if (provider.isNotEmpty() && songId.isNotEmpty()) "$provider:$songId"
            else "$title|$artistRaw"
        }
        val mediaId = if (provider.isNotEmpty() && songId.isNotEmpty()) "$provider:$songId" else nativeId
        val albumId = getString(firstSource, "albumId")

        if (sources.size() > 0) {
            sourceCache[nativeId] = sources
        } else if (provider.isNotEmpty() && songId.isNotEmpty()) {
            sourceCache[nativeId] = JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("provider", provider)
                    addProperty("songId", songId)
                    addProperty("title", title)
                    addProperty("artist", artistRaw)
                    addProperty("album", album)
                    addProperty("duration", durationSec)
                    if (albumId.isNotEmpty()) addProperty("albumId", albumId)
                })
            }
        }

        val stable = MusicSources.stableId(MusicSource.SBMUSIC, nativeId)
        return NeteaseTrack(
            id = stable,
            name = title,
            artists = artists,
            durationMs = durationMs,
            coverUrl = cover,
            source = MusicSource.SBMUSIC,
            nativeId = nativeId,
            mediaId = mediaId,
            albumId = albumId,
        ).apply {
            albumName = album
        }
    }

    /** 刷新当前登录用户信息（读取真实 Casdoor/SBmusic 显示名称） */
    fun refreshUser(): Boolean {
        SbMusicConfig.load()
        if (SbMusicConfig.token.isBlank()) return false
        val resp = requestJson("GET", "/api/auth/me") ?: return false
        if (resp.get("ok")?.asBoolean != true) return false
        val u = resp.getAsJsonObject("user") ?: return false
        SbMusicConfig.userName = getString(u, "username")
        SbMusicConfig.userNickname = getString(u, "nickname").ifEmpty { SbMusicConfig.userName }
        SbMusicConfig.save()
        return true
    }

    /** 检查是否已配置有效 Token */
    val loggedIn: Boolean
        get() {
            SbMusicConfig.load()
            return SbMusicConfig.token.isNotBlank()
        }

    /** 联合搜索（若输入为分享码/链接，优先返回分享内容） */
    fun search(query: String): List<NeteaseTrack> {
        val code = extractShareCode(query)
        if (code != null) {
            val shared = fetchShare(code)
            if (shared != null && shared.tracks.isNotEmpty()) {
                return shared.tracks
            }
        }
        val resp = requestJson("GET", "/api/search?q=${enc(query)}&limit=20") ?: return emptyList()
        if (resp.get("ok")?.asBoolean != true) return emptyList()
        val arr = resp.getAsJsonArray("tracks") ?: resp.getAsJsonArray("items") ?: return emptyList()
        return arr.mapNotNull { el -> if (el.isJsonObject) parseTrack(el.asJsonObject) else null }
    }

    /** 调用 /api/track/resolve 智能解析最佳音频直链 */
    fun resolveStream(track: NeteaseTrack): NeteaseApi.SongUrl? {
        SbMusicConfig.load()
        val cached = sourceCache[track.nativeId]
        val sources = if (cached != null && cached.size() > 0) cached else {
            val idx = track.mediaId.indexOf(':')
            if (idx <= 0) return null
            val provider = track.mediaId.substring(0, idx)
            val songId = track.mediaId.substring(idx + 1)
            JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("provider", provider)
                    addProperty("songId", songId)
                    addProperty("title", track.name)
                    addProperty("artist", track.artists.joinToString(" / "))
                    addProperty("album", track.albumName)
                    addProperty("duration", track.durationMs / 1000L)
                    if (track.albumId.isNotEmpty()) addProperty("albumId", track.albumId)
                })
            }
        }

        val body = JsonObject().apply {
            add("sources", sources)
            addProperty("preferredQuality", SbMusicConfig.preferredQuality)
            addProperty("allowTrialFallback", true)
        }
        val resp = requestJson("POST", "/api/track/resolve", body, timeoutMs = 18_000) ?: return null
        if (resp.get("ok")?.asBoolean != true) return null
        val rawUrl = getString(resp, "streamUrl").ifEmpty { getString(resp, "url") }
        if (rawUrl.isBlank()) return null
        val finalUrl = SbMusicConfig.absoluteUrl(rawUrl)
        val trialOnly = resp.get("trialOnly")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        val replaced = resp.get("replaced")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        return NeteaseApi.SongUrl(finalUrl, trialOnly = trialOnly, replaced = replaced)
    }

    /** 下载音频字节流（支持防盗链代理与相对路径） */
    fun downloadAudio(url: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(SbMusicConfig.absoluteUrl(url)).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "SBmusic-MC/1.0")
                if (SbMusicConfig.token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${SbMusicConfig.token}")
                }
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: Exception) {
            DangoLogger.warn("SBmusic audio download failed: {}", e.toString())
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 获取歌词（使用 /api/track/lyric，自动尝试缓存的第一个音源） */
    fun fetchLyricRaw(track: NeteaseTrack): String {
        val cached = sourceCache[track.nativeId]
        val pair = if (cached != null && cached.size() > 0) {
            val s = cached.get(0)?.takeIf { it.isJsonObject }?.asJsonObject
            getString(s, "provider") to getString(s, "songId")
        } else {
            val idx = track.mediaId.indexOf(':')
            if (idx > 0) track.mediaId.substring(0, idx) to track.mediaId.substring(idx + 1)
            else "" to ""
        }
        val (provider, songId) = pair
        if (provider.isEmpty() || songId.isEmpty()) return ""
        val q = "/api/track/lyric?provider=${enc(provider)}&songId=${enc(songId)}" +
            if (track.albumId.isNotEmpty()) "&albumId=${enc(track.albumId)}" else ""
        val resp = requestJson("GET", q) ?: return ""
        return getString(resp, "lyric")
    }

    /** 统一收藏夹（包含本站收藏、本地收藏及各平台收藏） */
    fun fetchAllFavorites(): List<NeteaseTrack> {
        if (!loggedIn) return emptyList()
        val resp = requestJson("GET", "/api/account/favorites/all", timeoutMs = 20_000) ?: return emptyList()
        if (resp.get("ok")?.asBoolean != true) return emptyList()
        val arr = resp.getAsJsonArray("unified") ?: resp.getAsJsonArray("tracks") ?: resp.getAsJsonArray("items") ?: return emptyList()
        return arr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
    }

    /** 每日推荐 */
    fun fetchDaily(source: String = "self"): List<NeteaseTrack> {
        if (!loggedIn) return emptyList()
        val resp = requestJson("GET", "/api/recommend/daily?source=${enc(source)}", timeoutMs = 20_000) ?: return emptyList()
        if (resp.get("ok")?.asBoolean != true) return emptyList()
        val arr = resp.getAsJsonArray("tracks") ?: resp.getAsJsonArray("items") ?: return emptyList()
        return arr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
    }

    /** 解析分享结果 */
    data class ShareResult(val code: String, val type: String, val title: String, val subtitle: String, val tracks: List<NeteaseTrack>)

    fun fetchShare(codeInput: String): ShareResult? {
        val code = extractShareCode(codeInput) ?: return null
        val resp = requestJson("GET", "/api/share/${enc(code)}", timeoutMs = 15_000) ?: return null
        if (resp.get("ok")?.asBoolean != true) return null
        val share = resp.getAsJsonObject("share") ?: return null
        val type = getString(share, "type")
        val title = getString(share, "title").ifEmpty { "分享内容 ($code)" }
        val subtitle = getString(share, "subtitle")
        val tracks = if (type == "track") {
            val t = share.getAsJsonObject("track")?.let(::parseTrack)
            if (t != null) listOf(t) else emptyList()
        } else {
            val arr = share.getAsJsonArray("tracks") ?: JsonArray()
            arr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
        }
        dynamicSharePlaylists[code] = tracks
        return ShareResult(code, type, title, subtitle, tracks)
    }

    /** 订阅的只读分享歌单 */
    fun fetchSubscribedShares(): List<NeteasePlaylist> {
        if (!loggedIn) return emptyList()
        val resp = requestJson("GET", "/api/share/subscribed/list") ?: return emptyList()
        if (resp.get("ok")?.asBoolean != true) return emptyList()
        val arr = resp.getAsJsonArray("items") ?: resp.getAsJsonArray("shares") ?: return emptyList()
        val out = ArrayList<NeteasePlaylist>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val code = getString(o, "shareId").ifEmpty { getString(o, "id") }
            if (code.isBlank()) continue
            val pid = MusicSources.stableId(MusicSource.SBMUSIC, "share:$code")
            shareCodeByPlaylistId[pid] = code
            val title = getString(o, "title").ifEmpty { "分享歌单 $code" }
            val count = getLong(o, "trackCount").toInt()
            val cover = getString(o, "cover").let { if (it.startsWith("/")) SbMusicConfig.absoluteUrl(it) else it }
            out.add(NeteasePlaylist(pid, "[只读] $title", count, cover, false))
        }
        return out
    }

    fun resolvePlaylistTracks(id: Long): List<NeteaseTrack> = when (id) {
        UNIFIED_PLAYLIST_ID, LOCAL_FAV_PLAYLIST_ID -> fetchAllFavorites()
        DAILY_SELF_PLAYLIST_ID -> fetchDaily("self")
        DAILY_NETEASE_PLAYLIST_ID -> fetchDaily("netease")
        DAILY_KUGOU_PLAYLIST_ID -> fetchDaily("kugou")
        DAILY_QISHUI_PLAYLIST_ID -> fetchDaily("qishui")
        else -> {
            val code = shareCodeByPlaylistId[id] ?: return emptyList()
            dynamicSharePlaylists[code] ?: fetchShare(code)?.tracks ?: emptyList()
        }
    }

    /** 上报听歌时长心跳（秒），计入 SBmusic 听歌时长榜单 */
    fun sendHeartbeat(seconds: Int = 15) {
        if (!SbMusicConfig.reportListeningStats || !loggedIn) return
        val body = JsonObject().apply {
            addProperty("seconds", seconds.coerceIn(1, 60))
            addProperty("client", "mc")
        }
        requestJson("POST", "/api/stats/heartbeat", body, timeoutMs = 8_000)
    }

    /** 探测本地桌面端联动模式是否在线 */
    fun isDesktopBridgeOnline(): Boolean {
        val resp = requestJson("GET", "/api/health", baseUrl = SbMusicConfig.desktopBridgeUrl, timeoutMs = 1_500)
        return resp?.get("ok")?.asBoolean == true
    }

    /** 申请全端扫码登录会话（免登录） */
    data class QrSession(val id: String, val payload: String)
    data class QrStatus(val status: String, val token: String = "")

    fun createQrSession(device: String = "SBmusic-MC"): QrSession? {
        val body = JsonObject().apply { addProperty("device", device) }
        val resp = requestJson("POST", "/api/auth/qr/create", body, timeoutMs = 8_000) ?: return null
        if (resp.get("ok")?.asBoolean != true) return null
        val id = getString(resp, "id")
        val payload = getString(resp, "payload")
        return if (id.isNotBlank() && payload.isNotBlank()) QrSession(id, payload) else null
    }

    /** 轮询扫码登录状态（免登录） */
    fun pollQrStatus(id: String): QrStatus {
        val resp = requestJson("GET", "/api/auth/qr/status?id=${enc(id)}", timeoutMs = 8_000) ?: return QrStatus("error")
        val st = getString(resp, "status")
        val tk = getString(resp, "token")
        return QrStatus(st.ifBlank { "pending" }, tk)
    }
}

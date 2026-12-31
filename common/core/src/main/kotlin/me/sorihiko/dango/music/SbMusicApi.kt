package me.sorihiko.dango.music

import com.google.gson.JsonArray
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
 */
object SbMusicApi {
    const val UNIFIED_PLAYLIST_ID = -900_001L
    const val LOCAL_FAV_PLAYLIST_ID = -900_002L
    const val PLATFORM_NETEASE_PLAYLIST_ID = -900_003L
    const val PLATFORM_KUGOU_PLAYLIST_ID = -900_004L
    const val PLATFORM_QISHUI_PLAYLIST_ID = -900_005L
    const val PLATFORM_SPOTIFY_PLAYLIST_ID = -900_006L
    const val UPLOAD_PLAYLIST_ID = -900_007L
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

    /** 服务器歌单缓存（/api/library 的 playlists） */
    private val serverPlaylistTracks = ConcurrentHashMap<Long, List<NeteaseTrack>>()

    /** 各平台独立收藏缓存（/api/account/favorites/all 的 platforms） */
    private val platformPlaylistTracks = ConcurrentHashMap<Long, List<NeteaseTrack>>()
    @Volatile private var unifiedTracksCache: List<NeteaseTrack> = emptyList()
    @Volatile private var unifiedCacheAt = 0L

    /** 缓存每首歌完整的 raw JSON 对象，用于收藏上报（/api/library/favorites/toggle） */
    private val rawTrackCache = ConcurrentHashMap<String, JsonObject>()
    private val favoriteIds = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var favSyncedAt = 0L

    fun isFavorite(track: NeteaseTrack): Boolean {
        if (!loggedIn) return false
        val now = System.currentTimeMillis()
        if (now - favSyncedAt > 60_000L) {
            refreshFavoriteIds()
        }
        val key = "${track.name.trim().lowercase()}|${track.artists.joinToString(" / ").trim().lowercase()}"
        return favoriteIds.contains(track.nativeId) || favoriteIds.contains(key)
    }

    private fun refreshFavoriteIds() {
        favSyncedAt = System.currentTimeMillis()
        val list = fetchAllFavorites()
        favoriteIds.clear()
        for (t in list) {
            favoriteIds.add(t.nativeId)
            val key = "${t.name.trim().lowercase()}|${t.artists.joinToString(" / ").trim().lowercase()}"
            favoriteIds.add(key)
        }
    }

    fun setFavorite(track: NeteaseTrack, like: Boolean): Boolean {
        if (!loggedIn) return false
        val raw = rawTrackCache[track.nativeId] ?: JsonObject().apply {
            addProperty("id", track.nativeId)
            addProperty("title", track.name)
            addProperty("artist", track.artists.joinToString(" / "))
            addProperty("album", track.albumName)
            addProperty("duration", track.durationMs / 1000L)
            addProperty("cover", track.coverUrl)
            sourceCache[track.nativeId]?.let { add("sources", it) }
        }
        val body = JsonObject().apply { add("track", raw) }
        val resp = requestJson("POST", "/api/library/favorites/toggle", body, timeoutMs = 10_000) ?: return false
        if (resp.get("ok")?.asBoolean != true) return false
        val key = "${track.name.trim().lowercase()}|${track.artists.joinToString(" / ").trim().lowercase()}"
        val isNowFav = resp.get("favorited")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: like
        if (isNowFav) {
            favoriteIds.add(track.nativeId)
            favoriteIds.add(key)
        } else {
            favoriteIds.remove(track.nativeId)
            favoriteIds.remove(key)
        }
        return isNowFav
    }

    /** 音源状态徽章缓存（nativeId -> 精简音源状态列表） */
    data class SourceBadge(val label: String, val isVip: Boolean, val isPlayable: Boolean)
    private val sourceBadgeCache = ConcurrentHashMap<String, List<SourceBadge>>()

    fun getSourceBadges(nativeId: String): List<SourceBadge> = sourceBadgeCache[nativeId].orEmpty()

    /** 每日推荐内存缓存（5 分钟） */
    private val dailyCache = ConcurrentHashMap<String, Pair<Long, List<NeteaseTrack>>>()
    @Volatile private var cachedDailySources: Pair<Long, List<DailySourceMeta>>? = null

    data class DailySourceMeta(val id: String, val label: String)

    private fun enc(s: String): String = URLEncoder.encode(s, StandardCharsets.UTF_8.name())

    /** 从任意输入文本中提取 SBmusic 分享码 */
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
                setRequestProperty("User-Agent", "SBmusic-MC/0.1")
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

    /** 将外部防盗链图片自动包装为 SBmusic 服务端 /api/proxy/image 代理链接 */
    fun normalizeCoverUrl(raw: String, provider: String = ""): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("/")) return SbMusicConfig.absoluteUrl(s)
        val https = if (s.startsWith("http://")) "https://" + s.removePrefix("http://") else s
        val host = try { URL(https).host.lowercase() } catch (_: Exception) { return https }
        if (host.contains("dnjcz.cn") || host.endsWith(".126.net") || host.endsWith(".163.com")) {
            return https
        }
        val p = provider.ifBlank { "bilibili" }
        return SbMusicConfig.apiBase() + "/api/proxy/image?url=${enc(https)}&provider=${enc(p)}"
    }

    /** 将 SBmusic 服务端返回的曲目对象转换为 NeteaseTrack（保留多源信息） */
    fun parseTrack(raw: JsonObject): NeteaseTrack? {
        val title = getString(raw, "title").ifEmpty { getString(raw, "name") }
        if (title.isBlank()) return null
        val artistRaw = getString(raw, "artist").ifEmpty { "未知歌手" }
        val artists = artistRaw.split("/", "、").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(artistRaw) }
        val album = getString(raw, "album")
        val durationSec = getLong(raw, "duration")
        val durationMs = if (durationSec > 10_000L) durationSec else durationSec * 1000L

        val sourcesEl = raw.get("sources")
        val sources = if (sourcesEl != null && sourcesEl.isJsonArray) sourcesEl.asJsonArray else JsonArray()
        val firstSource = sources.firstOrNull { it.isJsonObject }?.asJsonObject
        val provider = getString(firstSource, "provider").ifEmpty { getString(raw, "provider") }
        val songId = getString(firstSource, "songId").ifEmpty { getString(raw, "songId") }

        val coverRaw = getString(raw, "cover").ifEmpty { getString(firstSource, "cover") }
        val cover = normalizeCoverUrl(coverRaw, provider)

        val nativeId = getString(raw, "id").ifEmpty {
            if (provider.isNotEmpty() && songId.isNotEmpty()) "$provider:$songId"
            else "$title|$artistRaw"
        }
        val mediaId = if (provider.isNotEmpty() && songId.isNotEmpty()) "$provider:$songId" else nativeId
        val albumId = getString(firstSource, "albumId")
        rawTrackCache[nativeId] = raw

        if (sources.size() > 0) {
            sourceCache[nativeId] = sources
            val badges = ArrayList<SourceBadge>()
            for (el in sources) {
                val so = el as? JsonObject ?: continue
                val pName = getString(so, "providerName").ifBlank { getString(so, "provider") }
                    .replace("音乐", "")
                    .ifBlank { "音源" }
                val isVip = so.get("vipRequired")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
                val playable = so.get("playable")?.takeIf { it.isJsonPrimitive }?.asBoolean != false
                val tag = if (isVip) "$pName·VIP" else if (playable) "$pName·免费" else pName
                if (badges.none { it.label == tag }) {
                    badges.add(SourceBadge(tag, isVip, playable && !isVip))
                }
            }
            if (badges.isNotEmpty()) sourceBadgeCache[nativeId] = badges.take(3)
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

    /** 刷新当前登录用户信息 */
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

    val loggedIn: Boolean
        get() {
            SbMusicConfig.load()
            return SbMusicConfig.token.isNotBlank()
        }

    /** 联合搜索（支持分享码/链接直达） */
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
        val arr = resp.getAsJsonArray("items") ?: resp.getAsJsonArray("tracks") ?: return emptyList()
        return arr.mapNotNull { el -> if (el.isJsonObject) parseTrack(el.asJsonObject) else null }
    }

    /** 调用 /api/track/resolve 解析播放直链（适配后端 selected.playUrl 字段，默认排除 MC 无法解码的 m4a 视频流） */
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

        // MC 内置解码器支持 MP3 / FLAC / Ogg Vorbis，排除仅返回 m4a/aac 的视频源
        val excludeArr = JsonArray().apply { add(com.google.gson.JsonPrimitive("bilibili")) }
        val body = JsonObject().apply {
            add("sources", sources)
            addProperty("preferredQuality", SbMusicConfig.preferredQuality)
            addProperty("allowTrialFallback", true)
            add("excludeProviders", excludeArr)
        }
        val resp = requestJson("POST", "/api/track/resolve", body, timeoutMs = 18_000) ?: return null
        if (resp.get("ok")?.asBoolean != true) return null

        val sel = resp.getAsJsonObject("selected")
        val directUrl = getString(sel, "directUrl")
        val proxyUrl = getString(sel, "proxyUrl")
        val playUrl = getString(sel, "playUrl")
            .ifEmpty { getString(resp, "streamUrl") }
            .ifEmpty { getString(resp, "url") }

        val fallbackRaw = proxyUrl.ifEmpty { playUrl }
        val rawUrl = directUrl.ifEmpty { fallbackRaw }
        if (rawUrl.isBlank()) return null

        val finalUrl = SbMusicConfig.absoluteUrl(rawUrl)
        val fallbackUrl = if (fallbackRaw.isNotBlank()) SbMusicConfig.absoluteUrl(fallbackRaw) else ""
        if (directUrl.isNotBlank() && fallbackUrl.isNotBlank() && fallbackUrl != finalUrl) {
            directFallbackCache[finalUrl] = fallbackUrl
        }
        val headersObj = sel?.getAsJsonObject("headers")
        if (headersObj != null && headersObj.size() > 0) {
            val map = LinkedHashMap<String, String>()
            headersObj.entrySet().forEach { (k, v) ->
                if (v.isJsonPrimitive) map[k] = v.asString
            }
            if (map.isNotEmpty()) directHeadersCache[finalUrl] = map
        }
        val trialOnly = sel?.get("isTrial")?.takeIf { it.isJsonPrimitive }?.asBoolean == true ||
            resp.get("trialOnly")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        val replaced = resp.get("autoSwitched")?.takeIf { it.isJsonPrimitive }?.asBoolean == true ||
            resp.get("replaced")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        return NeteaseApi.SongUrl(finalUrl, trialOnly = trialOnly, replaced = replaced)
    }

    private val directFallbackCache = ConcurrentHashMap<String, String>()
    private val directHeadersCache = ConcurrentHashMap<String, Map<String, String>>()

    /** 下载音频字节流（跟随重定向；若直连 CDN 失败则自动回退 proxyUrl） */
    fun downloadAudio(url: String): ByteArray? {
        val absUrl = SbMusicConfig.absoluteUrl(url)
        val directHeaders = directHeadersCache[absUrl]
        val firstAttempt = downloadAudioOnce(absUrl, directHeaders)
        if (firstAttempt != null) return firstAttempt

        val fallback = directFallbackCache[absUrl]
        if (!fallback.isNullOrBlank() && fallback != absUrl) {
            DangoLogger.info("SBmusic direct stream failed, falling back to proxy: {}", fallback)
            return downloadAudioOnce(fallback, null)
        }
        return null
    }

    private fun downloadAudioOnce(url: String, extraHeaders: Map<String, String>?): ByteArray? {
        var current = url
        repeat(5) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "SBmusic-MC/0.1")
                    extraHeaders?.forEach { (k, v) ->
                        if (k.isNotBlank() && v.isNotBlank()) setRequestProperty(k, v)
                    }
                    if (current.startsWith(SbMusicConfig.apiBase()) && SbMusicConfig.token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${SbMusicConfig.token}")
                    }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) return null
                return conn.inputStream.use { input ->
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
                return null
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    /** 获取歌词（依次尝试全部可用候选源，避免首源无歌词导致空白） */
    fun fetchLyricRaw(track: NeteaseTrack): String {
        val candidates = ArrayList<Triple<String, String, String>>()
        val cached = sourceCache[track.nativeId]
        if (cached != null && cached.size() > 0) {
            for (el in cached) {
                val s = el as? JsonObject ?: continue
                val p = getString(s, "provider")
                val id = getString(s, "songId")
                val alb = getString(s, "albumId")
                if (p.isNotEmpty() && id.isNotEmpty()) candidates.add(Triple(p, id, alb))
            }
        }
        if (candidates.isEmpty()) {
            val idx = track.mediaId.indexOf(':')
            if (idx > 0) {
                candidates.add(Triple(track.mediaId.substring(0, idx), track.mediaId.substring(idx + 1), track.albumId))
            }
        }
        for ((provider, songId, alb) in candidates.take(4)) {
            val q = "/api/track/lyric?provider=${enc(provider)}&songId=${enc(songId)}" +
                if (alb.isNotEmpty()) "&albumId=${enc(alb)}" else ""
            val resp = requestJson("GET", q, timeoutMs = 8_000) ?: continue
            val lyric = getString(resp, "lyric")
            if (lyric.isNotBlank()) return lyric
        }
        return ""
    }

    /** 统一收藏夹（同时缓存各平台独立收藏，避免重复请求） */
    fun fetchAllFavorites(forceRefresh: Boolean = false): List<NeteaseTrack> {
        if (!loggedIn) return emptyList()
        val now = System.currentTimeMillis()
        if (!forceRefresh && unifiedTracksCache.isNotEmpty() && now - unifiedCacheAt < 60_000L) {
            return unifiedTracksCache
        }
        val resp = requestJson("GET", "/api/account/favorites/all", timeoutMs = 20_000) ?: return unifiedTracksCache
        if (resp.get("ok")?.asBoolean != true) return unifiedTracksCache

        val arr = resp.getAsJsonArray("unified") ?: resp.getAsJsonArray("tracks") ?: resp.getAsJsonArray("items")
        val unified = arr?.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }.orEmpty()
        unifiedTracksCache = unified
        unifiedCacheAt = now

        // 缓存本站收藏与上传
        resp.getAsJsonArray("local")?.let { la ->
            val list = la.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
            if (list.isNotEmpty()) serverPlaylistTracks[LOCAL_FAV_PLAYLIST_ID] = list
        }
        resp.getAsJsonArray("uploads")?.let { ua ->
            val list = ua.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
            if (list.isNotEmpty()) platformPlaylistTracks[UPLOAD_PLAYLIST_ID] = list
        }

        // 缓存各平台独立收藏（网易云 / 酷狗 / 汽水等）
        resp.getAsJsonObject("platforms")?.let { pf ->
            val mapping = listOf(
                "netease" to PLATFORM_NETEASE_PLAYLIST_ID,
                "kugou" to PLATFORM_KUGOU_PLAYLIST_ID,
                "qishui" to PLATFORM_QISHUI_PLAYLIST_ID,
                "spotify" to PLATFORM_SPOTIFY_PLAYLIST_ID,
            )
            for ((key, pid) in mapping) {
                val pArr = pf.getAsJsonArray(key) ?: continue
                val list = pArr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
                if (list.isNotEmpty()) platformPlaylistTracks[pid] = list
                else platformPlaylistTracks.remove(pid)
            }
        }
        return unified
    }

    /** 返回各平台独立收藏歌单（仅返回有曲目的平台） */
    fun getPlatformPlaylists(): List<NeteasePlaylist> {
        val defaultCover = SbMusicConfig.absoluteUrl("/icon.jpg")
        val out = ArrayList<NeteasePlaylist>()
        val defs = listOf(
            PLATFORM_NETEASE_PLAYLIST_ID to "网易云收藏",
            PLATFORM_KUGOU_PLAYLIST_ID to "酷狗收藏",
            PLATFORM_QISHUI_PLAYLIST_ID to "汽水收藏",
            UPLOAD_PLAYLIST_ID to "我的上传",
        )
        for ((pid, label) in defs) {
            val list = platformPlaylistTracks[pid].orEmpty()
            if (list.isEmpty()) continue
            val cover = list.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty().ifBlank { defaultCover }
            out.add(NeteasePlaylist(pid, label, list.size, cover, true))
        }
        return out
    }

    /** 一次性获取可用日推源并缓存首份推荐（避免串行 4 次请求卡死） */
    fun fetchAvailableDailySources(): List<DailySourceMeta> {
        if (!loggedIn) return emptyList()
        val now = System.currentTimeMillis()
        cachedDailySources?.let { (at, list) ->
            if (now - at < 5 * 60_000L && list.isNotEmpty()) return list
        }
        val resp = requestJson("GET", "/api/recommend/daily?source=auto", timeoutMs = 15_000) ?: return listOf(DailySourceMeta("self", "每日推荐"))
        val srcArr = resp.getAsJsonArray("availableSources")
        val metas = if (srcArr != null && srcArr.size() > 0) {
            srcArr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = getString(o, "id")
                val label = getString(o, "label").ifBlank { id }
                if (id.isBlank()) null else DailySourceMeta(id, label)
            }
        } else listOf(DailySourceMeta("self", "每日推荐"))

        val activeSource = getString(resp, "source").ifBlank { "self" }
        val itemsArr = resp.getAsJsonArray("items") ?: resp.getAsJsonArray("tracks")
        if (itemsArr != null) {
            val parsed = itemsArr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
            dailyCache[activeSource] = now to parsed
        }
        cachedDailySources = now to metas
        return metas
    }

    /** 每日推荐（带 5 分钟缓存） */
    fun fetchDaily(source: String = "self"): List<NeteaseTrack> {
        if (!loggedIn) return emptyList()
        val now = System.currentTimeMillis()
        dailyCache[source]?.let { (at, list) ->
            if (now - at < 5 * 60_000L && list.isNotEmpty()) return list
        }
        val resp = requestJson("GET", "/api/recommend/daily?source=${enc(source)}", timeoutMs = 20_000) ?: return emptyList()
        if (resp.get("ok")?.asBoolean != true) return emptyList()
        val arr = resp.getAsJsonArray("items") ?: resp.getAsJsonArray("tracks") ?: return emptyList()
        val list = arr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
        if (list.isNotEmpty()) dailyCache[source] = now to list
        return list
    }

    /** 获取指定日推源的缓存首曲封面（不发额外 HTTP） */
    fun cachedDailyCover(source: String): String =
        dailyCache[source]?.second?.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()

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
            val cover = normalizeCoverUrl(getString(o, "cover"))
            out.add(NeteasePlaylist(pid, "[只读] $title", count, cover, false))
        }
        return out
    }

    /** 同步服务器自建/聚合歌单列表（/api/library） */
    fun fetchServerPlaylists(): List<NeteasePlaylist> {
        if (!loggedIn) return emptyList()
        val resp = requestJson("GET", "/api/library", timeoutMs = 15_000) ?: return emptyList()
        if (resp.get("ok")?.asBoolean != true) return emptyList()
        val out = ArrayList<NeteasePlaylist>()
        val favArr = resp.getAsJsonArray("favorites")
        if (favArr != null && favArr.size() > 0) {
            val favTracks = favArr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
            serverPlaylistTracks[LOCAL_FAV_PLAYLIST_ID] = favTracks
            val cover = favTracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
                .ifBlank { SbMusicConfig.absoluteUrl("/icon.jpg") }
            out.add(NeteasePlaylist(LOCAL_FAV_PLAYLIST_ID, "本站收藏", favTracks.size, cover, true))
        }
        val plArr = resp.getAsJsonArray("playlists") ?: return out
        for (el in plArr) {
            val p = el as? JsonObject ?: continue
            val rawId = getString(p, "id")
            if (rawId.isBlank()) continue
            val name = getString(p, "name").ifBlank { "未命名歌单" }
            val tracksArr = p.getAsJsonArray("tracks") ?: JsonArray()
            val tracks = tracksArr.mapNotNull { if (it.isJsonObject) parseTrack(it.asJsonObject) else null }
            val pid = MusicSources.stableId(MusicSource.SBMUSIC, "pl:$rawId")
            serverPlaylistTracks[pid] = tracks
            val cover = normalizeCoverUrl(getString(p, "cover"))
                .ifBlank { tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
                .ifBlank { SbMusicConfig.absoluteUrl("/icon.jpg") }
            out.add(NeteasePlaylist(pid, name, tracks.size, cover, true))
        }
        return out
    }

    fun resolvePlaylistTracks(id: Long): List<NeteaseTrack> = when (id) {
        UNIFIED_PLAYLIST_ID -> fetchAllFavorites(forceRefresh = true)
        LOCAL_FAV_PLAYLIST_ID -> serverPlaylistTracks[LOCAL_FAV_PLAYLIST_ID] ?: fetchAllFavorites()
        PLATFORM_NETEASE_PLAYLIST_ID,
        PLATFORM_KUGOU_PLAYLIST_ID,
        PLATFORM_QISHUI_PLAYLIST_ID,
        PLATFORM_SPOTIFY_PLAYLIST_ID,
        UPLOAD_PLAYLIST_ID -> {
            platformPlaylistTracks[id] ?: run {
                fetchAllFavorites(forceRefresh = true)
                platformPlaylistTracks[id].orEmpty()
            }
        }
        DAILY_SELF_PLAYLIST_ID -> fetchDaily("self")
        DAILY_NETEASE_PLAYLIST_ID -> fetchDaily("netease")
        DAILY_KUGOU_PLAYLIST_ID -> fetchDaily("kugou")
        DAILY_QISHUI_PLAYLIST_ID -> fetchDaily("qishui")
        else -> {
            serverPlaylistTracks[id]?.let { return it }
            val code = shareCodeByPlaylistId[id] ?: return emptyList()
            dynamicSharePlaylists[code] ?: fetchShare(code)?.tracks ?: emptyList()
        }
    }

    /** 创建单曲分享链接（调用后端 POST /api/share） */
    fun createShareTrack(track: NeteaseTrack): String? {
        if (!loggedIn) return null
        val raw = rawTrackCache[track.nativeId] ?: JsonObject().apply {
            addProperty("id", track.nativeId)
            addProperty("title", track.name)
            addProperty("artist", track.artists.joinToString(" / "))
            addProperty("album", track.albumName)
            addProperty("duration", track.durationMs / 1000L)
            addProperty("cover", track.coverUrl)
            sourceCache[track.nativeId]?.let { add("sources", it) }
        }
        val body = JsonObject().apply {
            addProperty("type", "track")
            addProperty("title", track.name)
            addProperty("subtitle", track.artists.joinToString(" / "))
            add("track", raw)
        }
        val resp = requestJson("POST", "/api/share", body, timeoutMs = 10_000) ?: return null
        if (resp.get("ok")?.asBoolean != true) return null
        return getString(resp, "url").ifBlank {
            val id = getString(resp, "id")
            if (id.isNotBlank()) SbMusicConfig.apiBase() + "/?share=$id" else ""
        }.ifBlank { null }
    }

    /** 创建歌单分享链接（调用后端 POST /api/share） */
    fun createSharePlaylist(playlistName: String, tracks: List<NeteaseTrack>): String? {
        if (!loggedIn || tracks.isEmpty()) return null
        val arr = JsonArray()
        for (t in tracks) {
            val raw = rawTrackCache[t.nativeId] ?: JsonObject().apply {
                addProperty("id", t.nativeId)
                addProperty("title", t.name)
                addProperty("artist", t.artists.joinToString(" / "))
                addProperty("album", t.albumName)
                addProperty("duration", t.durationMs / 1000L)
                addProperty("cover", t.coverUrl)
                sourceCache[t.nativeId]?.let { add("sources", it) }
            }
            arr.add(raw)
        }
        val body = JsonObject().apply {
            addProperty("type", "playlist")
            addProperty("title", playlistName.ifBlank { "分享歌单" })
            addProperty("subtitle", "共 ${tracks.size} 首歌曲")
            add("tracks", arr)
        }
        val resp = requestJson("POST", "/api/share", body, timeoutMs = 15_000) ?: return null
        if (resp.get("ok")?.asBoolean != true) return null
        return getString(resp, "url").ifBlank {
            val id = getString(resp, "id")
            if (id.isNotBlank()) SbMusicConfig.apiBase() + "/?share=$id" else ""
        }.ifBlank { null }
    }

    /** 上报听歌时长心跳（秒） */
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

    /** 清空登出缓存 */
    fun clearCaches() {
        dailyCache.clear()
        cachedDailySources = null
        dynamicSharePlaylists.clear()
        shareCodeByPlaylistId.clear()
        serverPlaylistTracks.clear()
        platformPlaylistTracks.clear()
        unifiedTracksCache = emptyList()
        unifiedCacheAt = 0L
        sourceBadgeCache.clear()
        rawTrackCache.clear()
        favoriteIds.clear()
        favSyncedAt = 0L
    }
}

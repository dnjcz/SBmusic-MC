package me.sorihiko.dango.music

import me.sorihiko.dango.lyrics.LyricLine
import me.sorihiko.dango.lyrics.Lyrics
import java.util.regex.Pattern

/**
 * SBmusic 音源适配器
 */
object SbMusicSource : MusicSourceApi {
    override val source = MusicSource.SBMUSIC

    override val libraryWarning: String
        get() = if (SbMusicApi.loggedIn) "" else "请先扫码或粘贴 Token 登录 SBmusic"

    override val canLike: Boolean
        get() = SbMusicApi.loggedIn

    override fun likedState(track: NeteaseTrack): Boolean = SbMusicApi.isFavorite(track)

    override fun setLiked(track: NeteaseTrack, like: Boolean) {
        SbMusicApi.setFavorite(track, like)
    }

    override fun search(query: String): List<NeteaseTrack> = SbMusicApi.search(query)

    override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = SbMusicApi.resolveStream(track)

    override fun lyrics(track: NeteaseTrack): Lyrics? {
        val raw = SbMusicApi.fetchLyricRaw(track)
        if (raw.isBlank()) return null
        return parseLrc(raw)
    }

    override fun playlists(): List<NeteasePlaylist> {
        if (!SbMusicApi.loggedIn) return emptyList()
        val defaultCover = SbMusicConfig.absoluteUrl("/icon.jpg")
        // 并发拉取：统一收藏夹（含各平台独立收藏）、服务器自建歌单、订阅的只读分享歌单
        val favFuture = java.util.concurrent.CompletableFuture.supplyAsync { SbMusicApi.fetchAllFavorites(forceRefresh = true) }
        val serverFuture = java.util.concurrent.CompletableFuture.supplyAsync { SbMusicApi.fetchServerPlaylists() }
        val shareFuture = java.util.concurrent.CompletableFuture.supplyAsync { SbMusicApi.fetchSubscribedShares() }

        val unifiedTracks = try { favFuture.get() } catch (_: Exception) { emptyList() }
        val serverLists = try { serverFuture.get() } catch (_: Exception) { emptyList() }
        val shareLists = try { shareFuture.get() } catch (_: Exception) { emptyList() }

        val unifiedCover = unifiedTracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty().ifBlank { defaultCover }
        val out = ArrayList<NeteasePlaylist>()
        // 1) 聚合歌单（统一收藏夹）始终放最顶上
        out.add(NeteasePlaylist(SbMusicApi.UNIFIED_PLAYLIST_ID, "统一收藏夹", unifiedTracks.size, unifiedCover, true))
        // 2) 服务器歌单：若名称含“聚合”，紧贴最顶上
        val aggServer = serverLists.filter { it.name.contains("聚合") }
        val otherServer = serverLists.filterNot { it.name.contains("聚合") }
        out.addAll(aggServer)
        // 3) 各平台独立收藏（网易云 / 酷狗 / 汽水 / 上传）
        out.addAll(SbMusicApi.getPlatformPlaylists())
        // 4) 其余服务器歌单（本站收藏、自建歌单）——避免和聚合重复名称
        out.addAll(otherServer)
        // 5) 订阅的只读分享歌单
        out.addAll(shareLists)
        return out
    }

    override fun recommend(): List<NeteasePlaylist> {
        if (!SbMusicApi.loggedIn) return emptyList()
        val defaultCover = SbMusicConfig.absoluteUrl("/icon.jpg")
        // 获取用户实际可用的日推源；除 self (SoundBridge) 外，其他日推封面统一取列表第一首歌的封面
        val metas = SbMusicApi.fetchAvailableDailySources()
        return metas.mapNotNull { meta ->
            val pid = when (meta.id) {
                "self" -> SbMusicApi.DAILY_SELF_PLAYLIST_ID
                "netease" -> SbMusicApi.DAILY_NETEASE_PLAYLIST_ID
                "kugou" -> SbMusicApi.DAILY_KUGOU_PLAYLIST_ID
                "qishui" -> SbMusicApi.DAILY_QISHUI_PLAYLIST_ID
                else -> return@mapNotNull null
            }
            val cover = if (meta.id == "self") {
                defaultCover
            } else {
                var c = SbMusicApi.cachedDailyCover(meta.id)
                if (c.isBlank()) {
                    val items = SbMusicApi.fetchDaily(meta.id)
                    c = items.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
                }
                c.ifBlank { defaultCover }
            }
            NeteasePlaylist(pid, meta.label, 30, cover, false)
        }
    }

    override fun playlistTracks(id: Long): List<NeteaseTrack> = SbMusicApi.resolvePlaylistTracks(id)

    private val LRC_LINE = Pattern.compile("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?](.*)""")

    /** 支持双语翻译合并的 LRC 解析器（同一时间戳第二行自动作为 translation） */
    private fun parseLrc(lrc: String): Lyrics? {
        val ordered = LinkedHashMap<Long, MutableList<String>>()
        for (rawLine in lrc.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val m = LRC_LINE.matcher(trimmed)
            if (!m.find()) continue
            val min = m.group(1).toLongOrNull() ?: continue
            val sec = m.group(2).toLongOrNull() ?: continue
            val fracRaw = m.group(3).orEmpty()
            val ms = when (fracRaw.length) {
                0 -> 0L
                1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                else -> fracRaw.take(3).toLongOrNull() ?: 0L
            }
            val text = m.group(4).trim()
            if (text.isEmpty()) continue
            val timeMs = min * 60_000L + sec * 1_000L + ms
            ordered.getOrPut(timeMs) { ArrayList(2) }.add(text)
        }
        if (ordered.isEmpty()) return null
        val lines = ordered.entries.sortedBy { it.key }.map { (timeMs, texts) ->
            val primary = texts[0]
            val trans = texts.getOrNull(1)?.takeIf { it != primary }
            LyricLine(timeMs, primary, translation = trans)
        }
        return Lyrics(lines, "SBmusic")
    }
}

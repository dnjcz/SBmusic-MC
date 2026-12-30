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
        // 标记 owned = true，使首页空闲态能直接显示「播放我喜欢的」
        val base = listOf(
            NeteasePlaylist(SbMusicApi.UNIFIED_PLAYLIST_ID, "统一收藏夹", 0, defaultCover, true),
        )
        return base + SbMusicApi.fetchSubscribedShares()
    }

    override fun recommend(): List<NeteasePlaylist> {
        if (!SbMusicApi.loggedIn) return emptyList()
        val defaultCover = SbMusicConfig.absoluteUrl("/icon.jpg")
        // 仅发 1 次请求获取用户实际可用的日推源
        val metas = SbMusicApi.fetchAvailableDailySources()
        return metas.mapNotNull { meta ->
            val pid = when (meta.id) {
                "self" -> SbMusicApi.DAILY_SELF_PLAYLIST_ID
                "netease" -> SbMusicApi.DAILY_NETEASE_PLAYLIST_ID
                "kugou" -> SbMusicApi.DAILY_KUGOU_PLAYLIST_ID
                "qishui" -> SbMusicApi.DAILY_QISHUI_PLAYLIST_ID
                else -> return@mapNotNull null
            }
            val cover = SbMusicApi.cachedDailyCover(meta.id).ifBlank { defaultCover }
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

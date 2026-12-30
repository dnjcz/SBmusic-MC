package me.sorihiko.dango.music

import me.sorihiko.dango.lyrics.LyricLine
import me.sorihiko.dango.lyrics.Lyrics
import java.util.regex.Pattern

/**
 * SBmusic 音源适配器：
 * - 搜索（支持关键词、分享码、分享链接）
 * - 智能多源播放解析（/api/track/resolve）
 * - 歌词解析（/api/track/lyric）
 * - 统一收藏夹 / 每日推荐 / 只读分享歌单
 */
object SbMusicSource : MusicSourceApi {
    override val source = MusicSource.SBMUSIC

    override val libraryWarning: String
        get() = if (SbMusicApi.loggedIn) "" else "未登录 SBmusic，请先在设置页填写 Token（仍可搜索与播放分享码）"

    override fun search(query: String): List<NeteaseTrack> = SbMusicApi.search(query)

    override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = SbMusicApi.resolveStream(track)

    override fun lyrics(track: NeteaseTrack): Lyrics? {
        val raw = SbMusicApi.fetchLyricRaw(track)
        if (raw.isBlank()) return null
        return parseLrc(raw)
    }

    override fun playlists(): List<NeteasePlaylist> {
        if (!SbMusicApi.loggedIn) return emptyList()
        val base = listOf(
            NeteasePlaylist(SbMusicApi.UNIFIED_PLAYLIST_ID, "统一收藏夹 (SBmusic)", 0, "", false),
        )
        return base + SbMusicApi.fetchSubscribedShares()
    }

    override fun recommend(): List<NeteasePlaylist> {
        if (!SbMusicApi.loggedIn) return emptyList()
        return listOf(
            NeteasePlaylist(SbMusicApi.DAILY_SELF_PLAYLIST_ID, "SBmusic 每日推荐", 30, "", false),
            NeteasePlaylist(SbMusicApi.DAILY_NETEASE_PLAYLIST_ID, "网易云日推 (经 SBmusic)", 30, "", false),
            NeteasePlaylist(SbMusicApi.DAILY_KUGOU_PLAYLIST_ID, "酷狗日推 (经 SBmusic)", 30, "", false),
            NeteasePlaylist(SbMusicApi.DAILY_QISHUI_PLAYLIST_ID, "汽水日推 (经 SBmusic)", 30, "", false),
        )
    }

    override fun playlistTracks(id: Long): List<NeteaseTrack> = SbMusicApi.resolvePlaylistTracks(id)

    private val LRC_LINE = Pattern.compile("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?](.*)""")

    /** 简易 LRC 解析器（复用 DangoMusic 的 LyricLine/Lyrics 3D 渲染模型） */
    private fun parseLrc(lrc: String): Lyrics? {
        val lines = ArrayList<LyricLine>()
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
            lines.add(LyricLine(min * 60_000L + sec * 1_000L + ms, text))
        }
        if (lines.isEmpty()) return null
        lines.sortBy { it.timeMs }
        return Lyrics(lines, "SBmusic")
    }
}

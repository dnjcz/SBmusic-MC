package me.sorihiko.dango.musicui

import me.sorihiko.dango.i18n.I18n

import me.sorihiko.dango.DangoClient
import me.sorihiko.dango.music.CloudDrives
import me.sorihiko.dango.music.CoverCache
import me.sorihiko.dango.music.MusicScreen
import me.sorihiko.dango.music.MusicSource
import me.sorihiko.dango.music.MusicSources
import me.sorihiko.dango.music.NativeAccounts
import me.sorihiko.dango.music.NeteaseApi
import me.sorihiko.dango.music.NeteasePlaylist
import me.sorihiko.dango.platform.Keys
import me.sorihiko.dango.ui.LayoutBounds
import me.sorihiko.dango.ui.ShapeStyle
import me.sorihiko.dango.ui.Theme
import me.sorihiko.dango.utils.Color

import kotlin.math.max
import kotlin.math.min

/**
 * "歌单"页左边的歌单列表：最上面"创建 / 收藏 / 专辑"三个标签，下面筛选框和这一组的列表（整列都能滚）。
 * "创建"里还有云盘。选中的歌单下面有一块"果冻"选中块（[JellyPill]）。
 */
internal class PlaylistRail(private val screen: MusicScreen) {
    private val ui = screen.ui

    /** 本帧画了歌单列表的区域（滚轮用），没画就是空的 */
    var area = LayoutBounds()

    // 筛选歌单名
    var filterText = ""
    var filterFocused = false
    var filterRect = LayoutBounds()
        private set

    // 平滑滚动（逻辑像素）
    private var target = 0f
    private var pos = 0f

    private val pill = JellyPill()

    // 三个标签下面的选中块：按"第几个标签"用弹簧滑过去
    private val tabPill = Spring(300f, 23f)
    private var tabSnap = true

    /** 下一帧把这个歌单滚到看得见的地方（换了标签之后用；列表还在读就等读到） */
    private var revealId: Long? = null

    fun reveal(id: Long) {
        revealId = id
        target = 0f
        pos = 0f
    }

    private fun selectTab(i: Int) {
        // 已经在"专辑"上再点一次：上次没读到就重读
        if (ScreenState.libraryTab == i) {
            if (i == 2) Library.loadAlbums(retry = true)
            return
        }
        ScreenState.libraryTab = i
        target = 0f
        pos = 0f
        if (i == 2) Library.loadAlbums(retry = true)
    }

    fun scroll(wheel: Int) {
        target += if (wheel > 0) -102f else 102f
    }

    private fun norm(s: String) = s.lowercase().replace(" ", "")

    fun draw(rail: LayoutBounds) {
        val ctx = ui.ctx
        val s = ScreenState
        ui.card(rail, Theme.CARD, 18f)
        val x = rail.x + 8f
        val iw = rail.width - 16f

        // 筛选框（已按需求移除顶部“创建 / 收藏 / 专辑”切换控件）
        filterRect = LayoutBounds(x, rail.y + 8f, iw, 28f)
        ui.card(filterRect, if (filterFocused) Theme.CARD_HOVER else Theme.CARD, 14f)
        if (filterFocused) ctx.drawShape(filterRect, ShapeStyle(Color(0f, 0f, 0f, 0f), 14f, 1f, RED))
        ctx.drawShape(LayoutBounds(filterRect.x + 10f, filterRect.y + 9f, 8f, 8f), ShapeStyle(Color(0f, 0f, 0f, 0f), 4f, 1.3f, Theme.TEXT_SECONDARY))
        ctx.drawShape(LayoutBounds(filterRect.x + 16.5f, filterRect.y + 16f, 4f, 1.5f), ShapeStyle(Theme.TEXT_SECONDARY, 0.75f))
        val caret = if (filterFocused && caretVisible()) "|" else ""
        val placeholder = filterText.isEmpty() && !filterFocused
        var shownText = if (placeholder) I18n.text("Filter playlists...") else filterText + caret
        val maxW = filterRect.width - 30f - (if (filterText.isNotEmpty()) 18f else 0f)
        while (shownText.length > 1 && ui.width(shownText, 11f) > maxW) shownText = shownText.substring(1)
        ui.text(shownText, filterRect.x + 26f, filterRect.y + 9f, 11f, if (placeholder) Theme.TEXT_TERTIARY else Theme.TEXT_PRIMARY)
        ui.hits += filterRect to {
            screen.blurTextFields()
            filterFocused = true
        }
        if (filterText.isNotEmpty()) {
            val xb = LayoutBounds(filterRect.right - 23f, filterRect.y + 5f, 18f, 18f)
            if (ui.hover(xb)) ctx.drawShape(xb, ShapeStyle(Theme.CARD_HOVER, 9f))
            ui.icon("×", xb.x + 9f, xb.y + 9f, 11f, Theme.TEXT_SECONDARY)
            ui.hits.add(ui.hits.size - 1, xb to { filterText = "" })     // 优先于筛选框本身
        }

        val source = MusicSources.selected
        val cloudId = CloudDrives.id(source)
        val all = Library.playlists.filterNot { it.id == cloudId }
        val liked = all.firstOrNull { it.id == me.sorihiko.dango.music.SbMusicApi.UNIFIED_PLAYLIST_ID } ?: all.firstOrNull { it.owned }
        val key = norm(filterText)
        fun match(p: NeteasePlaylist) = key.isEmpty() || norm(p.name).contains(key)
        val list = all.filter(::match)

        area = LayoutBounds(rail.x + 4f, filterRect.bottom + 8f, rail.width - 8f, rail.bottom - 6f - (filterRect.bottom + 8f))
        val rowH = 34f
        val cloud = if (key.isEmpty()) CloudDrives.entry(source) else null
        if (list.isEmpty()) {
            // 提示写在云盘那一行的下面，不和它叠在一起
            val my = area.y + (if (cloud != null) rowH else 0f)
            val loggedIn = if (source == MusicSource.SBMUSIC) me.sorihiko.dango.music.SbMusicApi.loggedIn
                else if (source == MusicSource.NETEASE) NeteaseApi.loggedIn else NativeAccounts.get(source) != null
            val loading = Library.playlistsLoading
            val msg = when {
                loading -> I18n.text("Loading...")
                !loggedIn -> I18n.text("Log in to see your playlists")
                key.isNotEmpty() -> I18n.text("No playlists")
                all.isEmpty() -> I18n.text("No playlists")
                else -> I18n.text("No playlists")
            }
            ui.text(ui.trim(msg, iw - 8f, 11f), x + 4f, my + 6f, 11f, Theme.TEXT_TERTIARY)
            if (loading) ui.progressBar(LayoutBounds(x + 4f, my + 24f, iw - 8f, 3f), null)
        }

        val total = (if (cloud != null) rowH else 0f) + list.size * rowH
        val maxScroll = max(0f, total + 6f - area.height)
        revealId?.let { id ->
            val idx = if (cloud?.id == id) 0 else list.indexOfFirst { it.id == id }.let { if (it >= 0 && cloud != null) it + 1 else it }
            if (idx >= 0) {
                target = idx * rowH - (area.height - rowH) / 2f
                pos = target.coerceIn(0f, maxScroll)
            }
            if (idx >= 0 || !Library.playlistsLoading) revealId = null
        }
        target = target.coerceIn(0f, maxScroll)
        pos = ui.approach(pos, target, 70f).coerceIn(0f, maxScroll)

        ui.beginClip(area)
        pill.draw(ui, area.x, area.width)
        var y = area.y - pos

        fun row(p: NeteasePlaylist, heart: Boolean, glyph: String) {
            val b = LayoutBounds(area.x, y, area.width, rowH - 2f)
            if (b.bottom > area.y && b.y < area.bottom) {
                val active = s.page == Page.PLAYLIST && s.opened?.id == p.id
                if (active) {
                    pill.aim("pl:${p.id}", b)
                } else if (ui.hover(b) && area.contains(ui.mx, ui.my)) {
                    ui.card(b, Theme.CARD_HOVER, 10f)
                }
                val thumb = if (heart || p.coverUrl.isEmpty()) null else CoverCache.playlistRounded(p, 0.25f)
                if (thumb != null) ui.drawCover(LayoutBounds(b.x + 8f, b.y + 5f, 22f, 22f), thumb)
                else ui.icon(if (heart) "♥" else glyph, b.x + 19f, b.y + 16f, 13f, if (heart || active) RED else Theme.TEXT_SECONDARY)
                val c = if (active || p.owned || p.album) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY
                ui.text(ui.trim(p.name, b.width - 48f, 12f), b.x + 40f, b.y + 10f, 12f, c, if (active) Theme.FONT_SEMIBOLD else Theme.FONT_REGULAR)
                ui.hits += b.intersect(area) to { screen.openPlaylist(p, null, true) }
            }
            y += rowH
        }

        if (cloud != null) row(cloud, false, "☁")
        for (p in list) {
            if (y > area.bottom) break
            row(p, p === liked, if (p.album) "◎" else "≡")
        }
        ui.endClip()

        if (maxScroll > 0f) {
            val th = max(24f, area.height * area.height / (total + 6f))
            val ty = area.y + (area.height - th) * (pos / maxScroll).coerceIn(0f, 1f)
            ctx.drawShape(LayoutBounds(rail.right - 5f, ty, 2.5f, th), ShapeStyle(Color(1f, 1f, 1f, 0.16f), 1.25f))
        }

    }

    /** 筛选框有焦点时的按键；返回 true 表示按键被吃掉了 */
    fun keyTyped(typedChar: Char, keyCode: Int): Boolean {
        if (!filterFocused) return false
        when {
            keyCode == Keys.ESCAPE -> { filterText = ""; filterFocused = false }
            keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> filterFocused = false
            keyCode == Keys.BACK -> if (filterText.isNotEmpty()) filterText = filterText.dropLast(1)
            DangoClient.platform.ctrlDown && keyCode == Keys.V -> {
                val clip = DangoClient.platform.clipboard.replace(Regex("[\\r\\n]"), " ")
                filterText = (filterText + clip).take(40)
            }
            DangoClient.platform.ctrlDown && keyCode == Keys.A -> filterText = ""
            Keys.isAllowedChar(typedChar) -> filterText = (filterText + typedChar).take(40)
        }
        target = 0f
        return true
    }
}

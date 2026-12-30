# Changelog · SBmusic-MC

## V0.1.0 (Build 1) - 2026-12-30
- **首发** 基于 [Sorihiko/DangoMusic](https://github.com/Sorihiko/DangoMusic)（GPL-3.0）二改，适配 **Minecraft Java 26.3 Fabric**
- **新增** `MusicSource.SBMUSIC` 音源适配器，默认直连 `https://m.dnjcz.cn` API（搜索、智能选源播放、歌词、统一收藏夹、每日推荐、只读分享歌单、15 秒听歌时长心跳上报）
- **新增** 纯客户端 / 纯服务端 / 双端三兼容（`environment: "*"` + 纯服务端安全入口 `SbMusicCommonEntry`），独立专服与局域网均支持多人听歌房
- **新增** 聊天分享码拦截，自动附带可点击 **`[SBmusic: 分享 <code>]`** 按钮
- **新增** 多人听歌房三级成员权限：`全部控制` / `自由点歌（插队下一首）` / `申请点歌（房主右上角弹窗审批）`
- **新增** 3D 空间歌词 + 可切换 2D 迷你 HUD 歌词条（自适应所有 GUI Scale）
- **新增** 双渠道免登录自动更新器（`SbMusicUpdater`，自动下载默认关、提示更新默认开）+ `/sbmusic` 客户端命令
- **新增** 兼容 **Mod Menu** (`modmenu-21.0.3.jar`) + 原生可视化设置界面 (`SbMusicConfigScreen`)

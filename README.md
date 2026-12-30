# SBmusic-MC (MC Java 26.3 Fabric)

基于 [Sorihiko/DangoMusic](https://github.com/Sorihiko/DangoMusic)（**GPL-3.0**）二次开发的 Minecraft Java `26.3` Fabric 音乐播放器 Mod，原生接入 **SBmusic**（`https://m.dnjcz.cn`）生态。

> **开源协议与致谢**
> - 本项目遵循 **GPL-3.0** 协议开源，完整保留原作者 **Sorihiko / DangoMusic** 的版权与许可证声明（见 [LICENSE](./LICENSE)）。
> - 本项目在二次开发过程中有 **AI 参与开发**。
> - SBmusic 后端、WebUI、桌面端、手机端仅通过标准 HTTP API 与本 Mod 通信。

## 核心特性

1. **SBmusic 音源原生接入**
   - 默认新增并选中 `SBmusic` 音源（`MusicSource.SBMUSIC`），兼容原有网易云 / QQ 音乐 / 酷狗音源。
   - 支持直连服务端 API（默认 `https://m.dnjcz.cn`，可在配置 `config/dangomusic/sbmusic.json` 修改），预留本地桌面端联动模式（`mode: "desktop"`）。
   - 支持联合搜索、`/api/track/resolve` 智能多源播放解析、`/api/track/lyric` 歌词解析、统一收藏夹、每日推荐（SBmusic / 网易 / 酷狗 / 汽水）及只读分享歌单。
   - 支持 **15 秒听歌时长心跳上报**（`POST /api/stats/heartbeat`），计入 SBmusic 听歌时长榜单。
2. **纯客户端 / 纯服务端 / 双端三兼容**
   - `environment: "*"`，提供纯服务端安全入口 `SbMusicCommonEntry`。
   - 网络通道可选：未安装客户端 Mod 的玩家照常进服，不受任何阻挡。
   - 聊天分享码自动识别：在双端服务器上发出 `https://m.dnjcz.cn/?share=<code>` 时，聊天框自动附带可点击的 **`[SBmusic: 分享 <code>]`** 按钮（仿 Xaero 小地图）。
   - 独立专服（Dedicated Server）与局域网房主均支持多人听歌房同步。
3. **多人听歌房三级成员权限**
   - `全部控制 (ALL)`：切歌 / 暂停 / 拖进度 / 换列表。
   - `自由点歌 (QUEUE_NEXT)`：成员点歌自动插队到房主队列下一首。
   - `申请点歌 (REQUEST)`：成员发起点歌请求，**房主右上角弹窗提示审批**，在听歌房页面点击「同意 / 拒绝」。
4. **3D 空间歌词 + 2D 迷你 HUD 歌词条**
   - 保留 DangoMusic 核心 3D 空间滚动歌词。
   - 新增 `2D mini HUD lyrics` 开关，可与 3D 歌词同时开启或单独切换，自适应所有 GUI Scale。

## 配置文件说明

- `config/dangomusic/sbmusic.json`：服务模式（`api` / `desktop`）、服务器地址、音质偏好、2D 歌词条开关等。
- 用户凭证目录 `sbmusic-token.txt`：保存 SBmusic Bearer Token（**不会**随整合包导出）。

## 构建说明（Minecraft 26.3 Fabric）

需要 **JDK 25**：

```powershell
cd modern26
.\gradlew.bat :26.3-fabric:build
```

产物位于 `modern26/versions/26.3-fabric/build/libs/`。

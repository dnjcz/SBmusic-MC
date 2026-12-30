package me.sorihiko.dango.fabric;

import me.sorihiko.dango.music.SbMusicApi;
import me.sorihiko.dango.music.SbMusicConfig;
import me.sorihiko.dango.music.SbMusicUpdater;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * SBmusic-MC 可视化配置界面（适配 Minecraft 26.3，支持 Mod Menu 与 /sbmusic config 打开）。
 */
public class SbMusicConfigScreen extends Screen {
    private static final String[] QUALITIES = {"standard", "320k", "flac"};
    private static final String[] VOL_LEVELS = {"low", "normal", "high"};

    private final Screen parent;

    private SbMusicConfig.Mode mode;
    private String preferredQuality;
    private boolean miniHudLyrics;
    private boolean reportStats;
    private boolean shareCodeAuto;
    private String updateChannel;
    private boolean autoUpdate;
    private boolean notifyUpdate;
    private boolean volumeNormalize;
    private String volumeLevel;

    private EditBox tokenBox;
    private EditBox serverUrlBox;

    public SbMusicConfigScreen(Screen parent) {
        super(Minecraft.getInstance(), Minecraft.getInstance().font, Component.literal("SBmusic-MC 设置"));
        this.parent = parent;
        SbMusicConfig.INSTANCE.load();
        this.mode = SbMusicConfig.INSTANCE.getMode();
        this.preferredQuality = SbMusicConfig.INSTANCE.getPreferredQuality();
        this.miniHudLyrics = SbMusicConfig.INSTANCE.getMiniHudLyrics();
        this.reportStats = SbMusicConfig.INSTANCE.getReportListeningStats();
        this.shareCodeAuto = SbMusicConfig.INSTANCE.getShareCodeAutoButton();
        this.updateChannel = SbMusicConfig.INSTANCE.getUpdateChannel();
        this.autoUpdate = SbMusicConfig.INSTANCE.getAutoUpdate();
        this.notifyUpdate = SbMusicConfig.INSTANCE.getNotifyUpdate();
        this.volumeNormalize = SbMusicConfig.INSTANCE.getVolumeNormalize();
        this.volumeLevel = SbMusicConfig.INSTANCE.getVolumeLevel();
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int leftX = cx - 154;
        int rightX = cx + 4;
        int btnW = 150;
        int rowH = 22;
        int y = 34;

        // 第 1 行：接入模式 + 音质偏好
        addRenderableWidget(Button.builder(modeLabel(), b -> {
            mode = (mode == SbMusicConfig.Mode.API) ? SbMusicConfig.Mode.DESKTOP : SbMusicConfig.Mode.API;
            b.setMessage(modeLabel());
        }).bounds(leftX, y, btnW, 20).build());

        addRenderableWidget(Button.builder(qualityLabel(), b -> {
            int idx = 0;
            for (int i = 0; i < QUALITIES.length; i++) {
                if (QUALITIES[i].equalsIgnoreCase(preferredQuality)) {
                    idx = i;
                    break;
                }
            }
            preferredQuality = QUALITIES[(idx + 1) % QUALITIES.length];
            b.setMessage(qualityLabel());
        }).bounds(rightX, y, btnW, 20).build());
        y += rowH;

        // 第 2 行：2D 迷你歌词 + 听歌时长上报
        addRenderableWidget(Button.builder(toggleLabel("2D 迷你歌词条", miniHudLyrics), b -> {
            miniHudLyrics = !miniHudLyrics;
            b.setMessage(toggleLabel("2D 迷你歌词条", miniHudLyrics));
        }).bounds(leftX, y, btnW, 20).build());

        addRenderableWidget(Button.builder(toggleLabel("听歌时长上报", reportStats), b -> {
            reportStats = !reportStats;
            b.setMessage(toggleLabel("听歌时长上报", reportStats));
        }).bounds(rightX, y, btnW, 20).build());
        y += rowH;

        // 第 3 行：聊天分享码按钮 + 更新渠道
        addRenderableWidget(Button.builder(toggleLabel("聊天分享码按钮", shareCodeAuto), b -> {
            shareCodeAuto = !shareCodeAuto;
            b.setMessage(toggleLabel("聊天分享码按钮", shareCodeAuto));
        }).bounds(leftX, y, btnW, 20).build());

        addRenderableWidget(Button.builder(channelLabel(), b -> {
            updateChannel = "beta".equals(updateChannel) ? "stable" : "beta";
            b.setMessage(channelLabel());
        }).bounds(rightX, y, btnW, 20).build());
        y += rowH;

        // 第 4 行：自动下载更新 + 发现新版本提示
        addRenderableWidget(Button.builder(toggleLabel("自动下载更新", autoUpdate), b -> {
            autoUpdate = !autoUpdate;
            b.setMessage(toggleLabel("自动下载更新", autoUpdate));
        }).bounds(leftX, y, btnW, 20).build());

        addRenderableWidget(Button.builder(toggleLabel("提示更新", notifyUpdate), b -> {
            notifyUpdate = !notifyUpdate;
            b.setMessage(toggleLabel("提示更新", notifyUpdate));
        }).bounds(rightX, y, btnW, 20).build());
        y += rowH;

        // 第 5 行：音量标准化 + 音量级别
        addRenderableWidget(Button.builder(toggleLabel("音量标准化", volumeNormalize), b -> {
            volumeNormalize = !volumeNormalize;
            b.setMessage(toggleLabel("音量标准化", volumeNormalize));
        }).bounds(leftX, y, btnW, 20).build());

        addRenderableWidget(Button.builder(volumeLevelLabel(), b -> {
            int idx = 1;
            for (int i = 0; i < VOL_LEVELS.length; i++) {
                if (VOL_LEVELS[i].equalsIgnoreCase(volumeLevel)) { idx = i; break; }
            }
            volumeLevel = VOL_LEVELS[(idx + 1) % VOL_LEVELS.length];
            b.setMessage(volumeLevelLabel());
        }).bounds(rightX, y, btnW, 20).build());
        y += rowH;

        // 第 6 行：检查更新 + 下载更新
        addRenderableWidget(Button.builder(Component.literal("立即检查更新"), b -> {
            applyConfig(false);
            SbMusicUpdater.checkAsync(true);
        }).bounds(leftX, y, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("下载最新安装包"), b -> {
            applyConfig(false);
            SbMusicUpdater.downloadAsync();
        }).bounds(rightX, y, btnW, 20).build());
        y += rowH + 16;

        // Token 输入框
        tokenBox = new EditBox(this.font, leftX, y, 308, 18, Component.literal("SBmusic Token"));
        tokenBox.setMaxLength(1024);
        tokenBox.setValue(SbMusicConfig.INSTANCE.getToken());
        tokenBox.setHint(Component.literal("粘贴 SBmusic 登录 Token（可选）"));
        addRenderableWidget(tokenBox);
        y += 34;

        // 服务器地址输入框（低调放底部防误触）
        serverUrlBox = new EditBox(this.font, leftX, y, 308, 18, Component.literal("服务器地址"));
        serverUrlBox.setMaxLength(256);
        serverUrlBox.setValue(SbMusicConfig.INSTANCE.getServerUrl());
        serverUrlBox.setHint(Component.literal("https://m.dnjcz.cn"));
        addRenderableWidget(serverUrlBox);

        // 底部保存 / 取消
        int bottomY = Math.min(this.height - 28, y + 36);
        addRenderableWidget(Button.builder(Component.literal("保存并返回"), b -> {
            applyConfig(true);
            onClose();
        }).bounds(leftX, bottomY, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("取消"), b -> onClose())
            .bounds(rightX, bottomY, btnW, 20).build());
    }

    private Component modeLabel() {
        return Component.literal("模式：" + (mode == SbMusicConfig.Mode.API ? "直连服务端" : "桌面端联动"));
    }

    private Component qualityLabel() {
        return Component.literal("音质：" + preferredQuality);
    }

    private Component channelLabel() {
        return Component.literal("渠道：" + ("beta".equals(updateChannel) ? "§e实验版" : "§a稳定版"));
    }

    private Component volumeLevelLabel() {
        String label = "low".equals(volumeLevel) ? "低音量" : ("high".equals(volumeLevel) ? "高音量" : "标准");
        return Component.literal("音量级别：" + label);
    }

    private Component toggleLabel(String name, boolean on) {
        return Component.literal(name + "：" + (on ? "§a开" : "§c关"));
    }

    private void applyConfig(boolean refreshUser) {
        SbMusicConfig cfg = SbMusicConfig.INSTANCE;
        cfg.setMode(mode);
        cfg.setPreferredQuality(preferredQuality);
        cfg.setMiniHudLyrics(miniHudLyrics);
        cfg.setReportListeningStats(reportStats);
        cfg.setShareCodeAutoButton(shareCodeAuto);
        cfg.setUpdateChannel(updateChannel);
        cfg.setAutoUpdate(autoUpdate);
        cfg.setNotifyUpdate(notifyUpdate);
        cfg.setVolumeNormalize(volumeNormalize);
        cfg.setVolumeLevel(volumeLevel);
        if (tokenBox != null) cfg.setToken(tokenBox.getValue().trim());
        if (serverUrlBox != null) {
            String url = serverUrlBox.getValue().trim();
            cfg.setServerUrl(url.isEmpty() ? SbMusicConfig.DEFAULT_SERVER_URL : url);
        }
        cfg.save();
        if (refreshUser && !cfg.getToken().isBlank()) {
            new Thread(() -> {
                try {
                    SbMusicApi.INSTANCE.refreshUser();
                } catch (Throwable ignored) {}
            }, "SBmusic-UserRefresh").start();
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        int cx = this.width / 2;
        int leftX = cx - 154;

        graphics.centeredText(this.font, this.title, cx, 12, 0xFFFFFFFF);
        graphics.centeredText(
            this.font,
            "当前版本 " + SbMusicUpdater.CURRENT_VERSION + " · 账户：" + SbMusicConfig.INSTANCE.displayName(),
            cx,
            23,
            0xFFA0B4CC
        );

        String updMsg = SbMusicUpdater.INSTANCE.getMessage();
        if (updMsg != null && !updMsg.isBlank()) {
            graphics.centeredText(this.font, updMsg, cx, 166, 0xFF58A6FF);
        }

        graphics.text(this.font, "SBmusic Bearer Token（登录态凭证）", leftX, 192, 0xFFCCCCCC);
        graphics.text(this.font, "服务器地址（默认无需修改）", leftX, 226, 0xFF8899AA);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(this.parent);
    }
}

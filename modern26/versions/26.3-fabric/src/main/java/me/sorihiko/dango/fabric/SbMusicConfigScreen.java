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
 * SBmusic-MC 可视化配置界面（自适应所有 GUI Scale，包含“自动”与小窗口模式，零重叠）。
 */
public class SbMusicConfigScreen extends Screen {
    private static final String[] QUALITIES = {"standard", "320k", "flac"};
    private static final String[] VOL_LEVELS = {"low", "normal", "high"};

    private final Screen parent;

    private SbMusicConfig.Mode mode;
    private String preferredQuality;
    private boolean miniHudLyrics;
    private boolean shareCodeAuto;
    private String updateChannel;
    private boolean autoUpdate;
    private boolean notifyUpdate;
    private boolean volumeNormalize;
    private String volumeLevel;

    private EditBox tokenBox;
    private EditBox serverUrlBox;

    // 本次 init 计算出来的动态排版坐标（确保任何 GUI Scale 都不重叠）
    private boolean compact;
    private int updMsgY;
    private int tokenLabelY;
    private int serverLabelY;
    private int serverLabelX;
    private int subtitleY;

    public SbMusicConfigScreen(Screen parent) {
        super(Minecraft.getInstance(), Minecraft.getInstance().font, Component.literal("SBmusic-MC 设置"));
        this.parent = parent;
        SbMusicConfig.INSTANCE.load();
        this.mode = SbMusicConfig.INSTANCE.getMode();
        this.preferredQuality = SbMusicConfig.INSTANCE.getPreferredQuality();
        this.miniHudLyrics = SbMusicConfig.INSTANCE.getMiniHudLyrics();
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
        int availW = Math.min(308, Math.max(200, this.width - 24));
        int gapX = 8;
        int btnW = (availW - gapX) / 2;
        int leftX = cx - availW / 2;
        int rightX = leftX + btnW + gapX;

        // 当 GUI Scale 为“自动”或窗口偏矮时进入紧凑模式
        compact = this.height < 285;
        int btnH = compact ? 16 : 20;
        int rowGap = compact ? 18 : 22;
        int headerY = compact ? 24 : 34;
        subtitleY = compact ? 14 : 22;
        int y = headerY;

        // 第 1 行：接入模式 + 音质偏好
        addRenderableWidget(Button.builder(modeLabel(), b -> {
            mode = (mode == SbMusicConfig.Mode.API) ? SbMusicConfig.Mode.DESKTOP : SbMusicConfig.Mode.API;
            b.setMessage(modeLabel());
        }).bounds(leftX, y, btnW, btnH).build());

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
        }).bounds(rightX, y, btnW, btnH).build());
        y += rowGap;

        // 第 2 行：2D 迷你歌词 + 聊天分享按钮
        addRenderableWidget(Button.builder(toggleLabel("2D歌词", miniHudLyrics), b -> {
            miniHudLyrics = !miniHudLyrics;
            b.setMessage(toggleLabel("2D歌词", miniHudLyrics));
        }).bounds(leftX, y, btnW, btnH).build());

        addRenderableWidget(Button.builder(toggleLabel("分享按钮", shareCodeAuto), b -> {
            shareCodeAuto = !shareCodeAuto;
            b.setMessage(toggleLabel("分享按钮", shareCodeAuto));
        }).bounds(rightX, y, btnW, btnH).build());
        y += rowGap;

        // 第 3 行：更新渠道（占整行，显示更清楚）
        addRenderableWidget(Button.builder(channelLabel(), b -> {
            updateChannel = "beta".equals(updateChannel) ? "stable" : "beta";
            b.setMessage(channelLabel());
        }).bounds(leftX, y, availW, btnH).build());
        y += rowGap;

        // 第 4 行：自动下载更新 + 发现新版本提示
        addRenderableWidget(Button.builder(toggleLabel("自动更新", autoUpdate), b -> {
            autoUpdate = !autoUpdate;
            b.setMessage(toggleLabel("自动更新", autoUpdate));
        }).bounds(leftX, y, btnW, btnH).build());

        addRenderableWidget(Button.builder(toggleLabel("提示更新", notifyUpdate), b -> {
            notifyUpdate = !notifyUpdate;
            b.setMessage(toggleLabel("提示更新", notifyUpdate));
        }).bounds(rightX, y, btnW, btnH).build());
        y += rowGap;

        // 第 5 行：音量标准化 + 音量级别
        addRenderableWidget(Button.builder(toggleLabel("音量标准化", volumeNormalize), b -> {
            volumeNormalize = !volumeNormalize;
            b.setMessage(toggleLabel("音量标准化", volumeNormalize));
        }).bounds(leftX, y, btnW, btnH).build());

        addRenderableWidget(Button.builder(volumeLevelLabel(), b -> {
            int idx = 1;
            for (int i = 0; i < VOL_LEVELS.length; i++) {
                if (VOL_LEVELS[i].equalsIgnoreCase(volumeLevel)) { idx = i; break; }
            }
            volumeLevel = VOL_LEVELS[(idx + 1) % VOL_LEVELS.length];
            b.setMessage(volumeLevelLabel());
        }).bounds(rightX, y, btnW, btnH).build());
        y += rowGap;

        // 第 6 行：检查更新 + 下载更新
        addRenderableWidget(Button.builder(Component.literal("检查更新"), b -> {
            applyConfig(false);
            SbMusicUpdater.checkAsync(true);
        }).bounds(leftX, y, btnW, btnH).build());

        addRenderableWidget(Button.builder(Component.literal("下载更新"), b -> {
            applyConfig(false);
            SbMusicUpdater.downloadAsync();
        }).bounds(rightX, y, btnW, btnH).build());
        y += rowGap;

        updMsgY = y + 1;
        int inputH = compact ? 16 : 18;
        if (compact) {
            // 紧凑模式（GUI Scale=自动）：两个输入框并排显示，节省 36px 高度
            y += 12;
            tokenLabelY = y;
            serverLabelY = y;
            serverLabelX = rightX;
            y += 10;

            tokenBox = new EditBox(this.font, leftX, y, btnW, inputH, Component.literal("Token"));
            tokenBox.setMaxLength(1024);
            tokenBox.setValue(SbMusicConfig.INSTANCE.getToken());
            tokenBox.setHint(Component.literal("Token（可选）"));
            addRenderableWidget(tokenBox);

            serverUrlBox = new EditBox(this.font, rightX, y, btnW, inputH, Component.literal("服务器地址"));
            serverUrlBox.setMaxLength(256);
            serverUrlBox.setValue(SbMusicConfig.INSTANCE.getServerUrl());
            serverUrlBox.setHint(Component.literal("https://m.dnjcz.cn"));
            addRenderableWidget(serverUrlBox);
            y += inputH + 8;
        } else {
            // 宽裕模式：上下各占一行
            y += 14;
            tokenLabelY = y;
            y += 11;
            tokenBox = new EditBox(this.font, leftX, y, availW, inputH, Component.literal("SBmusic Token"));
            tokenBox.setMaxLength(1024);
            tokenBox.setValue(SbMusicConfig.INSTANCE.getToken());
            tokenBox.setHint(Component.literal("粘贴 SBmusic 登录 Token（可选）"));
            addRenderableWidget(tokenBox);
            y += inputH + 8;

            serverLabelY = y;
            serverLabelX = leftX;
            y += 11;
            serverUrlBox = new EditBox(this.font, leftX, y, availW, inputH, Component.literal("服务器地址"));
            serverUrlBox.setMaxLength(256);
            serverUrlBox.setValue(SbMusicConfig.INSTANCE.getServerUrl());
            serverUrlBox.setHint(Component.literal("https://m.dnjcz.cn"));
            addRenderableWidget(serverUrlBox);
            y += inputH + 10;
        }

        // 底部保存 / 取消（保证不压在输入框上）
        int bottomY = Math.max(y, this.height - btnH - 6);
        if (bottomY + btnH > this.height - 2) {
            bottomY = this.height - btnH - 2;
        }
        addRenderableWidget(Button.builder(Component.literal("保存并返回"), b -> {
            applyConfig(true);
            onClose();
        }).bounds(leftX, bottomY, btnW, btnH).build());

        addRenderableWidget(Button.builder(Component.literal("取消"), b -> onClose())
            .bounds(rightX, bottomY, btnW, btnH).build());
    }

    private Component modeLabel() {
        return Component.literal("模式：" + (mode == SbMusicConfig.Mode.API ? "直连" : "联动"));
    }

    private Component qualityLabel() {
        return Component.literal("音质：" + preferredQuality);
    }

    private Component channelLabel() {
        return Component.literal("更新渠道：" + ("beta".equals(updateChannel) ? "§e实验版" : "§a稳定版"));
    }

    private Component volumeLevelLabel() {
        String label = "low".equals(volumeLevel) ? "低音量" : ("high".equals(volumeLevel) ? "高音量" : "标准");
        return Component.literal("级别：" + label);
    }

    private Component toggleLabel(String name, boolean on) {
        return Component.literal(name + "：" + (on ? "§a开" : "§c关"));
    }

    private void applyConfig(boolean refreshUser) {
        SbMusicConfig cfg = SbMusicConfig.INSTANCE;
        cfg.setMode(mode);
        cfg.setPreferredQuality(preferredQuality);
        cfg.setMiniHudLyrics(miniHudLyrics);
        cfg.setShareCodeAutoButton(shareCodeAuto);
        cfg.setUpdateChannel(updateChannel);
        cfg.setAutoUpdate(autoUpdate);
        cfg.setNotifyUpdate(notifyUpdate);
        cfg.setVolumeNormalize(volumeNormalize);
        cfg.setVolumeLevel(volumeLevel);
        if (tokenBox != null) {
            String newToken = tokenBox.getValue().trim();
            String oldToken = cfg.getToken();
            if (refreshUser && !newToken.isEmpty() && !newToken.equals(oldToken)) {
                cfg.setToken(newToken);
                cfg.save();
                new Thread(() -> {
                    boolean ok = false;
                    try {
                        ok = SbMusicApi.INSTANCE.refreshUser();
                    } catch (Throwable ignored) {}
                    if (!ok) {
                        cfg.setToken(oldToken);
                        cfg.save();
                        Minecraft mc = Minecraft.getInstance();
                        mc.execute(() -> {
                            if (mc.player != null) {
                                mc.player.sendSystemMessage(Component.literal("§c[SBmusic-MC] Token 验证失败，已恢复原登录态"));
                            }
                        });
                    }
                }, "SBmusic-UserRefresh").start();
                return;
            }
            cfg.setToken(newToken);
        }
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
        int availW = Math.min(308, Math.max(200, this.width - 24));
        int leftX = cx - availW / 2;

        if (!compact) {
            graphics.centeredText(this.font, this.title, cx, 8, 0xFFFFFFFF);
            graphics.centeredText(
                this.font,
                "版本 " + SbMusicUpdater.INSTANCE.getCURRENT_VERSION() + " · " + SbMusicConfig.INSTANCE.displayName(),
                cx,
                subtitleY,
                0xFFA0B4CC
            );
        } else {
            graphics.centeredText(
                this.font,
                "SBmusic-MC " + SbMusicUpdater.INSTANCE.getCURRENT_VERSION() + " · " + SbMusicConfig.INSTANCE.displayName(),
                cx,
                6,
                0xFFFFFFFF
            );
        }

        String updMsg = SbMusicUpdater.INSTANCE.getMessage();
        if (updMsg != null && !updMsg.isBlank()) {
            String shownMsg = this.font.plainSubstrByWidth(updMsg, availW);
            graphics.centeredText(this.font, shownMsg, cx, updMsgY, 0xFF58A6FF);
        }

        graphics.text(this.font, compact ? "Token" : "SBmusic Bearer Token（登录态凭证）", leftX, tokenLabelY, 0xFFCCCCCC);
        graphics.text(this.font, compact ? "服务器地址" : "服务器地址（默认无需修改）", serverLabelX, serverLabelY, 0xFF8899AA);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(this.parent);
    }
}

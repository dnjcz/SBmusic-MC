package me.sorihiko.dango.fabric;

import com.mojang.brigadier.arguments.StringArgumentType;
import me.sorihiko.dango.modern.ModernDango;
import me.sorihiko.dango.modern.ModernKeyBindings;
import me.sorihiko.dango.music.SbMusicConfig;
import me.sorihiko.dango.music.SbMusicUpdater;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Fabric 客户端入口：启动 SBmusic-MC（基于 DangoMusic GPL-3.0 二改）。
 */
public class DangoMusicFabric implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ModernKeyBindings.register(KeyMappingHelper::registerKeyMapping);
        ModernDango.start();
        PartyNetwork.registerClient();

        // 启动时后台免登录静默检查双渠道更新（autoUpdate 默认关，notifyUpdate 默认开）
        SbMusicUpdater.checkAsync(false);

        // 注册 /sbmusic 客户端命令
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommands.literal("sbmusic")
                .then(ClientCommands.literal("config").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.gui.setScreen(new SbMusicConfigScreen(mc.gui.screen())));
                    return 1;
                }))
                .then(ClientCommands.literal("approve").executes(ctx -> {
                    me.sorihiko.dango.party.ListenParty.INSTANCE.approvePending();
                    ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §a已同意点歌申请"));
                    return 1;
                }))
                .then(ClientCommands.literal("reject").executes(ctx -> {
                    me.sorihiko.dango.party.ListenParty.INSTANCE.rejectPending();
                    ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §c已拒绝点歌申请"));
                    return 1;
                }))
                .then(ClientCommands.literal("share")
                    .then(ClientCommands.argument("code", StringArgumentType.greedyString()).executes(ctx -> {
                        String code = StringArgumentType.getString(ctx, "code").trim();
                        if (!me.sorihiko.dango.music.SbMusicApi.INSTANCE.getLoggedIn()) {
                            ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §c请先按 I 登录 SBmusic 后再播放分享内容"));
                            return 0;
                        }
                        ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §f正在加载分享内容：" + code));
                        new Thread(() -> {
                            Minecraft mc = Minecraft.getInstance();
                            try {
                                var res = me.sorihiko.dango.music.SbMusicApi.INSTANCE.fetchShare(code);
                                if (res == null || res.getTracks().isEmpty()) {
                                    mc.execute(() -> {
                                        if (mc.player != null) {
                                            mc.player.sendSystemMessage(Component.literal("§b[SBmusic-MC] §c分享内容不存在、已过期或为空：" + code));
                                        }
                                    });
                                    return;
                                }
                                me.sorihiko.dango.music.MusicPlayer.INSTANCE.playQueue(res.getTracks(), 0, null);
                                String firstTitle = res.getTracks().get(0).getName();
                                int count = res.getTracks().size();
                                mc.execute(() -> {
                                    if (mc.player != null) {
                                        mc.player.sendSystemMessage(Component.literal(
                                            "§b[SBmusic-MC] §a正在播放：" + firstTitle + (count > 1 ? " §7(共 " + count + " 首)" : "")
                                        ));
                                    }
                                });
                            } catch (Throwable t) {
                                mc.execute(() -> {
                                    if (mc.player != null) {
                                        mc.player.sendSystemMessage(Component.literal("§b[SBmusic-MC] §c加载分享失败，请检查网络连接"));
                                    }
                                });
                            }
                        }, "SBmusic-SharePlay").start();
                        return 1;
                    })))
                .then(ClientCommands.literal("check").executes(ctx -> {
                    SbMusicUpdater.checkAsync(true);
                    ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §f正在检查更新..."));
                    return 1;
                }))
                .then(ClientCommands.literal("update").executes(ctx -> {
                    if (SbMusicUpdater.INSTANCE.getLatest() == null) {
                        SbMusicUpdater.checkAsync(true);
                        ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §f正在获取最新版本信息..."));
                    } else {
                        SbMusicUpdater.downloadAsync();
                        ctx.getSource().sendFeedback(Component.literal("§b[SBmusic-MC] §f开始下载更新到 mods/ 目录..."));
                    }
                    return 1;
                }))
                .then(ClientCommands.literal("channel")
                    .then(ClientCommands.argument("ch", StringArgumentType.word()).executes(ctx -> {
                        String ch = StringArgumentType.getString(ctx, "ch").toLowerCase();
                        String finalCh = "beta".equals(ch) ? "beta" : "stable";
                        SbMusicConfig.INSTANCE.setUpdateChannel(finalCh);
                        SbMusicConfig.INSTANCE.save();
                        SbMusicUpdater.checkAsync(true);
                        ctx.getSource().sendFeedback(Component.literal(
                            "§b[SBmusic-MC] §f更新渠道已切换为：" + ("beta".equals(finalCh) ? "§e实验版 (注意：可能不稳定)" : "§a稳定版")
                        ));
                        return 1;
                    })))
                .then(ClientCommands.literal("autoupdate")
                    .then(ClientCommands.argument("on", StringArgumentType.word()).executes(ctx -> {
                        String v = StringArgumentType.getString(ctx, "on").toLowerCase();
                        boolean enabled = "on".equals(v) || "true".equals(v) || "1".equals(v);
                        SbMusicConfig.INSTANCE.setAutoUpdate(enabled);
                        SbMusicConfig.INSTANCE.save();
                        ctx.getSource().sendFeedback(Component.literal(
                            "§b[SBmusic-MC] §f自动下载更新已" + (enabled ? "§a开启" : "§c关闭")
                        ));
                        return 1;
                    })))
                .then(ClientCommands.literal("notify")
                    .then(ClientCommands.argument("on", StringArgumentType.word()).executes(ctx -> {
                        String v = StringArgumentType.getString(ctx, "on").toLowerCase();
                        boolean enabled = "on".equals(v) || "true".equals(v) || "1".equals(v);
                        SbMusicConfig.INSTANCE.setNotifyUpdate(enabled);
                        SbMusicConfig.INSTANCE.save();
                        ctx.getSource().sendFeedback(Component.literal(
                            "§b[SBmusic-MC] §f更新提示已" + (enabled ? "§a开启" : "§c关闭")
                        ));
                        return 1;
                    })))
            )
        );

        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            ModernDango.tick();
            // 若有未读更新提示且玩家已进入世界，则自动显示到聊天栏
            String notice = SbMusicUpdater.INSTANCE.getUnreadNotice();
            if (notice != null && client.player != null) {
                SbMusicUpdater.INSTANCE.clearNotice();
                client.player.sendSystemMessage(Component.literal(notice));
            }
        });
    }
}

package me.sorihiko.dango.fabric;

import me.sorihiko.dango.music.SbMusicApi;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.net.URI;

/**
 * 通用/服务端入口（纯服务端安全，不引用任何客户端渲染类）：
 * 1. 注册可选的听歌房网络通道（未安装客户端 Mod 的玩家可正常进服）；
 * 2. 拦截包含 SBmusic 分享链接的聊天消息，广播可点击的 [SBmusic: 分享] 按钮（仿 Xaero 小地图）。
 */
public class SbMusicCommonEntry implements ModInitializer {
    @Override
    public void onInitialize() {
        PartyNetwork.registerServer();
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            try {
                String raw = message.signedContent();
                if (raw == null || raw.isEmpty()) return;
                kotlin.Pair<String, String> found = SbMusicApi.findShareInChat(raw);
                if (found == null) return;
                String code = found.getFirst();
                String url = "https://m.dnjcz.cn/?share=" + code;
                MutableComponent btn = Component.literal("[SBmusic: 分享 " + code + "]")
                    .setStyle(Style.EMPTY
                        .withColor(0x58A6FF)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.OpenUrl(URI.create(url)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("点击打开 SBmusic 分享：" + code))));
                Component notice = Component.literal("§7[SBmusic] §f" + sender.getName().getString() + " 分享了一首歌 ").append(btn);
                var server = sender.level().getServer();
                if (server != null) {
                    server.getPlayerList().broadcastSystemMessage(notice, false);
                }
            } catch (Throwable ignored) {
                // 不干扰原版聊天流程
            }
        });
    }
}

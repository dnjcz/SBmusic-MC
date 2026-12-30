package me.sorihiko.dango.fabric;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Mod Menu 集成入口：在模组列表点击配置按钮即可打开 SBmusic-MC 可视化设置界面。
 */
public class SbMusicModMenuIntegration implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return SbMusicConfigScreen::new;
    }
}

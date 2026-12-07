package com.flashbackgltf.client.compat;

import com.flashbackgltf.client.config.GltfSettingsScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Optional ModMenu integration (M10): the "modmenu" entrypoint in {@code fabric.mod.json}. Fabric Loader
 * instantiates it only when ModMenu is installed, and this is the ONLY class referencing
 * {@code com.terraformersmc.modmenu.*} ({@code FlashbackNonInterferenceTest.N13}), so the add-on runs
 * unchanged without ModMenu. The config button opens the pure-vanilla {@link GltfSettingsScreen}.
 */
public final class FlashbackGltfModMenuApi implements ModMenuApi {

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return GltfSettingsScreen::new;
    }
}

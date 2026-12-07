package com.flashbackgltf.client;

import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.client.render.GltfPipelines;
import com.flashbackgltf.client.render.GltfPropRenderer;
import com.flashbackgltf.client.render.GltfTextureCache;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.tick.FlashbackReplayEnvironment;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FlashbackGltfClient implements ClientModInitializer {
    public static final String MOD_ID = "flashback_gltf";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static volatile boolean tickFailureLogged;

    @Override
    public void onInitializeClient() {
        try {
            GltfClientConfig.init(FabricLoader.getInstance().getConfigDir().resolve(GltfClientConfig.FILE_NAME));
            if (GltfClientConfig.lastSaveError() != null) {
                LOGGER.warn("Could not write {}: {}", GltfClientConfig.FILE_NAME, GltfClientConfig.lastSaveError());
            }
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("glTF settings could not be loaded; using defaults", e);
        }
        try {
            GltfPipelines.bootstrap();
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("glTF pipeline bootstrap failed; props will not render", e);
            return;
        }

        FlashbackGltfRuntime runtime;
        try {
            GltfTextureCache textureCache = new GltfTextureCache();
            ClientSceneController controller = new ClientSceneController(new FlashbackReplayEnvironment(), textureCache);
            GltfPropRenderer renderer = new GltfPropRenderer(controller, textureCache);
            runtime = new FlashbackGltfRuntime(textureCache, controller, renderer);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("glTF runtime initialization failed; props will not render", e);
            return;
        }
        FlashbackGltfRuntime.install(runtime);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            try {
                runtime.controller().clientTick();
            } catch (RuntimeException | LinkageError e) {
                if (!tickFailureLogged) {
                    tickFailureLogged = true;
                    LOGGER.error("glTF client tick failed (further failures suppressed)", e);
                }
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            try {
                runtime.controller().close();
            } catch (RuntimeException | LinkageError e) {
                LOGGER.error("glTF scene controller close failed", e);
            }
            try {
                runtime.textureCache().onAllAssetsUnloaded();
            } catch (RuntimeException | LinkageError e) {
                LOGGER.error("glTF texture cache release failed", e);
            }
        });

        LOGGER.info("Flashback glTF initialized");
    }
}

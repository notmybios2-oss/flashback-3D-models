package com.flashbackgltf.client.scene;

/** Notified by the scene controller when GPU-side resources tied to an asset must be released. */
public interface AssetLifecycleListener {

    AssetLifecycleListener NONE = new AssetLifecycleListener() {
        @Override
        public void onAssetUnloaded(String assetKey) {
        }

        @Override
        public void onAllAssetsUnloaded() {
        }
    };

    /** The asset was hot-reloaded or is no longer referenced; release its textures. */
    void onAssetUnloaded(String assetKey);

    /** Replay closed / client shutdown: release everything. */
    void onAllAssetsUnloaded();
}

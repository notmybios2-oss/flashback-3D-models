package com.flashbackgltf.client.tick;

import com.flashbackgltf.client.scene.ReplayEnvironment;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.FlashbackMeta;
import java.nio.file.Path;
import java.util.UUID;

/** Live Flashback-backed {@link ReplayEnvironment}. */
public final class FlashbackReplayEnvironment implements ReplayEnvironment {

    public FlashbackReplayEnvironment() {
    }

    @Override
    public Path dataDirectory() {
        return Flashback.getDataDirectory();
    }

    @Override
    public String activeReplayUuid() {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null) {
            return null;
        }
        FlashbackMeta meta = server.getMetadata();
        if (meta == null) {
            return null;
        }
        UUID id = meta.replayIdentifier;
        return id == null ? null : SidecarStore.canonicalReplayUuid(id.toString());
    }

    @Override
    public boolean exporting() {
        return Flashback.EXPORT_JOB != null && Flashback.isExporting();
    }

    @Override
    public double currentTick() {
        return FlashbackTickProvider.currentTick();
    }
}

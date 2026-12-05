package com.flashbackgltf.client.tick;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.exporting.ExportJob;
import com.moulberry.flashback.playback.ReplayServer;

/** Live {@link FlashbackStateView} reading Flashback statics. The only class here touching Flashback. */
final class LiveFlashbackStateView implements FlashbackStateView {

    static final LiveFlashbackStateView INSTANCE = new LiveFlashbackStateView();

    private LiveFlashbackStateView() {
    }

    @Override
    public boolean inReplay() {
        return Flashback.getReplayServer() != null;
    }

    @Override
    public boolean exporting() {
        return Flashback.EXPORT_JOB != null && Flashback.isExporting();
    }

    @Override
    public int exportStartTick() {
        ExportJob job = Flashback.EXPORT_JOB;
        return job == null ? 0 : job.getSettings().startTick();
    }

    @Override
    public double exportRelativeTickDouble() {
        ExportJob job = Flashback.EXPORT_JOB;
        return job == null ? 0.0 : job.getCurrentTickDouble();
    }

    @Override
    public boolean paused() {
        ReplayServer server = Flashback.getReplayServer();
        return server != null && server.replayPaused;
    }

    @Override
    public int jumpToTick() {
        ReplayServer server = Flashback.getReplayServer();
        return server == null ? -1 : server.jumpToTick;
    }

    @Override
    public int cursorTick() {
        return TimelineWindow.getCursorTick();
    }

    @Override
    public double partialReplayTick() {
        ReplayServer server = Flashback.getReplayServer();
        return server == null ? Double.NaN : server.getPartialReplayTick();
    }
}

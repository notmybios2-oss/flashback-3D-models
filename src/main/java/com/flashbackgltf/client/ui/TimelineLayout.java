package com.flashbackgltf.client.ui;

/**
 * Snapshot of Flashback {@code TimelineWindow}'s private static layout fields, copied by
 * {@code MixinTimelineWindow} from its {@code @Shadow}s at every hook (pure data + pixel/tick math,
 * no Minecraft / ImGui types). Formulas mirror {@code replayTickToTimelineX(I)I},
 * {@code timelineDeltaToReplayTickDelta(F)I} and {@code timelineXToReplayTick(F)I}.
 */
public final class TimelineLayout {

    public float x;
    public float y;
    public float width;
    public float height;
    public float mouseX;
    public float mouseY;
    public float timelineWidth;
    public float availableTicks;
    public int middleX;
    public int middleY;
    public int zoomBarHeight;
    public int keyframeSize;
    public int timelineOffset;
    public int minTicks;
    public int cursorTicks;
    public boolean zoomBarHovered;
    public boolean zoomBarExpanded;
    public boolean hoveredControls;
    /** {@code editorScene.keyframeTracks.size()}: native rows above the glTF rows. */
    public int vanillaTracks;
    /** {@code dragSelectOrigin} (box selection start) or NaN when none. */
    public float dragSelectX = Float.NaN;
    public float dragSelectY = Float.NaN;
    /** Total replay ticks seen by the last {@code renderKeyframes} / {@code handleClick} call. */
    public int totalTicks;

    /** {@code replayTickToTimelineX}: x offset of a tick relative to {@link #x}. */
    public int tickToX(int tick) {
        if (!(availableTicks > 0f)) {
            return timelineOffset;
        }
        return timelineOffset + (int) ((float) (tick - minTicks) / availableTicks * timelineWidth);
    }

    /** {@code timelineDeltaToReplayTickDelta}: horizontal pixel delta to a tick delta. */
    public int deltaXToTicks(float dx) {
        if (!(timelineWidth > 0f)) {
            return 0;
        }
        return Math.round(dx / timelineWidth * availableTicks);
    }

    /** Fractional tick under a screen x (unclamped). */
    public float screenXToTickF(float screenX) {
        if (!(timelineWidth > 0f)) {
            return minTicks;
        }
        return minTicks + (screenX - x - timelineOffset) / timelineWidth * availableTicks;
    }

    /** {@code timelineXToReplayTick(mouseX - x)}: tick under a screen x, clamped to the visible range. */
    public int screenXToTick(float screenX) {
        float t = (screenX - x - timelineOffset) / Math.max(1e-6f, timelineWidth);
        t = Math.max(0f, Math.min(1f, t));
        return minTicks + Math.round(t * availableTicks);
    }

    /** Mouse inside the keyframe lanes (not controls, zoom bar or the track header column). */
    public boolean mouseInLanes() {
        if (hoveredControls || zoomBarHovered) {
            return false;
        }
        if (zoomBarExpanded && mouseY >= y + height - zoomBarHeight && mouseY <= y + height) {
            return false;
        }
        return mouseX > x + middleX && mouseX < x + width - 2f && mouseY > y + middleY && mouseY < y + height;
    }

    /** Global row index (native rows first) under a screen y: {@code floor((y - (contentY + 2)) / lineHeight)}. */
    public static int rowAt(float screenY, float contentY, float lineHeight) {
        return (int) Math.floor((screenY - (contentY + 2f)) / lineHeight);
    }

    /** Vertical centre of a global row: {@code contentY + 2 + (row + 0.5) * lineHeight}. */
    public static float rowMidY(int row, float contentY, float lineHeight) {
        return contentY + 2f + (row + 0.5f) * lineHeight;
    }
}

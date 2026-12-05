package com.flashbackgltf.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.ui.TimelineTrackModel.Channel;
import com.flashbackgltf.client.ui.TimelineTrackModel.KeyRef;
import com.flashbackgltf.client.ui.TimelineTrackModel.Row;
import com.flashbackgltf.client.ui.TimelineTrackModel.RowKey;
import com.flashbackgltf.client.ui.TimelineTrackModel.RowKind;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class TimelineTrackModelTest {

    static PropDefinition prop(String id, boolean collapsed) {
        PropDefinition p = new PropDefinition();
        p.id = id;
        p.assetPath = id + ".glb";
        p.collapsed = collapsed;
        return p;
    }

    static TransformKeyframe tk(double tick, InterpolationMode m) {
        return new TransformKeyframe(tick, new Vector3d(), new Quaternionf(), new Vector3f(1), m);
    }

    static void boneKey(PropDefinition p, String bone, double tick, InterpolationMode m) {
        KeyframeTrack<Vector3f> t = p.nodeRotationTracks.get(bone);
        List<Keyframe<Vector3f>> keys = t == null ? new ArrayList<>() : new ArrayList<>(t.keyframes());
        keys.add(new Keyframe<>(tick, new Vector3f(), m));
        p.nodeRotationTracks.put(bone, new KeyframeTrack<>(keys));
    }

    static List<String> kinds(List<Row> rows) {
        return rows.stream().map(r -> r.kind() + (r.bone() == null ? "" : ":" + r.bone())).toList();
    }

    @Test
    void collapsedPropsShowOnlyTheirParentRow() {
        List<Row> rows = TimelineTrackModel.flatten(List.of(prop("a", true), prop("b", true)), p -> List.of("x", "y"));
        assertEquals(List.of("PROP", "PROP"), kinds(rows));
        assertEquals(List.of("a", "b"), rows.stream().map(Row::propId).toList());
        assertEquals(0, rows.get(0).depth());
    }

    @Test
    void smallRigsListEveryJointAsASubRow() {
        // security_cam.glb style rig: two joints
        List<Row> rows = TimelineTrackModel.flatten(List.of(prop("cam", false)), p -> List.of("b_pitch", "b_yaw"));
        assertEquals(List.of("PROP", "TRANSFORM", "VISIBILITY", "BONE:b_pitch", "BONE:b_yaw"), kinds(rows));
        assertEquals(1, rows.get(3).depth());
        assertEquals("Bone: b_pitch", TimelineTrackModel.label(rows.get(3), null));

        List<String> eight = IntStream.range(0, TimelineTrackModel.MAX_AUTO_BONES).mapToObj(i -> "j" + i).toList();
        List<Row> r8 = TimelineTrackModel.flatten(List.of(prop("p", false)), p -> eight);
        assertEquals(3 + 8, r8.size(), "exactly 8 joints are all listed");
        assertFalse(kinds(r8).contains("ADD_BONE"));
        assertFalse(TimelineTrackModel.needsBonePicker(eight));
    }

    @Test
    void largeRigsListOnlyKeyedJointsPlusABonePicker() {
        List<String> twelve = IntStream.range(0, 12).mapToObj(i -> "j" + i).toList();
        assertTrue(TimelineTrackModel.needsBonePicker(twelve));
        PropDefinition p = prop("big", false);
        List<Row> none = TimelineTrackModel.flatten(List.of(p), x -> twelve);
        assertEquals(List.of("PROP", "TRANSFORM", "VISIBILITY", "ADD_BONE"), kinds(none));
        assertFalse(none.get(3).hasKeys());

        boneKey(p, "j9", 5, InterpolationMode.LINEAR);
        boneKey(p, "j2", 5, InterpolationMode.LINEAR);
        boneKey(p, "ghost", 7, InterpolationMode.LINEAR); // keyed joint the model no longer has
        List<Row> keyed = TimelineTrackModel.flatten(List.of(p), x -> twelve);
        assertEquals(List.of("PROP", "TRANSFORM", "VISIBILITY", "BONE:j2", "BONE:j9", "BONE:ghost", "ADD_BONE"),
                kinds(keyed), "model order first, then unknown keyed joints, then the picker");
    }

    @Test
    void parentRowMergesEveryChannelPerTick() {
        PropDefinition p = prop("cam", true);
        p.transformKeyframes.add(tk(10, InterpolationMode.SMOOTH));
        p.visibilityKeyframes.add(new Keyframe<>(10.0, true, InterpolationMode.STEP));
        boneKey(p, "b_yaw", 10, InterpolationMode.LINEAR);
        boneKey(p, "b_yaw", 30.4, InterpolationMode.STEP); // rounds to tick 30
        p.visibilityKeyframes.add(new Keyframe<>(50.0, false, InterpolationMode.STEP));

        List<RowKey> merged = TimelineTrackModel.keysOf(new Row(RowKind.PROP, "cam", null), p);
        assertEquals(List.of(10, 30, 50), merged.stream().map(RowKey::tick).toList());
        assertEquals(3, merged.get(0).refs().size(), "transform + visibility + bone at tick 10");
        assertEquals(InterpolationMode.SMOOTH, merged.get(0).interpolation(), "transform shape wins");
        assertEquals(InterpolationMode.STEP, merged.get(1).interpolation(), "bone shape when no transform key");
        assertEquals(InterpolationMode.STEP, merged.get(2).interpolation(), "visibility-only = square");

        List<RowKey> bone = TimelineTrackModel.keysOf(new Row(RowKind.BONE, "cam", "b_yaw"), p);
        assertEquals(List.of(10, 30), bone.stream().map(RowKey::tick).toList());
        assertEquals(List.of(new KeyRef("cam", Channel.BONE, "b_yaw", 30)), bone.get(1).refs());
        assertEquals(1, TimelineTrackModel.keysOf(new Row(RowKind.TRANSFORM, "cam", null), p).size());
        assertEquals(2, TimelineTrackModel.keysOf(new Row(RowKind.VISIBILITY, "cam", null), p).size());
        assertTrue(TimelineTrackModel.keysOf(new Row(RowKind.ADD_BONE, "cam", null), p).isEmpty());

        assertTrue(TimelineTrackModel.isSelected(merged.get(0), List.of(new KeyRef("cam", Channel.VISIBILITY, null, 10))));
        assertFalse(TimelineTrackModel.isSelected(merged.get(1), List.of(new KeyRef("cam", Channel.VISIBILITY, null, 10))));
        assertEquals(InterpolationMode.STEP,
                TimelineTrackModel.interpolationOf(p, new KeyRef("cam", Channel.VISIBILITY, null, 50)));
        assertNull(TimelineTrackModel.interpolationOf(p, new KeyRef("cam", Channel.TRANSFORM, null, 50)));
        assertEquals(null, new KeyRef("cam", Channel.TRANSFORM, "ignored", 1).bone(), "bone only for BONE refs");
    }

    @Test
    void boxSelectionCoversRowAndTickRanges() {
        PropDefinition a = prop("a", false);
        a.transformKeyframes.add(tk(0, InterpolationMode.LINEAR));
        a.transformKeyframes.add(tk(40, InterpolationMode.LINEAR));
        a.visibilityKeyframes.add(new Keyframe<>(20.0, false, InterpolationMode.STEP));
        boneKey(a, "b_yaw", 20, InterpolationMode.LINEAR);
        PropDefinition b = prop("b", true);
        b.transformKeyframes.add(tk(20, InterpolationMode.LINEAR));
        List<Row> rows = TimelineTrackModel.flatten(List.of(a, b), p -> p == a ? List.of("b_yaw") : List.of());
        assertEquals(List.of("PROP", "TRANSFORM", "VISIBILITY", "BONE:b_yaw", "PROP"), kinds(rows));
        Map<String, PropDefinition> byId = Map.of("a", a, "b", b);

        // Transform + Visibility rows, ticks 10..40 (reversed arguments are normalized)
        List<KeyRef> box = TimelineTrackModel.keysInBox(rows, byId::get, 2, 1, 40, 10);
        assertEquals(List.of(new KeyRef("a", Channel.TRANSFORM, null, 40), new KeyRef("a", Channel.VISIBILITY, null, 20)), box);

        // the parent row selects the merged keys of every channel
        List<KeyRef> parent = TimelineTrackModel.keysInBox(rows, byId::get, 0, 0, 15, 25);
        assertEquals(2, parent.size(), "visibility + bone at 20");
        // rows past the end are clamped; prop b's collapsed row contributes its key
        List<KeyRef> all = TimelineTrackModel.keysInBox(rows, byId::get, 3, 99, 0, 100);
        assertEquals(List.of(new KeyRef("a", Channel.BONE, "b_yaw", 20), new KeyRef("b", Channel.TRANSFORM, null, 20)), all);
        assertTrue(TimelineTrackModel.keysInBox(rows, byId::get, 0, 4, 41, 99).isEmpty());
    }

    @Test
    void layoutMathMirrorsFlashbackTimelineFormulas() {
        TimelineLayout l = new TimelineLayout();
        l.x = 100f;
        l.y = 50f;
        l.width = 900f;
        l.height = 300f;
        l.middleX = 200;
        l.middleY = 40;
        l.timelineOffset = 10;
        l.timelineWidth = 600f;
        l.minTicks = 100;
        l.availableTicks = 300f;
        // replayTickToTimelineX
        assertEquals(10, l.tickToX(100));
        assertEquals(310, l.tickToX(250));
        assertEquals(610, l.tickToX(400));
        // timelineDeltaToReplayTickDelta
        assertEquals(50, l.deltaXToTicks(100f));
        assertEquals(-3, l.deltaXToTicks(-6f));
        // timelineXToReplayTick (clamped to the visible range)
        assertEquals(250, l.screenXToTick(100f + 310f));
        assertEquals(100, l.screenXToTick(0f));
        assertEquals(400, l.screenXToTick(5000f));
        assertEquals(250f, l.screenXToTickF(410f), 1e-4f);

        // rows: midY of row r sits inside row r for the hit-test formula
        float lh = 21f;
        float contentY = 80f;
        for (int r = 0; r < 6; r++) {
            assertEquals(r, TimelineLayout.rowAt(TimelineLayout.rowMidY(r, contentY, lh), contentY, lh));
        }
        assertEquals(contentY + 2f + 2.5f * lh, TimelineLayout.rowMidY(2, contentY, lh), 1e-4f);

        l.mouseX = 500f;
        l.mouseY = 150f;
        assertTrue(l.mouseInLanes());
        l.mouseX = 250f; // track header column (x + middleX = 300)
        assertFalse(l.mouseInLanes());
        l.mouseX = 500f;
        l.hoveredControls = true;
        assertFalse(l.mouseInLanes());
        l.hoveredControls = false;
        l.zoomBarExpanded = true;
        l.zoomBarHeight = 20;
        l.mouseY = 345f;
        assertFalse(l.mouseInLanes(), "expanded zoom bar");
    }

    @Test
    void trackColourPacksToImGuiAbgr() {
        assertEquals(0xFF0000FF, GltfTimelineUi.abgr(0xFF0000, 0xFF), "red");
        assertEquals(0x28FF6633, GltfTimelineUi.abgr(0x3366FF, 0x28));
        assertEquals(GltfTimelineUi.KEY_SELECTED, 0xFF0000FF, "Flashback's selected key colour is red (ABGR)");
    }
}

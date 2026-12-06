package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class GltfJsonTest {

    static final String UUID_A = "123e4567-e89b-12d3-a456-426614174000";

    /** Every field set to a non-default value. */
    static PropDefinition fullProp(String id) {
        PropDefinition p = new PropDefinition();
        p.id = id;
        p.name = "Camera <\"&'> é";
        p.assetPath = "models/cam.glb";
        p.visible = false;
        p.visibleStartTick = 12.5;
        p.visibleEndTick = 400.25;
        p.position = new Vector3d(1.0000001, -64.3, 1e7 + 0.123);
        p.rotation = new Quaternionf(0.1f, 0.2f, 0.3f, 0.927f);
        p.scale = new Vector3f(0.1f, 2.5f, 3.3333333f);
        p.textureFilter = TextureFilter.NEAREST;
        p.lightingMode = LightingMode.OVERRIDE;
        p.lightOffset = new float[] {0.1f, -2f, 3.75f};
        p.blockLightOverride = 7;
        p.skyLightOverride = 3;
        p.castShadow = false;
        p.emissiveStrength = 2.75f;
        p.clipName = "Idle";
        p.playMode = PlayMode.HOLD_LAST;
        p.clipStartTick = 33.3;
        p.clipSpeed = 0.5;
        // deliberately unsorted on input
        p.transformKeyframes = new ArrayList<>(List.of(
                new TransformKeyframe(40, new Vector3d(3, 2, 1), new Quaternionf(0f, 0.7071f, 0f, 0.7071f),
                        new Vector3f(2f), InterpolationMode.SMOOTH),
                new TransformKeyframe(0, new Vector3d(0.1, 0.2, 0.3), new Quaternionf(),
                        new Vector3f(1f), InterpolationMode.STEP),
                new TransformKeyframe(20.5, new Vector3d(-1, -2, -3), new Quaternionf(0.5f, 0.5f, 0.5f, 0.5f),
                        new Vector3f(0.25f, 0.5f, 0.75f), InterpolationMode.LINEAR)));
        Map<String, KeyframeTrack<Vector3f>> tracks = new LinkedHashMap<>();
        tracks.put("b_pitch", new KeyframeTrack<>(new ArrayList<>(List.of(
                new Keyframe<>(0, new Vector3f(0f, 0f, 0f), InterpolationMode.LINEAR),
                new Keyframe<>(10, new Vector3f(-45.5f, 0f, 0f), InterpolationMode.SMOOTH)))));
        tracks.put("b_yaw", new KeyframeTrack<>(new ArrayList<>(List.of(
                new Keyframe<>(5, new Vector3f(0f, 90.125f, 0f), InterpolationMode.STEP)))));
        p.nodeRotationTracks = tracks;
        return p;
    }

    static void assertPropEquals(PropDefinition e, PropDefinition a) {
        assertEquals(e.id, a.id);
        assertEquals(e.name, a.name);
        assertEquals(e.assetPath, a.assetPath);
        assertEquals(e.visible, a.visible);
        assertEquals(e.visibleStartTick, a.visibleStartTick);
        assertEquals(e.visibleEndTick, a.visibleEndTick);
        assertEquals(e.position, a.position);
        assertEquals(e.rotation, a.rotation);
        assertEquals(e.scale, a.scale);
        assertEquals(e.textureFilter, a.textureFilter);
        assertEquals(e.lightingMode, a.lightingMode);
        assertArrayEquals(e.lightOffset, a.lightOffset);
        assertEquals(e.blockLightOverride, a.blockLightOverride);
        assertEquals(e.skyLightOverride, a.skyLightOverride);
        assertEquals(e.castShadow, a.castShadow);
        assertEquals(e.emissiveStrength, a.emissiveStrength);
        assertEquals(e.clipName, a.clipName);
        assertEquals(e.playMode, a.playMode);
        assertEquals(e.clipStartTick, a.clipStartTick);
        assertEquals(e.clipSpeed, a.clipSpeed);
        assertEquals(e.transformKeyframes, a.transformKeyframes);
        assertEquals(e.nodeRotationTracks, a.nodeRotationTracks);
        assertEquals(List.copyOf(e.nodeRotationTracks.keySet()), List.copyOf(a.nodeRotationTracks.keySet()));
    }

    @Test
    void fullPropRoundTripIsExact() {
        ReplayGltfState s = new ReplayGltfState(UUID_A);
        s.linkedScenes.add("Monde_1");
        s.hiddenSharedPropIds.add("shared-1");
        s.props.add(fullProp("p1"));
        PropDefinition unset = fullProp("p2");
        unset.visibleStartTick = null;
        unset.visibleEndTick = null;
        unset.clipName = null;
        s.props.add(unset);

        String json = GltfJson.toJson(s);
        ReplayGltfState back = GltfJson.readReplay(json);

        assertEquals(GltfJson.CURRENT_SCHEMA_VERSION, back.schemaVersion);
        assertEquals(2, back.loadedSchemaVersion, "written as schema 2");
        assertEquals(UUID_A, back.replayUuid);
        assertEquals(List.of("Monde_1"), back.linkedScenes);
        assertEquals(List.of("shared-1"), back.hiddenSharedPropIds);
        assertEquals(2, back.props.size());

        PropDefinition expected = fullProp("p1");
        GltfJson.normalize(expected); // sorts keyframes like the read path does
        assertEquals(List.of(0.0, 20.5, 40.0),
                back.props.get(0).transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        assertPropEquals(expected, back.props.get(0));

        PropDefinition expected2 = fullProp("p2");
        expected2.visibleStartTick = null;
        expected2.visibleEndTick = null;
        expected2.clipName = null;
        GltfJson.normalize(expected2);
        assertPropEquals(expected2, back.props.get(1));
        assertNull(back.props.get(1).visibleStartTick);

        // stable: once normalized (keys sorted), serialization is a byte-identical fixed point
        String normalized = GltfJson.toJson(back);
        assertEquals(normalized, GltfJson.toJson(GltfJson.readReplay(normalized)));
    }

    @Test
    void sceneRoundTrip() {
        SceneGltfState s = new SceneGltfState("Monde_1.v2-final");
        s.props.add(fullProp("s1"));
        SceneGltfState back = GltfJson.readScene(GltfJson.toJson(s));
        assertEquals("Monde_1.v2-final", back.sceneName);
        PropDefinition expected = fullProp("s1");
        GltfJson.normalize(expected);
        assertPropEquals(expected, back.props.get(0));
    }

    @Test
    void jsonShapeSnapshot() {
        ReplayGltfState s = new ReplayGltfState(UUID_A);
        s.props.add(fullProp("p1"));
        String json = GltfJson.toJson(s);
        assertTrue(json.contains("\n  \"schemaVersion\": 2"), json);
        assertTrue(json.contains("<\\\"&'>"), "html escaping must be disabled: " + json);
        assertFalse(json.startsWith("﻿"));

        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        assertEquals(2, root.get("schemaVersion").getAsInt());
        JsonObject p = root.getAsJsonArray("props").get(0).getAsJsonObject();
        JsonArray pos = p.getAsJsonArray("position");
        assertEquals(3, pos.size());
        assertEquals(-64.3, pos.get(1).getAsDouble());
        assertEquals(4, p.getAsJsonArray("rotation").size());
        assertEquals(0.927f, p.getAsJsonArray("rotation").get(3).getAsFloat());
        assertEquals(3, p.getAsJsonArray("scale").size());
        assertEquals("NEAREST", p.get("textureFilter").getAsString());
        assertEquals("OVERRIDE", p.get("lightingMode").getAsString());
        assertEquals("HOLD_LAST", p.get("playMode").getAsString());
        JsonObject key = p.getAsJsonArray("transformKeyframes").get(0).getAsJsonObject();
        assertTrue(key.get("position").isJsonArray());
        assertEquals("SMOOTH", key.get("interpolation").getAsString());
        JsonObject pitch = p.getAsJsonObject("nodeRotationTracks").getAsJsonObject("b_pitch");
        JsonObject k1 = pitch.getAsJsonArray("keyframes").get(1).getAsJsonObject();
        assertEquals(10.0, k1.get("tick").getAsDouble());
        assertEquals(-45.5f, k1.getAsJsonArray("value").get(0).getAsFloat());
        assertEquals("SMOOTH", k1.get("interpolation").getAsString());
        // JOML internals must not leak
        assertFalse(json.contains("\"x\""), json);
    }

    @Test
    void lenientReadAppliesDefaults() {
        String json = """
                {
                  "replayUuid": "%s",
                  "linkedScenes": null,
                  "props": [
                    null,
                    { "id": "a", "lightingMode": "DISCO", "textureFilter": 3, "playMode": "loop",
                      "blockLightOverride": 99, "skyLightOverride": -4, "lightOffset": [1, 2],
                      "transformKeyframes": [
                        {"tick": 30, "position": [1,2,3]},
                        {"tick": 10, "interpolation": "WOBBLE"}
                      ],
                      "nodeRotationTracks": {"b_yaw": {"keyframes": [
                        {"tick": 9, "value": [0,1,0]}, {"tick": 2, "value": [0,2,0], "interpolation": "STEP"}
                      ]}, "b_none": null},
                      "futureField": {"x": 1}
                    },
                    { "id": "b", "lightOffset": [1, 2, 3, 4], "rotation": null }
                  ]
                }
                """.formatted(UUID_A);
        ReplayGltfState s = GltfJson.readReplay(json);
        assertEquals(GltfJson.CURRENT_SCHEMA_VERSION, s.schemaVersion);
        assertEquals(1, s.loadedSchemaVersion, "schema 1 document");
        assertNotNull(s.linkedScenes);
        assertTrue(s.linkedScenes.isEmpty());
        assertNotNull(s.hiddenSharedPropIds);
        assertEquals(2, s.props.size());

        PropDefinition a = s.props.get(0);
        assertEquals(LightingMode.WORLD, a.lightingMode);
        assertEquals(TextureFilter.LINEAR, a.textureFilter);
        assertEquals(PlayMode.LOOP, a.playMode);
        assertEquals(15, a.blockLightOverride);
        assertEquals(0, a.skyLightOverride);
        assertArrayEquals(new float[] {1f, 2f, 0f}, a.lightOffset);
        assertTrue(a.visible);
        assertEquals(new Vector3d(), a.position);
        assertEquals(new Vector3f(1f), a.scale);
        assertEquals(1d, a.clipSpeed);
        assertEquals(List.of(10.0, 30.0), a.transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        TransformKeyframe k0 = a.transformKeyframes.get(0);
        assertEquals(InterpolationMode.LINEAR, k0.interpolation());
        assertEquals(new Quaternionf(), k0.rotation());
        assertEquals(new Vector3f(1f), k0.scale());
        assertEquals(List.of("b_yaw"), List.copyOf(a.nodeRotationTracks.keySet()));
        List<Keyframe<Vector3f>> yaw = a.nodeRotationTracks.get("b_yaw").keyframes();
        assertEquals(2.0, yaw.get(0).tick());
        assertEquals(InterpolationMode.STEP, yaw.get(0).interpolation());
        assertEquals(new Vector3f(0, 2, 0), yaw.get(0).value());
        assertEquals(InterpolationMode.LINEAR, yaw.get(1).interpolation());

        PropDefinition b = s.props.get(1);
        assertArrayEquals(new float[] {1f, 2f, 3f}, b.lightOffset);
        assertEquals(new Quaternionf(), b.rotation);
    }

    @Test
    void emptyObjectReadsDefaults() {
        SceneGltfState s = GltfJson.readScene("{}");
        assertEquals(1, s.schemaVersion);
        assertNotNull(s.props);
        ReplayGltfState r = GltfJson.readReplay("{\"schemaVersion\": 1}");
        assertNotNull(r.linkedScenes);
        assertNotNull(r.props);
        assertNotNull(r.hiddenSharedPropIds);
    }

    @Test
    void futureSchemaVersionRejected() {
        GltfJsonException e = assertThrows(GltfJsonException.class,
                () -> GltfJson.readReplay("{\"schemaVersion\": 3, \"props\": []}"));
        assertTrue(e.getMessage().contains("schemaVersion 3"), e.getMessage());
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("{\"schemaVersion\": 3}"));
        assertEquals(2, GltfJson.readReplay("{\"schemaVersion\": 2}").loadedSchemaVersion, "schema 2 accepted");
        assertEquals(1, GltfJson.readReplay("{\"schemaVersion\": 1}").loadedSchemaVersion, "schema 1 accepted");
        assertThrows(GltfJsonException.class, () -> GltfJson.readReplay("{\"schemaVersion\": 0}"));
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("{\"schemaVersion\": \"one\"}"));
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("{\"schemaVersion\": 0}"));
    }

    @Test
    void malformedInputRejected() {
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("[]"));
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("{\"props\": [ {\"position\": [1,2]} ]}"));
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("{\"props\": [ {\"clipSpeed\": NaN} ]}"));
        assertThrows(GltfJsonException.class, () -> GltfJson.readScene("{ not json"));
    }

    @Test
    void nonFiniteRejectedOnWrite() {
        ReplayGltfState s = new ReplayGltfState(UUID_A);
        PropDefinition p = new PropDefinition();
        p.id = "nan";
        p.position.y = Double.NaN;
        s.props.add(p);
        GltfJsonException e = assertThrows(GltfJsonException.class, () -> GltfJson.toJson(s));
        assertTrue(e.getMessage().contains("position"), e.getMessage());

        p.position.y = 0;
        p.clipSpeed = Double.POSITIVE_INFINITY;
        assertThrows(GltfJsonException.class, () -> GltfJson.toJson(s));

        p.clipSpeed = 1;
        p.nodeRotationTracks.put("b", new KeyframeTrack<>(List.of(
                new Keyframe<>(0, new Vector3f(Float.NaN, 0, 0), InterpolationMode.LINEAR))));
        e = assertThrows(GltfJsonException.class, () -> GltfJson.toJson(s));
        assertTrue(e.getMessage().contains("nodeRotationTracks[b]"), e.getMessage());

        p.nodeRotationTracks.clear();
        p.emissiveStrength = Float.NaN;
        SceneGltfState scene = new SceneGltfState("x");
        scene.props.add(p);
        assertThrows(GltfJsonException.class, () -> GltfJson.toJson(scene));
    }
}

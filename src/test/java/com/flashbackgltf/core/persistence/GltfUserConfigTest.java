package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultAddScope;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultPivot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultSnap;
import com.flashbackgltf.core.timeline.InterpolationMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GltfUserConfigTest {

    @TempDir
    Path dir;

    @Test
    void defaultsMatchTheDesignTable() {
        GltfUserConfig d = GltfUserConfig.DEFAULTS;
        assertEquals("T", d.keyTranslate());
        assertEquals("R", d.keyRotate());
        assertEquals("S", d.keyScale());
        assertEquals("G", d.keyToggleInspector());
        assertEquals("W", d.keyToggleSpace());
        assertEquals("P", d.keyTogglePivot());
        assertEquals(InterpolationMode.LINEAR, d.defaultInterpolation());
        assertEquals(DefaultAddScope.THIS_SCENE, d.defaultAddScope());
        assertEquals(DefaultPivot.BOUNDS_CENTER, d.defaultPivot());
        assertFalse(d.defaultWorldSpace());
        assertTrue(d.defaultAutoKey());
        assertTrue(d.defaultCastShadow());
        assertEquals(DefaultSnap.OFF, d.defaultSnap());
        assertEquals(0.0625, d.snapFineStep());
        assertEquals(1.0, d.snapBlockStep());
        assertEquals(15.0, d.snapRotateDegrees());
        assertEquals(0.0625, d.snapScaleStep());
        assertEquals(3.0, d.frontPlaceDistance());
        assertTrue(d.hotReloadEnabled());
        assertEquals(10, d.hotReloadIntervalTicks());
        assertTrue(d.showSelectionBox());
        assertTrue(d.isSanitized());
        for (ActionSlot s : ActionSlot.values()) {
            assertEquals(s.defaultKey(), d.key(s));
        }
    }

    @Test
    void jsonRoundTripPreservesEveryField() throws Exception {
        GltfUserConfig.Builder b = GltfUserConfig.DEFAULTS.toBuilder();
        b.keyTranslate = "K";
        b.keyRotate = "";
        b.keyScale = "4";
        b.defaultInterpolation = InterpolationMode.SMOOTH;
        b.defaultAddScope = DefaultAddScope.ALL_SCENES;
        b.defaultPivot = DefaultPivot.MODEL_ORIGIN;
        b.defaultWorldSpace = true;
        b.defaultAutoKey = false;
        b.defaultCastShadow = false;
        b.defaultSnap = DefaultSnap.BLOCK;
        b.snapFineStep = 0.25;
        b.snapBlockStep = 2.0;
        b.snapRotateDegrees = 45.0;
        b.snapScaleStep = 0.5;
        b.frontPlaceDistance = 7.5;
        b.hotReloadEnabled = false;
        b.hotReloadIntervalTicks = 40;
        b.showSelectionBox = false;
        GltfUserConfig c = b.build();
        Path file = dir.resolve("config/flashback_gltf.json");
        GltfConfigIo.save(file, c);
        assertEquals(c, GltfConfigIo.load(file));
        assertFalse(Files.exists(file.resolveSibling("flashback_gltf.json.tmp")), "no temp file left");
        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"schemaVersion\": 1"), json);
        assertFalse(json.startsWith("﻿"));
        // overwrite in place (atomic replace of an existing file)
        GltfConfigIo.save(file, GltfUserConfig.DEFAULTS);
        assertEquals(GltfUserConfig.DEFAULTS, GltfConfigIo.load(file));
        try (Stream<Path> s = Files.list(file.getParent())) {
            assertEquals(1, s.count(), "only the config file in the directory");
        }
    }

    @Test
    void missingCorruptAndPartialJsonRecover() throws Exception {
        assertSame(GltfUserConfig.DEFAULTS, GltfConfigIo.load(dir.resolve("absent.json")));
        assertSame(GltfUserConfig.DEFAULTS, GltfConfigIo.load(null));
        Path bad = dir.resolve("bad.json");
        Files.writeString(bad, "{ not json ");
        assertEquals(GltfUserConfig.DEFAULTS, GltfConfigIo.load(bad));
        Files.writeString(bad, "[1, 2]");
        assertEquals(GltfUserConfig.DEFAULTS, GltfConfigIo.load(bad));
        Files.writeString(bad, "");
        assertEquals(GltfUserConfig.DEFAULTS, GltfConfigIo.load(bad));
        // partial: present fields kept, missing / wrong-typed / unknown fields default
        GltfUserConfig p = GltfConfigIo.fromJson("{\"keyRotate\": \"q\", \"defaultInterpolation\": \"hold\","
                + " \"defaultAddScope\": \"WORLD_PRESET\", \"defaultAutoKey\": \"yes\", \"snapBlockStep\": \"2.5\","
                + " \"defaultSnapMode\": \"fine\", \"defaultPivotBase\": \"model-origin\", \"unknown\": 3}");
        assertEquals("Q", p.keyRotate());
        assertEquals("T", p.keyTranslate());
        assertEquals(InterpolationMode.STEP, p.defaultInterpolation());
        assertEquals(DefaultAddScope.THIS_SCENE, p.defaultAddScope(), "unknown enum -> default");
        assertTrue(p.defaultAutoKey(), "wrong type -> default");
        assertEquals(2.5, p.snapBlockStep());
        assertEquals(DefaultSnap.FINE, p.defaultSnap(), "design alias defaultSnapMode");
        assertEquals(DefaultPivot.MODEL_ORIGIN, p.defaultPivot(), "design alias defaultPivotBase");
    }

    @Test
    void keyNormalizationAndRejection() {
        assertEquals("T", GltfUserConfig.normalizeBindKey("t"));
        assertEquals("7", GltfUserConfig.normalizeBindKey(" 7 "));
        assertEquals("", GltfUserConfig.normalizeBindKey("Alt+T"));
        assertEquals("", GltfUserConfig.normalizeBindKey("F1"));
        assertEquals("", GltfUserConfig.normalizeBindKey("@"));
        assertEquals("", GltfUserConfig.normalizeBindKey(null));
        assertEquals("Alt+K", GltfUserConfig.formatAltChord("k"));
        assertEquals("Unbound", GltfUserConfig.formatAltChord(""));
        GltfUserConfig c = GltfConfigIo.fromJson("{\"keyTranslate\": \"t\", \"keyRotate\": \"Alt+R\", \"keyScale\": \"F1\","
                + " \"keyToggleInspector\": 5}");
        assertEquals("T", c.keyTranslate());
        assertEquals("", c.keyRotate());
        assertEquals("", c.keyScale());
        assertEquals("G", c.keyToggleInspector(), "wrong type -> default key");
    }

    @Test
    void duplicateKeysKeepTheEarliestSlot() {
        GltfUserConfig c = GltfConfigIo.fromJson("{\"keyTranslate\": \"x\", \"keyRotate\": \"X\", \"keyTogglePivot\": \"T\","
                + " \"keyToggleSpace\": \"x\"}");
        assertEquals("X", c.keyTranslate());
        assertEquals("", c.keyRotate());
        assertEquals("", c.keyToggleSpace());
        assertEquals("T", c.keyTogglePivot(), "T no longer used by Translate");
        GltfUserConfig.Builder b = GltfUserConfig.DEFAULTS.toBuilder();
        b.keyTogglePivot = "s";
        GltfUserConfig s = b.build().sanitize();
        assertEquals("S", s.keyScale());
        assertEquals("", s.keyTogglePivot(), "later slot loses the duplicate");
    }

    @Test
    void withActionKeyUnbindsTheConflictingSlot() {
        GltfUserConfig.WithKeyResult r = GltfUserConfig.DEFAULTS.withActionKey(ActionSlot.TOGGLE_PIVOT, "t");
        assertEquals("T", r.config().keyTogglePivot());
        assertEquals("", r.config().keyTranslate());
        assertEquals(ActionSlot.TRANSLATE, r.unbound());
        GltfUserConfig.WithKeyResult same = GltfUserConfig.DEFAULTS.withActionKey(ActionSlot.TRANSLATE, "T");
        assertNull(same.unbound());
        assertEquals(GltfUserConfig.DEFAULTS, same.config());
        GltfUserConfig.WithKeyResult unbind = GltfUserConfig.DEFAULTS.withActionKey(ActionSlot.ROTATE, "");
        assertEquals("", unbind.config().keyRotate());
        assertNull(unbind.unbound());
        assertEquals(ActionSlot.SCALE, GltfUserConfig.DEFAULTS.slotForKey('s'));
        assertNull(GltfUserConfig.DEFAULTS.slotForKey('Z'));
        assertNull(GltfUserConfig.DEFAULTS.slotForKey((char) 0));
    }

    @Test
    void numericClamping() {
        double[] bad = {0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e9};
        for (double v : bad) {
            GltfUserConfig.Builder b = GltfUserConfig.DEFAULTS.toBuilder();
            b.snapFineStep = v;
            b.snapBlockStep = v;
            b.snapRotateDegrees = v;
            b.snapScaleStep = v;
            b.frontPlaceDistance = v;
            GltfUserConfig c = b.build().sanitize();
            assertInRange(c.snapFineStep(), 0.001, 16.0, v);
            assertInRange(c.snapBlockStep(), 0.01, 64.0, v);
            assertInRange(c.snapRotateDegrees(), 0.5, 180.0, v);
            assertInRange(c.snapScaleStep(), 0.001, 10.0, v);
            assertInRange(c.frontPlaceDistance(), 0.5, 64.0, v);
            if (!Double.isFinite(v)) {
                assertEquals(GltfUserConfig.DEFAULTS.snapFineStep(), c.snapFineStep(), "non-finite -> default");
            }
        }
        GltfUserConfig zero = GltfConfigIo.fromJson("{\"snapFineStep\": 0, \"snapScaleStep\": -3, \"snapRotateDegrees\": 999,"
                + " \"hotReloadIntervalTicks\": 0, \"frontPlaceDistance\": \"NaN\"}");
        assertEquals(0.001, zero.snapFineStep());
        assertEquals(0.001, zero.snapScaleStep());
        assertEquals(180.0, zero.snapRotateDegrees());
        assertEquals(5, zero.hotReloadIntervalTicks());
        assertEquals(3.0, zero.frontPlaceDistance());
        assertEquals(200, GltfConfigIo.fromJson("{\"hotReloadIntervalTicks\": 1e12}").hotReloadIntervalTicks());
        GltfUserConfig.Builder nulls = GltfUserConfig.DEFAULTS.toBuilder();
        nulls.defaultInterpolation = null;
        nulls.defaultSnap = null;
        nulls.defaultPivot = null;
        nulls.defaultAddScope = null;
        nulls.keyTranslate = null;
        assertEquals(GltfUserConfig.DEFAULTS.toBuilder().key(ActionSlot.TRANSLATE, "").build(), nulls.build().sanitize());
    }

    @Test
    void sessionDefaultsDiffer() {
        GltfUserConfig d = GltfUserConfig.DEFAULTS;
        assertFalse(d.sessionDefaultsDiffer(d));
        GltfUserConfig.Builder b = d.toBuilder();
        b.snapFineStep = 0.5;
        assertFalse(d.sessionDefaultsDiffer(b.build()), "snap step is read live, not a session default");
        b.defaultWorldSpace = true;
        assertTrue(d.sessionDefaultsDiffer(b.build()));
        assertTrue(d.sessionDefaultsDiffer(null));
    }

    private static void assertInRange(double v, double min, double max, double input) {
        assertTrue(v >= min && v <= max, v + " not in [" + min + ", " + max + "] for input " + input);
    }
}

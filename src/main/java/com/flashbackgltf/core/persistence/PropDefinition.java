package com.flashbackgltf.core.persistence;

import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * One placed glTF prop. Mutable POJO edited by the UI and (de)serialized by Gson.
 * Ticks are replay ticks (20/s). Null visibleStart/EndTick means unbounded.
 */
public final class PropDefinition {
    public String id;
    public String name;
    /** Model path, relative to the Flashback data dir models folder or absolute. */
    public String assetPath;

    public boolean visible = true;
    public Double visibleStartTick;
    public Double visibleEndTick;

    public Vector3d position = new Vector3d();
    public Quaternionf rotation = new Quaternionf();
    public Vector3f scale = new Vector3f(1f, 1f, 1f);

    public TextureFilter textureFilter = TextureFilter.LINEAR;
    public LightingMode lightingMode = LightingMode.WORLD;
    public float[] lightOffset = new float[] {0f, 0f, 0f};
    public int blockLightOverride = 15;
    public int skyLightOverride = 15;
    public boolean castShadow = true;
    public float emissiveStrength = 1f;

    /** Embedded clip name, null = none. */
    public String clipName;
    public PlayMode playMode = PlayMode.NONE;
    public double clipStartTick;
    public double clipSpeed = 1d;

    /** Sorted by tick. Empty = static base transform. */
    public List<TransformKeyframe> transformKeyframes = new ArrayList<>();
    /**
     * Visibility keys (STEP semantics, interpolation ignored): the last key at or before the tick
     * decides; before the first key the first key's value holds. Empty = always on. Combined (AND)
     * with {@link #visible} and the start / end window.
     */
    public List<Keyframe<Boolean>> visibilityKeyframes = new ArrayList<>();
    /** Node name -> additive local Euler rotation track (degrees XYZ). */
    public Map<String, KeyframeTrack<Vector3f>> nodeRotationTracks = new LinkedHashMap<>();

    // ---- optional editor UI metadata (absent in older files; never affects rendering)

    /** Timeline row colour as 0xRRGGBB, null = default. */
    public Integer trackColour;
    /**
     * Timeline row collapsed (true, default) or expanded into Transform / Visibility / Bone sub-rows.
     * Runtime mirror of {@link ReplayGltfState#expandedPropIds} (per replay): read from legacy files for
     * migration but never written by {@link GltfJson}.
     */
    public boolean collapsed = true;
}

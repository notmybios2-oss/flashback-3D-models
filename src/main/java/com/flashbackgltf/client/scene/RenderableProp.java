package com.flashbackgltf.client.scene;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PosedInstance;

/**
 * One prop ready to render this frame. Instances are owned and reused by the scene controller
 * (no per-frame allocation); treat every field as read-only.
 *
 * @param id       prop id (unique within the resolved scene)
 * @param prop     live definition (lighting, filter, castShadow, emissiveStrength ...)
 * @param assetKey stable key of the loaded asset (texture cache namespace; lowercase [a-z0-9_])
 * @param asset    decoded asset
 * @param posed    dedicated per-prop pose, already evaluated at the current tick and visible
 */
public record RenderableProp(String id, PropDefinition prop, String assetKey, GltfAsset asset, PosedInstance posed) {
}

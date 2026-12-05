package com.flashbackgltf.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;

/** Records every VertexConsumer call: one {@link Vertex} per addVertex plus the attribute call order. */
class RecordingVertexConsumer implements VertexConsumer {

    static final class Vertex {
        float x, y, z;
        int r = -1, g = -1, b = -1, a = -1;
        float u = Float.NaN, v = Float.NaN;
        int overlayU = -1, overlayV = -1, lightU = -1, lightV = -1;
        float nx = Float.NaN, ny = Float.NaN, nz = Float.NaN;
        final List<String> calls = new ArrayList<>();
    }

    final List<Vertex> vertices = new ArrayList<>();
    final List<String> unexpected = new ArrayList<>();

    private Vertex cur() {
        if (vertices.isEmpty()) {
            unexpected.add("attribute before addVertex");
            vertices.add(new Vertex());
        }
        return vertices.get(vertices.size() - 1);
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        Vertex v = new Vertex();
        v.x = x;
        v.y = y;
        v.z = z;
        v.calls.add("addVertex");
        vertices.add(v);
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        Vertex v = cur();
        v.r = r;
        v.g = g;
        v.b = b;
        v.a = a;
        v.calls.add("setColor");
        return this;
    }

    @Override
    public VertexConsumer setColor(int argb) {
        return setColor((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, argb >>> 24);
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        Vertex x = cur();
        x.u = u;
        x.v = v;
        x.calls.add("setUv");
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        Vertex x = cur();
        x.overlayU = u;
        x.overlayV = v;
        x.calls.add("setOverlay");
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        Vertex x = cur();
        x.lightU = u;
        x.lightV = v;
        x.calls.add("setLight");
        return this;
    }

    @Override
    public VertexConsumer setNormal(float nx, float ny, float nz) {
        Vertex x = cur();
        x.nx = nx;
        x.ny = ny;
        x.nz = nz;
        x.calls.add("setNormal");
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        unexpected.add("setLineWidth");
        return this;
    }
}

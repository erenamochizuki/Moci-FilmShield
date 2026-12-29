#version 110

// Shared by the screen stencil, silhouette and normal passes.
attribute vec2 corner;
attribute vec4 a0; // position, cos and sin
attribute vec4 a1; // local lower left, size
attribute vec4 a2; // texture rectangle
attribute vec4 a3; // sprite color
attribute vec4 a4; // shield center, inverse shield size times cos and sin
attribute vec4 a5; // tile origin, texture slot, tile scale
uniform float passKind; // 0 screen stencil, 1 silhouette, 2 normal
varying vec4 tex;
varying vec4 color;
varying vec2 localUV;

void main() {
    vec2 world = a0.xy + mat2(a0.z, a0.w, -a0.w, a0.z) * (a1.xy + corner * a1.zw);
    tex = vec4(a2.xy + corner * a2.zw, a5.z, passKind);
    color = a3;
    if (passKind < 0.5) {
        gl_Position = gl_ModelViewProjectionMatrix * vec4(world, 0.0, 1.0);
        localUV = vec2(0.5);
    } else {
        vec2 offset = mat2(a4.z, -a4.w, a4.w, a4.z) * (world - a4.xy);
        localUV = offset * a5.w + vec2(0.5);
        vec2 atlas = a5.xy + (vec2(0.5) + offset) * vec2(0.25, 0.5);
        gl_Position = vec4(atlas * 2.0 - 1.0, 0.0, 1.0);
    }
}

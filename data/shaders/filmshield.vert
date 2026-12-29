#version 110

varying vec2 fragUV;

#ifdef FILMSHIELD_BATCH
attribute vec2 corner;
attribute vec4 a0; // world center, rotated half-axis
attribute vec4 a1; // clip center, reciprocal half extents
attribute vec4 a2; // effect state
attribute vec4 a3; // effect arguments, type
attribute vec4 a4; // low color, flux
attribute vec4 a5; // high color, normal strength
attribute vec4 a6; // tile origin, UV half span, tile half width
varying float tileHalf;
varying vec4 batchClip;
varying vec4 batchState;
varying vec4 batchArgs;
varying vec4 batchLow;
varying vec4 batchHigh;
#endif

void main() {
#ifdef FILMSHIELD_BATCH
    vec2 p = corner * 2.0 - 1.0;
    vec2 world = a0.xy + mat2(a0.z, a0.w, -a0.w, a0.z) * p;
    gl_Position = gl_ModelViewProjectionMatrix * vec4(world, 0.0, 1.0);
    fragUV = vec2(0.5) + p * a6.z;
    batchClip = vec4((world - a1.xy) * a1.zw, a6.xy);
    tileHalf = a6.w;
    batchState = a2;
    batchArgs = a3;
    batchLow = a4;
    batchHigh = a5;
#else
    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
    fragUV = gl_MultiTexCoord0.xy;
#endif
}

#version 110

// Film shield vertex shader (pass-through).
// Based on the HSIShield.vert layout; keep this file ASCII only.

varying vec2 fragUV;

void main() {
    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
    fragUV = gl_MultiTexCoord0.xy;
}

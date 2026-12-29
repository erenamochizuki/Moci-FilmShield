#version 110

uniform sampler2D images[16];
varying vec4 tex;
varying vec4 color;
varying vec2 localUV;

// Constant sampler indices also work on drivers without dynamic indexing.
vec4 readPart(float slot) {
    if (slot < 7.5) {
        if (slot < 3.5) {
            if (slot < 0.5) return texture2D(images[0], tex.xy);
            if (slot < 1.5) return texture2D(images[1], tex.xy);
            if (slot < 2.5) return texture2D(images[2], tex.xy);
            return texture2D(images[3], tex.xy);
        }
        if (slot < 4.5) return texture2D(images[4], tex.xy);
        if (slot < 5.5) return texture2D(images[5], tex.xy);
        if (slot < 6.5) return texture2D(images[6], tex.xy);
        return texture2D(images[7], tex.xy);
    }
    if (slot < 11.5) {
        if (slot < 8.5) return texture2D(images[8], tex.xy);
        if (slot < 9.5) return texture2D(images[9], tex.xy);
        if (slot < 10.5) return texture2D(images[10], tex.xy);
        return texture2D(images[11], tex.xy);
    }
    if (slot < 12.5) return texture2D(images[12], tex.xy);
    if (slot < 13.5) return texture2D(images[13], tex.xy);
    if (slot < 14.5) return texture2D(images[14], tex.xy);
    return texture2D(images[15], tex.xy);
}

void main() {
    if (any(lessThan(localUV, vec2(0.0))) || any(greaterThanEqual(localUV, vec2(1.0)))) discard;
    vec4 src = readPart(tex.z);
    // The screen stencil only uses the source texture alpha. The R8 silhouette stores
    // the old alpha channel in red so the source-alpha blend remains unchanged.
    if (tex.w < 0.5) gl_FragColor = src;
    else if (tex.w < 1.5) gl_FragColor = vec4(src.a * color.a);
    else gl_FragColor = src * color;
}

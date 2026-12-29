#version 110

// Film shield fragment shader.
// type 0      : idle spread wave over the hull (premultiplied, blend GL_ONE / GL_ONE_MINUS_SRC_ALPHA)
// type 1..2.5 : hit glow, type - 1 is the ship alpha (premultiplied, same blend)
// type 3      : stencil pass, flat color
// type 4 / 5  : edge glow inside / outside the hull silhouette (premultiplied, same blend)
// All gameplay-facing uniforms keep the 1.4.0 names and meanings; rimTex is optional.
// Performance rules: multiply by reciprocals instead of dividing, compare squared distances.

uniform sampler2D fxTex;
uniform sampler2D normalTex;
uniform sampler2D rimTex;
uniform vec3 normalLightDir;
varying vec2 fragUV;

#ifdef FILMSHIELD_BATCH
varying vec4 batchClip;
varying vec4 batchState;
varying vec4 batchArgs;
varying vec4 batchLow;
varying vec4 batchHigh;
varying float tileHalf;
#define state batchState
#define type batchArgs.w
#define gnColor batchArgs.xyz
#define lowColor batchLow.rgb
#define fluxLevel batchLow.a
#define highColor batchHigh.rgb
#define normalCtrl vec4(batchHigh.a, batchHigh.a, 0.0, 0.0)

// Tiles use the original 512 texels per UV unit. Keep bilinear taps inside this ship.
vec2 tileUV(vec2 uv) {
    float limit = tileHalf - 0.0009765625;
    return batchClip.zw + clamp(uv, 0.5 - limit, 0.5 + limit) * vec2(0.25, 0.5);
}
float mask(vec2 uv) { return texture2D(rimTex, tileUV(uv)).r; }
#else
uniform sampler2D shieldTex;
uniform float type;
uniform vec4 state;
uniform vec3 gnColor;
uniform float fluxLevel;
uniform vec4 normalCtrl;
uniform vec3 lowColor;
uniform vec3 highColor;
vec2 tileUV(vec2 uv) { return uv; }
float mask(vec2 uv) { return texture2D(rimTex, uv).a; }
#endif

const float TAU = 6.2831853;
const float INV_HEX_CELL = 0.0666667;   // 1 / 15 world units per hex cell
const float INV_WAVE_SPAN = 1.6666667;  // outward wave lasts life 0.00 .. 0.60
const float INV_CHARGE_SPAN = 8.3333333; // core charges over life 0.88 .. 1.00
const float INV_RELEASE_SPAN = 12.5;    // core releases over life 0.00 .. 0.08

vec4 applyNormalRelief(vec2 uv, vec3 baseColor) {
    float alphaMul = 1.0;
    if (normalCtrl.x <= 0.5) {
        return vec4(baseColor, alphaMul);
    }

    vec3 n = texture2D(normalTex, tileUV(uv)).xyz * 2.0 - 1.0;
    n *= inversesqrt(max(dot(n, n), 1.0e-8));

    vec3 l = normalLightDir; // already normalized on the CPU
    float relief = dot(n, l) - l.z;

    float lighting = clamp(1.0 + relief * normalCtrl.y, 0.75, 2.0);
    alphaMul = clamp(1.0 + max(relief, 0.0) * normalCtrl.y, 1.0, 2.0);
    return vec4(baseColor * lighting, alphaMul);
}

// Hex cell border mask in world units: ~1 on borders, 0 inside cells.
float hexLines(vec2 p) {
    vec2 q = p * INV_HEX_CELL;
    q.x *= 1.1547005;
    q.y += mod(floor(q.x), 2.0) * 0.5;
    q = abs(fract(q) - 0.5);
    float e = abs(max(q.x * 1.5 + q.y, q.y * 2.0) - 1.0);
    return 1.0 - smoothstep(0.02, 0.11, e);
}

// Asymmetric wave band: x > 0 is ahead of the front (sharp), x < 0 is the wake (soft, long).
// Takes reciprocal widths so the caller pays for at most one division.
float waveBand(float x, float invFront, float invWake) {
    if (x > 0.0) {
        float k = x * invFront;
        return exp(-k * k);
    }
    return exp(x * invWake);
}

// Average hull coverage on a ring of 8 taps. a and b are perpendicular UV offsets of the ring radius.
float ringCoverage(vec2 uv, vec2 a, vec2 b) {
    vec2 c = (a + b) * 0.7071068;
    vec2 e = (a - b) * 0.7071068;
    float s = mask(uv + a) + mask(uv - a)
            + mask(uv + b) + mask(uv - b)
            + mask(uv + c) + mask(uv - c)
            + mask(uv + e) + mask(uv - e);
    return clamp(s * 0.1875, 0.0, 1.0);   // 1/8 * 1.5: silhouette alpha may land as low as ~0.64
}

// Same outward wave front as type 0: returns the band strength at distance d, 0 when no wave is out.
float waveFrontAt(float d, float life, float R) {
    if (life >= 0.6) {
        return 0.0;
    }
    float t = life * INV_WAVE_SPAN;
    float s = 1.0 - t;
    float x = (d - R * (1.0 - s * s * s)) * 0.03;   // ~33 world units wide
    return exp(-x * x) * pow(s, 0.8);
}

// Combine the light terms into a premultiplied color.
// rgb: tint * cover (colors bright hulls) + additive glow (lights dark hulls); a: cover.
vec4 shieldLight(vec3 tint, float glow, float crest, float cells, float grid, float film, float baseA) {
    float hexPart = grid * (cells * 0.9 + film);
    float cover = clamp((glow * 0.55 + cells * 0.25 + crest * 0.25) * baseA, 0.0, 0.65);
    vec3 hot = mix(tint, vec3(1.0, 1.0, 1.0), 0.55);
    vec3 glowRgb = (tint * glow * 0.45 + hot * crest * 0.9 + mix(tint, hot, 0.5) * hexPart * 1.2) * baseA;
    return vec4(tint * cover + glowRgb, cover);
}

void main() {
#ifdef FILMSHIELD_BATCH
    // Adjacent ships may share a stencil reference. Clip the large wave and hit quads to this ship.
    if (any(greaterThan(abs(batchClip.xy), vec2(1.0)))) discard;
#endif
    vec4 col = vec4(1.0); // only the stencil pass (type 3) samples shieldTex
    float alpha = 0.0;
    vec3 finalColor = vec3(0.2, 0.4, 1.0);
    vec2 reliefUV = fragUV;

    if (type <= 0.5) {
        // state: (cycle progress 0..1, spread radius, quad half size, ship alpha)
        float life = state.x;
        float R = state.y;
        float Q = state.z;
        float baseA = state.w;

        vec2 p = (fragUV - 0.5) * (2.0 * Q);
        float d2 = dot(p, p);
        float d = sqrt(d2);          // needed linearly for the ring position
        // atan(0, 0) is undefined in GLSL; the single texel at the exact center uses 0
        float ang = d2 > 1.0e-6 ? atan(p.y, p.x) : 0.0;
        vec3 tint = mix(lowColor, highColor, clamp(fluxLevel, 0.0, 1.0));

        // Wobble uses integer angular / temporal frequencies only, so it is seamless
        // across the atan seam and across the life wrap.
        float wob = sin(ang * 5.0 + TAU * life) * 0.55
                  + sin(ang * 9.0 - TAU * life * 2.0) * 0.30
                  + sin(ang * 3.0 + 1.7 + TAU * life) * 0.15;
        float wobAmp = 4.0 + 6.0 * fluxLevel;

        float glow = 0.0;
        float crest = 0.0;
        float cells = 0.0;

        // Outward wave, life 0.00 .. 0.60: decelerating, losing energy, sharp front, soft wake.
        if (life < 0.6) {
            float t = life * INV_WAVE_SPAN;
            float s = 1.0 - t;
            float r = R * (1.0 - s * s * s) + wob * wobAmp * t;
            float x = d - r;
            float energy = pow(s, 0.8);
            float band = waveBand(x, 0.25, 1.0 / (14.0 + 50.0 * t));
            glow += band * energy * 0.75;
            crest += exp(-x * x * 0.25) * energy;
            cells += band * energy;
            if (x < 0.0) {
                cells += exp(x * 0.0111111) * 0.30 * energy;
            }
        }

        // Core pulse that launches the wave: charges over 0.88 .. 1.00, releases over 0.00 .. 0.08.
        float u = -1.0;
        if (life >= 0.88) {
            u = (life - 0.88) * INV_CHARGE_SPAN;
        } else if (life < 0.08) {
            u = 1.0 + life * INV_RELEASE_SPAN;
        }
        if (u >= 0.0) {
            float charge = (u < 1.0) ? u * u : 1.0;
            float release = (u < 1.0) ? 1.0 : 2.0 - u;
            float k = charge * release;
            float invCoreR = 1.0 / (8.0 + 20.0 * charge);
            float core = exp(-d2 * invCoreR * invCoreR);
            glow += core * k;
            crest += core * k * 0.7;
            cells += exp(-d * invCoreR * 0.5) * k * 0.5;
        }

        // Faint standing film so the shield never fully disappears between waves.
        float film = 0.035 + 0.02 * sin(TAU * life * 2.0 + d * 0.05);

        col = shieldLight(tint, glow, crest, cells, hexLines(p), film, baseA);
        alpha = 1.0;
        finalColor = vec3(1.0, 1.0, 1.0);
    } else if (type <= 2.5) {
        // state: (life 1 -> 0, hit size, rel / 256); gnColor: (shield center rel x, y, 1 / render size)
        float life = clamp(state.x, 0.0, 1.0);
        float size = state.y;
        vec2 relUV = state.zw;
        float baseA = clamp(type - 1.0, 0.0, 1.0);

        vec2 offset = (fragUV - 0.5) * 2.0;   // quad-local, inscribed circle has radius 1 (= size)
        vec2 localPoint = relUV * 256.0 + offset * size;
        vec2 shieldPoint = localPoint - gnColor.xy;
        reliefUV = vec2(0.5, 0.5) + shieldPoint * gnColor.z;

        // Squared distance only: no sqrt in this branch.
        float wn2 = dot(offset, offset);
        float edge = 1.0 - smoothstep(0.5625, 1.0, wn2);
        float fog = texture2D(fxTex, fragUV).a;
        vec3 tint = mix(lowColor, highColor, clamp(fluxLevel, 0.0, 1.0));

        // A hot core that cools and shrinks with life.
        float coreR = 0.12 + 0.18 * life;
        float core = exp(-wn2 / (coreR * coreR));
        float energy = life * edge;

        float glow = core * 1.2 * energy;
        float crest = core * energy;
        float cells = core * 0.72 * energy;

        col = shieldLight(tint, glow, crest, cells, hexLines(shieldPoint), 0.0, baseA);
        col *= mix(1.0, fog, 0.5);
        alpha = 1.0;
        finalColor = vec3(1.0, 1.0, 1.0);
    } else if (type > 3.5) {
        // state: same as type 0; gnColor: (1 / render size, glow width in world units, strength)
        float life = state.x;
        float R = state.y;
        float Q = state.z;
        float baseA = state.w;
        float width = gnColor.y;
        vec2 tapA = vec2(width * gnColor.x, 0.0);
        vec2 tapB = vec2(0.0, tapA.x);
        vec3 tint = mix(lowColor, highColor, clamp(fluxLevel, 0.0, 1.0));

        vec2 p = (fragUV - 0.5) * (2.0 * Q);
        float wave = waveFrontAt(length(p), life, R);
        // Slow breathing, integer multiple of the cycle so it loops cleanly.
        float breath = 0.85 + 0.15 * sin(TAU * life * 2.0);
        float gain = gnColor.z * baseA * (breath + 0.9 * wave);

        float glow;
        float crest;
        if (type < 4.5) {
            // Inside the hull: a thin line hugging the edge.
            float inner = ringCoverage(fragUV, tapA * 0.35, tapB * 0.35);
            float rim = 1.0 - inner;
            rim *= rim;
            glow = rim * 0.5;
            crest = rim * 0.6;
        } else {
            // Outside the hull: a soft halo that fades over the glow width.
            float near = ringCoverage(fragUV, tapA * 0.4, tapB * 0.4);
            float far = ringCoverage(fragUV, (tapA * 0.9239 + tapB * 0.3827), (tapB * 0.9239 - tapA * 0.3827));
            float halo = clamp((near * 0.6 + far * 0.4) * 2.0, 0.0, 1.0);
            halo = halo * halo * (3.0 - 2.0 * halo);
            glow = halo * 0.55;
            crest = halo * halo * 0.12;
        }
        col = shieldLight(tint, glow * gain, crest * gain, 0.0, 0.0, 0.0, 1.0);
        alpha = 1.0;
        finalColor = vec3(1.0, 1.0, 1.0);
#ifndef FILMSHIELD_BATCH
    } else {
        col = texture2D(shieldTex, fragUV);
        alpha = 1.0;
        finalColor = gnColor + vec3(fluxLevel * 0.0001);
#endif
    }

    vec4 relief = applyNormalRelief(reliefUV, finalColor);
    gl_FragColor = vec4(relief.rgb * col.xyz, col.w * alpha * relief.a);
}

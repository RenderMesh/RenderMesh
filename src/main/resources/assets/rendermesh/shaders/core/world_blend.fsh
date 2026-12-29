#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:world_effects.glsl>
#ifdef WORLD_LIGHT
uniform sampler2D WorldLight;

vec4 gatherLight(vec2 uv) {
    vec2 position = uv / Pixel.xy - 0.5;
    ivec2 base = ivec2(floor(position));
    vec2 f = fract(position);
    ivec2 limit = textureSize(WorldFrame, 0) - 1;
    float depth = length(worldPoint(uv));
    float tolerance = max(0.016, depth * 0.012);
    vec4 sum = vec4(0.0);
    float total = 0.0;
    for (int i = 0; i < 4; ++i) {
        ivec2 corner = ivec2(i, i >> 1) & 1;
        ivec2 pixel = clamp(base + corner, ivec2(0), limit);
        float sampleDepth = texelFetch(WorldFrame, pixel, 0).a;
        float delta = abs(sampleDepth - depth);
        if (sampleDepth <= 0.0 || delta >= tolerance) continue;
        vec2 w = mix(1.0 - f, f, vec2(corner));
        float weight = w.x * w.y * (1.0 - delta / tolerance);
        sum += texelFetch(WorldLight, pixel, 0) * weight;
        total += weight;
    }
    return sum / max(0.08, total);
}
#endif

void main() {
    vec2 uv = gl_FragCoord.xy * Pixel.zw;
#ifdef WORLD_LIGHT
    result = gatherLight(uv);
#else
    result = vec4(0.0);
#endif
#ifdef GLOW
    vec3 light = textureLod(Glow, uv, 1.5).rgb * 0.36;
    light += textureLod(Glow, uv, 3.0).rgb * 0.29;
    light += textureLod(Glow, uv, 4.75).rgb * 0.22;
    light += textureLod(Glow, uv, 6.5).rgb * 0.13;
    vec3 halo = max(vec3(0.0), light - textureLod(Glow, uv, 0.0).rgb);
    if (any(greaterThan(halo, vec3(0.00001)))) {
        vec3 base = textureLod(WorldFrame, uv, 0.0).rgb;
        result.rgb += encodeScene(base + halo * Effects.z) - encodeScene(base);
    }
#endif
}

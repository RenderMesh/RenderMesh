#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
layout(location = 0) out vec4 fragColor;

#ifdef OPAQUE_LEVEL
#define SRGB_LEVEL
#endif
#if defined(COLOR_LEVEL) || defined(SRGB_LEVEL)
#include <rendermesh:color_space.glsl>
#endif

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
#ifdef COPY_LEVEL
    fragColor = texelFetch(Sampler0, pixel, 0);
#else
    ivec2 size = textureSize(Sampler0, 0);
    vec2 scale = vec2(size) / vec2(max(size / 2, ivec2(1)));
    vec2 start = vec2(pixel) * scale;
    vec2 end = start + scale;
    ivec2 base = pixel * 2;
    ivec2 limit = min(size, base + ivec2(ceil(scale)));
    vec4 sum = vec4(0.0);
#ifdef LAB_NORMAL_LEVEL
    float normalZ = 0.0;
#endif
#ifdef LAB_SPECULAR_LEVEL
    vec4 reference = texelFetch(Sampler0, ivec2((start + end) * 0.5), 0);
    bool discreteMetal = false;
    bool mixedScattering = false;
    bool emits = false;
#endif
    for (int y = base.y; y < limit.y; ++y) {
        for (int x = base.x; x < limit.x; ++x) {
            vec2 cell = vec2(x, y);
            vec2 span = min(end, cell + 1.0) - max(start, cell);
            vec4 sampleColor = texelFetch(Sampler0, ivec2(x, y), 0);
#ifdef COLOR_LEVEL
            sampleColor.rgb = toLinear(sampleColor.rgb) * sampleColor.a;
#elif defined(SRGB_LEVEL)
            sampleColor.rgb = toLinear(sampleColor.rgb);
#elif defined(PBR_NORMAL_LEVEL)
            vec3 direction = sampleColor.rgb * 2.0 - 1.0;
            float deviation = 1.0 - sampleColor.a;
            float length2 = max(dot(direction, direction), 1e-12);
            sampleColor.rgb = direction * sqrt(max(0.0, 1.0 - deviation * deviation) / length2);
#elif defined(LAB_NORMAL_LEVEL)
            vec2 xy = sampleColor.xy * 2.0 - 1.0;
            normalZ += sqrt(max(0.0, 1.0 - dot(xy, xy))) * span.x * span.y;
#elif defined(LAB_SPECULAR_LEVEL)
            discreteMetal = discreteMetal || sampleColor.g >= 229.5 / 255.0;
            mixedScattering = mixedScattering || ((sampleColor.b > 64.5 / 255.0) != (reference.b > 64.5 / 255.0));
            emits = emits || sampleColor.a < 1.0;
            if (sampleColor.a == 1.0) sampleColor.a = 0.0;
#endif
            sum += sampleColor * (span.x * span.y);
        }
    }
    fragColor = sum / (scale.x * scale.y);
#ifdef COLOR_LEVEL
    fragColor.rgb = sum.a > 0.0 ? toSrgb(sum.rgb / sum.a) : vec3(0.0);
#elif defined(SRGB_LEVEL)
    fragColor.rgb = toSrgb(fragColor.rgb);
#ifdef OPAQUE_LEVEL
    fragColor.a = 1.0;
#endif
#elif defined(PBR_NORMAL_LEVEL)
    float coherence = dot(fragColor.rgb, fragColor.rgb);
    fragColor.a = 1.0 - sqrt(max(0.0, 1.0 - coherence));
    fragColor.rgb = coherence > 1e-6 ? normalize(fragColor.rgb) * 0.5 + 0.5 : vec3(0.5, 0.5, 1.0);
#elif defined(LAB_NORMAL_LEVEL)
    vec3 n = vec3(fragColor.xy * 2.0 - 1.0, normalZ / (scale.x * scale.y));
    fragColor.xy = dot(n, n) > 0.0001 ? normalize(n).xy * 0.5 + 0.5 : vec2(0.5);
#elif defined(LAB_SPECULAR_LEVEL)
    if (discreteMetal) fragColor.g = reference.g;
    if (mixedScattering) fragColor.b = reference.b;
    if (!emits) fragColor.a = 1.0;
#elif defined(NORMAL_LEVEL)
    vec3 n = fragColor.rgb * 2.0 - 1.0;
    fragColor.rgb = dot(n, n) > 0.0001 ? normalize(n) * 0.5 + 0.5 : vec3(0.5, 0.5, 1.0);
#endif
#endif
}

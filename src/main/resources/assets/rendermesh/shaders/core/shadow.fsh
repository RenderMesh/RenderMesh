#version 330
#extension GL_ARB_separate_shader_objects : require

#if defined(MASKED) || defined(EMITTER)
layout(location = 0) in vec4 mask;
#ifdef TEXTURED
uniform sampler2D Sampler0;
#endif
#endif
#ifdef CAPTURE_EMISSION
layout(location = 0) out vec4 radiance;
#endif
#ifdef EMITTER
#include <rendermesh:color_space.glsl>
layout(location = 1) in vec2 emitterUv;
uniform sampler2D EmitterMap;
layout(std140) uniform Emitter {
    vec4 GlowU;
    vec4 GlowV;
    vec4 GlowFactor;
};
#endif

void main() {
#ifdef TEXTURED
    vec4 base = texture(Sampler0, mask.xy);
#else
    vec4 base = vec4(1.0);
#endif
#ifdef MASKED
    if (base.a * mask.z < mask.w) discard;
#endif
#ifdef CAPTURE_EMISSION
#ifdef EMITTER
    vec3 st = vec3(emitterUv, 1.0);
    vec4 light = texture(EmitterMap, vec2(dot(GlowU.xyz, st), dot(GlowV.xyz, st)));
    vec3 energy;
    if (GlowFactor.w < 1.5) {
        energy = toLinear(light.rgb) * (GlowFactor.w > 0.5 ? light.a : 1.0);
    } else {
        float emission = GlowFactor.w > 3.5 ? light.g : GlowFactor.w > 2.5 ? light.b
            : (light.a < 254.5 / 255.0 ? light.a * (255.0 / 254.0) : 0.0);
        energy = toLinear(base.rgb) * emission;
    }
    radiance = vec4(min(energy * GlowFactor.rgb, vec3(1024.0)), gl_FragCoord.z);
#else
    radiance = vec4(0.0);
#endif
#endif
}

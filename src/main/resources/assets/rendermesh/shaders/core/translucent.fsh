#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:color_space.glsl>

uniform sampler2D Sampler0;
#ifndef MASK_ONLY
uniform sampler2D TransmittanceMap;
#if defined(LAB_PBR) || defined(OLD_PBR)
uniform sampler2D PropertiesMap;
#endif
#endif
layout(push_constant) uniform Coverage {
    vec4 Factor;
    vec4 Params;
};
layout(location = 0) out vec4 fragColor;

void main() {
#ifdef MASK_ONLY
    vec4 base = texelFetch(Sampler0, ivec2(gl_FragCoord.xy), 0);
    fragColor = vec4(base.rgb, step(Params.z, base.a * Factor.a));
#else
    vec2 st = gl_FragCoord.xy * Params.xy;
    vec4 base = textureLod(Sampler0, st, 0.0);
    vec4 filterMap = textureLod(TransmittanceMap, st, 0.0);
    float weight = filterMap.a * Params.w;
#ifdef LAB_PBR
    float f0 = textureLod(PropertiesMap, st, 0.0).g;
    weight = f0 >= 229.5 / 255.0 ? 0.0 : filterMap.a * (1.0 - f0);
#elif defined(OLD_PBR)
    weight *= 1.0 - textureLod(PropertiesMap, st, 0.0).g;
#endif
    vec3 filterColor = toLinear(filterMap.rgb);
    vec3 linearBase = toLinear(base.rgb);
    float light = dot(linearBase * Factor.rgb * filterColor, vec3(0.2126, 0.7152, 0.0722));
    float coverage = Params.z < 0.0 ? base.a : step(Params.z, base.a * Factor.a);
    float opacity = max(26.0 / 255.0, 1.0 - weight * light);
    vec3 tint = mix(linearBase, linearBase * filterColor, weight);
    fragColor = vec4(toSrgb(tint), coverage * opacity);
#endif
}

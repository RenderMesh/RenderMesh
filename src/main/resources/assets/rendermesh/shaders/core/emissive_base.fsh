#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:color_space.glsl>

uniform sampler2D Sampler0;
#ifdef EMISSION_MAP
uniform sampler2D EmissionMap;
#endif
#ifdef EMISSION_LAYER
uniform sampler2D EmissionLayer;
layout(location = 1) out vec4 combinedEmission;
#endif
layout(location = 0) out vec4 fragColor;

void main() {
    ivec2 size = textureSize(Sampler0, 0);
#ifdef EMISSION_MAP
    size = max(size, textureSize(EmissionMap, 0));
#endif
#ifdef EMISSION_LAYER
    size = max(size, textureSize(EmissionLayer, 0));
#endif
    vec2 uv = gl_FragCoord.xy / vec2(size);
    vec4 color = textureLod(Sampler0, uv, 0.0);
    vec3 radiance = vec3(0.0);
#ifdef EMISSION_MAP
    vec4 glow = textureLod(EmissionMap, uv, 0.0);
    radiance = toLinear(glow.rgb) * exp2(floor(glow.a * 255.0 + 0.5) - 1.0);
#endif
#ifdef EMISSION_LAYER
    vec4 overlay = textureLod(EmissionLayer, uv, 0.0);
    radiance += toLinear(overlay.rgb) * overlay.a;
#endif
    float peak = max(radiance.r, max(radiance.g, radiance.b));
#ifdef EMISSION_LAYER
#ifdef EMISSION_MAP
    float exponent = floor(glow.a * 255.0 + 0.5);
#else
    float exponent = 0.0;
#endif
    combinedEmission = vec4(toSrgb(radiance * exp2(-exponent)), (exponent + 1.0) / 255.0);
#endif
    vec3 result = toLinear(color.rgb) * max(1.0 - peak, 0.0) + radiance / max(1.0, peak);
    fragColor = vec4(toSrgb(result), color.a);
}

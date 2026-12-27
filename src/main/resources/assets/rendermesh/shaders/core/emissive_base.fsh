#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:color_space.glsl>

uniform sampler2D Sampler0;
uniform sampler2D EmissionMap;
layout(location = 0) out vec4 fragColor;

void main() {
    ivec2 baseSize = textureSize(Sampler0, 0);
    ivec2 glowSize = textureSize(EmissionMap, 0);
    vec2 uv = gl_FragCoord.xy / vec2(glowSize.x * glowSize.y > baseSize.x * baseSize.y ? glowSize : baseSize);
    vec4 color = textureLod(Sampler0, uv, 0.0);
    vec4 glow = textureLod(EmissionMap, uv, 0.0);
    vec3 radiance = toLinear(glow.rgb) * exp2(floor(glow.a * 255.0 + 0.5) - 1.0);
    float peak = max(radiance.r, max(radiance.g, radiance.b));
    vec3 result = toLinear(color.rgb) * max(1.0 - peak, 0.0) + radiance / max(1.0, peak);
    fragColor = vec4(toSrgb(result), color.a);
}

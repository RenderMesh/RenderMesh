#version 330
#extension GL_ARB_separate_shader_objects : require
#include <rendermesh:color_space.glsl>
#include <rendermesh:world_depth.glsl>

uniform sampler2D SceneColor;
uniform sampler2D ModelDepth;
layout(push_constant) uniform WorldCapture {
    mat4 InvProjection;
    vec4 Frame;
};
layout(location = 0) out vec4 result;
#ifdef CAPTURE_EMISSION
uniform sampler2D Emission;
layout(location = 1) out vec4 power;
#endif

void main() {
    vec2 uv = gl_FragCoord.xy * Frame.xy;
    vec4 point = depthPoint(uv, Frame.z);
    float depth = point.w;
    float mesh = texelFetch(ModelDepth, ivec2(gl_FragCoord.xy), 0).r;
    vec3 color = decodeScene(textureLod(SceneColor, uv, 0.0).rgb);
    vec4 view = InvProjection * vec4(point.xyz, 1.0);
    float distance = depth <= 0.0 ? 0.0 : min(65000.0, length(view.xyz) / max(view.w, 1e-6));
    if (mesh < 1.0 && 1.0 - mesh >= depth - max(0.00001, 0.008 * depth)) distance = -max(0.001, distance);
    result = vec4(color, distance);
#ifdef CAPTURE_EMISSION
    vec3 energy = distance < 0.0 ? texelFetch(Emission, ivec2(gl_FragCoord.xy), 0).rgb : vec3(0.0);
    power = vec4(energy, 0.0);
#endif
}

#version 330
#extension GL_ARB_separate_shader_objects : require
#include <rendermesh:color_space.glsl>

uniform sampler2D Sampler0;
layout(location = 0) out vec4 result;

void main() {
    result = vec4(decodeScene(texelFetch(Sampler0, ivec2(gl_FragCoord.xy), 0).rgb), 1.0);
}

#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fullscreen_triangle.glsl>

void main() {
    gl_Position = vec4(fullscreen_triangle_position(), 0.0, 1.0);
}

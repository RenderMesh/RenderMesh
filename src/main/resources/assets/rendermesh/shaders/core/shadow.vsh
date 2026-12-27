#version 330
#extension GL_ARB_separate_shader_objects : require

#define BINDING(name)
#define POSE_POSITIONS_ONLY
#include <rendermesh:vertex_deformation.glsl>

#ifdef INSTANCED
#ifdef POSITION_NORMAL
layout(location = 2) in vec4 ClipX;
layout(location = 3) in vec4 ClipY;
layout(location = 4) in vec4 ClipZ;
layout(location = 5) in vec4 ClipW;
#else
layout(location = 4) in vec4 ClipX;
layout(location = 5) in vec4 ClipY;
layout(location = 6) in vec4 ClipZ;
layout(location = 7) in vec4 ClipW;
#endif
#endif

#if !defined(INSTANCED) || defined(MASKED) || defined(EMITTER)
layout(push_constant) uniform LightTransform {
#ifndef INSTANCED
    mat4 clipFromModel;
#endif
#if defined(MASKED) || defined(EMITTER)
    vec4 maskU;
    vec4 maskV;
#endif
};
#endif

layout(location = 0) in vec3 Position;
#ifdef POSITION_NORMAL
layout(location = 1) in vec3 Normal;
const vec2 UV0 = vec2(0.0);
const vec4 Color = vec4(1.0);
#else
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in vec3 Normal;
#endif

#if defined(MASKED) || defined(EMITTER)
layout(location = 0) out vec4 mask;
#endif
#ifdef EMITTER
layout(location = 1) out vec2 emitterUv;
#ifdef SECONDARY_UV
uniform samplerBuffer SecondaryUv;
#endif
#endif

void main() {
#ifdef POINT_PRIMITIVE
    gl_PointSize = 1.0;
#endif
    vec3 point = Position;
    vec3 n = Normal;
    vec4 tangent = vec4(0.0);
    vec2 uv = UV0;
    vec4 color = Color;
    animateVertex(gl_VertexIndex, point, n, tangent, uv, color);
#ifdef INSTANCED
    mat4 clipFromModel = mat4(ClipX, ClipY, ClipZ, ClipW);
#endif
    gl_Position = clipFromModel * vec4(point, 1.0);
#if defined(MASKED) || defined(EMITTER)
    vec3 st = vec3(uv, 1.0);
    mask = vec4(dot(maskU.xyz, st), dot(maskV.xyz, st), color.a * maskU.w, maskV.w);
#endif
#ifdef EMITTER
#ifdef SECONDARY_UV
    emitterUv = texelFetch(SecondaryUv, gl_VertexIndex).xy;
#else
    emitterUv = uv;
#endif
#endif
}

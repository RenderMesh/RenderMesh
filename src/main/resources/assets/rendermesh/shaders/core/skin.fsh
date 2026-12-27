#version 330
#extension GL_ARB_separate_shader_objects : require

#define BINDING(name)
#include <rendermesh:tangent_buffer.glsl>
#ifdef SKINNED
#include <rendermesh:skinning.glsl>
#endif
#ifdef MORPHS
#include <rendermesh:morph.glsl>
#endif

uniform usamplerBuffer PackedVertices;
layout(push_constant) uniform MeshSize {
    int vertices;
};

layout(location = 0) out vec4 skinnedPosition;
#ifndef POSE_POSITIONS_ONLY
layout(location = 1) out vec4 skinnedNormal;
#endif
#ifdef TANGENTS
layout(location = 2) out vec4 skinnedTangent;
#endif

void main() {
    int vertex = int(gl_FragCoord.y) * POSE_WIDTH + int(gl_FragCoord.x);
    if (vertex >= vertices) discard;
#ifdef POSITION_NORMAL
    uvec4 attributes = texelFetch(PackedVertices, vertex);
#else
    int start = vertex * 7;
    uvec4 attributes = uvec4(texelFetch(PackedVertices, start).x, texelFetch(PackedVertices, start + 1).x,
        texelFetch(PackedVertices, start + 2).x, texelFetch(PackedVertices, start + 6).x);
#endif
    vec3 point = uintBitsToFloat(attributes.xyz);
    vec3 normal = vec3(ivec3(attributes.www << uvec3(24, 16, 8)) >> 24) / 127.0;
    vec4 tangent = readTangent(vertex);
#ifdef MORPHS
    morph(vertex, point, normal, tangent);
#endif
#ifdef SKINNED
    deform(vertex, point, normal, tangent);
#endif
    skinnedPosition = vec4(point, 1.0);
#ifndef POSE_POSITIONS_ONLY
    skinnedNormal = vec4(normal, 0.0);
#endif
#ifdef TANGENTS
    skinnedTangent = tangent;
#endif
}

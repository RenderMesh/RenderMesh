#ifdef SKINNED
#include <rendermesh:skinning.glsl>
#endif

#ifdef MORPHS
#include <rendermesh:morph.glsl>
#endif

#ifdef POSE_WIDTH
BINDING(SkinnedPositions) uniform sampler2D SkinnedPositions;
#if !defined(OIT_ALPHA_ONLY) && !defined(POSE_POSITIONS_ONLY)
BINDING(SkinnedNormals) uniform sampler2D SkinnedNormals;
#ifdef TANGENTS
BINDING(SkinnedTangents) uniform sampler2D SkinnedTangents;
#endif
#endif
#endif

#ifdef DYNAMIC_SURFACE
BINDING(SurfaceIndices) uniform usamplerBuffer SurfaceIndices;
BINDING(SurfaceVertices) uniform usamplerBuffer SurfaceVertices;
#endif

void animateVertex(int vertex, inout vec3 point, inout vec3 normal, inout vec4 tangent, inout vec2 uv, inout vec4 color) {
#if defined(MORPHS) && defined(MORPH_ATTRIBUTES)
    morph(vertex, point, normal, tangent, uv, color);
#endif
#ifdef DYNAMIC_SURFACE
    uint index = texelFetch(SurfaceIndices, vertex).x;
    if (index > 0u) {
        uvec4 value = texelFetch(SurfaceVertices, int(index - 1u));
        point = uintBitsToFloat(value.xyz);
        normal = vec3(ivec3(value.www << uvec3(24, 16, 8)) >> 24) / 127.0;
        return;
    }
#endif
#ifdef POSE_WIDTH
    ivec2 at = ivec2(vertex % POSE_WIDTH, vertex / POSE_WIDTH);
    point = texelFetch(SkinnedPositions, at, 0).xyz;
#if !defined(OIT_ALPHA_ONLY) && !defined(POSE_POSITIONS_ONLY)
    normal = texelFetch(SkinnedNormals, at, 0).xyz;
#ifdef TANGENTS
    tangent = texelFetch(SkinnedTangents, at, 0);
#endif
#endif
#else
#if defined(MORPHS) && !defined(MORPH_ATTRIBUTES)
    morph(vertex, point, normal, tangent);
#endif
#ifdef SKINNED
    deform(vertex, point, normal, tangent);
#endif
#endif
}

#version 330
#extension GL_ARB_separate_shader_objects : require

#define BINDING(name)
#include <rendermesh:vertex_deformation.glsl>
#include <rendermesh:color_space.glsl>

layout(push_constant) uniform EntitySize {
    int vertices;
    uint tint;
    uint light;
#ifdef ATLAS
    int firstRow;
#endif
};
uniform usamplerBuffer EntityTemplate;
uniform usamplerBuffer EntityMapping;
#ifdef ATLAS
layout(location = 0) out vec4 posed;
uvec2 result;
#else
layout(location = 0) out uvec2 result;
#endif

uvec4 channels(uint rgba) {
    return (uvec4(rgba) >> uvec4(0u, 8u, 16u, 24u)) & 255u;
}

#ifdef MORPH_ATTRIBUTES
void attributesAt(int id, inout vec2 uv, inout vec4 color) {
    int vertex = int(texelFetch(EntityMapping, id).r);
    vec3 p = vec3(0.0);
    vec3 n = vec3(0.0);
    vec4 t = vec4(0.0);
    morph(vertex, p, n, t, uv, color);
}
#endif

vec2 uvAt(int id) {
    int base = id * ENTITY_PAIRS;
    vec2 uv = uintBitsToFloat(texelFetch(EntityTemplate, base + 2).xy);
#ifdef MORPH_ATTRIBUTES
    vec2 offset = vec2(0.0);
    vec4 color = vec4(0.0);
    attributesAt(id, offset, color);
    int transform = vertices + 7 * int(texelFetch(EntityTemplate, base + 5).x >> 5u);
    vec2 x = uintBitsToFloat(uvec2(texelFetch(EntityMapping, transform).r, texelFetch(EntityMapping, transform + 1).r));
    vec2 y = uintBitsToFloat(uvec2(texelFetch(EntityMapping, transform + 2).r, texelFetch(EntityMapping, transform + 3).r));
    uv += vec2(dot(x, offset), dot(y, offset));
#endif
    return uv;
}

uint colorAt(int base, uint material) {
    uint vertex = texelFetch(EntityTemplate, base + 4).y;
    uint flags = texelFetch(EntityTemplate, base + 5).x;
    uvec4 color = (channels(material) * channels(tint) + 127u) / 255u;
    uvec4 rgba = channels(vertex);
#ifdef MORPH_ATTRIBUTES
    vec4 value = vec4(rgba) / 255.0;
    vec2 uv = vec2(0.0);
    attributesAt(base / ENTITY_PAIRS, uv, value);
    rgba = uvec4(value * 255.0 + 0.5);
#endif
    if ((flags & 16u) != 0u) rgba.a = 255u;
    if ((flags & 8u) != 0u) {
        int offset = vertices + 7 * int(flags >> 5u) + 4;
        vec3 factor = uintBitsToFloat(uvec3(texelFetch(EntityMapping, offset).r,
            texelFetch(EntityMapping, offset + 1).r, texelFetch(EntityMapping, offset + 2).r));
        vec3 linear = clamp((vec3(rgba.rgb) / 255.0) * factor, 0.0, 1.0);
        color = uvec4(toSrgb(linear) * 255.0 + 0.5, float(channels(material).a));
        color.a = (color.a * rgba.a + 127u) / 255u;
        rgba = channels(tint);
    }
    color = (color * rgba + 127u) / 255u;
    if ((flags & 1u) != 0u) color.rgb = uvec3(toSrgb(vec3(color.rgb) / 255.0) * 255.0 + 0.5);
    return color.r | (color.g << 8u) | (color.b << 16u) | (color.a << 24u);
}

uint directionBytes(vec3 direction) {
    uvec3 bytes = uvec3(ivec3(round(normalize(direction) * 127.0))) & 255u;
    return bytes.x | (bytes.y << 8u) | (bytes.z << 16u);
}

#if defined(ATLAS) || defined(FACE_NORMALS) || defined(REBUILD_TANGENTS)
vec3 positionAt(int id) {
    int vertex = int(texelFetch(EntityMapping, id).r);
#ifdef DYNAMIC_SURFACE
    uint surface = texelFetch(SurfaceIndices, vertex).r;
    if (surface != 0u) return uintBitsToFloat(texelFetch(SurfaceVertices, int(surface - 1u)).xyz);
#endif
#ifdef POSE_WIDTH
    return texelFetch(SkinnedPositions, ivec2(vertex % POSE_WIDTH, vertex / POSE_WIDTH), 0).xyz;
#else
    int start = id * ENTITY_PAIRS;
    return uintBitsToFloat(uvec3(texelFetch(EntityTemplate, start).xy, texelFetch(EntityTemplate, start + 1).x));
#endif
}

#endif

#if defined(FACE_NORMALS) || defined(REBUILD_TANGENTS)
#ifdef REBUILD_TANGENTS
vec3 normalAt(int id) {
    int vertex = int(texelFetch(EntityMapping, id).r);
    uint value = texelFetch(EntityTemplate, id * ENTITY_PAIRS + 4).x;
#ifdef DYNAMIC_SURFACE
    uint surface = texelFetch(SurfaceIndices, vertex).r;
    if (surface != 0u) {
        uint normal = texelFetch(SurfaceVertices, int(surface - 1u)).w;
        if ((normal & 0xFFFFFFu) != 0u) value = normal;
    } else
#endif
    {
#if defined(POSE_WIDTH) && !defined(POSE_POSITIONS_ONLY)
        vec3 normal = texelFetch(SkinnedNormals, ivec2(vertex % POSE_WIDTH, vertex / POSE_WIDTH), 0).xyz;
        if (dot(normal, normal) > 1e-20) return normalize(normal);
#endif
    }
    return normalize(vec3(ivec3(uvec3(value) << uvec3(24, 16, 8)) >> 24));
}
#endif

void faceBasis(int id, int a, int lane) {
    vec3 point = positionAt(a);
    vec3 u = positionAt(a + 1) - point;
    vec3 v = positionAt(a + 2) - point;
#ifdef FACE_NORMALS
    vec3 normal = cross(u, v);
    if (dot(normal, normal) < 1e-20) return;
    if (lane == 4) {
        result.x = directionBytes(normal);
        return;
    }
    normal = normalize(normal);
#else
    vec3 normal = normalAt(id);
#endif
    vec2 uv = uvAt(a);
    vec2 du = uvAt(a + 1) - uv;
    vec2 dv = uvAt(a + 2) - uv;
    float orientation = du.x * dv.y < dv.x * du.y ? -1.0 : 1.0;
    vec3 tangent = (u * dv.y - v * du.y) * orientation;
    vec3 bitangent = (v * du.x - u * dv.x) * orientation;
    tangent -= normal * dot(tangent, normal);
    if (dot(tangent, tangent) < 1e-20) {
        vec3 axis = abs(normal.y) < 0.99 ? vec3(0, 1, 0) : vec3(1, 0, 0);
        tangent = cross(axis, normal);
    }
    bool negative = dot(cross(tangent, normal), bitangent) < 0.0;
    result.y = directionBytes(tangent) | (negative ? 0x81000000u : 0x7F000000u);
}
#endif

void assemble(int id, int lane) {
    int index = id * ENTITY_PAIRS + lane;
    result = texelFetch(EntityTemplate, index).xy;
    if (lane == 1) result.y = colorAt(index - 1, result.y);
    if (lane == 3 && result.y == 0u) result.y = light;
    if (lane == 4) result.y = 0u;
    if (lane == 5) result.x = 0u;
#ifdef MORPH_ATTRIBUTES
    if (lane == 2) result = floatBitsToUint(uvAt(id));
    if (lane == 5) result.y = floatBitsToUint(uvAt(id).x + 0.5);
    if (lane == 6) result.x = floatBitsToUint(uvAt(id).y + 0.5);
#endif
    if (lane == 2 || lane == 3 || lane == 5) return;
#ifdef FACE_NORMALS
    if (lane >= 4) {
        faceBasis(id, id - id % 3, lane);
        return;
    }
#elif defined(REBUILD_TANGENTS)
    if (lane == 6) {
        uint corner = (texelFetch(EntityTemplate, index - 1).x >> 1u) & 3u;
        if (corner != 0u) {
            faceBasis(id, id - int(corner) + 1, lane);
            return;
        }
    }
#endif
#ifndef TANGENTS
    if (lane == 6) return;
#endif
    int vertex = int(texelFetch(EntityMapping, id).r);
#ifdef DYNAMIC_SURFACE
    uint surface = texelFetch(SurfaceIndices, vertex).r;
    if (surface != 0u) {
        uvec4 data = texelFetch(SurfaceVertices, int(surface - 1u));
        if (lane == 0) result = data.xy;
        if (lane == 1) result.x = data.z;
        if (lane == 4 && (data.w & 0xFFFFFFu) != 0u) result.x = data.w;
        return;
    }
#endif
#ifdef POSE_WIDTH
    ivec2 uv = ivec2(vertex % POSE_WIDTH, vertex / POSE_WIDTH);
    if (lane < 2) {
        uvec3 point = floatBitsToUint(texelFetch(SkinnedPositions, uv, 0).xyz);
        if (lane == 0) result = point.xy;
        else result.x = point.z;
    }
#ifndef POSE_POSITIONS_ONLY
    if (lane == 4) {
        vec3 normal = texelFetch(SkinnedNormals, uv, 0).xyz;
        if (dot(normal, normal) > 1e-20) result.x = directionBytes(normal);
    }
#endif
#ifdef TANGENTS
    if (lane == 6) {
        vec4 tangent = texelFetch(SkinnedTangents, uv, 0);
        if (dot(tangent.xyz, tangent.xyz) > 1e-20 && tangent.w != 0.0) {
            result.y = directionBytes(tangent.xyz) | (tangent.w < 0.0 ? 0x7F000000u : 0x81000000u);
        }
    }
#endif
#endif
}

void main() {
#ifdef ATLAS
    int lane = int(gl_FragCoord.x) % ATLAS;
    int id = (int(gl_FragCoord.y) - firstRow) * ROW_WIDTH + int(gl_FragCoord.x) / ATLAS;
    if (id >= vertices) discard;
    if (lane == 0) {
        assemble(id, 4);
        posed = vec4(positionAt(id), float(result.x & 0xFFFFFFu));
    } else if (lane == 1) {
        assemble(id, 6);
        posed = vec4(ivec4(uvec4(result.y) << uvec4(24, 16, 8, 0)) >> 24) / 127.0;
    } else {
        int base = id * ENTITY_PAIRS;
        uint color = colorAt(base, texelFetch(EntityTemplate, base + 1).y);
        posed = vec4(uvAt(id), float(color & 65535u), float(color >> 16u));
    }
#else
    int index = int(gl_FragCoord.y) * ROW_WIDTH + int(gl_FragCoord.x);
    int id = index / ENTITY_PAIRS;
    if (id >= vertices) discard;
    assemble(id, index % ENTITY_PAIRS);
#endif
}

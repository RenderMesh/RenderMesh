#version 460

#ifdef MESH_STAGE
#extension GL_EXT_mesh_shader : require
#ifdef SEQUENTIAL
layout(local_size_x = MAX_TRIANGLES) in;
#else
layout(local_size_x = 32) in;
#endif
layout(triangles, max_vertices = MAX_VERTICES, max_primitives = MAX_TRIANGLES) out;
#define BINDING(name) layout(binding = BIND_ ## name)
#else
#define BINDING(name)
#endif

BINDING(DynamicTransforms) layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
BINDING(Projection) layout(std140) uniform Projection {
    mat4 ProjMat;
};
BINDING(PackedVertices) uniform usamplerBuffer PackedVertices;
BINDING(Meshlets) uniform usamplerBuffer Meshlets;
BINDING(InstanceRows) uniform samplerBuffer InstanceRows;

#include <rendermesh:model_vertex.glsl>

uint meshWord(uint i) {
    return texelFetch(Meshlets, int(i)).x;
}

uint vertexWord(uint i) {
    return texelFetch(PackedVertices, int(i)).x;
}

mat4 instanceMatrix(int base) {
    return transpose(mat4(texelFetch(InstanceRows, base), texelFetch(InstanceRows, base + 1),
                          texelFetch(InstanceRows, base + 2), vec4(0, 0, 0, 1)));
}

bool visible(vec3 center, vec3 extent, mat4 clip) {
    vec4 p = clip * vec4(center, 1.0);
    vec4 r = abs(clip[0]) * extent.x + abs(clip[1]) * extent.y + abs(clip[2]) * extent.z;
    float farW = p.w + r.w;
    return abs(p.x) <= farW + r.x && abs(p.y) <= farW + r.y && p.z + r.z >= 0.0 && p.z - r.z <= farW;
}

void main() {
#ifdef MESH_STAGE
    uint group = gl_WorkGroupID.x + gl_WorkGroupID.z * gl_NumWorkGroups.x;
    if (gl_NumWorkGroups.z > 1u && group >= uint(TextureMat[3].y)) {
        SetMeshOutputsEXT(0u, 0u);
        return;
    }
    int row = (int(TextureMat[3].x) + int(gl_WorkGroupID.y)) * 4;
#else
    uint group = uint(gl_VertexIndex) / (3 * MAX_TRIANGLES);
    int row = (int(TextureMat[3].x) + gl_InstanceIndex) * 4;
#endif
    mat4 model = instanceMatrix(row);
#ifdef OIT_ALPHA_ONLY
    vec4 colorLight = vec4(1.0);
#else
    vec4 colorLight = texelFetch(InstanceRows, row + 3);
#endif
#ifdef SEQUENTIAL
#ifdef SHADE_FACES
    int first = (int(ModelOffset.z) + int(group)) * FACE_TEXELS;
#else
    int first = (int(ModelOffset.z) + int(group)) * 2;
#endif
    uvec4 centerAndFirst = texelFetch(Meshlets, first);
    uvec4 extentAndCount = texelFetch(Meshlets, first + 1);
    uint triangles = extentAndCount.w & 255u;
#ifdef SHADE_FACES
    uint vertices = extentAndCount.w >> 8;
#else
    uint vertices = triangles * 3u;
#endif
#else
    uint start = meshWord(uint(ModelOffset.z) + group);
    uint sizes = meshWord(start);
    uint vertices = sizes & 255u;
    uint triangles = sizes >> 8;
    uint table = start + 7u;
#endif
    mat4 viewProjection = ProjMat * ModelViewMat;

#ifdef MESH_STAGE
#if defined(SKINNED) || defined(MORPHS) || defined(POSE_WIDTH) || defined(DYNAMIC_SURFACE)
    bool keep = true;
#else
#ifdef SEQUENTIAL
    vec3 center = uintBitsToFloat(centerAndFirst.xyz);
    vec3 extent = uintBitsToFloat(extentAndCount.xyz);
#else
    vec3 center = uintBitsToFloat(uvec3(meshWord(start + 1), meshWord(start + 3), meshWord(start + 5)));
    vec3 extent = uintBitsToFloat(uvec3(meshWord(start + 2), meshWord(start + 4), meshWord(start + 6)));
#endif
    bool keep = visible(center, extent, viewProjection * model);
#endif
    SetMeshOutputsEXT(keep ? vertices : 0u, keep ? triangles : 0u);
    if (!keep) return;
#ifdef SEQUENTIAL
    if (gl_LocalInvocationIndex < triangles) {
        uint i = gl_LocalInvocationIndex;
#ifdef SHADE_FACES
        uvec4 pair = texelFetch(Meshlets, first + 2 + int(i / 2u));
        uvec2 face = (i & 1u) == 0u ? pair.xy : pair.zw;
        gl_PrimitiveTriangleIndicesEXT[i] = (uvec3(face.x) >> uvec3(0, 8, 16)) & 255u;
        vec3 normal = unpackSnorm4x8(face.y).xyz;
        writeLitColor(int(i), normal, mat3(model), ColorModulator, colorLight);
#else
        gl_PrimitiveTriangleIndicesEXT[i] = uvec3(3u * i) + uvec3(0, 1, 2);
#endif
    }
#else
    for (uint i = gl_LocalInvocationIndex; i < triangles; i += gl_WorkGroupSize.x) {
        uint tri = meshWord(table + vertices + i);
        gl_PrimitiveTriangleIndicesEXT[i] = (uvec3(tri) >> uvec3(0, 8, 16)) & 255u;
    }
#endif
    for (uint i = gl_LocalInvocationIndex; i < vertices; i += gl_WorkGroupSize.x) {
        #define POSITION gl_MeshVerticesEXT[i].gl_Position
#else
#ifdef SEQUENTIAL
        uint i = min(uint(gl_VertexIndex) % (3u * MAX_TRIANGLES), vertices - 1u);
#else
        uint triangle = (uint(gl_VertexIndex) / 3u) % MAX_TRIANGLES;
        uint tri = meshWord(table + vertices + min(triangle, triangles - 1u));
        uint i = triangle < triangles ? (tri >> (8u * (uint(gl_VertexIndex) % 3u))) & 255u : 0u;
#endif
        #define POSITION gl_Position
#endif
#ifdef SHADE_FACES
        uvec4 ids = texelFetch(Meshlets, first + SOURCE_TEXEL + int(i >> 4));
        uint local = (ids[(i >> 2) & 3u] >> (8u * (i & 3u))) & 255u;
        uint vertex = centerAndFirst.w + local;
#elif defined(SEQUENTIAL)
        uint vertex = centerAndFirst.w + i;
#else
        uint vertex = meshWord(table + i);
#endif
#ifdef POSITION_NORMAL
        uvec4 attributes = texelFetch(PackedVertices, int(vertex));
        vec3 point = uintBitsToFloat(attributes.xyz);
        vec3 n = unpackSnorm4x8(attributes.w).xyz;
        vec2 texCoord = vec2(0.0);
        vec4 color = vec4(1.0);
#else
        uint base = vertex * 7u;
        vec3 point = uintBitsToFloat(uvec3(vertexWord(base), vertexWord(base + 1), vertexWord(base + 2)));
        vec3 n = unpackSnorm4x8(vertexWord(base + 6)).xyz;
        vec2 texCoord = uintBitsToFloat(uvec2(vertexWord(base + 3), vertexWord(base + 4)));
        vec4 color = unpackUnorm4x8(vertexWord(base + 5));
#endif
        vec4 tangent = readTangent(int(vertex));
        animateVertex(int(vertex), point, n, tangent, texCoord, color);
        vec4 p = model * vec4(point, 1.0);
        POSITION = ProjMat * (ModelViewMat * p);
#ifdef SHADE_FACES
#ifndef NO_FOG
        writeFogDistance(int(i), p.xyz);
#endif
#else
        writeMaterial(int(i), int(vertex), p.xyz, n, tangent, mat3(model), model[3].xyz, texCoord, color, colorLight);
#endif
#ifdef MESH_STAGE
    }
#endif
}

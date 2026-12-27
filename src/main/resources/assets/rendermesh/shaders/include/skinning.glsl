BINDING(JointWeights) uniform usamplerBuffer JointWeights;
BINDING(JointRows) uniform samplerBuffer JointRows;
#ifdef ADDITIONAL_WEIGHTS
BINDING(AdditionalWeights) uniform usamplerBuffer AdditionalWeights;
#endif

#ifdef ADVANCED_SKINNING
#include <rendermesh:dual_quaternion.glsl>
#endif

void deform(int vertex, inout vec3 position, inout vec3 normal, inout vec4 tangent) {
    uvec4 packedWeights = texelFetch(JointWeights, vertex);
#if SKINNED == 1
    if (packedWeights.x == 0u) return;
    int base = (int(packedWeights.x) - 1) * 3;
    vec4 x = texelFetch(JointRows, base);
    vec4 y = texelFetch(JointRows, base + 1);
    vec4 z = texelFetch(JointRows, base + 2);
#else
#ifdef PACKED_PAIR
    uint pair = packedWeights.x;
    packedWeights = uvec4(pair & 0xffff00ffu, ((pair >> 8u) & 255u) | (~pair & 0xffff0000u), 0u, 0u);
#endif
#ifdef SPHERICAL_SKINNING
    int record = -1;
    uvec2 centerXY = uvec2(0u);
    const uint sphericalTag = 0xffff0000u;
    if ((packedWeights.x & packedWeights.y) >= sphericalTag) {
        record = int(((packedWeights.x & 65535u) | (packedWeights.y << 16u)) * 2u);
        uvec4 anchor = texelFetch(Deformations, record);
        packedWeights = uvec4(anchor.xy, 0u, 0u);
        centerXY = anchor.zw;
    }
#endif
    uvec4 quantized = packedWeights >> 16u;
    uint total = quantized.x + quantized.y + quantized.z + quantized.w;
#ifdef ADDITIONAL_WEIGHTS
    int start = int(texelFetch(AdditionalWeights, vertex).x);
    uint info = start == 0 ? 0u : texelFetch(AdditionalWeights, start).x;
    total += info >> 16u;
#endif
    if (total == 0u) return;
#ifdef ADVANCED_SKINNING
    const uint dualWeightBit = 1u << 15u;
    bool dual = abs(int(total) - 65535) > int(dualWeightBit / 2u);
    if (dual) {
        quantized.x ^= dualWeightBit;
        total = quantized.x + quantized.y + quantized.z + quantized.w;
    }
#endif
    vec4 weights = vec4(quantized) / float(total);
    ivec4 joints = ivec4(packedWeights & 65535u);
#ifdef ADVANCED_SKINNING
    ivec4 rows = joints * 5;
#ifdef SPHERICAL_SKINNING
    if (record >= 0 && spherical(record, centerXY, rows.xy, weights.xy, position, normal, tangent)) return;
#endif
    if (dual && dualQuaternion(rows, weights, position, normal, tangent)) return;
#else
    ivec4 rows = joints * 3;
#endif
    vec4 x = vec4(0.0);
    vec4 y = vec4(0.0);
    vec4 z = vec4(0.0);
    for (int i = 0; i < SKINNED; ++i) {
        if (weights[i] == 0.0) continue;
        int base = rows[i];
        x += texelFetch(JointRows, base) * weights[i];
        y += texelFetch(JointRows, base + 1) * weights[i];
        z += texelFetch(JointRows, base + 2) * weights[i];
    }
#ifdef ADDITIONAL_WEIGHTS
    int count = int(info & 65535u);
    for (int i = 1; i <= count; ++i) {
        uint influence = texelFetch(AdditionalWeights, start + i).x;
        float weight = float(influence >> 16u) / float(total);
#ifdef ADVANCED_SKINNING
        int base = int(influence & 65535u) * 5;
#else
        int base = int(influence & 65535u) * 3;
#endif
        x += texelFetch(JointRows, base) * weight;
        y += texelFetch(JointRows, base + 1) * weight;
        z += texelFetch(JointRows, base + 2) * weight;
    }
#endif
#endif
    vec4 p = vec4(position, 1.0);
    position = vec3(dot(x, p), dot(y, p), dot(z, p));
#ifndef OIT_ALPHA_ONLY
    vec3 cofactor = cross(y.xyz, z.xyz);
    float orientation = sign(dot(x.xyz, cofactor));
#ifdef TANGENTS
    tangent = vec4(transpose(mat3(x.xyz, y.xyz, z.xyz)) * tangent.xyz, tangent.w * orientation);
#endif
    normal = orientation * vec3(dot(cofactor, normal),
        dot(cross(z.xyz, x.xyz), normal), dot(cross(x.xyz, y.xyz), normal));
#endif
}

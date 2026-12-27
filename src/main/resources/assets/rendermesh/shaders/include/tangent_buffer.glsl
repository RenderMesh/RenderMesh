#ifdef TANGENTS
BINDING(Tangents) uniform usamplerBuffer Tangents;
#endif

vec4 readTangent(int vertex) {
#ifdef TANGENTS
    uvec4 packedTangent = texelFetch(Tangents, vertex).xxxx;
    return vec4(ivec4(packedTangent << uvec4(24, 16, 8, 0)) >> 24) / 127.0;
#else
    return vec4(0.0);
#endif
}

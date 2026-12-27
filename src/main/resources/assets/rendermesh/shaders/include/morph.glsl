BINDING(MorphRanges) uniform usamplerBuffer MorphRanges;
BINDING(MorphDeltas) uniform usamplerBuffer MorphDeltas;
BINDING(MorphWeights) uniform usamplerBuffer MorphWeights;
#ifdef MORPH_DIRECTIONS
BINDING(MorphDirections) uniform samplerBuffer MorphDirections;
#endif

#ifdef MORPH_ATTRIBUTES
BINDING(MorphAttributes) uniform samplerBuffer MorphAttributes;
#endif

#ifdef ACTIVE_MORPHS
uint morphIndex(uint first, uint end, uint target) {
    while (first < end) {
        uint mid = (first + end) >> 1u;
        if (texelFetch(MorphDeltas, int(mid)).x < target) first = mid + 1u;
        else end = mid;
    }
    return first;
}
#endif

void applyMorph(uint index, uvec3 offset, float weight, inout vec3 point, inout vec3 normal, inout vec4 tangent,
        inout vec2 uv, inout vec4 color) {
    point += uintBitsToFloat(offset) * weight;
#ifdef MORPH_ATTRIBUTES
    color += texelFetch(MorphAttributes, int(index) * 2) * weight;
    uv += texelFetch(MorphAttributes, int(index) * 2 + 1).xy * weight;
#endif
#ifdef MORPH_DIRECTIONS
    normal += texelFetch(MorphDirections, int(index) * 2).xyz * weight;
#ifdef TANGENTS
    tangent.xyz += texelFetch(MorphDirections, int(index) * 2 + 1).xyz * weight;
#endif
#endif
}

void morph(int vertex, inout vec3 point, inout vec3 normal, inout vec4 tangent, inout vec2 uv, inout vec4 color) {
    uint first = texelFetch(MorphRanges, vertex).x;
    uint end = texelFetch(MorphRanges, vertex + 1).x;
#ifndef ACTIVE_MORPHS
    for (uint i = first; i < end; ++i) {
        uvec4 delta = texelFetch(MorphDeltas, int(i));
        applyMorph(i, delta.yzw, uintBitsToFloat(texelFetch(MorphWeights, int(delta.x)).x), point, normal, tangent, uv, color);
    }
#else
    if (first == end) return;
    int count = int(texelFetch(MorphWeights, 0).x);
    uint low = texelFetch(MorphDeltas, int(first)).x;
    uint high = texelFetch(MorphDeltas, int(end - 1u)).x;
    bool contiguous = high - low + 1u == end - first;
    for (int i = 0; i < count; ++i) {
        uint target = texelFetch(MorphWeights, 1 + 2 * i).x;
        if (target < low || target > high) continue;
        uint index = contiguous ? first + target - low : morphIndex(first, end, target);
        uvec4 delta = texelFetch(MorphDeltas, int(index));
        if (delta.x == target) {
            applyMorph(index, delta.yzw, uintBitsToFloat(texelFetch(MorphWeights, 2 + 2 * i).x), point, normal, tangent, uv, color);
        }
    }
#endif
#ifdef MORPH_ATTRIBUTES
    color = clamp(color, 0.0, 1.0);
#endif
}

#ifndef MORPH_ATTRIBUTES
void morph(int vertex, inout vec3 point, inout vec3 normal, inout vec4 tangent) {
    vec2 uv = vec2(0.0);
    vec4 color = vec4(0.0);
    morph(vertex, point, normal, tangent, uv, color);
}
#endif

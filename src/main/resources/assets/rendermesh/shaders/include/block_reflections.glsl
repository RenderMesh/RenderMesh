uniform sampler2D BlockAtlas;

vec2 faceUv(vec3 point, int face) {
    vec3 st = fract(point);
    if (face == 0) return 1.0 - st.zy;
    if (face == 1) return vec2(st.z, 1.0 - st.y);
    if (face == 2) return st.xz;
    if (face == 3) return vec2(st.x, 1.0 - st.z);
    if (face == 4) return vec2(st.x, 1.0 - st.y);
    return 1.0 - st.xy;
}

vec2 spriteCoord(uint packedUv) {
    return vec2(packedUv & 65535u, packedUv >> 16) * (1.0 / 65535.0);
}

vec3 blockAlbedo(BlockHit hit, float footprint) {
    vec3 n = hit.normal;
    int face = n.x != 0.0 ? (n.x > 0.0 ? 0 : 1) : n.y != 0.0 ? (n.y > 0.0 ? 2 : 3) : (n.z > 0.0 ? 4 : 5);
    int index = blockMaterial(hit.block);
    uvec4 material = texelFetch(BlockField, index);
    uvec4 pair = texelFetch(BlockField, index + 1 + (face >> 1));
    uvec2 corners = (face & 1) == 0 ? pair.xy : pair.zw;
    vec3 color;
    if (corners.y == 0u) {
        color = vec3(uvec3(material.w >> 16, material.w >> 8, material.w) & 255u) / 255.0;
    } else {
        vec2 lo = spriteCoord(corners.x);
        vec2 hi = spriteCoord(corners.y);
        vec2 dimensions = vec2(textureSize(BlockAtlas, 0));
        vec2 size = (hi - lo) * dimensions;
        float pixels = max(1.0, min(size.x, size.y));
        float lod = log2(clamp(footprint * pixels, 1.0, pixels));
        vec2 inset = min(0.5 * exp2(ceil(lod)) / dimensions, (hi - lo) * 0.5);
        vec2 uv = clamp(mix(lo, hi, faceUv(hit.point, face)), lo + inset, hi - inset);
        color = textureLod(BlockAtlas, uv, lod).rgb;
    }
    if ((material.x & (1u << face)) != 0u) {
        color *= vec3(uvec3(hit.block >> 13, hit.block >> 18, hit.block >> 23) & 31u) / 31.0;
    }
    return toLinear(color);
}

vec4 reflectBlocks(vec3 p, vec3 n, vec3 ray, float roughness) {
    if ((BlockOptions & 2) == 0 || roughness >= 0.62 || dot(n, ray) <= 0.0) return vec4(0.0);
    BlockHit hit;
    if (!traceBlocks(p + n * 0.008, ray, 24.0, hit)) return vec4(0.0);
    float cosine = max(0.08, -dot(hit.normal, ray));
    float footprint = max(0.001 * length(p), roughness * roughness * hit.distance) / cosine;
    vec3 albedo = blockAlbedo(hit, footprint);
    vec3 light = textureLod(IrradianceMap, lightUv(hit.normal), 0.0).rgb;
#ifdef SCENE_LIGHTS
    int count = int(abs(texelFetch(SceneLights, 0).x));
    for (int i = 1; i <= 4 * count; i += 4) {
        vec4 axis = texelFetch(SceneLights, i + 1);
        if (axis.w >= -2.5) break;
        float nl = dot(axis.xyz, hit.normal);
        if (nl <= 0.0) continue;
        float visibility = blockVisibility(hit.point - BlockEye, hit.normal, axis.xyz, 24.0);
        light += texelFetch(SceneLights, i + 2).rgb * (nl * visibility);
    }
#endif
    float emission = float(hit.block >> 28) / 15.0;
    float weight = hit.weight * (1.0 - smoothstep(0.27, 0.62, roughness));
    weight *= 1.0 - smoothstep(0.8, 3.0, footprint);
    return vec4(albedo * (light * skyVisibility() + emission * emission), weight);
}

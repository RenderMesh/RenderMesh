vec3 sheenRadiance;
float sheenInvAlpha;
float baseWeight;

float sheenEnergy(float nv, float roughness) {
    float f = sqrt(nv / roughness);
    vec4 r = vec4(1.0, roughness, roughness * roughness, roughness * roughness * roughness);
    float energy = dot(r, vec4(-0.258442, -0.719758, -5.639808, 3.821057));
    energy = energy * f + dot(r, vec4(0.656896, 2.086272, 7.985640, -6.133588));
    energy = energy * f + dot(r, vec4(-2.173666, -0.976857, -3.221910, 2.800273));
    energy = energy * f + dot(r, vec4(-0.475230, 0.572611, -0.365408, -0.140747));
    energy = energy * f + dot(r, vec4(-1.322602, 0.016748, 1.127153, -0.470561));
    return exp2(energy) / roughness;
}

vec3 prepareSheen(float nv) {
    vec4 layer = Sheen;
#ifdef SHEEN_MAP
    vec4 packedSheen = texture(SheenMap, mapUv(SHEEN_MAP));
    layer *= vec4(toLinear(packedSheen.rgb), packedSheen.a);
#endif
#ifdef SHEEN_COLOR_MAP
    layer.rgb *= toLinear(texture(SheenColorMap, mapUv(SHEEN_COLOR_MAP)).rgb);
#endif
#ifdef SHEEN_ROUGHNESS_MAP
    layer.a *= texture(SheenRoughnessMap, mapUv(SHEEN_ROUGHNESS_MAP)).a;
#endif
    float roughness = max(0.045, layer.a);
    float energy = sheenEnergy(nv, roughness);
    sheenInvAlpha = 1.0 / (roughness * roughness);
    sheenRadiance = layer.rgb / max(1.0, energy);
    baseWeight = 1.0 - max(max(layer.r, layer.g), layer.b) * min(1.0, energy);
    return layer.rgb * min(1.0, energy);
}

vec3 sheenLight(float nl, float nv, float nh) {
    float distribution = (2.0 + sheenInvAlpha) * pow(max(0.0, 1.0 - nh * nh), 0.5 * sheenInvAlpha);
    return sheenRadiance * (0.125 * distribution / (nl + nv - nl * nv));
}

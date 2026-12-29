#version 330
#extension GL_ARB_separate_shader_objects : require

#ifdef SECONDARY_UV
layout(location = 0) in vec4 coordinates;
#else
vec4 coordinates;
layout(push_constant) uniform PackTransform {
    vec4 inverseU;
    vec4 inverseV;
};
#endif
#define PACK_PBR
#include <rendermesh:pbr_inputs.glsl>

#ifdef DETAILS_ONLY
layout(location = 0) out vec4 packedDetails;
#ifdef SECONDARY_UV
layout(location = 1) flat in int detailTile;
#endif
#elif defined(TRANSMISSION_ONLY)
layout(location = 0) out vec4 packedTransmission;
#else
layout(location = 0) out vec4 packedNormal;
layout(location = 1) out vec4 packedSpecular;
#ifdef EMISSION_TARGET
layout(location = EMISSION_TARGET) out vec4 packedEmission;
#endif
#ifdef SPECULAR_GLOSSINESS
layout(location = 2) out vec4 packedSpecularGlossiness;
#endif
#ifdef DIFFUSE_TRANSMISSION
layout(location = 2) out vec4 packedDiffuseTransmission;
#endif
#ifdef TRANSMISSION
#ifdef DIFFUSE_TRANSMISSION
layout(location = 3) out vec4 packedTransmission;
#else
layout(location = 2) out vec4 packedTransmission;
#endif
#endif
#endif

#if defined(IRIDESCENCE) && (defined(LAB_PBR) || defined(DETAILS_ONLY))
#include <rendermesh:iridescence.glsl>
#endif

#ifdef ANISOTROPY
vec2 brushing() {
    vec2 direction = Anisotropy.yz;
    float weight = Anisotropy.x;
#ifdef ANISOTROPY_MAP
    vec3 controls = readMap(AnisotropyMap, ANISOTROPY_MAP, vec4(1.0, 0.5, 1.0, 1.0)).rgb;
    direction = mat2(direction, vec2(-direction.y, direction.x)) * (controls.xy * 2.0 - 1.0);
    weight *= controls.z;
#endif
    return direction * (weight * inversesqrt(max(1e-12, dot(direction, direction))));
}
#endif

#ifdef SHEEN
vec4 sheenLayer() {
    vec4 sheen = Sheen;
#ifdef SHEEN_MAP
    vec4 packedSheen = readMap(SheenMap, SHEEN_MAP, vec4(1.0));
    sheen *= vec4(toLinear(packedSheen.rgb), packedSheen.a);
#endif
#ifdef SHEEN_COLOR_MAP
    sheen.rgb *= toLinear(readMap(SheenColorMap, SHEEN_COLOR_MAP, vec4(1.0)).rgb);
#endif
#ifdef SHEEN_ROUGHNESS_MAP
    sheen.a *= readMap(SheenRoughnessMap, SHEEN_ROUGHNESS_MAP, vec4(1.0)).a;
#endif
    return sheen;
}
#endif

#ifdef CLEARCOAT
vec2 coatLayer() {
    float coat = Coat.x;
    float coatRoughness = Coat.y;
#ifdef COAT_MAP
    coat *= readMap(CoatMap, COAT_MAP, vec4(1.0)).r;
#endif
#ifdef COAT_ROUGHNESS_MAP
    coatRoughness *= readMap(CoatRoughnessMap, COAT_ROUGHNESS_MAP, vec4(1.0)).g;
#endif
    return vec2(coat, coatRoughness);
}
#endif

void main() {
#ifndef SECONDARY_UV
    vec3 pixel = vec3(gl_FragCoord.xy, 1.0);
    coordinates = vec4(dot(inverseU.xyz, pixel), dot(inverseV.xyz, pixel), 0.0, 0.0);
#endif
#if !defined(DETAILS_ONLY) || defined(SCATTER)
    vec4 properties = vec4(1.0);
#ifdef PROPERTIES_MAP
    properties = readMap(PropertiesMap, PROPERTIES_MAP, properties);
#elif defined(PROPERTIES_RG_MAP)
    properties.gb = readMap(PropertiesMap, PROPERTIES_RG_MAP, vec4(1.0)).rg;
#elif defined(PROPERTIES_MER_MAP)
    properties = unpackMer(readMap(PropertiesMap, PROPERTIES_MER_MAP, vec4(0.0, 0.0, 1.0, 0.0)));
#endif
#ifdef METALLIC_MAP
    properties.b = readMap(MetallicMap, METALLIC_MAP, vec4(1.0)).r;
#endif
#ifdef ROUGHNESS_MAP
    properties.g = readMap(RoughnessMap, ROUGHNESS_MAP, vec4(1.0)).r;
#endif
    float metallic = Factors.x * properties.b;
#if defined(VOLUME) || defined(TRANSMISSION)
    vec2 optical = opticalProperties();
#ifdef VOLUME
    vec3 filterColor = attenuation(optical.y * VolumeScale);
#else
    vec3 filterColor = vec3(1.0);
#endif
#endif
#ifdef SCATTER
    vec4 medium = scatterProperties();
    float scatterWeight = medium.a * optical.x * (1.0 - metallic);
#ifdef VOLUME
    if (Optical.w > 0.0) scatterWeight *= 1.0 - dot(filterColor, vec3(0.2126, 0.7152, 0.0722));
#endif
#endif
#endif
#ifdef DETAILS_ONLY
#ifndef SECONDARY_UV
    int detailTile = int(inverseU.w);
#endif
    packedDetails = vec4(0.0);
    if (detailTile == 0) {
#ifdef CLEARCOAT
        packedDetails.xy = coatLayer();
#endif
#ifdef ANISOTROPY
        packedDetails.zw = brushing();
#endif
    } else if (detailTile == 1) {
#ifdef SHEEN
        packedDetails = sheenLayer();
#endif
    } else if (detailTile == 2) {
#ifdef IRIDESCENCE
        packedDetails.xyz = vec3(filmParameters(), Film.y);
#endif
#ifdef RETROREFLECTION
        packedDetails.w = retroStrength();
#endif
    } else {
#ifdef SCATTER
        packedDetails = vec4(medium.rgb * scatterWeight, 0.5 + 0.5 * ScatterPhase.x);
#endif
    }
#else
#ifdef TRANSMISSION
    float through = optical.x * (1.0 - metallic);
#ifdef SCATTER
    if (Optical.w <= 0.0) through *= 1.0 - medium.a;
#endif
    packedTransmission = vec4(toSrgb(filterColor), through);
#endif
#ifndef TRANSMISSION_ONLY
#ifdef SPECULAR_GLOSSINESS
    vec4 gloss = specularGlossiness();
    packedSpecularGlossiness = vec4(toSrgb(gloss.rgb), gloss.a);
    float roughness = 1.0 - gloss.a;
#ifdef OLD_PBR
    metallic = clamp((max(max(gloss.r, gloss.g), gloss.b) - 0.04) / 0.96, 0.0, 1.0);
#endif
#else
    float roughness = Factors.y * properties.g;
#endif
#ifdef ANISOTROPY
    float stretch = length(brushing());
    float alpha = roughness * roughness;
    roughness = sqrt(sqrt(alpha * mix(alpha, 1.0, stretch * stretch)));
#endif
    float ao = properties.r;
#ifdef OCCLUSION_MAP
    ao = readMap(OcclusionMap, OCCLUSION_MAP, vec4(1.0)).r;
#endif
    ao = mix(1.0, ao, Factors.w);
    vec3 n = vec3(0.0, 0.0, 1.0);
#ifdef NORMAL_MAP
    n = readMap(NormalMap, NORMAL_MAP, vec4(0.5, 0.5, 1.0, 1.0)).rgb * 2.0 - 1.0;
    n.xy *= Factors.z;
#endif
    vec4 f0 = Dielectric;
#ifdef SPECULAR_GLOSSINESS
    f0.rgb = gloss.rgb;
#endif
#ifdef SPECULAR_MAP
    f0.a *= readMap(SpecularMap, SPECULAR_MAP, vec4(1.0)).a;
#endif
#ifdef SPECULAR_COLOR_MAP
    f0.rgb *= toLinear(readMap(SpecularColorMap, SPECULAR_COLOR_MAP, vec4(1.0)).rgb);
#endif
    vec3 dielectric = f0.rgb * f0.a;
#if defined(IRIDESCENCE) && defined(LAB_PBR)
    vec2 layer = filmParameters();
    if (layer.x > 0.0) dielectric = mix(dielectric, thinFilm(dielectric, 1.0, layer.y), layer.x);
#endif
    float reflectance = dot(dielectric, vec3(0.2126, 0.7152, 0.0722));
#ifdef SHEEN
    vec4 sheen = sheenLayer();
    roughness = mix(roughness, max(roughness, sheen.a), max(max(sheen.r, sheen.g), sheen.b));
#endif
#ifdef CLEARCOAT
    vec2 coatValues = coatLayer();
    float coat = coatValues.x;
    float coatRoughness = coatValues.y;
#ifdef COAT_NORMAL_MAP
    vec3 coatNormal = readMap(CoatNormalMap, COAT_NORMAL_MAP, vec4(0.5, 0.5, 1.0, 1.0)).xyz * 2.0 - 1.0;
    coatNormal.xy *= Coat.z;
    n = mix(n, coatNormal, coat);
#endif
    reflectance = mix(reflectance, max(0.04, reflectance), coat);
    roughness = mix(roughness, min(roughness, coatRoughness), coat);
#endif
#ifdef BENT_NORMAL_MAP
    vec3 bent = readMap(BentNormalMap, BENT_NORMAL_MAP, vec4(0.5, 0.5, 1.0, 1.0)).rgb * 2.0 - 1.0;
    ao *= clamp(bent.z, 0.0, 1.0);
#endif
    n = dot(n, n) < 1e-20 ? vec3(0.0, 0.0, 1.0) : normalize(n);
    vec3 emission = Emissive;
#ifdef EMISSION_MAP
    emission *= toLinear(readMap(EmissionMap, EMISSION_MAP, vec4(1.0)).rgb);
#endif
    float glow = clamp(max(emission.r, max(emission.g, emission.b)), 0.0, 1.0);
#ifdef PROPERTIES_MER_MAP
    glow = max(glow, properties.r);
#endif
#ifdef EMISSION_TARGET
    float exponent = ceil(log2(max(1.0, max(Emissive.r, max(Emissive.g, Emissive.b)))));
    packedEmission = vec4(toSrgb(emission * exp2(-exponent)), (exponent + 1.0) / 255.0);
#endif
#ifdef DIFFUSE_TRANSMISSION
    vec4 transmitted = diffuseTransmittance(properties.a);
#if defined(VOLUME) || defined(TRANSMISSION)
    transmitted.a *= 1.0 - optical.x;
    transmitted.rgb *= filterColor;
#endif
    packedDiffuseTransmission = vec4(toSrgb(transmitted.rgb), transmitted.a * (1.0 - metallic));
#endif
#ifdef LAB_PBR
    float material = metallic >= 0.5 ? 1.0 : min(229.0 / 255.0, reflectance);
    float scattering = 0.0;
#ifdef SCATTER
    if (scatterWeight > 0.0) scattering = (65.0 + 190.0 * scatterWeight) / 255.0;
#endif
#ifdef PROPERTIES_MERS_MAP
    if (properties.a > 0.0) scattering = (65.0 + 190.0 * properties.a) / 255.0;
#endif
#ifdef DIFFUSE_TRANSMISSION
    float weight = transmitted.a * dot(transmitted.rgb, vec3(0.2126, 0.7152, 0.0722));
    if (metallic < 0.5 && weight > 0.0) scattering = (65.0 + 190.0 * weight) / 255.0;
#endif
    packedNormal = vec4(n.xy * 0.5 + 0.5, ao, 1.0);
    packedSpecular = vec4(1.0 - roughness, material, scattering, glow * (254.0 / 255.0));
#else
    packedNormal = vec4(n * 0.5 + 0.5, 1.0);
    packedSpecular = vec4(1.0 - roughness, metallic, glow, 1.0);
#endif
#endif
#endif
}

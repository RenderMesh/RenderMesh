#include <rendermesh:color_space.glsl>

layout(std140) uniform Surface {
    vec4 Factors;
    vec3 Emissive;
    vec4 Dielectric;
#ifdef CLEARCOAT
    vec4 Coat;
#endif
#ifdef ANISOTROPY
    vec4 Anisotropy;
#endif
#ifdef SHEEN
    vec4 Sheen;
#endif
#ifdef IRIDESCENCE
    vec4 Film;
#endif
#ifdef DIFFUSE_TRANSMISSION
    vec4 DiffuseTransmission;
#endif
#if defined(TRANSMISSION) || defined(VOLUME)
    vec4 Optical;
#endif
#ifdef VOLUME
    vec3 Absorption;
    float VolumeScale;
    mat3 VolumeInverse;
#endif
#ifdef RETROREFLECTION
    vec4 Retroreflection;
#endif
#ifdef SCATTER
    vec4 Multiscatter;
    vec4 ScatterPhase;
#endif
#ifdef SURFACE_MAPS
    vec4 UvRows[2 * SURFACE_MAPS];
#endif
};
#ifdef PROPERTIES_DIFFUSE_MAP
#define PROPERTIES_MAP PROPERTIES_DIFFUSE_MAP
#endif
#ifdef PROPERTIES_MERS_MAP
#define PROPERTIES_MER_MAP PROPERTIES_MERS_MAP
#endif
#ifdef PROPERTIES_MER_MAP
vec4 unpackMer(vec4 layer) {
#ifdef PROPERTIES_MERS_MAP
    bool metal = layer.r > layer.a;
    return vec4(layer.g, layer.b, metal ? layer.r : 0.0, metal ? 0.0 : layer.a);
#else
    return vec4(layer.g, layer.b, layer.r, 0.0);
#endif
}
#endif
#if defined(PROPERTIES_MAP) || defined(PROPERTIES_RG_MAP) || defined(PROPERTIES_MER_MAP)
uniform sampler2D PropertiesMap;
#endif
#ifdef METALLIC_MAP
uniform sampler2D MetallicMap;
#endif
#ifdef ROUGHNESS_MAP
uniform sampler2D RoughnessMap;
#endif
#ifdef OCCLUSION_MAP
uniform sampler2D OcclusionMap;
#endif
#ifdef EMISSION_MAP
uniform sampler2D EmissionMap;
#endif

#ifdef SPECULAR_MAP
uniform sampler2D SpecularMap;
#endif
#ifdef SPECULAR_COLOR_MAP
uniform sampler2D SpecularColorMap;
#endif
#ifdef COAT_MAP
uniform sampler2D CoatMap;
#endif
#ifdef COAT_ROUGHNESS_MAP
uniform sampler2D CoatRoughnessMap;
#endif
#ifdef COAT_NORMAL_MAP
uniform sampler2D CoatNormalMap;
#endif
#ifdef ANISOTROPY_MAP
uniform sampler2D AnisotropyMap;
#endif
#ifdef SHEEN_MAP
uniform sampler2D SheenMap;
#endif
#ifdef SHEEN_COLOR_MAP
uniform sampler2D SheenColorMap;
#endif
#ifdef SHEEN_ROUGHNESS_MAP
uniform sampler2D SheenRoughnessMap;
#endif
#ifdef FILM_MAP
uniform sampler2D FilmMap;
#endif
#ifdef FILM_STRENGTH_MAP
uniform sampler2D FilmStrengthMap;
#endif
#ifdef FILM_THICKNESS_MAP
uniform sampler2D FilmThicknessMap;
#endif
#ifdef DIFFUSE_TRANSMISSION_MAP
uniform sampler2D DiffuseTransmissionMap;
#endif
#ifdef DIFFUSE_STRENGTH_MAP
uniform sampler2D DiffuseStrengthMap;
#endif
#ifdef DIFFUSE_TINT_MAP
uniform sampler2D DiffuseTintMap;
#endif
#ifdef TRANSMISSION_MAP
uniform sampler2D TransmissionMap;
#endif
#ifdef TRANSMITTANCE_MAP
uniform sampler2D TransmittanceMap;
#endif
#ifdef SPECULAR_GLOSSINESS_MAP
uniform sampler2D SpecularGlossinessMap;
#endif
#ifdef THICKNESS_MAP
uniform sampler2D ThicknessMap;
#endif
#ifdef TRANSMISSION_VOLUME_MAP
uniform sampler2D TransmissionVolumeMap;
#endif

#include <rendermesh:surface_maps.glsl>

#ifdef SURFACE_MAPS
#ifdef PACK_PBR
vec4 readMap(sampler2D source, int index, vec4 fallback) {
#ifndef SECONDARY_UV
    if (UvRows[2 * index].w != 0.0) return fallback;
#endif
    return textureLod(source, mapUv(index), 0.0);
}
#endif

vec4 layerTexel(sampler2D source, int index) {
#ifdef PACK_PBR
    return readMap(source, index, vec4(1.0));
#else
    return texture(source, mapUv(index));
#endif
}
#endif

#ifdef SPECULAR_GLOSSINESS
vec4 specularGlossiness() {
    vec4 value = vec4(Dielectric.rgb, Factors.y);
#ifdef SPECULAR_GLOSSINESS_MAP
    vec4 layer = layerTexel(SpecularGlossinessMap, SPECULAR_GLOSSINESS_MAP);
    value *= vec4(toLinear(layer.rgb), layer.a);
#endif
    return value;
}
#endif

#if defined(TRANSMISSION) || defined(VOLUME)
vec2 opticalProperties() {
    vec2 value = Optical.xw;
#ifdef TRANSMISSION_VOLUME_MAP
    value *= layerTexel(TransmissionVolumeMap, TRANSMISSION_VOLUME_MAP).rg;
#endif
#ifdef TRANSMISSION_MAP
    value.x *= layerTexel(TransmissionMap, TRANSMISSION_MAP).r;
#endif
#ifdef THICKNESS_MAP
    value.y *= layerTexel(ThicknessMap, THICKNESS_MAP).g;
#endif
    return value;
}
#endif

#ifdef VOLUME
vec3 attenuation(float distanceTraveled) {
    return exp2(max(vec3(-128.0), Absorption * distanceTraveled));
}
#endif

#ifdef DIFFUSE_TRANSMISSION
vec4 diffuseTransmittance(float propertyAlpha) {
    vec4 value = DiffuseTransmission;
#ifdef PROPERTIES_DIFFUSE_MAP
    value.a *= propertyAlpha;
#endif
#ifdef DIFFUSE_TRANSMISSION_MAP
    vec4 data = layerTexel(DiffuseTransmissionMap, DIFFUSE_TRANSMISSION_MAP);
    value *= vec4(toLinear(data.rgb), data.a);
#endif
#ifdef DIFFUSE_STRENGTH_MAP
    value.a *= layerTexel(DiffuseStrengthMap, DIFFUSE_STRENGTH_MAP).a;
#endif
#ifdef DIFFUSE_TINT_MAP
    value.rgb *= toLinear(layerTexel(DiffuseTintMap, DIFFUSE_TINT_MAP).rgb);
#endif
    return value;
}
#endif

#ifdef BENT_NORMAL_MAP
uniform sampler2D BentNormalMap;
#endif

#ifdef RETROREFLECTION
#ifdef RETROREFLECTION_MAP
uniform sampler2D RetroreflectionMap;
#endif
float retroStrength() {
#ifdef RETROREFLECTION_MAP
    return Retroreflection.x * layerTexel(RetroreflectionMap, RETROREFLECTION_MAP).r;
#else
    return Retroreflection.x;
#endif
}
#endif

#ifdef SCATTER
#ifdef SCATTER_COMBINED_MAP
uniform sampler2D ScatterCombinedMap;
#endif
#ifdef SCATTER_STRENGTH_MAP
uniform sampler2D ScatterStrengthMap;
#endif
#ifdef SCATTER_COLOR_MAP
uniform sampler2D ScatterColorMap;
#endif
vec4 scatterProperties() {
    vec4 value = Multiscatter;
#ifdef SCATTER_COMBINED_MAP
    vec4 layer = layerTexel(ScatterCombinedMap, SCATTER_COMBINED_MAP);
    value *= vec4(toLinear(layer.rgb), layer.a);
#endif
#ifdef SCATTER_STRENGTH_MAP
    value.a *= layerTexel(ScatterStrengthMap, SCATTER_STRENGTH_MAP).a;
#endif
#ifdef SCATTER_COLOR_MAP
    value.rgb *= toLinear(layerTexel(ScatterColorMap, SCATTER_COLOR_MAP).rgb);
#endif
    return value;
}
#endif

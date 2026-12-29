#include <rendermesh:pbr_inputs.glsl>
#include <rendermesh:tangent_frame.glsl>
#include <rendermesh:packed_pbr.glsl>
#if defined(VOLUME) || defined(TRANSMISSION)
#include <rendermesh:transmission.glsl>
#endif
#ifdef SCATTER
#include <rendermesh:scattering.glsl>
#endif
#ifdef ANISOTROPY
#include <rendermesh:anisotropy.glsl>
#endif
#ifdef SHEEN
#include <rendermesh:sheen.glsl>
#endif
#ifdef IRIDESCENCE
#include <rendermesh:iridescence.glsl>
vec4 filmResponse;
float filmThickness;
#endif
#if defined(DIFFUSE_TRANSMISSION) || defined(SCATTER) || defined(LAB_PBR) || defined(PROPERTIES_MERS_MAP)
vec3 backDiffuse;
#endif
#ifdef RETROREFLECTION
#include <rendermesh:retroreflection.glsl>
#endif
#ifdef BENT_NORMAL_MAP
vec3 bentNormal;
#endif
#ifdef IMAGE_BASED_LIGHTING
#include <rendermesh:environment_light.glsl>
#endif

vec3 reflectedLight(vec3 n, vec3 v, vec3 l, vec3 diffuse, vec3 reflectance, float grazing, float alphaSquared, bool baseLayer) {
    float nl = dot(n, l);
#if defined(DIFFUSE_TRANSMISSION) || defined(SCATTER) || defined(LAB_PBR) || defined(PROPERTIES_MERS_MAP)
    if (nl <= 0.0) return baseLayer ? backDiffuse * -nl : vec3(0.0);
#else
    if (nl <= 0.0) return vec3(0.0);
#endif
    float nv = max(dot(n, v), 0.0001);
    vec3 h = l + v;
    h *= inversesqrt(max(dot(h, h), 1e-20));
    float nh = clamp(dot(n, h), 0.0, 1.0);
    float vh = clamp(dot(v, h), 0.0, 1.0);
    float highlight;
#ifdef ANISOTROPY
    if (baseLayer && directionAlpha.x > directionAlpha.y) {
        highlight = anisotropicGgx(v, l, h, nv, nl, nh);
    } else
#endif
    {
        vec3 perpendicular = cross(n, h);
        float d = nh > 0.0 ? dot(perpendicular, perpendicular) + nh * nh * alphaSquared : 1.0;
        float distribution = alphaSquared / (d * d);
        float gv = nl * sqrt(nv * nv * (1.0 - alphaSquared) + alphaSquared);
        float gl = nv * sqrt(nl * nl * (1.0 - alphaSquared) + alphaSquared);
        highlight = distribution * (0.5 / (gv + gl));
    }
    vec3 fresnel = mix(reflectance, vec3(grazing), pow(1.0 - vh, 5.0));
#ifdef IRIDESCENCE
    if (baseLayer && filmResponse.a > 0.0) fresnel = mix(fresnel, thinFilm(reflectance, vh, filmThickness), filmResponse.a);
#endif
    float transmission = 1.0 - max(max(fresnel.r, fresnel.g), fresnel.b);
    return (transmission * diffuse + fresnel * highlight) * nl;
}

vec3 directLight(vec3 n, vec3 v, vec3 l, vec3 diffuse, vec3 reflectance, float grazing, float alphaSquared, bool baseLayer) {
    vec3 value = reflectedLight(n, v, l, diffuse, reflectance, grazing, alphaSquared, baseLayer);
#ifdef RETROREFLECTION
    if (baseLayer && retro > 0.0 && dot(n, l) > 0.0) {
        float distribution = returnDistribution(n, v, l, sqrt(alphaSquared));
        vec3 returned = reflectedLight(n, reflect(-v, n), l, diffuse * distribution, reflectance, grazing, alphaSquared, true);
        value = mix(value, returned, retro);
    }
#endif
#ifdef SHEEN
    float nl = dot(n, l);
    if (baseLayer && nl > 0.0) {
        vec3 halfVector = v + l;
        float nh = clamp(dot(n, halfVector) * inversesqrt(max(dot(halfVector, halfVector), 1e-20)), 0.0, 1.0);
        value = value * baseWeight + sheenLight(nl, max(dot(n, v), 0.0001), nh) * nl;
    }
#endif
#ifdef PARALLAX
    value *= parallaxVisibility(l);
#endif
    return value;
}

#ifdef MODEL_LIGHTS
#include <rendermesh:punctual_lights.glsl>
#endif

float normalVariance(float coherence, float scale) {
    float deviation = (1.0 - coherence) * scale;
    return 0.5 * deviation * deviation;
}

float filteredRoughness(float roughness, vec3 n, float unresolved) {
    vec3 dx = dFdx(n);
    vec3 dy = dFdy(n);
    float variance = min(0.04, unresolved + 0.12 * (dot(dx, dx) + dot(dy, dy)));
    float alpha = roughness * roughness;
    return sqrt(sqrt(min(1.0, alpha * alpha + variance)));
}

vec3 shadePbr(vec3 sampleColor, vec3 n, vec3 v) {
#ifdef CLEARCOAT
    vec3 coatNormal = n;
    float coatVariance = 0.0;
#ifdef COAT_NORMAL_MAP
    vec2 coatSt = mapUv(COAT_NORMAL_MAP);
    vec4 coatSample = texture(CoatNormalMap, coatSt);
    coatVariance = normalVariance(coatSample.a, Coat.z);
    coatNormal = mappedNormal(n, coatSt, coatSample.rgb * 2.0 - 1.0, Coat.z);
#endif
#endif
#ifdef BENT_NORMAL_MAP
    vec2 bentSt = mapUv(BENT_NORMAL_MAP);
    bentNormal = mappedNormal(n, bentSt, texture(BentNormalMap, bentSt).rgb * 2.0 - 1.0, 1.0);
#endif
#ifdef RETROREFLECTION
    retro = retroStrength();
#endif
    float ao = 1.0;
    float variance = 0.0;
#ifdef NORMAL_MAP
    vec2 normalSt = mapUv(NORMAL_MAP);
    vec4 normalSample = texture(NormalMap, normalSt);
    vec3 local = normalSample.rgb;
#ifdef LAB_PBR
    ao = local.b;
    local.xy = local.xy * 2.0 - 1.0;
    local.z = sqrt(max(0.0, 1.0 - dot(local.xy, local.xy)));
#else
    local = local * 2.0 - 1.0;
#ifndef OLD_PBR
    variance = normalVariance(normalSample.a, Factors.z);
#endif
#endif
    n = mappedNormal(n, normalSt, local, Factors.z);
#endif
    vec3 base = toLinear(sampleColor) * tint.rgb;
    vec3 emission = Emissive;
    vec4 specular = Dielectric;
    vec3 metalColor = base;
    float scattering = 0.0;
#ifdef PROPERTIES_MAP
    vec4 properties = texture(PropertiesMap, mapUv(PROPERTIES_MAP));
#elif defined(PROPERTIES_RG_MAP)
    vec4 properties = vec4(1.0, texture(PropertiesMap, mapUv(PROPERTIES_RG_MAP)).rg, 1.0);
#elif defined(PROPERTIES_MER_MAP)
    vec4 properties = unpackMer(texture(PropertiesMap, mapUv(PROPERTIES_MER_MAP)));
#else
    vec4 properties = vec4(1.0);
#endif
#ifdef METALLIC_MAP
    properties.b = texture(MetallicMap, mapUv(METALLIC_MAP)).r;
#endif
#ifdef ROUGHNESS_MAP
    properties.g = texture(RoughnessMap, mapUv(ROUGHNESS_MAP)).r;
#endif
#if defined(LAB_PBR) || defined(OLD_PBR)
    float metallic = 0.0;
    float roughness = 1.0;
#ifdef PROPERTIES_MAP
    roughness = max(0.045, 1.0 - properties.r);
#ifdef LAB_PBR
    int materialId = int(properties.g * 255.0 + 0.5);
    if (materialId >= 230) {
        metallic = 1.0;
        metalColor *= conductor(materialId);
    } else {
        specular.rgb = vec3(properties.g);
        float porosity = properties.b <= 64.5 / 255.0 ? properties.b * (255.0 / 64.0) : 0.0;
        scattering = max(0.0, (properties.b * 255.0 - 65.0) / 190.0);
        base *= 1.0 - 0.45 * Factors.x * porosity;
        roughness = mix(roughness, 0.045, Factors.x * (1.0 - porosity));
    }
    if (properties.a < 254.5 / 255.0) emission = base * min(1.0, properties.a * (255.0 / 254.0));
#else
    metallic = properties.g;
    emission = base * properties.b;
#endif
#endif
#else
#ifdef SPECULAR_GLOSSINESS
    vec4 gloss = specularGlossiness();
    float metallic = 0.0;
    float roughness = max(0.045, 1.0 - gloss.a);
    specular.rgb = gloss.rgb;
#elif defined(MATERIAL_LAYERS)
    float metallic = layerFactors.x;
    float roughness = max(0.045, layerFactors.y);
#else
    float metallic = Factors.x * properties.b;
    float roughness = max(0.045, Factors.y * properties.g);
#endif
#ifdef OCCLUSION_MAP
    ao = mix(1.0, texture(OcclusionMap, mapUv(OCCLUSION_MAP)).r, Factors.w);
#else
    ao = mix(1.0, properties.r, Factors.w);
#endif
#endif
    roughness = filteredRoughness(roughness, n, variance);
    float alpha = roughness * roughness;
#ifdef ANISOTROPY
    prepareAnisotropy(n, alpha);
#endif
#ifdef SPECULAR_MAP
    specular.a *= texture(SpecularMap, mapUv(SPECULAR_MAP)).a;
#endif
#ifdef SPECULAR_COLOR_MAP
    specular.rgb *= toLinear(texture(SpecularColorMap, mapUv(SPECULAR_COLOR_MAP)).rgb);
#endif
#ifdef DISPERSION
    specular.rgb = spectralReflectance(specular.rgb);
#endif
    float grazing = mix(specular.a, 1.0, metallic);
    vec3 dielectric = min(specular.rgb, vec3(1.0)) * specular.a;
    vec3 reflectance = mix(dielectric, metalColor, metallic);
    vec3 diffuse = base * (1.0 - metallic);
#if defined(TRANSMISSION) || defined(VOLUME)
    vec2 optics = opticalProperties();
#ifdef TRANSMITTANCE_MAP
    vec4 transmittance = layerTexel(TransmittanceMap, TRANSMITTANCE_MAP);
    optics.x *= transmittance.a;
#endif
    diffuse *= 1.0 - optics.x;
#endif
#ifdef DIFFUSE_TRANSMISSION
    vec4 scatter = diffuseTransmittance(properties.a);
#ifdef VOLUME
    scatter.rgb *= attenuation(volumeDistance(n, optics.y));
#endif
    diffuse *= 1.0 - scatter.a;
#ifdef TRANSMISSION
    scatter.a *= 1.0 - optics.x;
#endif
    backDiffuse = scatter.rgb * (scatter.a * (1.0 - metallic));
#elif defined(SCATTER)
    backDiffuse = vec3(0.0);
#elif defined(LAB_PBR)
    backDiffuse = diffuse * scattering;
#elif defined(PROPERTIES_MERS_MAP)
    backDiffuse = diffuse * properties.a;
    diffuse -= backDiffuse;
#endif
#ifdef SCATTER
    scatterLight(n, 1.0 - metallic, optics, diffuse, backDiffuse);
#endif
    vec3 ambientDiffuse = diffuse;
#if defined(SCATTER) || defined(DIFFUSE_TRANSMISSION) || defined(PROPERTIES_MERS_MAP)
    ambientDiffuse += backDiffuse;
#endif
#if defined(SPECULAR_GLOSSINESS) && !defined(IMAGE_BASED_LIGHTING)
    ambientDiffuse *= 1.0 - max(max(reflectance.r, reflectance.g), reflectance.b);
#endif
#ifdef IMAGE_BASED_LIGHTING
    vec3 indirect = indirectLight(n, v, roughness, reflectance, grazing, diffuse, ao);
#else
    vec3 indirect = (ambientDiffuse + reflectance * (1.0 - 0.5 * roughness)) * MINECRAFT_AMBIENT_LIGHT * ao;
#endif
#ifdef IRIDESCENCE
    vec2 layer = filmParameters();
    filmThickness = layer.y;
    filmResponse = vec4(0.0);
    if (layer.x > 0.0) {
        vec3 film = thinFilm(reflectance, clamp(dot(n, v), 0.0, 1.0), layer.y);
        filmResponse = vec4(film, layer.x);
#ifdef IMAGE_BASED_LIGHTING
        indirect = mix(indirect, indirectLight(n, v, roughness, film, 1.0, diffuse, ao), layer.x);
#else
        vec3 transmitted = ambientDiffuse * (1.0 - max(max(film.r, film.g), film.b));
        vec3 reflected = film * (1.0 - 0.5 * roughness);
        indirect = mix(indirect, (transmitted + reflected) * MINECRAFT_AMBIENT_LIGHT * ao, layer.x);
#endif
    }
#endif
#if defined(DIFFUSE_TRANSMISSION) || defined(TRANSMISSION)
    float nv = clamp(dot(n, v), 0.0, 1.0);
    vec3 fresnelBack = mix(dielectric, vec3(specular.a), pow(1.0 - nv, 5.0));
#ifdef IRIDESCENCE
    fresnelBack = mix(fresnelBack, filmResponse.rgb, filmResponse.a);
#endif
    vec3 through = 1.0 - fresnelBack;
#if defined(DIFFUSE_TRANSMISSION) || defined(SCATTER)
    backDiffuse *= through;
#endif
#ifdef TRANSMISSION
    vec3 transmitted = through * (1.0 - metallic) * optics.x;
#endif
#endif
#ifdef SHEEN
    vec3 sheenAmbient = prepareSheen(clamp(dot(n, v), 0.0, 1.0));
#ifdef IMAGE_BASED_LIGHTING
    indirect = indirect * baseWeight + sheenAmbient * clothRadiance(n, v) * (EnvironmentRotation.z * ao);
#else
    indirect = indirect * baseWeight + sheenAmbient * MINECRAFT_AMBIENT_LIGHT * ao;
#endif
#if defined(DIFFUSE_TRANSMISSION) || defined(SCATTER)
    backDiffuse *= baseWeight;
#endif
#ifdef TRANSMISSION
    transmitted *= baseWeight;
#endif
#endif
    vec3 direct = directLight(n, v, Light0_Direction, diffuse, reflectance, grazing, alpha * alpha, true)
                + directLight(n, v, Light1_Direction, diffuse, reflectance, grazing, alpha * alpha, true);
#ifdef EMISSION_MAP
    emission *= toLinear(texture(EmissionMap, mapUv(EMISSION_MAP)).rgb);
#endif
#ifdef PROPERTIES_MER_MAP
    emission += base * properties.r;
#endif
    vec3 illumination = toLinear(lightColor);
    vec3 blockBounce = vec3(0.0);
    float directScale = MINECRAFT_LIGHT_POWER;
#ifdef IMAGE_BASED_LIGHTING
    directScale *= EnvironmentLighting.x;
    if (EnvironmentLighting.y > 0.0) {
        vec3 energy = reflectance;
#ifdef IRIDESCENCE
        energy = mix(energy, filmResponse.rgb, filmResponse.a);
#endif
        vec3 bounce = ambientDiffuse * (1.0 - energy) + energy;
#ifdef SHEEN
        bounce = bounce * baseWeight + sheenAmbient;
#endif
        blockBounce = bounce * toLinear(localLight.rgb) * (ao * EnvironmentRotation.z);
        illumination = vec3(1.0);
    }
#endif
    vec3 result = (indirect + direct * directScale) * illumination + blockBounce + emission;
#ifdef TRANSMITTANCE_MAP
    base *= toLinear(transmittance.rgb);
#endif
#ifdef SCENE_COLOR
    result += base * transmitted * sceneTransmission(n, v, optics.y, roughness);
#elif defined(TRANSMISSION)
#ifdef VOLUME
    base *= attenuation(volumeDistance(n, optics.y));
#endif
    transmittedCoverage = dot(transmitted * base, vec3(0.2126, 0.7152, 0.0722));
#endif
#ifdef CLEARCOAT
    float strength = Coat.x;
    float coatRoughness = Coat.y;
#ifdef COAT_MAP
    strength *= texture(CoatMap, mapUv(COAT_MAP)).r;
#endif
#ifdef COAT_ROUGHNESS_MAP
    coatRoughness *= texture(CoatRoughnessMap, mapUv(COAT_ROUGHNESS_MAP)).g;
#endif
    coatRoughness = filteredRoughness(max(0.045, coatRoughness), coatNormal, coatVariance);
    float coatAlpha = coatRoughness;
    coatAlpha *= coatAlpha;
    float coatSquared = coatAlpha * coatAlpha;
    float fresnel = 0.04 + 0.96 * pow(1.0 - clamp(dot(coatNormal, v), 0.0, 1.0), 5.0);
    vec3 highlight = directLight(coatNormal, v, Light0_Direction, vec3(0.0), vec3(0.04), 1.0, coatSquared, false)
                   + directLight(coatNormal, v, Light1_Direction, vec3(0.0), vec3(0.04), 1.0, coatSquared, false);
    highlight *= directScale;
#ifdef IMAGE_BASED_LIGHTING
    vec3 coatEnergy;
    highlight += indirectSpecular(coatNormal, v, coatRoughness, vec3(0.04), 1.0, ao, false, coatEnergy) * EnvironmentRotation.z;
#endif
    result = result * (1.0 - strength * fresnel) + highlight * strength * illumination;
#if defined(TRANSMISSION) && !defined(SCENE_COLOR)
    transmittedCoverage *= 1.0 - strength * fresnel;
#endif
#endif
#ifdef MODEL_LIGHTS
    addModelLights(result, n, v, diffuse, reflectance, grazing, alpha * alpha
#ifdef CLEARCOAT
        , coatNormal, strength, coatSquared, fresnel
#endif
    );
#endif
#ifdef SCENE_LIGHTS
    vec4 settings = texelFetch(SceneLights, 0);
    ivec4 span = lightRange(SceneLights, settings.x, relativePosition);
    for (int slot = 0; slot < span.x; ++slot) {
        int i = lightRecord(SceneLights, span, slot);
        LightSample light;
        if (!sampleSceneLight(i, settings, relativePosition, n, light) || light.visibility <= 0.0) continue;
        float radius = light.angularRadius * 0.5;
        float spread = min(1.0, alpha * alpha + radius * radius);
        vec3 value = directLight(n, v, light.direction, diffuse, reflectance, grazing, spread, true);
#ifdef CLEARCOAT
        value *= 1.0 - strength * fresnel;
        value += strength * directLight(coatNormal, v, light.direction, vec3(0.0), vec3(0.04), 1.0,
            min(1.0, coatSquared + radius * radius), false);
#endif
        result += value * light.radiance * light.visibility;
    }
#endif
#if defined(IMAGE_BASED_LIGHTING) && !defined(PACK_SCENE)
    result = displayLight(result);
#endif
    return toSrgb(result);
}

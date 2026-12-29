#include <rendermesh:environment_uv.glsl>
#ifdef WORLD_REFLECTIONS
#include <rendermesh:world_reflections.glsl>
#endif

layout(std140) uniform Environment {
    vec4 EnvironmentRotation;
    vec4 EnvironmentLighting;
};
uniform sampler2D RadianceMap;
uniform sampler2D IrradianceMap;
uniform sampler2D BrdfLookup;

float skyVisibility() {
    return EnvironmentLighting.y > 0.0 ? skyExposure * skyExposure : 1.0;
}

vec2 lightUv(vec3 dir) {
    vec2 rotation = EnvironmentRotation.xy;
    dir.xz = mat2(rotation.x, rotation.y, -rotation.y, rotation.x) * dir.xz;
    return environmentUv(dir);
}

#ifdef SHEEN
uniform sampler2D CharlieMap;

vec3 clothRadiance(vec3 n, vec3 v) {
    float band = 3.0 * inversesqrt(sheenInvAlpha);
    vec2 uv = lightUv(reflect(-v, n));
    float inset = min(0.5, 2.0 / float(textureSize(CharlieMap, 0).y));
    uv.y = (clamp(uv.y, inset, 1.0 - inset) + floor(band)) * 0.25;
    return mix(textureLod(CharlieMap, uv, 0.0).rgb,
        textureLod(CharlieMap, uv + vec2(0.0, 0.25), 0.0).rgb, fract(band)) * skyVisibility();
}
#endif

#ifdef WORLD_BLOCKS
#include <rendermesh:block_reflections.glsl>
#endif

vec3 transmissionEnvironment(vec3 ray, float roughness) {
    return textureLod(RadianceMap, lightUv(ray), roughness * EnvironmentRotation.w).rgb * (EnvironmentRotation.z * skyVisibility());
}

vec3 incidentLight(vec3 n, vec3 r, float roughness) {
    vec3 incident = textureLod(RadianceMap, lightUv(r), roughness * EnvironmentRotation.w).rgb * skyVisibility();
#ifdef WORLD_BLOCKS
    vec4 nearby = reflectBlocks(relativePosition, n, r, roughness);
#endif
#ifdef WORLD_REFLECTIONS
#ifdef WORLD_BLOCKS
    if (nearby.a < 1.0)
#endif
    incident = reflectWorld(relativePosition, n, r, roughness, incident);
#endif
#ifdef WORLD_BLOCKS
    incident = mix(incident, nearby.rgb, nearby.a);
#endif
    return incident;
}

vec3 indirectSpecular(vec3 n, vec3 v, float roughness, vec3 f0, float grazing, float ao, bool baseLayer, out vec3 energy) {
    float nv = clamp(dot(n, v), 0.0, 1.0);
    vec2 brdf = texture(BrdfLookup, vec2(nv, roughness)).rg;
    energy = f0 * brdf.x + grazing * brdf.y;
    float lost = clamp(1.0 - brdf.x - brdf.y, 0.0, 1.0);
    vec3 average = f0 + (vec3(grazing) - f0) * (1.0 / 21.0);
    vec3 multiple = energy * average / max(vec3(1e-4), 1.0 - lost * average);

    vec3 axis = n;
#ifdef ANISOTROPY
    if (baseLayer) axis = anisotropicNormal(n, v, roughness);
#endif
    vec3 r = reflect(-v, axis);
    vec3 incident = incidentLight(n, r, roughness);
#ifdef RETROREFLECTION
    if (baseLayer && retro > 0.0) {
        vec3 returned = reflect(-v, n);
#ifdef ANISOTROPY
        axis = anisotropicNormal(n, returned, roughness);
#endif
        incident = mix(incident, incidentLight(n, reflect(-returned, axis), roughness), retro);
    }
#endif
    float visibility = clamp(pow(nv + ao, exp2(-16.0 * roughness - 1.0)) + ao - 1.0, 0.0, 1.0);
#ifdef BENT_NORMAL_MAP
    float alignment = clamp(dot(bentNormal, r), 0.0, 1.0);
    visibility *= mix(alignment, 1.0, ao);
#endif
    vec3 reflected = incident * energy + texture(IrradianceMap, lightUv(n)).rgb * (multiple * lost * skyVisibility());
    energy = min(vec3(1.0), energy + multiple * lost);
    return reflected * visibility;
}

vec3 indirectLight(vec3 n, vec3 v, float roughness, vec3 f0, float grazing, vec3 diffuse, float ao) {
    vec3 energy;
    vec3 specularLight = indirectSpecular(n, v, roughness, f0, grazing, ao, true, energy);
#ifdef BENT_NORMAL_MAP
    vec3 diffuseLight = diffuse * texture(IrradianceMap, lightUv(bentNormal)).rgb;
#else
    vec3 diffuseLight = diffuse * texture(IrradianceMap, lightUv(n)).rgb;
#endif
#ifdef RETROREFLECTION
    if (retro > 0.0) {
        vec3 returned = textureLod(RadianceMap, lightUv(v), roughness * EnvironmentRotation.w).rgb;
        diffuseLight = mix(diffuseLight, diffuse * returned, retro * (1.0 - roughness * roughness));
    }
#endif
#if defined(SCATTER) || defined(DIFFUSE_TRANSMISSION) || defined(PROPERTIES_MERS_MAP)
    diffuseLight += backDiffuse * texture(IrradianceMap, lightUv(-n)).rgb;
#endif
    return (diffuseLight * (1.0 - energy) * (ao * skyVisibility()) + specularLight) * EnvironmentRotation.z;
}

vec3 displayLight(vec3 color) {
    float peak = max(color.r, max(color.g, color.b));
    if (peak < 0.75) return color;
    float mapped = 1.0 - 0.0625 / (peak - 0.5);
    return color * (mapped / peak);
}

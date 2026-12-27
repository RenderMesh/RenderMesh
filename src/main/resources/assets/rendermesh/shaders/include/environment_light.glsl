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

vec2 lightUv(vec3 dir) {
    vec2 rotation = EnvironmentRotation.xy;
    dir.xz = mat2(rotation.x, rotation.y, -rotation.y, rotation.x) * dir.xz;
    return environmentUv(dir);
}

#ifdef WORLD_BLOCKS
#include <rendermesh:block_reflections.glsl>
#endif

vec3 indirectSpecular(vec3 n, vec3 v, float roughness, vec3 f0, float grazing, out vec3 energy) {
    float nv = clamp(dot(n, v), 0.0, 1.0);
    vec2 brdf = texture(BrdfLookup, vec2(nv, roughness)).rg;
    energy = f0 * brdf.x + grazing * brdf.y;
    float lost = clamp(1.0 - brdf.x - brdf.y, 0.0, 1.0);
    vec3 average = f0 + (vec3(grazing) - f0) * (1.0 / 21.0);
    vec3 multiple = energy * average / max(vec3(1e-4), 1.0 - lost * average);
    vec3 r = reflect(-v, n);
    vec3 incident = textureLod(RadianceMap, lightUv(r), roughness * EnvironmentRotation.w).rgb;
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
    vec3 reflected = incident * energy + texture(IrradianceMap, lightUv(n)).rgb * (multiple * lost);
    energy = min(vec3(1.0), energy + multiple * lost);
    return reflected;
}

vec3 indirectLight(vec3 n, vec3 v, float roughness, vec3 f0, float grazing, vec3 diffuse, float ao) {
    vec3 energy;
    vec3 specularLight = indirectSpecular(n, v, roughness, f0, grazing, energy);
    vec3 diffuseLight = diffuse * texture(IrradianceMap, lightUv(n)).rgb;
#if defined(DIFFUSE_TRANSMISSION) || defined(PROPERTIES_MERS_MAP)
    diffuseLight += backDiffuse * texture(IrradianceMap, lightUv(-n)).rgb;
#endif
    return (diffuseLight * (1.0 - energy) + specularLight) * (EnvironmentRotation.z * ao);
}

vec3 displayLight(vec3 color) {
    float peak = max(color.r, max(color.g, color.b));
    if (peak < 0.75) return color;
    float mapped = 1.0 - 0.0625 / (peak - 0.5);
    return color * (mapped / peak);
}

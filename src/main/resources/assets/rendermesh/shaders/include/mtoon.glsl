#include <rendermesh:color_space.glsl>

layout(std140) uniform Surface {
    vec4 Shade;
    vec4 Emission;
    vec4 Band;
#ifdef MTOON_RIM
    vec4 Rim;
    vec4 Matcap;
#endif
#ifdef SURFACE_MAPS
    vec4 UvRows[2 * SURFACE_MAPS];
#endif
};
#ifdef SHADE_MAP
uniform sampler2D ShadeMap;
#endif
#ifdef SHIFT_MAP
uniform sampler2D ShiftMap;
#endif
#ifdef EMISSION_MAP
uniform sampler2D EmissionMap;
#endif
#ifdef RIM_MAP
uniform sampler2D RimMap;
#endif
#ifdef MATCAP_MAP
uniform sampler2D MatcapMap;
#endif
#include <rendermesh:surface_maps.glsl>
#include <rendermesh:tangent_frame.glsl>

vec3 toonBand(vec3 lit, vec3 shade, float incidence, float shift) {
    return mix(shade, lit, clamp((incidence + shift) * Band.y + 0.5, 0.0, 1.0));
}

#ifdef MODEL_LIGHTS
#include <rendermesh:punctual_lights.glsl>
#endif

vec3 shadeMToon(vec3 sampleColor, vec3 n, vec3 v) {
#ifdef NORMAL_MAP
    vec2 st = mapUv(NORMAL_MAP);
    n = mappedNormal(n, st, texture(NormalMap, st).rgb * 2.0 - 1.0, Emission.w);
#endif
    vec3 lit = toLinear(sampleColor) * ColorModulator.rgb;
    vec3 shade = Shade.rgb;
    float shift = Shade.a;
#ifdef SHADE_MAP
    shade *= toLinear(texture(ShadeMap, mapUv(SHADE_MAP)).rgb);
#endif
#ifdef SHIFT_MAP
    shift += texture(ShiftMap, mapUv(SHIFT_MAP)).r * Band.x;
#endif
    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, n);
    vec3 direct = toonBand(lit, shade, max(light.x, light.y), shift);
    float ambient = MINECRAFT_AMBIENT_LIGHT * (1.0 + 0.5 * n.y * Band.z);
    vec3 illumination = toLinear(lightColor);
    vec3 result = (direct * MINECRAFT_LIGHT_POWER + lit * ambient) * illumination;
    vec3 lighting = (MINECRAFT_LIGHT_POWER + ambient) * illumination;
#ifdef MODEL_LIGHTS
    addModelLights(result, n, lit, shade, shift, lighting);
#endif
#ifdef MTOON_RIM
    float edge = clamp(1.0 - dot(n, v) + Matcap.w, 0.0, 1.0);
    vec3 rim = Rim.rgb * pow(edge, Rim.a);
#ifdef MATCAP_MAP
    vec3 x = vec3(v.z, 0.0, -v.x);
    x = dot(x, x) > 1e-12 ? normalize(x) : vec3(1.0, 0.0, 0.0);
    vec2 projected = vec2(dot(x, n), dot(cross(v, x), n)) * vec2(0.495, -0.495) + 0.5;
    rim += Matcap.rgb * toLinear(texture(MatcapMap, mapUv(MATCAP_MAP, projected)).rgb);
#endif
#ifdef RIM_MAP
    rim *= toLinear(texture(RimMap, mapUv(RIM_MAP)).rgb);
#endif
    result += rim * mix(vec3(1.0), lighting, Band.w);
#endif
    vec3 emission = Emission.xyz;
#ifdef EMISSION_MAP
    emission *= toLinear(texture(EmissionMap, mapUv(EMISSION_MAP)).rgb);
#endif
    return toSrgb((result + emission) * tint.rgb);
}

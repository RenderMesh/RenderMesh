#version 330
#extension GL_ARB_separate_shader_objects : require

#if defined(MASKED) || defined(EMITTER) || defined(FILTER_SHADOW)
layout(location = 0) in vec4 mask;
#ifdef TEXTURED
uniform sampler2D Sampler0;
#endif
#endif
#ifdef CAPTURE_EMISSION
layout(location = 0) out vec4 radiance;
#endif
#ifdef EMITTER
#include <rendermesh:color_space.glsl>
layout(location = 1) in vec2 emitterUv;
uniform sampler2D EmitterMap;
layout(std140) uniform Emitter {
    vec4 GlowU;
    vec4 GlowV;
    vec4 GlowFactor;
};
#endif

#ifdef FILTER_SHADOW
layout(location = 1) in vec4 filterColor;
#ifdef SURFACE_MAPS
layout(location = 2) in vec4 coordinates;
#endif
layout(location = 0) out vec4 shadowFilter;
#include <rendermesh:pbr_inputs.glsl>

vec3 filterLight(vec3 base) {
    vec2 optics = opticalProperties();
    vec3 through = base * optics.x;
#ifdef TRANSMITTANCE_MAP
    vec4 transmittance = layerTexel(TransmittanceMap, TRANSMITTANCE_MAP);
    through *= toLinear(transmittance.rgb) * transmittance.a;
#endif
#ifdef VOLUME
    through *= attenuation(min(1e30, optics.y * VolumeScale * filterColor.w));
#endif
#ifdef SCATTER
    if (Optical.w == 0.0) through *= 1.0 - scatterProperties().a;
#endif
    vec4 specular = Dielectric;
#if defined(LAB_PBR) || defined(OLD_PBR)
    float metal = 0.0;
#ifdef PROPERTIES_MAP
    float value = layerTexel(PropertiesMap, PROPERTIES_MAP).g;
#ifdef LAB_PBR
    metal = step(229.5 / 255.0, value);
    specular.rgb = vec3(value);
#else
    metal = value;
#endif
#endif
#else
    float metal = Factors.x;
#ifdef METALLIC_MAP
    metal *= layerTexel(MetallicMap, METALLIC_MAP).r;
#elif defined(PROPERTIES_MAP)
    metal *= layerTexel(PropertiesMap, PROPERTIES_MAP).b;
#elif defined(PROPERTIES_RG_MAP)
    metal *= layerTexel(PropertiesMap, PROPERTIES_RG_MAP).g;
#elif defined(PROPERTIES_MER_MAP)
    metal *= unpackMer(layerTexel(PropertiesMap, PROPERTIES_MER_MAP)).b;
#endif
#ifdef SPECULAR_MAP
    specular.a *= layerTexel(SpecularMap, SPECULAR_MAP).a;
#endif
#ifdef SPECULAR_COLOR_MAP
    specular.rgb *= toLinear(layerTexel(SpecularColorMap, SPECULAR_COLOR_MAP).rgb);
#endif
#endif
    vec3 transmitted = through * (1.0 - metal) * (1.0 - min(specular.rgb, vec3(1.0)) * specular.a);
    return clamp(transmitted, 0.0, 1.0);
}
#endif

#ifdef PEEL_DEPTH
uniform sampler2D LayerDepth;
#endif

void main() {
#ifdef PEEL_DEPTH
    if (gl_FragCoord.z <= texelFetch(LayerDepth, ivec2(gl_FragCoord.xy), 0).r + 1e-6) discard;
#endif
#ifdef TEXTURED
    vec4 base = texture(Sampler0, mask.xy);
#else
    vec4 base = vec4(1.0);
#endif
#ifdef MASKED
    if (base.a * mask.z < mask.w) discard;
#endif
#ifdef FILTER_SHADOW
    vec3 factor = filterLight(toLinear(base.rgb) * filterColor.rgb);
#ifdef BLENDED_SHADOW
    factor = mix(vec3(1.0), factor, clamp(base.a * mask.z, 0.0, 1.0));
#endif
    if (all(equal(factor, vec3(1.0)))) discard;
    shadowFilter = vec4(factor, 1.0 - gl_FragCoord.z);
#endif
#ifdef CAPTURE_EMISSION
#ifdef EMITTER
    vec3 st = vec3(emitterUv, 1.0);
    vec4 light = texture(EmitterMap, vec2(dot(GlowU.xyz, st), dot(GlowV.xyz, st)));
    vec3 energy;
    if (GlowFactor.w < 1.5) {
        energy = toLinear(light.rgb) * (GlowFactor.w > 0.5 ? light.a : 1.0);
    } else {
        float emission = GlowFactor.w > 3.5 ? light.g : GlowFactor.w > 2.5 ? light.b
            : (light.a < 254.5 / 255.0 ? light.a * (255.0 / 254.0) : 0.0);
        energy = toLinear(base.rgb) * emission;
    }
    radiance = vec4(min(energy * GlowFactor.rgb, vec3(1024.0)), gl_FragCoord.z);
#else
    radiance = vec4(0.0);
#endif
#endif
}

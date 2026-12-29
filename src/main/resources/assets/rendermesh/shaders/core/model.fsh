#version 460
#ifdef FACE_LIGHTING
#extension GL_EXT_mesh_shader : require
#define COLOR_RATE perprimitiveEXT
#else
#define COLOR_RATE
#endif

#if defined(PACK_LINEAR) || defined(PACK_SQUARE) || defined(PACK_GAMMA)
#define PACK_SCENE
#endif
#include <minecraft:dynamictransforms.glsl>
#ifdef PBR
#include <minecraft:projection.glsl>
#endif
#include <minecraft:oit.glsl>
#if defined(LINEAR_UNLIT) || (defined(PACK_SCENE) && !defined(PBR) && !defined(MTOON) && !defined(SCENE_LIGHTS))
#include <rendermesh:color_space.glsl>
#endif

#ifdef MATERIAL_LAYERS
uniform sampler2DArray Sampler0;
layout(location = 5) flat in vec3 layerFactors;
#elif defined(TEXTURED)
uniform sampler2D Sampler0;
#endif
#ifdef EMISSION_LAYER
uniform sampler2D EmissionLayer;
#endif
#if defined(TEXTURED) || defined(EMISSION_LAYER)
layout(location = 0) in vec2 uv;
#endif
#ifdef UNIFORM_ALPHA
#define tint ColorModulator
#else
layout(location = 1) COLOR_RATE in vec4 tint;
#endif
#ifndef OIT_ALPHA_ONLY
#ifndef NO_FOG
#include <minecraft:fog.glsl>
#endif

#ifdef VERTEX_LIGHT
layout(location = 2) COLOR_RATE in vec3 backColor;
#ifndef NO_FOG
layout(location = 3) in vec2 fogDistance;
#endif
#else
#include <minecraft:light.glsl>
layout(location = 2) in vec3 relativePosition;
layout(location = 3) in vec3 worldNormal;
layout(location = 4) flat in vec3 lightColor;
#ifdef WORLD_BLOCKS
#include <rendermesh:world_blocks.glsl>
#endif
#if defined(IMAGE_BASED_LIGHTING) || defined(SCENE_LIGHTS)
layout(location = 13) flat in vec4 localLight;
#define skyExposure localLight.w
#endif
#ifdef SCENE_LIGHTS
#include <rendermesh:scene_lights.glsl>
#if !defined(PBR) && !defined(MTOON)
#include <rendermesh:color_space.glsl>
#endif
#endif
#if defined(SURFACE_MAPS) || defined(SECONDARY_UV) || defined(ANISOTROPY)
layout(location = 5) in vec4 coordinates;
#endif
#ifdef PBR
#include <rendermesh:metallic_roughness.glsl>
#elif defined(MTOON)
#include <rendermesh:mtoon.glsl>
#elif defined(TOON)
#include <rendermesh:toon.glsl>
#endif
#endif
layout(location = 0) out vec4 fragColor;
#include <rendermesh:pack_outputs.glsl>
#endif

void main() {
#ifdef PBR
    vec3 eye = ProjMat[2].w == 0.0 ? transpose(mat3(ModelViewMat))[2]
        : -relativePosition * inversesqrt(max(1e-30, dot(relativePosition, relativePosition)));
#endif
#ifdef MATERIAL_LAYERS
    vec4 texel = texture(Sampler0, vec3(uv, layerFactors.z));
#elif defined(TEXTURED)
#ifdef PARALLAX
    uvShift = parallaxOffset(uv, eye);
    vec4 texel = texture(Sampler0, uv + uvShift);
#else
    vec4 texel = texture(Sampler0, uv);
#endif
#else
    vec4 texel = vec4(1.0);
#endif
    vec4 color = texel * tint;
#ifdef OIT_ALPHA_ONLY
    executeAlphaOnlyPhase(gl_FragCoord.z, color.a);
#else
#ifdef MASKED
    if (color.a < ModelOffset.x) discard;
#endif
#if !defined(TRANSLUCENT) && !defined(OIT)
    color.a = 1.0;
#endif
#ifdef VERTEX_LIGHT
#ifdef LINEAR_UNLIT
    color.rgb = toSrgb(toLinear(texel.rgb) * tint.rgb);
#else
    if (!gl_FrontFacing) color.rgb = texel.rgb * backColor;
#endif
#else
    vec3 n = dot(worldNormal, worldNormal) > 1e-30
        ? (gl_FrontFacing ? worldNormal : -worldNormal)
        : cross(dFdx(relativePosition), dFdy(relativePosition));
    n *= inversesqrt(max(1e-30, dot(n, n)));
#ifdef PBR
    color.rgb = shadePbr(texel.rgb, n, eye);
#if defined(TRANSMISSION) && !defined(SCENE_COLOR)
    float peak = max(max(color.r, color.g), color.b);
    float opacity = clamp(max(1.0 - transmittedCoverage, peak), 0.0, 1.0);
    color.rgb /= max(opacity, 1e-6);
    color.a *= opacity;
#endif
#elif defined(MTOON)
    color.rgb = shadeMToon(texel.rgb, n, normalize(-relativePosition));
#elif defined(TOON)
    color.rgb = shadeToon(color.rgb, n, normalize(-relativePosition));
#else
    color = minecraft_mix_light(Light0_Direction, Light1_Direction, n, color);
    color.rgb *= lightColor;
#endif
#if defined(SCENE_LIGHTS) && !defined(PBR)
    vec3 direct = diffuseIrradiance(relativePosition, n);
    color.rgb = toSrgb(toLinear(color.rgb) + toLinear(texel.rgb * tint.rgb) * direct);
#endif
#ifndef NO_FOG
    vec2 fogDistance = vec2(fog_spherical_distance(relativePosition), fog_cylindrical_distance(relativePosition));
#endif
#endif
#ifdef EMISSION_LAYER
    vec4 light = texture(EmissionLayer, uv);
    color.rgb = sqrt(color.rgb * color.rgb + light.rgb * light.rgb * light.a);
#endif
#ifndef NO_FOG
    color = apply_fog(color, fogDistance.x, fogDistance.y, FogEnvironmentalStart, FogEnvironmentalEnd,
        FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
#endif
#ifdef OIT_ACCUMULATE
    color = sampleColorForAccumulation(color);
#endif
#ifdef PACK_SCENE
    color.rgb = encodeScene(toLinear(color.rgb));
#endif
    fragColor = color;
    writePackOutputs(color.a);
#endif
}

#version 330
#extension GL_ARB_separate_shader_objects : require

#define RECEIVER
#include <rendermesh:light_grid.glsl>
#include <rendermesh:world_effects.glsl>
#ifdef WORLD_BLOCKS
#include <rendermesh:world_blocks.glsl>
#endif
#ifdef SCENE_LIGHTS
const float skyExposure = 1.0;
#include <rendermesh:scene_lights.glsl>
#endif

#ifdef EMISSION_HISTORY
uniform sampler2D PreviousEmission;
layout(location = 1) out vec4 nextEmission;
#endif

vec4 receiver(ivec2 pixel) {
    vec4 point = depthPoint((vec2(pixel) + 0.5) * Pixel.xy, Effects.x);
    vec4 world = InverseViewProjection * vec4(point.xyz, 1.0);
    return vec4(world.xyz / max(world.w, 1e-6), point.w);
}

vec3 edge(vec3 p, ivec2 pixel, ivec2 axis, inout bool reuse) {
    ivec2 previous = pixel - axis;
    ivec2 next = pixel + axis;
    vec4 left = receiver(previous);
    vec4 right = receiver(next);
#ifdef EMISSION_HISTORY
    reuse = reuse && all(greaterThanEqual(previous, ivec2(0))) && all(lessThan(next, textureSize(WorldFrame, 0)))
                  && left.w == texelFetch(PreviousEmission, previous, 0).a
                  && right.w == texelFetch(PreviousEmission, next, 0).a;
#endif
    vec3 a = p - left.xyz;
    vec3 b = right.xyz - p;
    return dot(a, a) < dot(b, b) ? a : b;
}

#ifdef SURFACE_EMISSION
uniform samplerBuffer EmissionProfiles;
uniform samplerBuffer EmittingInstances;

vec3 incidentPower(vec3 ray, vec3 normal, vec3 area, vec4 energy, inout vec4 lightMoment) {
    float distance2 = max(dot(ray, ray), 1e-12);
    float receiver = max(0.0, dot(normal, ray));
    float source = max(0.0, -dot(area, ray));
    float shape = receiver * source / distance2;
    vec3 power = energy.rgb * (shape / (distance2 + energy.w * 0.318309886));
#ifdef WORLD_BLOCKS
    lightMoment += vec4(ray, 1.0) * dot(power, vec3(0.2126, 0.7152, 0.0722));
#endif
    return power;
}

#ifdef SHARED_PROFILE
struct EmitterFace {
    vec4 energy;
    vec3 center;
};

struct EmitterAxis {
    EmitterFace positive;
    EmitterFace negative;
    vec3 area;
};

EmitterFace projectedFace(int index, mat3 axes, float area) {
    vec4 energy = texelFetch(EmissionProfiles, index);
    vec3 center = axes * texelFetch(EmissionProfiles, index + 1).xyz;
    return EmitterFace(vec4(energy.rgb, energy.w * area), center);
}

EmitterAxis projectedAxis(int index, mat3 axes, vec3 area) {
    float size = length(area);
    return EmitterAxis(projectedFace(index, axes, size), projectedFace(index + 2, axes, size), area);
}

vec3 reflectedEnergy(EmitterAxis axis, vec3 local, vec3 normal, inout vec4 lightMoment) {
    bool positive = dot(axis.area, local) >= 0.0;
    EmitterFace face = positive ? axis.positive : axis.negative;
    return incidentPower(face.center - local, normal, positive ? axis.area : -axis.area, face.energy, lightMoment);
}
#else
vec3 faceRadiance(int index, vec3 area, mat3 axes, vec3 local, vec3 normal, inout vec4 lightMoment) {
    if (dot(area, local) < 0.0) {
        area = -area;
        index += 2;
    }
    vec4 flux = texelFetch(EmissionProfiles, index);
    if (flux.w <= 0.0) return vec3(0.0);
    vec3 center = texelFetch(EmissionProfiles, index + 1).xyz;
    return incidentPower(axes * center - local, normal, area, vec4(flux.rgb, flux.w * length(area)), lightMoment);
}
#endif

vec3 surfaceRadiance(vec3 p, vec3 n) {
    ivec4 span = lightRange(EmittingInstances, texelFetch(EmittingInstances, 0).x, p);
#ifdef SHARED_PROFILE
    vec4 x = texelFetch(EmittingInstances, 2);
    vec4 y = texelFetch(EmittingInstances, 3);
    vec3 z = texelFetch(EmittingInstances, 4).xyz;
    mat3 axes = mat3(x.xyz, y.xyz, z);
    int index = int(x.w);
    EmitterAxis east = projectedAxis(index, axes, cross(y.xyz, z) * y.w);
    EmitterAxis up = projectedAxis(index + 4, axes, cross(z, x.xyz) * y.w);
    EmitterAxis south = projectedAxis(index + 8, axes, cross(x.xyz, y.xyz) * y.w);
#endif
    vec3 sum = vec3(0.0);
    for (int slot = 0; slot < span.x; ++slot) {
        int i = lightRecord(EmittingInstances, span, slot);
        vec4 bounds = texelFetch(EmittingInstances, i);
        vec3 local = p - bounds.xyz;
        float distance2 = dot(local, local);
        if (distance2 >= bounds.w) continue;
        vec4 lightMoment = vec4(0.0);
#ifdef SHARED_PROFILE
        vec3 light = reflectedEnergy(east, local, n, lightMoment);
        light += reflectedEnergy(up, local, n, lightMoment);
        light += reflectedEnergy(south, local, n, lightMoment);
#else
        vec4 x = texelFetch(EmittingInstances, i + 1);
        vec4 y = texelFetch(EmittingInstances, i + 2);
        vec3 z = texelFetch(EmittingInstances, i + 3).xyz;
        mat3 axes = mat3(x.xyz, y.xyz, z);
        int index = int(x.w);
        vec3 light = faceRadiance(index, cross(y.xyz, z) * y.w, axes, local, n, lightMoment);
        light += faceRadiance(index + 4, cross(z, x.xyz) * y.w, axes, local, n, lightMoment);
        light += faceRadiance(index + 8, cross(x.xyz, y.xyz) * y.w, axes, local, n, lightMoment);
#endif
#ifdef WORLD_BLOCKS
        if (lightMoment.w > 1e-6) {
            vec3 ray = lightMoment.xyz / lightMoment.w;
            float distance = length(ray);
            light *= blockVisibility(p, n, ray / max(distance, 1e-6), distance);
        }
#endif
        sum += light * (1.0 - smoothstep(0.5, 1.0, distance2 / bounds.w));
    }
    return sum * (Effects.y * 0.318309886);
}
#endif

#ifdef SCENE_LIGHTS
void illuminate(int i, vec4 settings, vec3 p, vec3 n, inout vec3 irradiance, inout vec3 shade) {
    LightSample light;
    if (!sampleSceneLight(i, settings, p, n, light)) return;
    float cosine = dot(n, light.direction);
    if (light.celestial) {
        float power = max(light.radiance.r, max(light.radiance.g, light.radiance.b)) * cosine;
        shade += (1.0 - shade) * (1.0 - light.transmittance) * light.visibility * min(0.78, power / (0.48 + power));
        return;
    }
    if (light.visibility <= 0.0) return;
    irradiance += light.radiance * (cosine * light.visibility);
}
#endif

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 scene = texelFetch(WorldFrame, pixel, 0);
    result = vec4(0.0);
    bool reuse = false;
    vec4 center = receiver(pixel);
#ifdef EMISSION_HISTORY
    nextEmission = vec4(vec3(-1.0), center.w);
#endif
    if (scene.a <= 0.0) return;
#ifdef EMISSION_HISTORY
    vec4 cached = texelFetch(PreviousEmission, pixel, 0);
    reuse = Effects.w > 0.0 && cached.r >= 0.0 && cached.a == center.w;
#endif
    vec3 p = center.xyz;
    vec3 dx = edge(p, pixel, ivec2(1, 0), reuse);
    vec3 dy = edge(p, pixel, ivec2(0, 1), reuse);
    vec3 n = cross(dx, dy);
    if (dot(n, n) < 1e-24) return;
    n = normalize(n) * (dot(n, p) > 0.0 ? -1.0 : 1.0);
    vec3 irradiance = vec3(0.0);
    vec3 shade = vec3(0.0);
#ifdef EMISSION_HISTORY
    if (reuse) irradiance = cached.rgb;
    else irradiance = surfaceRadiance(p, n);
    nextEmission = vec4(irradiance, center.w);
#elif defined(SURFACE_EMISSION)
    irradiance = surfaceRadiance(p, n);
#endif
#ifdef SCENE_LIGHTS
    vec4 settings = texelFetch(SceneLights, 0);
    if (settings.x > 0.0) {
        for (int i = 1; i <= 4 * int(settings.x); i += 4)
            illuminate(i, settings, p, n, irradiance, shade);
    } else {
        ivec4 span = lightRange(SceneLights, settings.x, p);
        for (int slot = 0; slot < span.x; ++slot)
            illuminate(lightRecord(SceneLights, span, slot), settings, p, n, irradiance, shade);
    }
#endif
    if (all(lessThanEqual(shade, vec3(0.0))) && all(lessThan(irradiance, vec3(0.00001)))) return;
    vec3 tinted = irradiance * sqrt(max(vec3(0.005), scene.rgb));
    vec3 base = scene.rgb * (1.0 - shade);
    float remaining = 1.0 - max(shade.r, max(shade.g, shade.b));
#ifdef PACK_SRGB
    vec3 lit = base + max(vec3(0.0), 1.0 - base) * (tinted / (1.0 + tinted));
    float scale = remaining;
#else
    vec3 lit = min(base + tinted, vec3(65504.0));
    float scale = sceneTransfer(vec3(remaining)).r;
#endif
    result = vec4(max(vec3(0.0), encodeScene(lit) - encodeScene(scene.rgb) * scale), 1.0 - scale);
}

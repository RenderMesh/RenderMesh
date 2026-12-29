#include <rendermesh:light_grid.glsl>

uniform samplerBuffer SceneLights;
uniform sampler2D ShadowAtlas;
uniform sampler2D ShadowFilter;

struct LightSample {
    vec3 direction;
    vec3 radiance;
    float angularRadius;
    float visibility;
    bool celestial;
#ifdef RECEIVER
    vec3 transmittance;
#endif
};

int cubeFace(vec3 p) {
    vec3 a = abs(p);
    if (a.x >= max(a.y, a.z)) return p.x >= 0.0 ? 0 : 1;
    if (a.y >= a.z) return p.y >= 0.0 ? 2 : 3;
    return p.z >= 0.0 ? 4 : 5;
}

float lightDepth(float z, float range, float nearPlane) {
    return range < 0.0 ? -4.0 * range * z : nearPlane * range / (range - z * (range - nearPlane));
}

vec3 shadowVisibility(vec4 settings, int tile, vec3 local, vec3 n, vec3 l, vec3 axis, float range, vec4 shape) {
    bool point = range > 0.0 && dot(axis, axis) < 0.5;
    vec3 d = abs(local);
    float plane = point ? max(max(d.x, d.y), d.z) : -dot(local, axis);
    float footprint = 2.0 * (range < 0.0 ? -range : plane * shape.z) / settings.y;
    float nl = dot(n, l);
    float slope = sqrt(max(0.0, 1.0 - nl * nl));
    vec3 bias = (n * (sign(nl) * (0.35 + slope)) + l * 0.18) * footprint;
    vec3 samplePoint = local + bias;
    if (point) tile += cubeFace(samplePoint);
    int first = (settings.x < 0.0 ? 3 : 1) + 4 * (int(abs(settings.x)) + tile);
    mat4 clipFromLight = mat4(texelFetch(SceneLights, first), texelFetch(SceneLights, first + 1),
        texelFetch(SceneLights, first + 2), texelFetch(SceneLights, first + 3));
    vec4 receiver = clipFromLight * vec4(samplePoint, 1.0);
    if (receiver.w <= 0.0) return vec3(1.0);
    vec3 projected = receiver.xyz / receiver.w;
    float z = projected.z * settings.w + (1.0 - settings.w);
    vec2 p = (projected.xy * 0.5 + 0.5) * settings.y;
    float edge = min(min(p.x, p.y), settings.y - max(p.x, p.y));
    if (z <= 0.0 || z >= 1.0 || (!point && edge < 0.0)) return vec3(1.0);
    bool filtered = settings.z < 0.0;
    int columns = int(abs(settings.z));
    ivec2 base = ivec2(tile % columns, tile / columns) * int(settings.y);
    ivec2 limit = ivec2(int(settings.y) - 1);
    float blocker = 0.0;
    float count = 0.0;
    for (int i = 0; i < 4; ++i) {
        vec2 delta = vec2(ivec2(i, i >> 1) & 1) - 0.5;
        ivec2 pixel = base + clamp(ivec2(p + delta), ivec2(0), limit);
        float depth = texelFetch(ShadowAtlas, pixel, 0).r;
        if (filtered) depth = min(depth, 1.0 - texelFetch(ShadowFilter, pixel, 0).a);
        if (depth < z) {
            blocker += lightDepth(depth, range, shape.w);
            count += 1.0;
        }
    }
    float distanceToLight = lightDepth(z, range, shape.w);
    float penumbra = 0.0;
    if (count > 0.0) {
        blocker /= count;
        penumbra = shape.y * max(0.0, distanceToLight - blocker);
        if (range > 0.0) penumbra /= max(shape.w, blocker);
    }
    float spread = clamp(penumbra / max(footprint, 1e-6), 0.65, 7.0);
    const vec2 poisson[12] = vec2[12](
        vec2(-0.332, -0.079), vec2(0.206, 0.248), vec2(0.103, -0.424), vec2(-0.305, 0.449),
        vec2(0.545, -0.102), vec2(-0.552, -0.420), vec2(0.670, 0.471), vec2(-0.783, 0.297),
        vec2(0.420, -0.759), vec2(-0.094, 0.900), vec2(-0.265, -0.852), vec2(0.938, -0.289)
    );
    vec3 visibility = vec3(0.0);
    for (int i = 0; i < 12; ++i) {
        ivec2 pixel = base + clamp(ivec2(p + spread * poisson[i]), ivec2(0), limit);
        if (texelFetch(ShadowAtlas, pixel, 0).r < z) continue;
        vec4 glass = filtered ? texelFetch(ShadowFilter, pixel, 0) : vec4(0.0);
        visibility += glass.a > 1.0 - z ? glass.rgb : vec3(1.0);
    }
    visibility *= 1.0 / 12.0;
    return range < 0.0 ? mix(vec3(1.0), visibility, smoothstep(0.0, 10.0, edge)) : visibility;
}

bool sampleSceneLight(int i, vec4 settings, vec3 p, vec3 n, out LightSample light) {
    vec4 position = texelFetch(SceneLights, i);
    vec3 local = p - position.xyz;
    float range = position.w;
    float squared = dot(local, local);
    float ratio = squared / (range * range);
    if (range > 0.0 && ratio >= 1.0) return false;
    vec4 emission = texelFetch(SceneLights, i + 2);
#ifndef PBR
    if (emission.w < 0.0) {
        light.direction = -local * inversesqrt(max(squared, 1e-12));
        if (dot(n, light.direction) <= 0.0) return false;
        float attenuation = (1.0 - ratio * ratio) / max(-emission.w, squared);
        light.radiance = emission.rgb * attenuation;
        light.visibility = 1.0;
        light.celestial = false;
        return true;
    }
#endif
    vec4 axis = texelFetch(SceneLights, i + 1);
    vec4 shape = texelFetch(SceneLights, i + 3);
    light.celestial = axis.w < -2.5;
#ifdef PACK_SHADOWS
    if (light.celestial) return false;
#endif
    light.radiance = emission.rgb;
    light.angularRadius = shape.y;
    int tile = int(shape.x);
    if (range < 0.0) {
        light.direction = axis.xyz;
        if (light.celestial) {
            if (skyExposure <= 0.0) return false;
            light.radiance *= skyExposure * skyExposure;
        }
    } else {
        float inverseDistance = inversesqrt(max(squared, 1e-12));
        light.direction = -local * inverseDistance;
        light.angularRadius *= inverseDistance;
        float attenuation = (1.0 - ratio * ratio) / max(max(1e-6, shape.y * shape.y), squared);
        if (emission.w > 0.0) {
            float cone = (dot(light.direction, axis.xyz) - axis.w) * emission.w;
            if (cone <= 0.0) return false;
            attenuation *= min(cone * cone, 1.0);
        }
        light.radiance *= attenuation;
    }
#ifndef PBR
    if (dot(n, light.direction) <= 0.0) return false;
#endif
    vec3 through = tile < 0 ? vec3(1.0) : shadowVisibility(settings, tile, local, n, light.direction, axis.xyz, range, shape);
#ifdef RECEIVER
    light.transmittance = through;
    if (!light.celestial)
#endif
    light.radiance *= through;
    light.visibility = any(greaterThan(through, vec3(0.0))) ? 1.0 : 0.0;
#ifdef RECEIVER
    if (light.celestial) light.visibility = 1.0;
#endif
#ifdef WORLD_BLOCKS
    if (tile >= 0 && light.visibility > 0.0) {
        float distance = range < 0.0 ? 24.0 : length(local);
        vec3 facing = dot(n, light.direction) < 0.0 ? -n : n;
        light.visibility *= blockVisibility(p, facing, light.direction, distance);
    }
#endif
    return true;
}

#ifndef PBR
vec3 diffuseIrradiance(vec3 p, vec3 n) {
    vec4 settings = texelFetch(SceneLights, 0);
    vec3 sum = vec3(0.0);
    ivec4 span = lightRange(SceneLights, settings.x, p);
    for (int slot = 0; slot < span.x; ++slot) {
        int i = lightRecord(SceneLights, span, slot);
        LightSample light;
        if (sampleSceneLight(i, settings, p, n, light))
            sum += max(dot(n, light.direction), 0.0) * light.radiance * light.visibility;
    }
    return sum;
}
#endif

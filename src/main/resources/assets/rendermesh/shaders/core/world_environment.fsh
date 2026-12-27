#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:color_space.glsl>
#include <rendermesh:environment_uv.glsl>

uniform sampler2D Clouds;
uniform sampler2D SunSprite;
uniform sampler2D MoonSprite;
layout(std140) uniform WorldSky {
    vec4 Sky;
    vec4 Horizon;
    vec4 Sun;
    vec4 Moon;
    vec4 Twilight;
    vec4 CloudColor;
    vec4 CloudLayer;
    vec4 Probe;
};
layout(location = 0) out vec4 radiance;

vec3 celestial(sampler2D sprite, vec4 source, vec3 dir, float extent) {
    float facing = dot(dir, source.xyz);
    if (source.w <= 0.0 || facing <= 0.0) return vec3(0.0);
    vec2 uv = vec2(dir.z, dot(dir.xy, vec2(-source.y, source.x))) / (2.0 * extent * facing) + 0.5;
    if (any(notEqual(clamp(uv, 0.0, 1.0), uv))) return vec3(0.0);
    vec4 texel = textureLod(sprite, uv, 0.0);
    return toLinear(texel.rgb) * (source.w * texel.a);
}

vec3 skyLight(vec3 dir) {
    vec3 highlight = vec3(0.0);
    float altitude = max(0.0, dir.y);
    float vertical = smoothstep(-0.03, 0.48, altitude);
    vec3 horizonColor = mix(Horizon.rgb, Sky.rgb, Horizon.w);
    float twilight = Twilight.w * max(0.0, dir.x * sign(Sun.x));
    vec3 fog = mix(Horizon.rgb, Twilight.rgb, twilight);
    vec3 color = toLinear(mix(mix(fog, Sky.rgb, Horizon.w), Sky.rgb, vertical));
    if (Sky.w > 0.5) {
        float facing = max(dot(dir, Sun.xyz), 0.0);
        vec3 sunlight = mix(vec3(1.0, 0.92, 0.79), toLinear(Twilight.rgb), Twilight.w);
        color += sunlight * (0.05 * Sun.w * pow(facing, 8.0));
        highlight = sunlight * celestial(SunSprite, Sun, dir, 0.3) * 4.0
                  + celestial(MoonSprite, Moon, dir, 0.2) * 6.0;
        if (CloudColor.w > 0.0 && abs(dir.y) > 0.001) {
            float height = CloudLayer.z + (dir.y > 0.0 ? 0.0 : 4.0);
            float t = height / dir.y;
            if (t > 0.0 && t < CloudLayer.w) {
                vec2 cells = (CloudLayer.xy + dir.xz * t) / 12.0;
                vec2 uv = cells / vec2(textureSize(Clouds, 0));
                vec4 texel = textureLod(Clouds, uv, 0.0);
                float coverage = texel.a * CloudColor.a * (1.0 - smoothstep(0.72, 1.0, t / CloudLayer.w));
                vec3 cloud = toLinear(CloudColor.rgb * texel.rgb) * (dir.y > 0.0 ? 0.7 : 1.0);
                color = mix(color, cloud, coverage);
                highlight *= 1.0 - coverage;
            }
        }
    }
    vec3 ground = toLinear(horizonColor) * mix(0.13, 0.55, pow(max(0.0, 1.0 + min(0.0, dir.y)), 4.0));
    float horizon = smoothstep(-0.09, 0.01, dir.y);
    highlight *= horizon;
    return mix(ground, color, horizon) + highlight;
}

void main() {
    vec2 uv = gl_FragCoord.xy * Probe.xy;
    float theta = uv.y * ENV_PI;
    float phi = (uv.x - 0.5) * (2.0 * ENV_PI);
    vec3 dir = vec3(sin(theta) * cos(phi), cos(theta), sin(theta) * sin(phi));
    radiance = vec4(skyLight(dir), 1.0);
}

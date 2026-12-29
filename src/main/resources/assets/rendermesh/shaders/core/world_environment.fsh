#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:color_space.glsl>
#include <rendermesh:environment_uv.glsl>

uniform sampler2D Clouds;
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

vec3 skyLight(vec3 dir) {
    vec3 zenith = toLinear(Sky.rgb);
    vec3 sunset = toLinear(Twilight.rgb);
    vec3 horizon = mix(toLinear(Horizon.rgb), zenith, Horizon.w);
    float vertical = smoothstep(-0.03, 0.48, dir.y);
    float twilight = Twilight.w * max(0.0, dir.x * sign(Sun.x));
    vec3 fog = mix(horizon, sunset, twilight * (1.0 - Horizon.w));
    vec3 color = mix(fog, zenith, vertical);
    if (Sky.w > 0.5) {
        float solar = max(dot(dir, Sun.xyz), 0.0);
        float lunar = max(dot(dir, Moon.xyz), 0.0);
        vec3 sunColor = mix(vec3(1.0, 0.92, 0.79), sunset, Twilight.w);
        color += sunColor * (0.05 * Sun.w * pow(solar, 8.0));
        color += vec3(0.46, 0.62, 1.0) * (0.05 * Moon.w * pow(lunar, 8.0));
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
            }
        }
    }
    float slope = clamp(1.0 + dir.y, 0.0, 1.0);
    vec3 ground = horizon * mix(0.13, 0.55, slope * slope * slope * slope);
    return mix(ground, color, smoothstep(-0.09, 0.01, dir.y));
}

void main() {
    vec2 uv = gl_FragCoord.xy * Probe.xy;
    float theta = uv.y * ENV_PI;
    float phi = (uv.x - 0.5) * (2.0 * ENV_PI);
    vec3 dir = vec3(sin(theta) * cos(phi), cos(theta), sin(theta) * sin(phi));
    radiance = vec4(skyLight(dir), 1.0);
}

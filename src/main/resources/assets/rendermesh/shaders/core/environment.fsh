#version 330
#extension GL_ARB_separate_shader_objects : require

#include <rendermesh:environment_uv.glsl>

layout(location = 0) out vec4 result;
layout(push_constant) uniform FilterSettings {
    vec2 inverseSize;
    float roughness;
    float texelAngle;
};

vec2 hammersley(uint i) {
    uint reverse = (i << 16u) | (i >> 16u);
    reverse = ((reverse & 0x55555555u) << 1u) | ((reverse & 0xAAAAAAAAu) >> 1u);
    reverse = ((reverse & 0x33333333u) << 2u) | ((reverse & 0xCCCCCCCCu) >> 2u);
    reverse = ((reverse & 0x0F0F0F0Fu) << 4u) | ((reverse & 0xF0F0F0F0u) >> 4u);
    reverse = ((reverse & 0x00FF00FFu) << 8u) | ((reverse & 0xFF00FF00u) >> 8u);
    return vec2((float(i) + 0.5) / float(SAMPLES), float(reverse) * (1.0 / 4294967296.0) + 0.5 / float(SAMPLES));
}

vec3 hemisphere(vec2 xi, float alpha2) {
    float angle = xi.x * (2.0 * ENV_PI);
    float cosine = sqrt((1.0 - xi.y) / (1.0 + (alpha2 - 1.0) * xi.y));
    return vec3(vec2(cos(angle), sin(angle)) * sqrt(max(0.0, 1.0 - cosine * cosine)), cosine);
}

#ifdef INTEGRATE_BRDF
void main() {
    vec2 uv = gl_FragCoord.xy * inverseSize;
    float nv = uv.x;
    float alpha2 = uv.y * uv.y * uv.y * uv.y;
    vec3 v = vec3(sqrt(1.0 - nv * nv), 0.0, nv);
    vec2 sum = vec2(0.0);
    float viewWeight = sqrt(nv * nv * (1.0 - alpha2) + alpha2);
    for (uint i = 0u; i < uint(SAMPLES); ++i) {
        vec3 h = hemisphere(hammersley(i), alpha2);
        float vh = max(0.0, dot(v, h));
        float nl = 2.0 * vh * h.z - nv;
        if (nl <= 0.0) continue;
        float lightWeight = sqrt(nl * nl * (1.0 - alpha2) + alpha2);
        float visibility = 2.0 * vh * nl / (h.z * (nl * viewWeight + nv * lightWeight));
        float edge = pow(1.0 - min(vh, 1.0), 5.0);
        sum += vec2(1.0 - edge, edge) * visibility;
    }
    result = vec4(sum / float(SAMPLES), 0.0, 1.0);
}
#else
uniform sampler2D Sampler0;

void main() {
    vec2 uv = gl_FragCoord.xy * inverseSize;
#ifdef CHARLIE
    float band = floor(uv.y * 4.0);
    float width = max(0.045, band / 3.0);
    float power = 1.0 + 0.5 / (width * width);
    uv.y = fract(uv.y * 4.0);
#endif
    float theta = uv.y * ENV_PI;
    float phi = (uv.x - 0.5) * (2.0 * ENV_PI);
    vec3 n = vec3(sin(theta) * cos(phi), cos(theta), sin(theta) * sin(phi));
    vec3 t = vec3(-sin(phi), 0.0, cos(phi));
    mat3 basis = mat3(t, cross(n, t), n);
#if !defined(IRRADIANCE) && !defined(CHARLIE)
    if (roughness == 0.0) {
        vec2 footprint = inverseSize * vec2(textureSize(Sampler0, 0));
        float lod = log2(max(1.0, max(footprint.x, footprint.y)));
        result = clamp(textureLod(Sampler0, uv, lod), 0.0, 65504.0);
        return;
    }
    float alpha2 = roughness * roughness * roughness * roughness;
#endif
    vec4 sum = vec4(0.0);
    for (uint i = 0u; i < uint(SAMPLES); ++i) {
#ifdef CHARLIE
        vec2 samplePoint = hammersley(i);
        float angle = samplePoint.y * (2.0 * ENV_PI);
        float radius = pow(samplePoint.x, 1.0 / power);
        float weight = 1.0 - radius;
        vec3 sampleDir = vec3(vec2(cos(angle), sin(angle)) * sqrt(1.0 - weight * weight), weight);
        float pdf = power * samplePoint.x / (2.0 * ENV_PI * radius);
#elif defined(IRRADIANCE)
        vec3 sampleDir = hemisphere(hammersley(i), 1.0);
        float weight = 1.0;
        float pdf = sampleDir.z / ENV_PI;
#else
        vec2 point = hammersley(i);
        point.y /= 1.0 + alpha2;
        vec3 h = hemisphere(point, alpha2);
        vec3 sampleDir = 2.0 * h.z * h - vec3(0.0, 0.0, 1.0);
        float weight = sampleDir.z;
        float divisor = h.z * h.z * (alpha2 - 1.0) + 1.0;
        float pdf = (1.0 + alpha2) * alpha2 / (4.0 * ENV_PI * divisor * divisor);
#endif
        vec3 dir = basis * sampleDir;
        float longitudinalScale = max(length(dir.xz), 0.5);
        float solidAngle = texelAngle * longitudinalScale;
        float lod = max(-0.5 * log2(float(SAMPLES) * pdf * solidAngle), 0.0);
        sum += vec4(textureLod(Sampler0, environmentUv(dir), lod).rgb, 1.0) * weight;
    }
    result = vec4(clamp(sum.rgb / max(sum.a, 1e-6), 0.0, 65504.0), 1.0);
}
#endif

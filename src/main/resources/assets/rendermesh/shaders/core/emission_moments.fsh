#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
layout(location = 0) out vec4 result;

vec3 localPosition(int face, vec3 projected) {
    float s = (face & 1) == 0 ? 1.0 : -1.0;
    if (face < 2) return vec3(s * projected.z, projected.y, -s * projected.x);
    if (face < 4) return vec3(-s * projected.x, s * projected.z, projected.y);
    return vec3(s * projected.x, projected.y, s * projected.z);
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    ivec2 base = pixel * BLOCK;
    vec4 sum = vec4(0.0);
#ifndef INTEGRATE
    const int size = BLOCK * BLOCK;
    int face = pixel.x / (2 * BLOCK);
    bool position = ((pixel.x / BLOCK) & 1) != 0;
    base.x = (pixel.x % BLOCK) * BLOCK + face * size;
#endif
    for (int y = 0; y < BLOCK; ++y) {
        for (int x = 0; x < BLOCK; ++x) {
            ivec2 texel = base + ivec2(x, y);
            vec4 source = texelFetch(Sampler0, texel, 0);
#ifdef INTEGRATE
            sum += source;
#else
            float intensity = dot(source.rgb, vec3(0.2126, 0.7152, 0.0722));
            if (intensity <= 0.0) continue;
            if (position) {
                vec2 st = (vec2(texel.x % size, texel.y) + 0.5) * (2.0 / float(size)) - 1.0;
                sum += vec4(st, 1.0 - 2.0 * source.a, 1.0) * intensity;
            } else {
                sum += vec4(source.rgb, 1.0);
            }
#endif
        }
    }
    result = sum * (1.0 / float(BLOCK * BLOCK));
#ifdef INTEGRATE
    if ((pixel.x & 1) != 0) result.xyz = localPosition(pixel.x / 2, sum.xyz / max(sum.w, 1e-20));
    else result *= 4.0;
#endif
}

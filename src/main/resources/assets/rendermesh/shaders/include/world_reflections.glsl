layout(std140) uniform ReflectionCamera {
    mat4 PreviousClip;
    vec4 PreviousOrigin;
};
uniform sampler2D WorldFrame;

vec4 reflectionSample(vec2 uv, float depth, float tolerance) {
    ivec2 size = textureSize(WorldFrame, 0);
    vec2 st = uv * vec2(size) - 0.5;
    ivec2 base = ivec2(floor(st));
    vec2 f = fract(st);
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 4; ++i) {
        ivec2 corner = ivec2(i, i >> 1) & 1;
        ivec2 pixel = clamp(base + corner, ivec2(0), size - 1);
        vec4 sampleValue = texelFetch(WorldFrame, pixel, 0);
        if (sampleValue.a <= 0.0) continue;
        vec2 w = mix(1.0 - f, f, vec2(corner));
        float gap = abs(sampleValue.a - depth);
        float weight = w.x * w.y * (1.0 - smoothstep(tolerance * 0.25, tolerance, gap));
        sum += vec4(sampleValue.rgb, 1.0) * weight;
    }
    return sum;
}

vec3 reflectWorld(vec3 p, vec3 n, vec3 ray, float roughness, vec3 environment) {
    if (PreviousOrigin.w <= 0.0 || roughness >= 0.52 || dot(n, ray) <= 0.0) return environment;
    vec3 origin = p + PreviousOrigin.xyz + max(0.004, 0.001 * length(p)) * n;
    vec4 start = PreviousClip * vec4(origin, 1.0);
    if (start.w <= 0.005) return environment;
    vec4 delta = PreviousClip * vec4(ray, 0.0);
    vec2 size = vec2(textureSize(WorldFrame, 0));
    float stride = clamp(0.012 * start.w, 0.015, 0.35);
    float t = stride;
    float last = 0.0;
    float depth = 0.0;
    vec2 uv;
    float high;
    bool hit = false;
    for (int stepIndex = 0; stepIndex < 24; ++stepIndex) {
        vec4 clip = start + delta * t;
        if (clip.w <= 0.005 || max(abs(clip.x), abs(clip.y)) >= clip.w) break;
        uv = clip.xy / clip.w * 0.5 + 0.5;
        depth = textureLod(WorldFrame, uv, 0.0).a;
        high = length(origin + t * ray) - depth;
        if (depth > 0.0 && high >= 0.0 &&
            abs(texelFetch(WorldFrame, min(ivec2(uv * size), ivec2(size) - 1), 0).a - depth) <= depth * 0.25) {
            hit = true;
            break;
        }
        last = t;
        t += stride;
        stride *= 1.24;
    }
    if (!hit) return environment;
    float low = 0.0;
    for (int j = 0; j < 5; ++j) {
        float mid = 0.5 * (last + t);
        vec4 probe = start + delta * mid;
        vec2 sampleUv = probe.xy / probe.w * 0.5 + 0.5;
        float testDepth = textureLod(WorldFrame, sampleUv, 0.0).a;
        float gap = length(origin + mid * ray) - testDepth;
        if (testDepth > 0.0 && gap >= 0.0) {
            high = gap;
            t = mid;
            depth = testDepth;
            uv = sampleUv;
        } else {
            low = max(0.0, -gap);
            last = mid;
        }
    }
    if (low > 0.0) {
        t = mix(last, t, low / (low + high));
        vec4 point = start + delta * t;
        uv = point.xy / point.w * 0.5 + 0.5;
        depth = textureLod(WorldFrame, uv, 0.0).a;
    }
    float expected = length(origin + t * ray);
    float tolerance = max(0.035, clamp(12.0 / size.y, 0.012, 0.06) * expected);
    float error = abs(expected - depth);
    if (error >= tolerance) return environment;
    float edge = 0.5 - max(abs(uv.x - 0.5), abs(uv.y - 0.5));
    float fade = smoothstep(0.0, 0.15, edge) * (1.0 - smoothstep(0.18, 0.52, roughness));
    fade *= (1.0 - smoothstep(5.0, 11.0, t / start.w)) * PreviousOrigin.w;
    fade *= 1.0 - smoothstep(0.25 * tolerance, tolerance, error);
    vec4 sampleValue = reflectionSample(uv, expected, tolerance);
    float radius = roughness * roughness * 0.25 * t / max(expected, 0.01);
    if (radius * size.y > 0.5) {
        float spread = smoothstep(0.5, 1.5, radius * size.y);
        vec4 blur = vec4(0.0);
        for (int i = 0; i < 4; ++i) {
            vec2 offset = vec2(ivec2(i, i >> 1) & 1) - 0.5;
            blur += reflectionSample(uv + radius * offset, expected, tolerance + radius * expected);
        }
        sampleValue = mix(sampleValue, blur * 0.25, spread);
    }
    return mix(environment, sampleValue.rgb / max(0.0001, sampleValue.a), fade * min(1.0, sampleValue.a));
}

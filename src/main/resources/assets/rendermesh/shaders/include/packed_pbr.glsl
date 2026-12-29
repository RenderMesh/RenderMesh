#if defined(LAB_PBR) && defined(PROPERTIES_MAP)
vec3 conductor(int id) {
    const vec3 f0[8] = vec3[8](
        vec3(0.531229, 0.512357, 0.495829),
        vec3(0.944230, 0.776102, 0.373402),
        vec3(0.912298, 0.913851, 0.919681),
        vec3(0.555597, 0.554537, 0.554779),
        vec3(0.925952, 0.720902, 0.504154),
        vec3(0.632484, 0.625937, 0.641479),
        vec3(0.678849, 0.642401, 0.588410),
        vec3(0.962000, 0.949468, 0.922116)
    );
    return id >= 230 && id <= 237 ? f0[id - 230] : vec3(1.0);
}
#endif

#ifdef PARALLAX
mat3 reliefFrame;
vec2 reliefDx;
vec2 reliefDy;
vec2 reliefUv;
float reliefDepth;

float depthAt(vec2 st) {
    return 1.0 - textureGrad(NormalMap, st, reliefDx, reliefDy).a;
}

vec2 parallaxOffset(vec2 st, vec3 eye) {
    reliefDepth = 0.0;
    reliefDx = dFdx(st);
    reliefDy = dFdy(st);
    vec3 dx = dFdx(relativePosition);
    vec3 dy = dFdy(relativePosition);
    float det = reliefDx.x * reliefDy.y - reliefDy.x * reliefDx.y;
    vec3 t = (dx * reliefDy.y - dy * reliefDx.y) * sign(det);
    vec3 b = (dy * reliefDx.x - dx * reliefDy.x) * sign(det);
    vec3 n = cross(t, b);
    if (dot(n, n) < 1e-30) return vec2(0.0);
    n = normalize(n);
    reliefFrame = transpose(mat3(normalize(t), normalize(b), dot(n, eye) < 0.0 ? -n : n));
    vec3 view = reliefFrame * eye;
    vec2 slope = -view.xy * (Factors.y / max(0.1, view.z));
    float gap = depthAt(st);
    int steps = int(clamp(ceil(length(slope * vec2(textureSize(NormalMap, 0)))), 8.0, 32.0));
    float stride = 1.0 / float(steps);
    for (int i = 0; i < steps && gap > 0.0; ++i) {
        float level = float(i + 1) * stride;
        float next = depthAt(st + slope * level) - level;
        if (next <= 0.0) {
            reliefDepth = level + stride * next / (gap - next);
            break;
        }
        gap = next;
    }
    reliefUv = st + slope * reliefDepth;
    return slope * reliefDepth;
}

float parallaxVisibility(vec3 light) {
    if (reliefDepth <= 0.0) return 1.0;
    vec3 ray = reliefFrame * light;
    if (ray.z <= 0.0) return 1.0;
    vec2 slope = ray.xy * (Factors.y * reliefDepth / max(ray.z, 0.1));
    if (dot(slope, slope) < 1e-12) return 1.0;
    float obstruction = 0.0;
    for (int i = 1; i <= 10; ++i) {
        float stepSize = float(i) / 11.0;
        float height = reliefDepth * (1.0 - stepSize) - depthAt(reliefUv + slope * stepSize);
        obstruction = max(obstruction, height / stepSize);
        if (obstruction > 0.1) return 0.0;
    }
    return 1.0 - smoothstep(0.01, 0.1, obstruction);
}
#endif

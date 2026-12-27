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
vec2 parallaxOffset(vec2 st) {
    vec3 dx = dFdx(relativePosition);
    vec3 dy = dFdy(relativePosition);
    vec2 du = dFdx(st);
    vec2 dv = dFdy(st);
    float det = du.x * dv.y - dv.x * du.y;
    vec3 t = (dx * dv.y - dy * du.y) * sign(det);
    vec3 b = (dy * du.x - dx * dv.x) * sign(det);
    vec3 n = cross(dx, dy);
    float distance = max(0.1 * length(relativePosition),
        abs(dot(relativePosition, n)) * inversesqrt(max(1e-20, dot(n, n))));
    vec2 view = vec2(dot(t, relativePosition), dot(b, relativePosition));
    view *= inversesqrt(max(vec2(1e-20), vec2(dot(t, t), dot(b, b))));
    float depth = 1.0 - texture(NormalMap, st).a;
    return view * (depth * Factors.y / max(distance, 1e-6));
}
#endif

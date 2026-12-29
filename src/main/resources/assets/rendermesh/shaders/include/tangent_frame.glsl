#if defined(NORMAL_MAP) || defined(COAT_NORMAL_MAP) || defined(ANISOTROPY) || defined(BENT_NORMAL_MAP)
#ifdef TANGENTS
layout(location = 6) in vec4 worldTangent;
#endif

mat3 tangentFrame(vec3 n, vec2 st) {
#ifdef TANGENTS
    vec3 tangent = worldTangent.xyz - n * dot(n, worldTangent.xyz);
    if (abs(worldTangent.w) > 0.5 && dot(tangent, tangent) > 1e-20) {
        tangent = normalize(tangent);
        vec3 bitangent = cross(n, tangent) * sign(worldTangent.w);
        return mat3(gl_FrontFacing ? tangent : -tangent, bitangent, n);
    }
#endif
    vec3 dx = dFdx(relativePosition);
    vec3 dy = dFdy(relativePosition);
    vec2 du = dFdx(st);
    vec2 dv = dFdy(st);
    float det = du.x * dv.y - dv.x * du.y;
    vec3 t = (dx * dv.y - dy * du.y) * sign(det);
    t -= n * dot(n, t);
    if (dot(t, t) < 1e-20) return mat3(vec3(0.0), vec3(0.0), n);
    t = normalize(t);
    vec3 b = cross(n, t);
    b *= sign(dot(b, dy * du.x - dx * dv.x) * det);
    return mat3(t, b, n);
}

vec3 mappedNormal(vec3 n, vec2 st, vec3 local, float scale) {
    local.xy *= scale;
    mat3 basis = tangentFrame(n, st);
    vec3 result = basis * local;
    return dot(result, result) < 1e-20 || dot(basis[0], basis[0]) == 0.0 ? n : normalize(result);
}
#endif

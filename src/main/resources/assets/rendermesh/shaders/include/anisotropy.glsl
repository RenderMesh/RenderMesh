vec3 stretchDirection;
vec3 crossDirection;
vec2 directionAlpha;

void prepareAnisotropy(vec3 n, float alpha) {
    vec2 st = vec2(0.0);
    vec2 direction = Anisotropy.yz;
    float strength = Anisotropy.x;
#ifdef ANISOTROPY_MAP
    st = mapUv(ANISOTROPY_MAP);
    vec3 control = texture(AnisotropyMap, st).rgb;
    vec2 xy = control.xy * 2.0 - 1.0;
    direction = mat2(direction, vec2(-direction.y, direction.x)) * xy;
    strength *= control.z;
#endif
#ifdef NORMAL_MAP
    st = mapUv(NORMAL_MAP);
#endif
    mat3 basis = tangentFrame(n, st);
    vec3 axis = direction.x * basis[0] + direction.y * basis[1];
    float squared = dot(axis, axis);
    if (squared < 1e-20) strength = 0.0;
    stretchDirection = axis * inversesqrt(max(1e-20, squared));
    crossDirection = cross(n, stretchDirection);
    directionAlpha = vec2(mix(alpha, 1.0, strength * strength), alpha);
}

vec2 anisotropicComponents(vec3 vector) {
    return vec2(dot(stretchDirection, vector), dot(crossDirection, vector));
}

float anisotropicGgx(vec3 v, vec3 l, vec3 h, float nv, float nl, float nh) {
    vec2 slope = anisotropicComponents(h) / directionAlpha;
    float d = dot(slope, slope) + nh * nh;
    if (d < 1e-12) return 0.0;
    float distribution = 1.0 / (directionAlpha.x * directionAlpha.y * d * d);
    float gv = nl * length(vec3(anisotropicComponents(v) * directionAlpha, nv));
    float gl = nv * length(vec3(anisotropicComponents(l) * directionAlpha, nl));
    return distribution * (0.5 / (gv + gl));
}

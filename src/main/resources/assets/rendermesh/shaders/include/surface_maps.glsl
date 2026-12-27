#ifdef PARALLAX
vec2 uvShift;
#endif
#ifdef SURFACE_MAPS
vec2 mapUv(int index, vec2 uv) {
    vec4 x = UvRows[index * 2];
    vec3 st = vec3(uv, 1.0);
    vec2 value = vec2(dot(x.xyz, st), dot(UvRows[index * 2 + 1].xyz, st));
#ifdef PARALLAX
    value += uvShift;
#endif
    return value;
}

vec2 mapUv(int index) {
    return mapUv(index, UvRows[index * 2].w == 0.0 ? coordinates.xy : coordinates.zw);
}
#endif

#ifdef NORMAL_MAP
uniform sampler2D NormalMap;
#endif

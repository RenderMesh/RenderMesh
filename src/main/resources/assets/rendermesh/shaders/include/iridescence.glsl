vec2 filmParameters() {
    vec2 levels = vec2(1.0);
#ifdef FILM_MAP
    levels = layerTexel(FilmMap, FILM_MAP).rg;
#endif
#ifdef FILM_STRENGTH_MAP
    levels.r = layerTexel(FilmStrengthMap, FILM_STRENGTH_MAP).r;
#endif
#ifdef FILM_THICKNESS_MAP
    levels.g = layerTexel(FilmThicknessMap, FILM_THICKNESS_MAP).g;
#endif
    float thickness = mix(Film.z, Film.w, levels.g);
    return vec2(thickness > 0.0 ? levels.r * Film.x : 0.0, thickness);
}

vec3 spectralColor(vec4 bands) {
    vec3 xyz = bands.xyz + vec3(bands.w, 0.0, 0.0);
    return vec3(dot(xyz, vec3(3.2404542, -1.5371385, -0.4985314)),
                dot(xyz, vec3(-0.9692660, 1.8760108, 0.0415560)),
                dot(xyz, vec3(0.0556434, -0.2040259, 1.0572252)));
}

vec3 thinFilm(vec3 substrate, float nv, float thickness) {
    float eta = mix(1.0, Film.y, smoothstep(0.0, 0.03, thickness));
    float cosine = sqrt(max(0.0, 1.0 - (1.0 - nv * nv) / (eta * eta)));
    float outer = (eta - 1.0) / (eta + 1.0);
    vec3 base = sqrt(clamp(substrate, 0.0, 0.9999));
    vec3 inner = (base - outer) / (1.0 - base * outer);
    float front = mix(outer * outer, 1.0, pow(1.0 - nv, 5.0));
    vec3 rear = mix(inner * inner, vec3(1.0), pow(1.0 - cosine, 5.0));
    vec3 bounce = clamp(front * rear, 1e-5, 0.9999);
    float through = 1.0 - front;
    vec3 reflected = through * through * rear / (1.0 - bounce);
    float phase = min(100.0, (0.0125663706 * thickness * cosine) * eta);
    vec4 wave = cos(phase * vec4(1.6810, 1.7953, 2.2084, 2.2399));
    vec4 spread = exp2((-phase * phase) * vec4(0.0062436956, 0.0134237003, 0.0095392439, 0.0065328117));
    const vec4 gain = vec4(0.8465900, 1.0002219, 1.0011225, 0.1538683);
    vec3 polarity = mix(vec3(-1.0), vec3(1.0), lessThan(base, vec3(outer)));
    vec3 first = spectralColor(gain * spread * wave * polarity.xyzx);
    spread *= spread;
    vec3 second = spectralColor(gain * spread * spread * (2.0 * wave * wave - 1.0));
    vec3 interference = first * sqrt(bounce) + second * bounce;
    return clamp(front + reflected + 2.0 * (reflected - through) * interference, 0.0, 1.0);
}

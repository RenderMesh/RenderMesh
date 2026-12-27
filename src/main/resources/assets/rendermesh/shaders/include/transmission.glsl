#ifdef VOLUME
layout(location = 10) flat in mat3 objectFromWorld;

float volumeDistance(vec3 ray, float thickness) {
    vec3 local = objectFromWorld * ray;
    float scale = dot(local, local);
    return scale > 1e-30 ? min(1e30, thickness * inversesqrt(scale)) : 0.0;
}
#endif

#ifdef SCENE_COLOR
uniform sampler2D SceneColor;

#ifdef VOLUME
vec3 traceVolume(vec3 n, vec3 v, float ior, float thickness, float lod, vec2 uv, vec4 entry, vec2 axis) {
    vec3 ray = refract(-v, n, 1.0 / max(1.0, ior));
    float travel = volumeDistance(ray, thickness);
    vec4 delta = ProjMat * vec4(mat3(ModelViewMat) * (ray * travel), 0.0);
    vec2 shift = (delta.xy - entry.xy * delta.w) / max(1e-6, entry.w + delta.w);
    vec2 exitUv = clamp(uv + axis * shift, 0.0, 1.0);
    return toLinear(textureLod(SceneColor, exitUv, lod).rgb) * attenuation(travel);
}
#endif

vec3 sceneTransmission(vec3 n, vec3 v, float thickness, float roughness) {
    ivec2 size = textureSize(SceneColor, 0);
    vec2 uv = gl_FragCoord.xy / vec2(size);
    float levels = float(findMSB(max(size.x, size.y)));
#ifdef TRANSMITTANCE_MAP
#ifdef PROPERTIES_MAP
    float lod = roughness * levels;
#else
    float lod = 0.0;
#endif
#else
    float lod = min(Factors.y, roughness) * clamp(2.0 * (Optical.y - 1.0), 0.0, 1.0) * levels;
#endif
#ifdef VOLUME
    vec4 entry = ProjMat * (ModelViewMat * vec4(relativePosition, 1.0));
    entry.xy /= max(1e-6, entry.w);
    vec2 axis = 0.5 * sign(vec2(dFdx(entry.x), dFdy(entry.y)));
#ifdef DISPERSION
    return vec3(traceVolume(n, v, Optical.y - Optical.z, thickness, lod, uv, entry, axis).r,
                traceVolume(n, v, Optical.y, thickness, lod, uv, entry, axis).g,
                traceVolume(n, v, Optical.y + Optical.z, thickness, lod, uv, entry, axis).b);
#else
    return traceVolume(n, v, Optical.y, thickness, lod, uv, entry, axis);
#endif
#else
    return toLinear(textureLod(SceneColor, uv, lod).rgb);
#endif
}
#elif defined(TRANSMISSION)
float transmittedCoverage;
#endif

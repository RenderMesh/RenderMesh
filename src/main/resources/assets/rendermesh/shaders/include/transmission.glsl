#ifdef VOLUME
layout(location = 10) flat in mat3 objectFromWorld;

#ifdef DISPERSION
vec3 spectralIor() {
    const vec3 wavelengths = vec3(700.0, 546.1, 435.8);
    const float f = 486.13;
    const float d = 587.56;
    const float c = 656.27;
    const vec3 shift = (1.0 / (wavelengths * wavelengths) - 1.0 / (d * d)) / (1.0 / (f * f) - 1.0 / (c * c));
    return max(vec3(1.0), Optical.y + (2.0 * Optical.z) * shift);
}

vec3 dispersedRadiance(vec3 red, vec3 green, vec3 blue) {
    vec3 bands = vec3(dot(red, vec3(0.92188175, 0.17660229, -0.09848404)),
                      dot(green, vec3(0.08959807, 0.81910829, 0.09129364)),
                      dot(blue, vec3(0.01706821, 0.10266831, 0.88026348)));
    const mat3 cieToLinearRgb = mat3(1.10698068, -0.12025794, -0.00743811,
                                   -0.25753979,  1.26489707, -0.14253584,
                                    0.15055910, -0.14463913,  1.14997396);
    return max(vec3(0.0), cieToLinearRgb * bands);
}

vec3 spectralReflectance(vec3 original) {
    if (Optical.y <= 1.0 || Optical.z == 0.0) return original;
    vec3 index = spectralIor();
    vec3 ratio = (index - 1.0) / (index + 1.0);
    float base = (Optical.y - 1.0) / (Optical.y + 1.0);
    return original * (ratio * ratio / (base * base));
}
#endif

float volumeDistance(vec3 ray, float thickness) {
    vec3 local = VolumeInverse * (objectFromWorld * ray);
    float scale = dot(local, local);
    return scale > 1e-30 ? min(1e30, thickness * inversesqrt(scale)) : 0.0;
}
#endif

#ifdef SCENE_COLOR
uniform sampler2D SceneColor;

vec3 backgroundLight(vec2 uv, float lod) {
    vec3 sampleRgb = textureLod(SceneColor, uv, lod).rgb;
#ifdef PACK_SCENE
    return sampleRgb;
#else
    return toLinear(sampleRgb);
#endif
}
#if defined(REFRACTION_FRONT) || defined(REFRACTION_MIDDLE) || defined(REFRACTION_BACK)
uniform sampler2D LayerDepth;
#ifdef REFRACTION_MIDDLE
uniform sampler2D CloserDepth;
#endif
#endif

#ifdef VOLUME
#ifdef IMAGE_BASED_LIGHTING
vec3 transmissionEnvironment(vec3 ray, float roughness);
#endif

vec3 traceVolume(vec3 n, vec3 v, float ior, float thickness, float roughness, vec2 uv, vec4 entry, vec2 axis) {
    vec3 ray = refract(-v, n, 1.0 / max(1.0, ior));
    float travel = volumeDistance(ray, thickness);
    vec4 delta = ProjMat * vec4(mat3(ModelViewMat) * (ray * travel), 0.0);
    float exitW = entry.w + delta.w;
    vec2 shift = axis * (delta.xy - entry.xy * delta.w) / max(1e-6, exitW);
    vec2 exitUv = uv + shift;
    ivec2 size = textureSize(SceneColor, 0);
    float blur = roughness * clamp(2.0 * (ior - 1.0), 0.0, 1.0);
    float lod = blur * floor(log2(float(max(size.x, size.y))));
    vec3 light = backgroundLight(clamp(exitUv, 0.0, 1.0), lod);
    float edge = 0.5 - max(abs(exitUv.x - 0.5), abs(exitUv.y - 0.5));
    float weight = exitW > 0.0 ? smoothstep(0.0, clamp(length(shift), 1e-6, 0.03), edge) : 0.0;
    if (weight < 1.0) {
#ifdef IMAGE_BASED_LIGHTING
        vec3 fallback = transmissionEnvironment(ray, blur);
#else
        vec3 fallback = backgroundLight(uv, lod);
#endif
        light = mix(fallback, light, weight);
    }
    return light * attenuation(travel);
}
#endif

vec3 sceneTransmission(vec3 n, vec3 v, float thickness, float roughness) {
    ivec2 size = textureSize(SceneColor, 0);
    vec2 uv = gl_FragCoord.xy / vec2(size);
#ifdef VOLUME
    vec4 entry = ProjMat * (ModelViewMat * vec4(relativePosition, 1.0));
    entry.xy /= max(1e-6, entry.w);
    vec2 axis = 0.5 * sign(vec2(dFdx(entry.x), dFdy(entry.y)));
#endif
#if defined(REFRACTION_FRONT) || defined(REFRACTION_MIDDLE) || defined(REFRACTION_BACK)
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    float depth = 1.0 - gl_FragCoord.z - 1e-6;
    float split = texelFetch(LayerDepth, pixel, 0).r;
#ifdef REFRACTION_BACK
    if (depth <= split) discard;
#else
    if (depth > split) discard;
#ifdef REFRACTION_MIDDLE
    if (depth <= texelFetch(CloserDepth, pixel, 0).r) discard;
#endif
#endif
#endif
#ifdef VOLUME
    float blur = min(Factors.y, roughness);
#ifdef DISPERSION
    vec3 index = spectralIor();
    return dispersedRadiance(traceVolume(n, v, index.r, thickness, blur, uv, entry, axis),
                             traceVolume(n, v, index.g, thickness, blur, uv, entry, axis),
                             traceVolume(n, v, index.b, thickness, blur, uv, entry, axis));
#else
    return traceVolume(n, v, Optical.y, thickness, blur, uv, entry, axis);
#endif
#else
    float levels = floor(log2(float(max(size.x, size.y))));
#ifdef TRANSMITTANCE_MAP
#ifdef PROPERTIES_MAP
    float lod = roughness * levels;
#else
    float lod = 0.0;
#endif
#else
    float lod = min(Factors.y, roughness) * clamp(2.0 * (Optical.y - 1.0), 0.0, 1.0) * levels;
#endif
    return backgroundLight(uv, lod);
#endif
}
#elif defined(TRANSMISSION)
float transmittedCoverage;
#endif

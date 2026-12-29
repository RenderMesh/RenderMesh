#ifdef VOLUME
vec3 singleAlbedo(vec3 color, float g) {
    vec3 s = 4.09712 + color * 4.20863 - sqrt(9.59217 + color * (41.6808 + 17.7126 * color));
    s = mix(clamp(s, 0.0, 1.0), vec3(1.0), lessThanEqual(color, vec3(0.0)));
    return clamp((1.0 - s * s) / (1.0 - g * s * s), 0.0, 1.0);
}

void slabFlux(vec3 opticalDepth, vec3 albedo, float g, out vec3 front, out vec3 back) {
    vec3 loss = 1.0 - albedo;
    vec3 swapRate = 0.5 * (1.0 - g) * albedo;
    vec3 rate = sqrt(loss * (loss + 2.0 * swapRate));
    vec3 t = exp(-rate * opticalDepth);
    vec3 integral = mix((1.0 - t * t) / max(rate, vec3(1e-7)), 2.0 * opticalDepth,
        lessThan(rate * opticalDepth, vec3(1e-4)));
    vec3 scale = 1.0 / (1.0 + t * t + (loss + swapRate) * integral);
    front = swapRate * integral * scale;
    back = max(2.0 * t * scale - exp(-opticalDepth), vec3(0.0));
    back = mix(back, vec3(0.0), equal(albedo, vec3(0.0)));
}
#endif

void scatterLight(vec3 n, float dielectricWeight, inout vec2 optics, inout vec3 front, inout vec3 back) {
    vec4 medium = scatterProperties();
    vec3 color = medium.rgb * medium.a;
    float g = ScatterPhase.x;
    float weight = optics.x * dielectricWeight;
#ifdef VOLUME
    if (Optical.w > 0.0) {
        vec3 depth = min(vec3(1e6), -0.69314718 * Absorption * volumeDistance(n, optics.y));
        vec3 reflected;
        vec3 transmitted;
        slabFlux(depth, singleAlbedo(color, g), g, reflected, transmitted);
        front += weight * reflected;
        back += weight * transmitted;
        return;
    }
#endif
    front += weight * color * (0.5 - 0.5 * g);
    back += weight * color * (0.5 + 0.5 * g);
    optics.x *= 1.0 - medium.a;
}

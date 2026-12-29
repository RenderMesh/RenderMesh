vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), greaterThan(c, vec3(0.04045)));
}

vec3 toSrgb(vec3 c) {
    return mix(c * 12.92, 1.055 * pow(max(c, vec3(0.0)), vec3(1.0 / 2.4)) - 0.055, greaterThan(c, vec3(0.0031308)));
}

vec3 sceneTransfer(vec3 color) {
#ifdef PACK_SQUARE
    return sqrt(max(color, vec3(0.0)));
#elif defined(PACK_LINEAR)
    return max(color, vec3(0.0));
#elif defined(PACK_GAMMA)
    return pow(max(color, vec3(0.0)), vec3(1.0 / 2.2));
#else
    return toSrgb(color);
#endif
}

vec3 inverseSceneTransfer(vec3 color) {
#ifdef PACK_SQUARE
    return color * color;
#elif defined(PACK_LINEAR)
    return color;
#elif defined(PACK_GAMMA)
    return pow(max(color, vec3(0.0)), vec3(2.2));
#else
    return toLinear(color);
#endif
}

#ifdef BSL_SCENE
const float sceneExposure = 4.0;
#else
const float sceneExposure = 1.0;
#endif

vec3 encodeScene(vec3 color) {
    return sceneTransfer(color / sceneExposure);
}

vec3 decodeScene(vec3 color) {
    return inverseSceneTransfer(color) * sceneExposure;
}

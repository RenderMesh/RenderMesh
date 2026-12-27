const float ENV_PI = 3.141592653589793;
vec2 environmentUv(vec3 dir) {
    float u = abs(dir.x) + abs(dir.z) < 1e-8 ? 0.0 : atan(dir.z, dir.x);
    return vec2(u * (0.5 / ENV_PI) + 0.5, acos(clamp(dir.y, -1.0, 1.0)) / ENV_PI);
}

float retro;

float returnDistribution(vec3 n, vec3 v, vec3 l, float widthSquared) {
    vec3 delta = dot(n, v) * v - dot(n, l) * l;
    float q = min(1.0, dot(delta, delta));
    float denominator = mix(widthSquared, 1.0, q);
    return widthSquared / (denominator * denominator);
}

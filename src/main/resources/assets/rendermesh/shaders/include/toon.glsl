layout(std140) uniform Surface {
    vec4 Specular;
    vec3 Ambient;
    int SphereMode;
};
#ifdef TOON_MAP
uniform sampler2D ToonMap;
#endif
#ifdef SPHERE_MAP
uniform sampler2D SphereMap;
#endif

vec3 shadeToon(vec3 base, vec3 n, vec3 v) {
    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, n);
    float diffuse = clamp(max(light.x, 0.0) + max(light.y, 0.0), 0.0, 1.0);
#ifdef TOON_MAP
    vec3 ramp = texture(ToonMap, vec2(0.5, 1.0 - diffuse)).rgb;
#else
    vec3 ramp = vec3(diffuse);
#endif
    vec3 color = base * (Ambient + ramp * MINECRAFT_LIGHT_POWER);
#ifdef SPHERE_MAP
#ifdef SECONDARY_UV
    vec2 st = coordinates.zw;
#else
    vec2 st = (mat3(ModelViewMat) * n).xy * vec2(0.5, -0.5) + 0.5;
#endif
    vec3 sphere = texture(SphereMap, st).rgb;
    color = SphereMode == 2 ? color + sphere : color * sphere;
#endif
    if (Specular.a > 0.0) {
        float spec = max(dot(n, normalize(Light0_Direction + v)), dot(n, normalize(Light1_Direction + v)));
        color += Specular.rgb * pow(max(0.0, spec), Specular.a);
    }
    return color * lightColor;
}

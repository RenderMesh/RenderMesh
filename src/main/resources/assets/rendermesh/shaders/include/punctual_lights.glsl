uniform samplerBuffer ModelLights;
layout(location = 7) flat in vec4 lightColumnX;
layout(location = 8) flat in vec4 lightColumnY;
layout(location = 9) flat in vec4 lightColumnZ;

#ifdef MTOON
void addModelLights(inout vec3 result, vec3 n, vec3 diffuse, vec3 shade, float shift, inout vec3 lighting) {
#else
void addModelLights(inout vec3 result, vec3 n, vec3 v, vec3 diffuse, vec3 reflectance, float grazing, float alphaSquared
#ifdef CLEARCOAT
                    , vec3 coatNormal, float strength, float coatSquared, float coatFresnel
#endif
) {
#endif
    mat3 basis = mat3(lightColumnX.xyz, lightColumnY.xyz, lightColumnZ.xyz);
    vec3 offset = vec3(lightColumnX.w, lightColumnY.w, lightColumnZ.w) - relativePosition;
    int count = textureSize(ModelLights);
    for (int i = 0; i < count; i += 3) {
        vec4 source = texelFetch(ModelLights, i);
        vec4 axis = texelFetch(ModelLights, i + 1);
        vec4 radiance = texelFetch(ModelLights, i + 2);
        float attenuation = 1.0;
        vec3 l;
        if (source.w == -2.0) {
#if defined(DIFFUSE_TRANSMISSION) || defined(PROPERTIES_MERS_MAP)
            result += (diffuse + backDiffuse) * radiance.rgb;
#else
            result += diffuse * radiance.rgb;
#endif
#ifdef MTOON
            lighting += radiance.rgb;
#endif
            continue;
        }
        if (source.w == -1.0) {
            l = basis * axis.xyz;
            l *= inversesqrt(max(1e-20, dot(l, l)));
        } else {
            l = basis * source.xyz + offset;
            float squared = dot(l, l);
            float range = source.w;
            float divisor = squared;
            if (range == -3.0) {
                vec4 falloff = texelFetch(ModelLights, i + 3);
                ++i;
                range = falloff.w;
                divisor = dot(falloff.xyz, vec3(1.0, sqrt(squared), squared));
            }
            float ratio = squared * range;
            if (ratio >= 1.0) continue;
            attenuation = (1.0 - ratio * ratio) / max(0.0001, divisor);
            l *= inversesqrt(max(1e-20, squared));
            if (radiance.w != 0.0) {
                vec3 direction = basis * axis.xyz;
                float cosine = dot(l, direction) * inversesqrt(max(1e-20, dot(direction, direction)));
                if (cosine <= axis.w) continue;
                if (radiance.w < 0.0) {
                    attenuation *= pow(clamp(cosine, 1e-20, 1.0), -1.0 - radiance.w);
                } else {
                    float cone = min((cosine - axis.w) * radiance.w, 1.0);
                    attenuation *= cone * cone;
                }
            }
        }
#ifdef MTOON
        vec3 value = toonBand(diffuse, shade, dot(n, l), shift);
        lighting += radiance.rgb * attenuation;
#else
        vec3 value = directLight(n, v, l, diffuse, reflectance, grazing, alphaSquared, true);
#ifdef CLEARCOAT
        value *= 1.0 - strength * coatFresnel;
        value += strength * directLight(coatNormal, v, l, vec3(0.0), vec3(0.04), 1.0, coatSquared, false);
#endif
#endif
        result += value * radiance.rgb * attenuation;
    }
}

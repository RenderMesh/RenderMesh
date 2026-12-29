#ifdef RM_BSL_MASK
layout(location = RM_BSL_MASK) out vec4 bslMask;
#endif
#ifdef RM_BSL_DISTORTION
layout(location = RM_BSL_DISTORTION) out vec4 bslDistortion;
#endif
#ifdef RM_COMP_MASK
layout(location = RM_COMP_MASK) out vec4 compMask;
#endif
#ifdef RM_COMP_REFLECTION
layout(location = RM_COMP_REFLECTION) out vec4 compReflection;
#endif

void writePackOutputs(float alpha) {
#if defined(RM_BSL_MASK) || defined(RM_BSL_DISTORTION) || defined(RM_COMP_MASK) || defined(RM_COMP_REFLECTION)
    if (alpha <= 0.0) discard;
#endif
#ifdef RM_BSL_MASK
    bslMask = vec4(0.0, 0.0, 0.25, 1.0);
#endif
#ifdef RM_BSL_DISTORTION
    bslDistortion = vec4(0.0, 0.0, 0.0, 1.0);
#endif
#ifdef RM_COMP_MASK
    compMask = vec4(0.0, 254.0 / 255.0, 0.0, 1.0);
#endif
#ifdef RM_COMP_REFLECTION
    vec3 direction = vec3(0.0, 1.0, 0.0);
#ifndef VERTEX_LIGHT
    float length2 = dot(worldNormal, worldNormal);
    if (length2 > 1e-20) direction = worldNormal * inversesqrt(length2) * (gl_FrontFacing ? 1.0 : -1.0);
#endif
    compReflection = vec4(direction, 0.0);
#endif
}

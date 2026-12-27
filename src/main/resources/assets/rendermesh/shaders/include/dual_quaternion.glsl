vec3 rotateJoint(vec4 q, vec3 v) {
    return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v);
}

vec3 translation(vec4 real, vec4 dual) {
    return 2.0 * (real.w * dual.xyz - dual.w * real.xyz + cross(real.xyz, dual.xyz));
}

#ifdef SPHERICAL_SKINNING
BINDING(Deformations) uniform usamplerBuffer Deformations;

vec4 slerp(vec4 a, vec4 b, float t) {
    float d = dot(a, b);
    if (d < 0.0) b = -b;
    d = abs(d);
    if (d > 0.9995) return normalize(mix(a, b, t));
    float angle = acos(d);
    return normalize(a * sin(angle * (1.0 - t)) + b * sin(angle * t));
}

bool spherical(int record, uvec2 centerXY, ivec2 rows, vec2 w, inout vec3 p, inout vec3 normal, inout vec4 tangent) {
    vec4 a = texelFetch(JointRows, rows.x + 3);
    vec4 b = texelFetch(JointRows, rows.y + 3);
    if (dot(a, a) == 0.0 || dot(b, b) == 0.0) return false;
    vec4 tail = uintBitsToFloat(texelFetch(Deformations, record + 1));
    vec3 center = vec3(uintBitsToFloat(centerXY), tail.x);
    vec3 shift = tail.yzw;
    vec3 first = rotateJoint(a, center + shift * w.y) + translation(a, texelFetch(JointRows, rows.x + 4));
    vec3 second = rotateJoint(b, center - shift * w.x) + translation(b, texelFetch(JointRows, rows.y + 4));
    vec4 q = slerp(a, b, w.y);
    p = first * w.x + second * w.y + rotateJoint(q, p - center);
#ifndef OIT_ALPHA_ONLY
    normal = rotateJoint(q, normal);
#ifdef TANGENTS
    tangent.xyz = rotateJoint(q, tangent.xyz);
#endif
#endif
    return true;
}
#endif

bool dualQuaternion(ivec4 rows, vec4 weights, inout vec3 p, inout vec3 normal, inout vec4 tangent) {
    vec4 real = vec4(0.0);
    vec4 dual = vec4(0.0);
    for (int i = 0; i < SKINNED; ++i) {
        if (weights[i] == 0.0) continue;
        vec4 q = texelFetch(JointRows, rows[i] + 3);
        if (dot(q, q) == 0.0) return false;
        float w = dot(q, real) < 0.0 ? -weights[i] : weights[i];
        real += w * q;
        dual += w * texelFetch(JointRows, rows[i] + 4);
    }
    float inverseLength = inversesqrt(dot(real, real));
    real *= inverseLength;
    p = rotateJoint(real, p) + translation(real, dual * inverseLength);
#ifndef OIT_ALPHA_ONLY
    normal = rotateJoint(real, normal);
#ifdef TANGENTS
    tangent.xyz = rotateJoint(real, tangent.xyz);
#endif
#endif
    return true;
}

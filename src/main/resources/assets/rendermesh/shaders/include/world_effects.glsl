#include <rendermesh:color_space.glsl>

uniform sampler2D WorldFrame;
#ifdef GLOW
uniform sampler2D Glow;
#endif
layout(push_constant) uniform WorldEffects {
    mat4 InverseViewProjection;
    vec4 Pixel;
    vec4 Effects;
};
layout(location = 0) out vec4 result;

#if !defined(GLOW) || defined(WORLD_LIGHT) || defined(RECEIVER)
#include <rendermesh:world_depth.glsl>
vec3 worldPoint(vec2 uv) {
    vec4 p = InverseViewProjection * vec4(depthPoint(uv, Effects.x).xyz, 1.0);
    return p.xyz / max(p.w, 1e-6);
}
#endif

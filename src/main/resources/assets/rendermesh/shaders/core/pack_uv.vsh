#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 1) in vec2 UV0;
uniform samplerBuffer SecondaryUv;
layout(push_constant) uniform PackTransform {
    vec4 transformU;
    vec4 transformV;
};
layout(location = 0) out vec4 coordinates;
#ifdef DETAILS_ONLY
layout(location = 1) flat out int detailTile;
#endif

void main() {
#ifdef DETAILS_ONLY
    detailTile = int(transformU.w);
#endif
    vec3 uv = vec3(UV0, 1.0);
    vec2 pixel = vec2(dot(uv, transformU.xyz), dot(uv, transformV.xyz));
    gl_Position = vec4(pixel * 2.0 - 1.0, 0.0, 1.0);
    coordinates = vec4(UV0, texelFetch(SecondaryUv, gl_VertexIndex).xy);
}

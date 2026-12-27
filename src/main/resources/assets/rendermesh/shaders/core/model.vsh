#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

#define BINDING(name)
#include <rendermesh:model_vertex.glsl>

layout(location = 0) in vec3 Position;
#ifdef POSITION_NORMAL
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec4 TransformX;
layout(location = 3) in vec4 TransformY;
layout(location = 4) in vec4 TransformZ;
layout(location = 5) in vec4 InstanceColorLight;
const vec2 UV0 = vec2(0.0);
const vec4 Color = vec4(1.0);
#else
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in vec3 Normal;
layout(location = 4) in vec4 TransformX;
layout(location = 5) in vec4 TransformY;
layout(location = 6) in vec4 TransformZ;
layout(location = 7) in vec4 InstanceColorLight;
#endif

#ifdef MATERIAL_LAYERS
layout(location = 8) in vec3 MaterialFactors;
layout(location = 5) flat out vec3 layerFactors;
#endif

void main() {
#ifdef MATERIAL_LAYERS
    layerFactors = MaterialFactors;
#endif
    vec3 point = Position;
    vec3 n = Normal;
    vec4 tangent = readTangent(gl_VertexIndex);
    vec2 uv = UV0;
    vec4 color = Color;
    animateVertex(gl_VertexIndex, point, n, tangent, uv, color);
#ifdef LINEAR_PRIMITIVE
    if (dot(n, n) < 1e-8) n = vec3(0.0, 1.0, 0.0);
#endif
#ifdef POINT_PRIMITIVE
    gl_PointSize = 1.0;
#endif
    vec4 vertex = vec4(point, 1.0);
    vec3 p = vec3(dot(TransformX, vertex), dot(TransformY, vertex), dot(TransformZ, vertex));
    gl_Position = ProjMat * (ModelViewMat * vec4(p, 1.0));
    mat3 model = transpose(mat3(TransformX.xyz, TransformY.xyz, TransformZ.xyz));
    writeMaterial(0, gl_VertexIndex, p, n, tangent, model, vec3(TransformX.w, TransformY.w, TransformZ.w),
        uv, color, InstanceColorLight);
}

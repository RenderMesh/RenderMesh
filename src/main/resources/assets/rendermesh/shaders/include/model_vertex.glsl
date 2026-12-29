#include <rendermesh:vertex_deformation.glsl>

#ifdef MESH_STAGE
#define VARYING []
#define AT [outputIndex]
#else
#define VARYING
#define AT
#endif

#if defined(MESH_STAGE) && defined(FACE_LIGHTING)
#define SHADE_FACES
#define COLOR_RATE perprimitiveEXT
#else
#define COLOR_RATE
#endif

#if defined(TEXTURED) || defined(EMISSION_LAYER)
layout(location = 0) out vec2 uv VARYING;
#endif
#ifndef UNIFORM_ALPHA
layout(location = 1) COLOR_RATE out vec4 tint VARYING;
#endif

#ifndef OIT_ALPHA_ONLY
#include <minecraft:sample_lightmap.glsl>
BINDING(Sampler2) uniform sampler2D Sampler2;

#ifdef VERTEX_LIGHT
#include <minecraft:light.glsl>
layout(location = 2) COLOR_RATE out vec3 backColor VARYING;
#ifndef NO_FOG
layout(location = 3) out vec2 fogDistance VARYING;

void writeFogDistance(int outputIndex, vec3 p) {
    fogDistance AT = vec2(length(p), max(length(p.xz), abs(p.y)));
}
#endif
#else
layout(location = 2) out vec3 relativePosition VARYING;
layout(location = 3) out vec3 worldNormal VARYING;
layout(location = 4) flat out vec3 lightColor VARYING;
#if defined(IMAGE_BASED_LIGHTING) || defined(SCENE_LIGHTS)
layout(location = 13) flat out vec4 localLight VARYING;
#endif
#if defined(SURFACE_MAPS) || defined(SECONDARY_UV) || defined(ANISOTROPY)
layout(location = 5) out vec4 coordinates VARYING;
#endif
#ifdef SECONDARY_UV
BINDING(SecondaryUv) uniform samplerBuffer SecondaryUv;
#endif
#endif
#endif

#ifdef TANGENTS
layout(location = 6) out vec4 worldTangent VARYING;
#endif
#ifdef MODEL_LIGHTS
layout(location = 7) flat out vec4 lightColumnX VARYING;
layout(location = 8) flat out vec4 lightColumnY VARYING;
layout(location = 9) flat out vec4 lightColumnZ VARYING;
#endif
#ifdef VOLUME
layout(location = 10) flat out mat3 objectFromWorld VARYING;
#endif

#if defined(POSE_WIDTH) && !defined(POSE_POSITIONS_ONLY)
vec4 readTangent(int vertex) {
    return vec4(0.0);
}
#else
#include <rendermesh:tangent_buffer.glsl>
#endif

#ifndef OIT_ALPHA_ONLY
vec3 transformNormal(mat3 model, vec3 n, out float orientation) {
    vec3 cofactor = cross(model[1], model[2]);
    mat3 normalMatrix = mat3(cofactor, cross(model[2], model[0]), cross(model[0], model[1]));
    orientation = sign(dot(model[0], cofactor));
    return (normalMatrix * n) * orientation;
}

ivec2 lightCoordinates(float value) {
    int light = int(value);
    return ivec2(light & 255, (light >> 16) & 255);
}

#ifdef VERTEX_LIGHT
void writeLitColor(int outputIndex, vec3 n, mat3 model, vec4 color, vec4 instance) {
    color.rgb *= instance.rgb;
    if (ModelOffset.y == 0.0) {
        float orientation;
        vec3 normal = transformNormal(model, n, orientation);
#if defined(SKINNED) || (defined(POSE_WIDTH) && !defined(POSE_POSITIONS_ONLY)) || defined(DYNAMIC_SURFACE) || defined(MORPH_DIRECTIONS)
        normal *= inversesqrt(max(1e-30, dot(normal, normal)));
#else
        normal *= sqrt(dot(n, n) / max(1e-30, dot(normal, normal)));
#endif
        vec2 directions = minecraft_compute_light(Light0_Direction, Light1_Direction, normal);
        color.rgb *= sample_lightmap(Sampler2, lightCoordinates(instance.w)).rgb;
        backColor AT = minecraft_mix_light_separate(-directions, color).rgb;
        color = minecraft_mix_light_separate(directions, color);
    } else {
        backColor AT = color.rgb;
    }
    tint AT = color;
}
#endif
#endif

void writeMaterial(int outputIndex, int vertex, vec3 p, vec3 n, vec4 tangent, mat3 model, vec3 translation,
                   vec2 texCoord, vec4 color, vec4 instance) {
#if defined(TEXTURED) || defined(EMISSION_LAYER)
    uv AT = mat2(TextureMat) * texCoord + TextureMat[2].xy;
#endif
#ifdef MTOON
    color = ColorModulator;
#else
    color *= ColorModulator;
#endif
#ifdef OIT_ALPHA_ONLY
#ifndef UNIFORM_ALPHA
    tint AT = color;
#endif
#elif defined(VERTEX_LIGHT)
#ifndef NO_FOG
    writeFogDistance(outputIndex, p);
#endif
    writeLitColor(outputIndex, n, model, color, instance);
#else
#ifdef MTOON
    color.rgb = instance.rgb;
#else
    color.rgb *= instance.rgb;
#endif
    tint AT = color;
    float orientation;
    worldNormal AT = transformNormal(model, n, orientation);
#ifdef VOLUME
    vec3 x = cross(model[1], model[2]);
    float det = dot(model[0], x);
    mat3 adjugate = transpose(mat3(x, cross(model[2], model[0]), cross(model[0], model[1])));
    objectFromWorld AT = abs(det) < 1e-30 ? mat3(0.0) : adjugate / det;
#endif
#ifdef MODEL_LIGHTS
    lightColumnX AT = vec4(model[0], translation.x);
    lightColumnY AT = vec4(model[1], translation.y);
    lightColumnZ AT = vec4(model[2], translation.z);
#endif
#ifdef TANGENTS
    worldTangent AT = vec4(model * tangent.xyz, tangent.w * orientation);
#endif
    relativePosition AT = p;
    ivec2 lighting = lightCoordinates(instance.w);
    lightColor AT = sample_lightmap(Sampler2, lighting).rgb;
#if defined(IMAGE_BASED_LIGHTING) || defined(SCENE_LIGHTS)
    vec3 blockLight = sample_lightmap(Sampler2, ivec2(lighting.x, 0)).rgb;
    localLight AT = vec4(blockLight, min(1.0, float(lighting.y) / 240.0));
#endif
#ifdef SECONDARY_UV
    coordinates AT = vec4(texCoord, texelFetch(SecondaryUv, vertex).xy);
#elif defined(SURFACE_MAPS) || defined(ANISOTROPY)
    coordinates AT = texCoord.xyxy;
#endif
#endif
}

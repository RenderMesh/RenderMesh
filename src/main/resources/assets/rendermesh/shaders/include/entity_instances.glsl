uniform sampler2D entityPoseTransforms;
uniform sampler2D entityDeformedVertices;
vec2 entityUv0;
vec4 entityMidUv;
vec4 entityTint;
mat4 entityInstanceView;
vec3 entityPosition;
vec3 entityNormal;
vec4 entityTangent;

vec4 instanceRow(int column, int index) {
    return texelFetch(entityPoseTransforms, ivec2(column, index), 0);
}

ivec2 entityAddress(ivec2 size, int id) {
    int pairs = size.x / 2;
    return ivec2((id % pairs) * 2, size.y - 1 - id / pairs);
}

mat3x4 entityJoints(ivec2 address, int index) {
    ivec4 joints = ivec4(texelFetch(entityPoseTransforms, address, 0));
    if (joints.x == 0) return mat3x4(1.0);
    vec4 x = instanceRow(joints.x, index);
    vec4 y = instanceRow(joints.x + 1, index);
    vec4 z = instanceRow(joints.x + 2, index);
    if (joints.y != 0) {
        vec4 weights = texelFetch(entityPoseTransforms, address + ivec2(1, 0), 0);
        x *= weights.x;
        y *= weights.x;
        z *= weights.x;
        for (int i = 1; i < 4 && joints[i] != 0; ++i) {
            x += instanceRow(joints[i], index) * weights[i];
            y += instanceRow(joints[i] + 1, index) * weights[i];
            z += instanceRow(joints[i] + 2, index) * weights[i];
        }
    }
    return mat3x4(x, y, z);
}

vec3 entityPoint(ivec2 size, int rows, int id, int index) {
    ivec2 address = entityAddress(size, id);
    vec3 point = texelFetch(entityPoseTransforms, address - ivec2(0, rows), 0).xyz;
    return vec4(point, 1.0) * entityJoints(address, index);
}

vec2 entityUv(ivec2 size, int rows, int id) {
    return texelFetch(entityPoseTransforms, entityAddress(size, id) + ivec2(1, -rows), 0).xy;
}

bool entityBasis(ivec2 size, int rows, int index, vec3 normal) {
    ivec2 address = entityAddress(size, gl_VertexID) - ivec2(0, rows);
    int corner = int(texelFetch(entityPoseTransforms, address, 0).w);
    if (corner == 0) return false;
    int a = gl_VertexID + 1 - corner;
    vec3 p = corner == 1 ? entityPosition : entityPoint(size, rows, a, index);
    vec3 u = (corner == 2 ? entityPosition : entityPoint(size, rows, a + 1, index)) - p;
    vec3 v = (corner == 3 ? entityPosition : entityPoint(size, rows, a + 2, index)) - p;
    if (texelFetch(entityPoseTransforms, address + ivec2(1, 0), 0).z > 0.0) {
        normal = cross(u, v);
        if (dot(normal, normal) < 1e-20) return true;
        normal = normalize(normal);
        entityNormal = round(normal * 127.0) / 127.0;
    }
    vec2 uv = entityUv(size, rows, a);
    vec2 du = entityUv(size, rows, a + 1) - uv;
    vec2 dv = entityUv(size, rows, a + 2) - uv;
    float signUv = du.x * dv.y < dv.x * du.y ? -1.0 : 1.0;
    vec3 tangent = (u * dv.y - v * du.y) * signUv;
    vec3 bitangent = (v * du.x - u * dv.x) * signUv;
    tangent -= normal * dot(tangent, normal);
    if (dot(tangent, tangent) < 1e-20) {
        vec3 axis = abs(normal.y) < 0.99 ? vec3(0, 1, 0) : vec3(1, 0, 0);
        tangent = cross(axis, normal);
    }
    float handedness = dot(cross(tangent, normal), bitangent) < 0.0 ? -1.0 : 1.0;
    entityTangent = vec4(round(normalize(tangent) * 127.0) / 127.0, handedness);
    return true;
}

void skinEntity(ivec2 size, int index) {
    vec4 layoutInfo = instanceRow(size.x - 1, index);
    mat3x4 transform;
    if (layoutInfo.w != 0.0) {
        int texel = gl_VertexID >> 2;
        int joint = int(instanceRow(texel % size.x, size.y - 1 - texel / size.x)[gl_VertexID & 3]);
        if (joint == 0) return;
        transform = mat3x4(instanceRow(joint, index), instanceRow(joint + 1, index), instanceRow(joint + 2, index));
    } else {
        transform = entityJoints(entityAddress(size, gl_VertexID), index);
    }
    vec4 x = transform[0], y = transform[1], z = transform[2];
    entityPosition = vec4(entityPosition, 1.0) * transform;
    vec3 cofactor = cross(y.xyz, z.xyz);
    float orientation = sign(dot(x.xyz, cofactor));
    vec3 normal = orientation * vec3(dot(cofactor, entityNormal),
        dot(cross(z.xyz, x.xyz), entityNormal), dot(cross(x.xyz, y.xyz), entityNormal));
    normal = dot(normal, normal) > 1e-20 ? normalize(normal) : entityNormal;
    entityNormal = round(normal * 127.0) / 127.0;
    int rows = int(layoutInfo.x);
    if (rows > 0 && entityBasis(size, rows, index, normal)) return;
    vec3 tangent = vec3(dot(x.xyz, entityTangent.xyz), dot(y.xyz, entityTangent.xyz), dot(z.xyz, entityTangent.xyz));
    if (orientation != 0.0 && dot(tangent, tangent) > 1e-20)
        entityTangent = vec4(round(normalize(tangent) * 127.0) / 127.0, orientation * entityTangent.w);
}

void readDeformedVertex(int index) {
    ivec3 tile = ivec3(instanceRow(4, index).xyz);
    int columns = textureSize(entityDeformedVertices, 0).x / tile.z;
    ivec2 address = ivec2((gl_VertexID % columns) * tile.z, tile.x * tile.y + gl_VertexID / columns);
    vec4 point = texelFetch(entityDeformedVertices, address, 0);
    entityPosition = point.xyz;
    entityNormal = vec3(ivec3(uvec3(uint(point.w)) << uvec3(24, 16, 8)) >> 24) / 127.0;
    entityTangent = texelFetch(entityDeformedVertices, address + ivec2(1, 0), 0);
    if (tile.z == 3) {
        vec4 surface = texelFetch(entityDeformedVertices, address + ivec2(2, 0), 0);
        entityUv0 = surface.xy;
        entityMidUv.xy = surface.xy + 0.5;
        uint rgba = uint(surface.z) | (uint(surface.w) << 16u);
        entityTint = vec4((uvec4(rgba) >> uvec4(0, 8, 16, 24)) & 255u) / 255.0;
    }
}

mat4 readInstanceView(mat4 original) {
    int index = gl_InstanceID;
    ivec2 size = textureSize(entityPoseTransforms, 0);
    if (size.x < 4 || index >= size.y) return original;
    if (size.x == 5) readDeformedVertex(index);
    else if (size.x > 4) skinEntity(size, index);
    if (index == 0) return original;
    return mat4(instanceRow(0, index), instanceRow(1, index), instanceRow(2, index), instanceRow(3, index));
}

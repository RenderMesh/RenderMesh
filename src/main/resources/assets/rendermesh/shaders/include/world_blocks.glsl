uniform usamplerBuffer BlockField;
layout(std140) uniform BlockGrid {
    vec3 BlockEye;
    int BlockOptions;
};

const int paletteOffset = 8 + 27 * 1024;

struct BlockHit {
    vec3 point;
    vec3 normal;
    float distance;
    float weight;
    uint block;
};

int blockMaterial(uint block) {
    return paletteOffset + int(block & 8191u) * 4;
}

vec3 unpackExtent(uint bits) {
    return vec3(uvec3(bits, bits >> 9, bits >> 18) & 511u) * (1.0 / 256.0);
}

vec3 closestAxis(vec3 distances) {
    if (distances.x <= min(distances.y, distances.z)) return vec3(1.0, 0.0, 0.0);
    return distances.y <= distances.z ? vec3(0.0, 1.0, 0.0) : vec3(0.0, 0.0, 1.0);
}

bool traceBlocks(vec3 p, vec3 ray, float limit, out BlockHit hit) {
    vec3 start = p + BlockEye;
    uvec2 bounds = texelFetch(BlockField, 7).xy;
    if ((start.y >= float(bounds.y) && ray.y >= 0.0) || (start.y < float(bounds.x) && ray.y <= 0.0)) return false;
    vec3 stepDir = mix(vec3(-1.0), vec3(1.0), greaterThanEqual(ray, vec3(0.0)));
    vec3 delta = 1.0 / max(abs(ray), vec3(1e-7));
    vec3 inv = stepDir * delta;
    ivec3 cell = ivec3(floor(start));
    vec3 normal = -stepDir * closestAxis(-abs(ray));
    float distance = 0.0;
    int lower = int(bounds.x);
    int upper = int(bounds.y);
    if (cell.y < lower || cell.y >= upper) {
        if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(48)))) return false;
        float first = cell.y < lower ? float(lower) : float(upper);
        distance = (first - start.y) * inv.y;
        if (distance >= limit) return false;
        vec2 crossing = start.xz + ray.xz * distance;
        vec2 edge = abs(crossing - round(crossing));
        if (min(edge.x, edge.y) < 0.0000625) {
            distance = 0.0;
        } else {
            cell.xz = ivec2(floor(crossing));
            cell.y = cell.y < lower ? lower : upper - 1;
            normal = vec3(0.0, -stepDir.y, 0.0);
        }
    }
    vec3 nextPlane = (vec3(cell) + max(stepDir, vec3(0.0)) - start) * inv;
    for (int i = 0; i < 44; ++i) {
        if (distance >= limit || any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(48)))) break;
        ivec3 section = cell >> 4;
        int slot = section.x + section.z * 3 + section.y * 9;
        int base = int(texelFetch(BlockField, slot >> 2)[slot & 3]);
        if (base != 0) {
            ivec3 local = cell & 15;
            int index = local.x + local.z * 16 + local.y * 256;
            uint block = texelFetch(BlockField, base + (index >> 2))[index & 3];
            if (block != 0u) {
                uvec4 shape = texelFetch(BlockField, blockMaterial(block));
                float entry = distance;
                bool inside = true;
                vec3 face = normal;
                if ((shape.x & 64u) != 0u) {
                    vec3 offset = vec3(cell) - start;
                    vec3 a = (offset + unpackExtent(shape.y)) * inv;
                    vec3 b = (offset + unpackExtent(shape.z)) * inv;
                    vec3 nearSide = min(a, b);
                    vec3 farSide = max(a, b);
                    float first = max(max(nearSide.x, nearSide.y), nearSide.z);
                    entry = max(entry, first);
                    inside = min(min(farSide.x, farSide.y), farSide.z) > entry;
                    face = -stepDir * closestAxis(-nearSide);
                }
                if (inside && entry < limit) {
                    hit.distance = entry;
                    hit.normal = face;
                    hit.point = start + entry * ray;
                    hit.block = block;
                    vec3 fromEye = abs(hit.point - BlockEye);
                    hit.weight = 1.0 - smoothstep(12.0, 16.0, max(max(fromEye.x, fromEye.y), fromEye.z));
                    return hit.weight > 0.0;
                }
            }
        }
        distance = min(min(nextPlane.x, nextPlane.y), nextPlane.z);
        vec3 axis = closestAxis(nextPlane);
        normal = -stepDir * axis;
        vec3 crossed = vec3(lessThanEqual(nextPlane, vec3(distance)));
        cell += ivec3(stepDir * crossed);
        nextPlane += delta * crossed;
        if ((cell.y >= int(bounds.y) && ray.y >= 0.0) || (cell.y < int(bounds.x) && ray.y <= 0.0)) break;
    }
    return false;
}

float blockVisibility(vec3 p, vec3 normal, vec3 ray, float distance) {
    if ((BlockOptions & 1) == 0 || distance <= 0.025) return 1.0;
    BlockHit hit;
    vec3 start = p + normal * 0.012 + ray * 0.004;
    if (!traceBlocks(start, ray, min(24.0, distance - 0.02), hit)) return 1.0;
    return 1.0 - hit.weight;
}

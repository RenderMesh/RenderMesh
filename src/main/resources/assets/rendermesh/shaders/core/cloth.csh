#version 450

layout(local_size_x = 128) in;
layout(std430, binding = 0) coherent buffer ClothData {
    uvec4 data[];
};
#ifdef VULKAN
layout(push_constant) uniform Phase {
    uvec3 command;
};
#else
uniform uvec3 command;
#endif

uint count;
uint frame;
uint begin;
uint stride;
uvec4 state;
uvec4 graph;
uvec4 grid;
uvec4 params;
uint attachments;
uint bodies;
uint bodyCount;
uint volumes;
uint joints;
shared vec3 sharedPoints[512];
shared uint maxDistance;
shared uint maxMotion;

vec4 readValue(uint offset) {
    return uintBitsToFloat(data[offset]);
}

vec3 position(uint i) {
    if (command.x == 0u) return sharedPoints[i];
    return readValue(state.x + i).xyz;
}

void store(uint offset, vec3 value) {
    data[offset] = uvec4(floatBitsToUint(value), 0u);
}

void movePoint(uint i, vec3 value) {
    if (command.x == 0u) sharedPoints[i] = value;
    else store(state.x + i, value);
}

uint pin(uint i) {
    return data[state.w + i].w;
}

vec3 transformAnchor(uint start, vec4 point) {
    return vec3(dot(readValue(start), point), dot(readValue(start + 1u), point), dot(readValue(start + 2u), point));
}

vec3 target(uint i) {
    uint slot = params.z != 0u ? i : pin(i) - 1u;
    vec3 local = readValue(frame + 9u + 5u * params.w + slot).xyz;
    if (bodyCount == 0u) return local;
    uvec3 binding = data[attachments + 1u + i].xyz;
    vec4 point = vec4(local, 1.0);
    if (binding.x < bodyCount) {
        local = transformAnchor(bodies + binding.x * 3u, point);
    } else {
        vec3 sum = vec3(0.0);
        float total = 0.0;
        for (uint k = binding.y; k < binding.y + binding.z; ++k) {
            uint weight = data[attachments + k / 4u][k % 4u];
            float amount = float(weight >> 16u);
            uint at = joints + (weight & 65535u) * 3u;
            if (amount == 0.0 || at + 2u >= uint(data.length())) continue;
            sum += transformAnchor(at, point) * amount;
            total += amount;
        }
        if (total > 0.0) local = sum / total;
    }
    mat3 worldToLocal = transpose(mat3(readValue(frame+5u).xyz, readValue(frame+6u).xyz, readValue(frame+7u).xyz));
    return inverse(worldToLocal) * local;
}

void rebase() {
    if (begin == 0u) data[4u + count] = uvec4(0u);
    for (uint i = begin; i < count; i += stride) {
        if (params.z != 0u) {
            vec3 p = target(i);
            movePoint(i, p);
            store(state.y + i, p);
        } else {
            vec3 delta = readValue(frame + 8u).xyz;
            movePoint(i, readValue(state.x + i).xyz + delta);
            store(state.y + i, readValue(state.y + i).xyz + delta);
        }
    }
}

void integrate(uint left) {
    vec4 time = readValue(frame + 1u);
    vec4 wind = readValue(frame + 3u);
    float lift = readValue(frame + 4u).x;
    float dt = time.x;
    float prior = left == params.x ? (params.z != 0u ? 0.0 : time.y) : dt;
    float inertia = prior > 0.0 ? time.z * dt / prior : 0.0;
    for (uint i = begin; i < count; i += stride) {
        vec3 p = position(i);
        if (pin(i) != 0u) {
            vec3 end = target(i);
            store(state.y + i, left == 1u ? end : p);
            movePoint(i, left == 1u ? end : p + (end - p) / float(left));
            continue;
        }
        vec3 v = (p - readValue(state.y + i).xyz) * inertia;
        store(state.y + i, p);
        p += v + readValue(frame + 2u).xyz * (dt * dt);
        vec3 air = wind.xyz - v / dt;
        float speed2 = dot(air, air);
        if (speed2 > 1e-16 && (wind.w > 0.0 || lift > 0.0)) {
            vec3 n = readValue(state.z + i).xyz;
            float pressure = dot(air, n);
            float amount = min(dt * dt * abs(pressure), dt);
            p += amount * (air * wind.w + (n - air * (pressure / speed2)) * (lift * pressure));
        }
        movePoint(i, p);
    }
}

void solve(uint iteration, uint color) {
    uvec2 range = data[data[0].z + color].xy;
    vec4 time = readValue(frame + 1u);
    for (uint i = begin; i < range.y; i += stride) {
        uint id = range.x + i;
        uvec4 edge = data[graph.x + id];
        float lambda = iteration == 0u ? 0.0 : readValue(graph.y + id).x;
        vec3 a = position(edge.x), b = position(edge.y);
        vec3 d = b - a;
        float dist = length(d);
        if (dist >= 1e-10) {
            float alpha = uintBitsToFloat(edge.w) / (time.x * time.x);
            bool freeA = pin(edge.x) == 0u;
            bool freeB = pin(edge.y) == 0u;
            float mass = freeA && freeB ? 2.0 * time.w : time.w;
            float amount = -(dist - uintBitsToFloat(edge.z) + alpha * lambda) / (mass + alpha);
            vec3 shift = d * (amount * time.w / dist);
            if (freeA) movePoint(edge.x, a - shift);
            if (freeB) movePoint(edge.y, b + shift);
            lambda += amount;
        }
        data[graph.y + id].x = floatBitsToUint(lambda);
    }
}

uint bucket(ivec3 key) {
    uvec3 a = uvec3(key) * uvec3(73856093u,19349663u,83492791u);
    uint h = a.x ^ a.y ^ a.z;
    return grid.x + ((h ^ (h >> 16u)) * 0x9e3779b1u) % count;
}

void clearGrid() {
    for (uint i = begin; i < count; i += stride) data[grid.x + i].x = 0u;
}

void insertPoints() {
    float gap = readValue(frame + 4u).w;
    for (uint i = begin; i < count; i += stride) {
        ivec3 key = ivec3(clamp(floor((position(i) - position(0u)) / gap),vec3(-2e9),vec3(2e9)));
        uint next = atomicExchange(data[bucket(key)].x, i + 1u);
        data[grid.y + i] = uvec4(key, next);
    }
}

void separate() {
    vec4 controls = readValue(frame + 4u);
    for (uint i = begin; i < count; i += stride) {
        if (pin(i) != 0u) continue;
        vec3 p = position(i);
        vec3 rest = readValue(state.w + i).xyz;
        vec3 shift = vec3(0.0);
        for (int cell = 0; cell < 27; ++cell) {
            ivec3 key = ivec3(data[grid.y + i].xyz) + ivec3(cell % 3, (cell / 3) % 3, cell / 9) - 1;
            uint link = data[bucket(key)].x;
            while (link != 0u) {
                uint j = link - 1u;
                uvec4 node = data[grid.y + j];
                link = node.w;
                if (i == j || any(notEqual(ivec3(node.xyz), key))) continue;
                vec3 delta = p - position(j);
                float r2 = dot(delta,delta);
                if (r2 <= 1e-20 || r2 >= controls.w * controls.w) continue;
                vec3 initial = rest - readValue(state.w+j).xyz;
                if (dot(initial, initial) <= controls.z * controls.z) continue;
                float weight = pin(j) != 0u ? 1.0 : 0.5;
                shift += delta * (weight * (controls.w * inversesqrt(r2) - 1.0));
            }
        }
        store(grid.z + i, shift);
    }
}

void collide() {
    float radius = readValue(frame + 2u).w;
    vec4 control = readValue(frame + 4u);
    for (uint i = begin; i < count; i += stride) {
        if (pin(i) != 0u) continue;
        vec3 p = position(i);
        if (control.w > 0.0) p += readValue(grid.z + i).xyz;
        for (uint j = 0u; j < bodyCount + params.w; ++j) {
            uint at;
            if (j < bodyCount) {
                at = volumes + j * 5u;
                if ((data[at + 3u].w & data[frame + 6u].w) != 0u ||
                    (data[at + 2u].w & data[frame + 7u].w) != 0u) continue;
            } else {
                at = frame + 9u + (j - bodyCount) * 5u;
            }
            vec4 center = readValue(at);
            vec4 bounds = readValue(at + 1u);
            vec3 v = p - center.xyz;
            if (dot(v,v) > (radius + bounds.w) * (radius + bounds.w)) continue;
            mat3 axes = mat3(readValue(at+2u).xyz, readValue(at+3u).xyz, readValue(at+4u).xyz);
            vec3 local = transpose(axes) * v;
            vec3 normal = local - clamp(local, -bounds.xyz, bounds.xyz);
            float d = length(normal);
            float depth = radius + center.w - d;
            if (d > 1e-9) {
                normal = axes * (normal / d);
            } else {
                vec3 gaps = bounds.xyz - abs(local);
                int k = gaps.x <= gaps.y ? 0 : 1;
                if (gaps.z < gaps[k]) k = 2;
                normal = local[k] < 0.0 ? -axes[k] : axes[k];
                depth = radius + center.w + gaps[k];
            }
            if (depth <= 0.0) continue;
            p += normal * depth;
            vec3 travel = p - readValue(state.y + i).xyz;
            travel -= dot(travel, normal) * normal;
            float slip = length(travel);
            if (slip > 1e-10) p -= travel * min(control.y * depth / slip, 1.0);
        }
        movePoint(i, p);
    }
}

void normals() {
    for (uint i = begin; i < count; i += stride) {
        vec3 p = position(i);
        vec3 n = vec3(0.0);
        uvec2 range = data[graph.z + i].xy;
        for (uint j = 0u; j < range.y; ++j) {
            uvec2 triangle = data[graph.w + range.x + j].xy;
            n += cross(position(triangle.x) - p, position(triangle.y) - p);
        }
        store(state.z + i, dot(n,n) > 1e-20 ? normalize(n) : vec3(0.0, 1.0, 0.0));
    }
}

void publishVertices() {
    if (gl_LocalInvocationIndex == 0u) {
        maxDistance = 0u;
        maxMotion = 0u;
    }
    barrier();
    float distance2 = 0.0;
    float motion2 = 0.0;
    mat3 inverseRoot = transpose(mat3(readValue(frame+5u).xyz, readValue(frame+6u).xyz, readValue(frame+7u).xyz));
    for (uint i = begin; i < count; i += stride) {
        if (command.x == 0u) store(state.x + i, sharedPoints[i]);
        vec3 p = inverseRoot * position(i);
        distance2 = max(distance2, dot(p, p));
        if (params.z == 0u) {
            vec3 travel = p - readValue(4u + i).xyz;
            motion2 = max(motion2, dot(travel, travel));
        }
        vec3 normal = normalize(inverseRoot * readValue(state.z+i).xyz);
        uvec3 bytes = uvec3(ivec3(floor(clamp(normal,-1.0,1.0)*127.0+0.5))) & 255u;
        data[4u+i] = uvec4(floatBitsToUint(p), bytes.x | (bytes.y<<8u) | (bytes.z<<16u));
    }
    atomicMax(maxDistance, floatBitsToUint(distance2));
    atomicMax(maxMotion, floatBitsToUint(motion2));
    barrier();
    if (gl_LocalInvocationIndex == 0u) {
        atomicMax(data[4u + count].x, maxDistance);
        atomicMax(data[4u + count].y, maxMotion);
    }
}

void syncPoints() {
    memoryBarrierShared();
    barrier();
}

void main() {
    count = data[0].x;
    frame = data[0].y;
    begin = gl_GlobalInvocationID.x;
    stride = gl_WorkGroupSize.x * gl_NumWorkGroups.x;
    graph = data[1];
    state = data[2];
    grid = data[3];
    params = data[frame];
    bodyCount = data[frame + 5u].w;
    if (bodyCount != 0u) {
        attachments = frame + data[frame + 8u].w;
        bodies = attachments + data[attachments].x;
        volumes = bodies + (bodyCount + 1u) * 3u;
        joints = volumes + bodyCount * 5u;
    }
    uint phase = command.x;
    if (phase == 0u) {
        rebase();
        syncPoints();
        if (params.z != 0u) {
            normals();
            syncPoints();
        }
        for (uint left = params.x; left > 0u; --left) {
            integrate(left);
            syncPoints();
            for (uint pass = 0u; pass < params.y; ++pass) {
                for (uint color = 0u; color < data[0].w; ++color) {
                    solve(pass, color);
                    syncPoints();
                }
                if (pass == params.y / 2u || pass + 1u == params.y) {
                    if (readValue(frame+4u).w > 0.0) {
                        clearGrid();
                        memoryBarrierBuffer();
                        barrier();
                        insertPoints();
                        memoryBarrierBuffer();
                        barrier();
                        separate();
                        memoryBarrierBuffer();
                        barrier();
                    }
                    if (readValue(frame+4u).w > 0.0 || params.w != 0u || bodyCount != 0u) {
                        collide();
                        syncPoints();
                    }
                }
            }
            normals();
            syncPoints();
        }
        publishVertices();
    } else if (phase == 1u) rebase();
    else if (phase == 2u) integrate(command.y);
    else if (phase == 3u) solve(command.y, command.z);
    else if (phase == 4u) clearGrid();
    else if (phase == 5u) insertPoints();
    else if (phase == 6u) separate();
    else if (phase == 7u) collide();
    else if (phase == 8u) normals();
    else if (phase == 9u) publishVertices();
}

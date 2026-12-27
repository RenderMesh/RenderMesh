#version 450

layout(local_size_x = 128) in;
layout(std430, binding = 0) coherent buffer RigidData {
    uvec4 data[];
};
#ifdef VULKAN
layout(push_constant) uniform Phase {
    uvec3 command;
};
#else
uniform uvec3 command;
#endif

uint base, count, frame, motions, properties, colors, groups, scratch, tiles, tileSize;
uint first, stride;
uvec4 options;
vec3 gravity;
float dt;

vec4 readValue(uint at) {
    return uintBitsToFloat(data[at]);
}

vec4 product(vec4 a, vec4 b) {
    return vec4(a.w * b.xyz + b.w * a.xyz + cross(a.xyz, b.xyz), a.w * b.w - dot(a.xyz, b.xyz));
}

vec4 conjugateQ(vec4 q) {
    return vec4(-q.xyz, q.w);
}

vec3 rotated(vec4 q, vec3 v) {
    return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v);
}

vec4 turned(vec4 q, vec3 twist) {
    float angle = length(twist);
    if (angle < 1e-12) return q;
    float h = 0.5 * angle;
    return normalize(product(vec4(twist * (sin(h) / angle), cos(h)), q));
}

vec4 interpolate(vec4 a, vec4 b, float t) {
    float d = dot(a, b);
    if (d < 0.0) b = -b;
    d = abs(d);
    if (d > 0.9995) return normalize(mix(a, b, t));
    float theta = acos(d);
    return normalize(a * sin((1.0-t)*theta) + b * sin(t*theta));
}

struct Body {
    vec3 p;
    vec4 q;
    vec3 previous;
    vec4 prior;
    vec3 inertia;
    float mass;
    float friction;
    float rebound;
    bool movable;
};

Body loadBody(uint id) {
    uint m = motions + 6u * id;
    uint a = properties + 4u * id;
    vec4 weights = readValue(a+1u);
    vec4 params = readValue(a+2u);
    return Body(readValue(m).xyz, readValue(m+1u), readValue(m+2u).xyz, readValue(m+3u),
        weights.xyz, weights.w, params.y, params.z, data[a+2u].w != 0u);
}

void storeBody(uint at, Body b) {
    data[at] = floatBitsToUint(vec4(b.p,0.0));
    data[at+1u] = floatBitsToUint(b.q);
    data[at+2u] = floatBitsToUint(vec4(b.previous,0.0));
    data[at+3u] = floatBitsToUint(b.prior);
}

vec3 response(Body b, vec3 axis) {
    return rotated(b.q, rotated(conjugateQ(b.q), axis) * b.inertia);
}

float angularWeight(Body b, vec3 axis) {
    vec3 local = rotated(conjugateQ(b.q), axis);
    return dot(local*local, b.inertia);
}

float effective(Body b, vec3 arm, vec3 axis) {
    return b.mass + angularWeight(b, cross(arm, axis));
}

float pivot(Body b, vec3 arm) {
    return max(b.inertia.x, max(b.inertia.y, b.inertia.z)) * dot(arm, arm);
}

void turn(inout Body b, vec3 axis, float amount) {
    if (b.movable) b.q = turned(b.q, response(b, axis) * amount);
}

void shift(inout Body b, vec3 arm, vec3 axis, float amount) {
    b.p += axis * (amount * b.mass);
    turn(b, cross(arm, axis), amount);
}

void initializeBodies() {
    uint start = frame + 3u + count*3u + options.z*2u;
    for (uint i=first; i<count; i+=stride) {
        uint m = motions + 6u*i;
        uint goal = frame + 3u + 3u*i;
        if (options.y != 0u) {
            data[m] = data[goal];
            data[m+1u] = data[goal+1u];
            data[m+4u] = uvec4(0u);
            data[m+5u] = uvec4(0u);
        } else {
            data[m].xyz = floatBitsToUint(readValue(m).xyz + readValue(frame+2u).xyz);
            if (options.w == 0u) continue;
            Body b = loadBody(i);
            if (!b.movable) continue;
            vec3 velocity = readValue(m+4u).xyz;
            vec3 spin = readValue(m+5u).xyz;
            for (uint k=0u; k<options.w; ++k) {
                uint at = start + 2u*k;
                if (data[at].w != i) continue;
                vec3 impulse = readValue(at+1u).xyz;
                velocity += impulse * b.mass;
                spin += response(b, cross(readValue(at).xyz - b.p, impulse));
            }
            data[m+4u].xyz = floatBitsToUint(velocity);
            data[m+5u].xyz = floatBitsToUint(spin);
        }
    }
}

void advance(uint remaining) {
    float fraction = 1.0 / float(remaining);
    for (uint i=first; i<count; i+=stride) {
        uint m = motions + 6u*i;
        uint goal = frame + 3u + 3u*i;
        Body b = loadBody(i);
        b.previous = b.p;
        b.prior = b.q;
        vec4 target = readValue(goal);
        if (b.mass == 0.0) b.p += (target.xyz-b.p) * fraction;
        else b.p += (readValue(m+4u).xyz * target.w + gravity * dt) * dt;
        if (b.movable) {
            b.q = turned(b.q, readValue(m+5u).xyz * (dt * readValue(goal+2u).x));
        } else {
            vec4 q = readValue(goal+1u);
            b.q = remaining == 1u ? q : interpolate(b.q, q, fraction);
        }
        storeBody(m,b);
    }
}

void finishStep() {
    for (uint i=first; i<count-1u; i+=stride) {
        uint m = motions + 6u*i;
        Body b = loadBody(i);
        if (!b.movable) continue;
        vec4 delta = product(b.q, conjugateQ(b.prior));
        if (delta.w < 0.0) delta = -delta;
        float len = length(delta.xyz);
        vec3 spin = len > 1e-10 ? delta.xyz * (2.0 * atan(len, delta.w) / (len * dt)) : vec3(0.0);
        data[m+4u].xyz = floatBitsToUint((b.p-b.previous)/dt);
        data[m+5u].xyz = floatBitsToUint(spin);
    }
}

float constrainAxis(uint at, float value, float weight, uint pass) {
    vec4 spec = readValue(at);
    float error = spec.x <= spec.y ? value-clamp(value,spec.x,spec.y) : 0.0;
    float sum = pass == 0u ? 0.0 : spec.w;
    bool spring = error == 0.0 && spec.z > 0.0;
    float amount = 0.0;
    if (weight > 1e-12) {
        if (spring) {
            float compliance = 1.0 / (spec.z * dt * dt);
            amount = -(value + compliance * sum) / (weight + compliance);
            sum += amount;
        } else if (abs(error) >= 1e-9) amount = -error/weight;
    }
    data[at].w = floatBitsToUint(sum);
    return amount;
}

mat3 basis(vec4 q) {
    return mat3(rotated(q,vec3(1,0,0)),rotated(q,vec3(0,1,0)),rotated(q,vec3(0,0,1)));
}

void solveJoints(uint pass, uint group) {
    uvec2 range = data[groups + group].xy;
    for (uint j=first; j<range.y; j+=stride) {
        uint at = base + range.x + 10u*j;
        uint x = data[at].w, y = data[at+1u].w;
        Body a = loadBody(x), b = loadBody(y);
        vec3 armA = rotated(a.q,readValue(at).xyz);
        vec3 armB = rotated(b.q,readValue(at+1u).xyz);
        vec3 separation = b.p-a.p + armB-armA;
        vec4 localA = readValue(at+2u), localB = readValue(at+3u);
        mat3 axes = basis(product(a.q,localA));
        bool pinned = a.mass == 0.0 && b.mass == 0.0;
        vec3 impulse = vec3(0.0);
        for (int k=0;k<3;k++) {
            vec3 axis = axes[k];
            float weight = pinned ? pivot(a,armA)+pivot(b,armB) : effective(a,armA,axis)+effective(b,armB,axis);
            float amount = constrainAxis(at+4u+uint(k),dot(separation,axis),weight,pass);
            if (pinned) impulse += axis*amount;
            else {
                shift(a,armA,axis,-amount);
                shift(b,armB,axis,amount);
            }
        }
        if (pinned) {
            turn(a,cross(armA,impulse),-1.0);
            turn(b,cross(armB,impulse),1.0);
        }
        vec4 orientation = product(a.q,localA);
        vec4 q = product(conjugateQ(orientation),product(b.q,localB));
        vec3 angles = vec3(atan(q.x*q.w-q.y*q.z,0.5-q.x*q.x-q.y*q.y),
            asin(clamp(2.0*(q.x*q.z+q.y*q.w),-1.0,1.0)),
            atan(q.z*q.w-q.x*q.y,0.5-q.y*q.y-q.z*q.z));
        axes = basis(orientation);
        for (int k=0;k<3;k++) {
            vec3 axis = axes[k];
            float amount = constrainAxis(at+7u+uint(k), angles[k], angularWeight(a,axis)+angularWeight(b,axis), pass);
            turn(a,axis,-amount);
            turn(b,axis,amount);
        }
        if (a.movable) {
            uint m = motions + 6u*x;
            data[m].xyz = floatBitsToUint(a.p);
            data[m+1u] = floatBitsToUint(a.q);
        }
        if (b.movable) {
            uint m = motions + 6u*y;
            data[m].xyz = floatBitsToUint(b.p);
            data[m+1u] = floatBitsToUint(b.q);
        }
    }
}

struct Shape {
    vec3 center;
    vec3 extent;
    float radius;
    mat3 axes;
};

struct Contact {
    vec3 normal;
    float depth;
    vec3 point;
};

Shape shape(uint i, Body b) {
    vec4 v = readValue(properties + i*4u);
    return Shape(b.p,v.xyz,v.w,basis(b.q));
}

vec3 closest(Shape box, vec3 point) {
    vec3 v = transpose(box.axes)*(point-box.center);
    return box.center + box.axes*clamp(v,-box.extent,box.extent);
}

float span(Shape box, vec3 axis) {
    return box.radius + dot(abs(transpose(box.axes)*axis),box.extent);
}

bool separating(Shape a, Shape b, vec3 axis, inout Contact hit) {
    float len2 = dot(axis,axis);
    if (len2 < 1e-12) return false;
    axis *= inversesqrt(len2);
    float offset = dot(a.center-b.center,axis);
    float depth = span(a,axis)+span(b,axis)-abs(offset);
    if (depth <= 0.0) return true;
    if (depth < hit.depth) {
        hit.depth = depth;
        hit.normal = offset < 0.0 ? -axis : axis;
    }
    return false;
}

bool outsideCapsule(Shape a, Shape b, bool flip, inout Contact hit) {
    Shape capsule = flip ? b : a;
    Shape other = flip ? a : b;
    vec3 arm = capsule.axes[1]*capsule.extent.y;
    vec3 point = capsule.center-arm;
    if (separating(a,b,point-closest(other,point),hit)) return true;
    point = capsule.center+arm;
    if (separating(a,b,point-closest(other,point),hit)) return true;
    if (other.radius == 0.0) {
        for (int i=0;i<8;i++) {
            vec3 signs = vec3((i&1)==0?-1:1, (i&2)==0?-1:1, (i&4)==0?-1:1);
            point = other.center+other.axes*(other.extent*signs);
            if (separating(a,b,point-closest(capsule,point),hit)) return true;
        }
    }
    return false;
}

bool contact(Shape a, Shape b, out Contact hit) {
    bool sphereA = all(equal(a.extent,vec3(0)));
    if (sphereA || all(equal(b.extent,vec3(0)))) {
        Shape ball = sphereA ? a : b;
        Shape other = sphereA ? b : a;
        vec3 local = transpose(other.axes)*(ball.center-other.center);
        vec3 normal = local - clamp(local,-other.extent,other.extent);
        float dist = length(normal);
        float thickness = other.radius+ball.radius;
        if (dist > 1e-8) {
            if (dist >= thickness) return false;
            normal = other.axes * (normal/dist);
            hit.depth = thickness-dist;
        } else {
            vec3 gap = other.extent - abs(local);
            int k = gap.y < gap.x ? 1 : 0;
            if (gap.z < gap[k]) k=2;
            normal = local[k] < 0.0 ? -other.axes[k] : other.axes[k];
            hit.depth = thickness+gap[k];
        }
        hit.point = ball.center+normal*(hit.depth-ball.radius);
        hit.normal = sphereA ? normal : -normal;
        return hit.depth>0.0;
    }
    hit.depth=3.402823e38;
    for (int k=0;k<3;k++) {
        if (separating(a,b,a.axes[k],hit) || separating(a,b,b.axes[k],hit)) return false;
    }
    for (int k=0;k<3;k++) {
        for (int l=0;l<3;l++) {
            if (separating(a,b,cross(a.axes[k],b.axes[l]),hit)) return false;
        }
    }
    if (a.radius>0.0 && outsideCapsule(a,b,false,hit)) return false;
    if (b.radius>0.0 && outsideCapsule(a,b,true,hit)) return false;
    vec3 point=closest(b,closest(a,b.center));
    vec3 center=(closest(a,point)+point)*0.5;
    hit.point=center+hit.normal*(dot(a.center-center,hit.normal)-span(a,hit.normal)+0.5*hit.depth);
    return true;
}

vec3 displacement(Body b, vec3 arm) {
    return b.p-b.previous + arm-rotated(b.prior,rotated(conjugateQ(b.q),arm));
}

void separate(inout Body a, vec3 arm, vec3 axis, float amount, float overlap) {
    vec3 torque = response(a,cross(arm,axis));
    a.p += axis * (a.mass*amount);
    a.q = turned(a.q,torque*amount);
    if (overlap!=0.0) {
        a.previous += axis * (a.mass*overlap);
        a.prior = turned(a.prior,torque*overlap);
    }
}

void correct(inout Body a, Body b, Contact hit, bool bounce) {
    vec3 armA=hit.point-a.p, armB=hit.point-b.p;
    vec3 normal=hit.normal;
    float weight = a.mass==0.0 && b.mass==0.0 ? pivot(a,armA)+pivot(b,armB) :
        effective(a,armA,normal)+effective(b,armB,normal);
    if (weight<1e-12) return;
    vec3 travel=displacement(a,armA)-displacement(b,armB);
    float approach=dot(travel,normal);
    float rebound=bounce && approach < -0.002 ? max(a.rebound,b.rebound) : 0.0;
    float amount=(hit.depth-rebound*approach)/weight;
    float overlap=max(hit.depth+min(approach,0.0),0.0)/weight;
    separate(a,armA,normal,amount,overlap);
    vec3 side=travel-normal*approach;
    float slip=length(side);
    if (slip<=1e-9) return;
    vec3 axis=side/slip;
    float tangent=effective(a,armA,axis)+effective(b,armB,axis);
    if (tangent<1e-12) return;
    float friction=sqrt(max(a.friction*b.friction,0.0));
    separate(a,armA,axis,-min(slip/tangent,friction*(amount-overlap)),0.0);
}

void reduceBounds() {
    uint n=count-1u;
    for (uint i=first; i*tileSize<n; i+=stride) {
        vec3 lo=vec3(3.402823e38), hi=-lo;
        uint end=min(n,(i+1u)*tileSize);
        for (uint j=i*tileSize; j<end; j++) {
            vec3 p=readValue(motions+6u*j).xyz;
            float r=readValue(properties+4u*j+2u).x;
            lo=min(lo,p-r);
            hi=max(hi,p+r);
        }
        data[tiles+2u*i]=floatBitsToUint(vec4(lo,0));
        data[tiles+2u*i+1u]=floatBitsToUint(vec4(hi,0));
    }
}

void collide(bool bounce) {
    uint n=count-1u;
    for (uint i=first;i<n;i+=stride) {
        Body a=loadBody(i);
        if (!a.movable) continue;
        uint pa=properties+4u*i;
        uvec2 masks=data[pa+3u].xy;
        float radius=readValue(pa+2u).x;
        Contact hit;
        for (uint tile=0u;tile*tileSize<n;++tile) {
            vec3 lo=readValue(tiles+2u*tile).xyz;
            vec3 hi=readValue(tiles+2u*tile+1u).xyz;
            if (any(lessThan(a.p+radius,lo)) || any(greaterThan(a.p-radius,hi))) continue;
            uint end=min(n,(tile+1u)*tileSize);
            for (uint j=tile*tileSize; j<end; j++) {
                if (i==j) continue;
                uint pb=properties+4u*j;
                uvec2 other=data[pb+3u].xy;
                if (((masks.x & other.y) | (masks.y & other.x))!=0u) continue;
                vec3 delta=a.p-readValue(motions+6u*j).xyz;
                float reach=radius+readValue(pb+2u).x;
                if (dot(delta,delta)>=reach*reach) continue;
                Body b=loadBody(j);
                Shape sa=shape(i,a), sb=shape(j,b);
                bool flip=i>j;
                if (!contact(flip?sb:sa,flip?sa:sb,hit)) continue;
                if (flip) hit.normal=-hit.normal;
                correct(a,b,hit,bounce);
            }
        }
        for (uint k=0u;k<options.z;k++) {
            uint at=frame+3u+3u*count+2u*k;
            vec4 center=readValue(at);
            vec3 extent=readValue(at+1u).xyz;
            if (any(greaterThan(abs(a.p-center.xyz),extent+radius))) continue;
            Shape block=Shape(center.xyz,extent,0.0,mat3(1));
            if (!contact(shape(i,a),block,hit)) continue;
            Body b=Body(center.xyz,vec4(0,0,0,1),center.xyz,vec4(0,0,0,1),
                vec3(0),0.0,a.friction,0.0,false);
            correct(a,b,hit,bounce);
        }
        storeBody(scratch+4u*i,a);
    }
}

void applyContacts() {
    for (uint i=first; i<count-1u; i+=stride) {
        if (data[properties+4u*i+2u].w == 0u) continue;
        for (uint k=0u;k<4u;++k) data[motions+6u*i+k]=data[scratch+4u*i+k];
    }
}

void publish() {
    for (uint i=first; i<count-1u; i+=stride) {
        data[base+3u+2u*i]=data[motions+6u*i];
        data[base+4u+2u*i]=data[motions+6u*i+1u];
    }
}

uint boneCount, bodyTable, boneTable, rootMatrix, paletteBase, bodyWorld, volumes;

mat4 affineAt(uint at) {
    return transpose(mat4(readValue(at),readValue(at+1u),readValue(at+2u),vec4(0,0,0,1)));
}

void writeAffine(uint at, mat4 transform) {
    mat4 rows=transpose(transform);
    data[at]=floatBitsToUint(rows[0]);
    data[at+1u]=floatBitsToUint(rows[1]);
    data[at+2u]=floatBitsToUint(rows[2]);
}

vec4 quaternion(mat3 m) {
    float x=m[0].x, y=m[1].y, z=m[2].z;
    vec4 q;
    if (x+y+z>0.0) {
        q=vec4(m[1].z-m[2].y,m[2].x-m[0].z,m[0].y-m[1].x,1.0+x+y+z);
    } else if (x>y && x>z) {
        q=vec4(1.0+x-y-z,m[1].x+m[0].y,m[2].x+m[0].z,m[1].z-m[2].y);
    } else if (y>z) {
        q=vec4(m[1].x+m[0].y,1.0+y-x-z,m[2].y+m[1].z,m[2].x-m[0].z);
    } else {
        q=vec4(m[2].x+m[0].z,m[2].y+m[1].z,1.0+z-x-y,m[0].y-m[1].x);
    }
    return normalize(q);
}

mat4 bodyMatrix(uint i) {
    uint state=motions+6u*i;
    mat4 transform=mat4(basis(readValue(state+1u)));
    transform[3].xyz=readValue(state).xyz*readValue(frame+2u).w;
    return affineAt(rootMatrix+3u)*transform*affineAt(bodyTable+6u*i+3u);
}

mat4 boneTransform(uint joint, bool driven) {
    mat4 chain=mat4(1.0);
    uint index=joint;
    while (index<boneCount) {
        uint at=boneTable+index*10u;
        uvec3 info=data[at].xyz;
        if (info.y<count && (driven || options.y==0u)) {
            mat4 driver=driven ? bodyMatrix(info.y) : affineAt(bodyWorld+info.y*3u);
            chain=driver*chain;
            break;
        }
        uint inputAt=rootMatrix+6u+4u*index;
        if (data[inputAt+3u].w != 0u) {
            mat4 delta=mat4(readValue(inputAt),readValue(inputAt+1u),readValue(inputAt+2u),readValue(inputAt+3u));
            chain=affineAt(at+1u)*delta*affineAt(at+4u)*chain;
        }
        index=info.x;
    }
    uint bone=boneTable+10u*joint;
    if (data[bone].z!=0u) chain=chain*affineAt(bone+7u);
    return chain;
}

void driveBodies() {
    for (uint i=first; i<count; i+=stride) {
        uint prop=properties+4u*i;
        uint bone=data[prop+3u].z;
        if (bone>=boneCount) continue;
        if (options.y==0u && readValue(prop+1u).w>0.0) continue;
        mat4 target=affineAt(rootMatrix)*boneTransform(bone,false)*affineAt(bodyTable+6u*i);
        uint dst=frame+3u+3u*i;
        data[dst].xyz=floatBitsToUint(target[3].xyz);
        mat3 axes=mat3(normalize(target[0].xyz),normalize(target[1].xyz),normalize(target[2].xyz));
        data[dst+1u]=floatBitsToUint(quaternion(axes));
    }
}

void skinPalette() {
    for (uint i=first; i<boneCount; i+=stride) {
        mat4 skin=boneTransform(i,true);
        writeAffine(paletteBase+3u*i,skin);
        uint dst=paletteBase+3u*boneCount+5u*i;
        writeAffine(dst,skin);
        vec4 real=quaternion(mat3(skin));
        mat3 diff=matrixCompMult(mat3(skin)-basis(real),mat3(skin)-basis(real));
        vec3 peak=max(diff[0],max(diff[1],diff[2]));
        if (any(greaterThan(peak,vec3(1e-8)))) real=vec4(0.0);
        data[dst+3u]=floatBitsToUint(real);
        data[dst+4u]=floatBitsToUint(product(vec4(skin[3].xyz*0.5,0.0),real));
    }
    for (uint i=first; i<count-1u; i+=stride) {
        writeAffine(bodyWorld+3u*i,bodyMatrix(i));
        uint prop=properties+4u*i;
        uint state=motions+6u*i;
        uint dst=volumes+5u*i;
        mat3 axes=basis(readValue(state+1u));
        data[dst]=uvec4(data[state].xyz,data[prop].w);
        data[dst+1u]=uvec4(data[prop].xyz,data[prop+2u].x);
        data[dst+2u]=uvec4(floatBitsToUint(axes[0]),data[prop+3u].x);
        data[dst+3u]=uvec4(floatBitsToUint(axes[1]),data[prop+3u].y);
        data[dst+4u]=uvec4(floatBitsToUint(axes[2]),0u);
    }
}

void syncBodies() {
    memoryBarrierBuffer();
    barrier();
}

void main() {
    first=gl_GlobalInvocationID.x;
    stride=gl_WorkGroupSize.x*gl_NumWorkGroups.x;
    base=gl_WorkGroupID.y*(uint(data.length())/gl_NumWorkGroups.y);
    uvec4 layoutA=data[base];
    uvec4 layoutB=data[base+1u];
    count=layoutA.x;
    frame=base+layoutA.y;
    motions=base+layoutA.z;
    properties=base+layoutA.w;
    groups=base+layoutB.x;
    colors=layoutB.y;
    scratch=base+layoutB.z;
    tiles=base+layoutB.w;
    tileSize=data[base+2u].x;
    options=data[frame];
    vec4 forces=readValue(frame+1u);
    gravity=forces.xyz;
    dt=forces.w;
    boneCount=data[base+2u].z;
    bodyTable=base+data[base+2u].w;
    boneTable=bodyTable+6u*count;
    rootMatrix=frame+3u+3u*count+2u*(options.z+options.w);
    paletteBase=base+3u+2u*count;
    bodyWorld=paletteBase+8u*boneCount;
    volumes=bodyWorld+3u*count;
    uint phase=command.x;
    if (phase==10u || (phase==0u && boneCount!=0u)) {
        driveBodies();
        if (phase==10u) return;
        syncBodies();
    }
    if (phase==0u) {
        initializeBodies();
        syncBodies();
        for(uint left=options.x;left>0u;--left){
            advance(left);
            syncBodies();
            for(uint pass=0u;pass<data[base+2u].y;++pass){
                for(uint g=0u;g<colors;g++){
                    solveJoints(pass,g);
                    syncBodies();
                }
                if (pass%2u==1u) {
                    reduceBounds();
                    syncBodies();
                    collide(pass==1u);
                    syncBodies();
                    applyContacts();
                    syncBodies();
                }
            }
            finishStep();
            syncBodies();
        }
        publish();
    } else if(phase==1u) initializeBodies();
    else if(phase==2u) advance(command.y);
    else if(phase==3u) solveJoints(command.y,command.z);
    else if(phase==4u) reduceBounds();
    else if(phase==5u) collide(command.y!=0u);
    else if(phase==6u) applyContacts();
    else if(phase==7u) finishStep();
    else if(phase==8u) publish();
    if (phase==0u || phase==9u) skinPalette();
}

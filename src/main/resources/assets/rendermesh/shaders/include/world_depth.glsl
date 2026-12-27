uniform sampler2D SceneDepth;

vec4 depthPoint(vec2 uv, float scale) {
    ivec2 size = textureSize(SceneDepth, 0);
    ivec2 xy = clamp(ivec2(uv * vec2(size)), ivec2(0), size - 1);
    vec2 pixel = (vec2(xy) + 0.5) / vec2(size);
    float depth = texelFetch(SceneDepth, xy, 0).r;
    return vec4(pixel * 2.0 - 1.0, depth * scale + (1.0 - scale), depth);
}

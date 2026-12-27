uniform sampler2D entityInstanceTransforms;
mat4 entityInstanceView;

mat4 readInstanceView(mat4 original) {
    int index = gl_InstanceID;
    if (index == 0) return original;
    ivec2 size = textureSize(entityInstanceTransforms, 0);
    if (size.x != 4 || index >= size.y) return original;
    return mat4(
        texelFetch(entityInstanceTransforms, ivec2(0, index), 0),
        texelFetch(entityInstanceTransforms, ivec2(1, index), 0),
        texelFetch(entityInstanceTransforms, ivec2(2, index), 0),
        texelFetch(entityInstanceTransforms, ivec2(3, index), 0)
    );
}

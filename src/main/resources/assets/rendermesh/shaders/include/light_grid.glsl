#ifndef LIGHT_GRID
#define LIGHT_GRID
ivec4 lightRange(samplerBuffer source, float size, vec3 p) {
    if (size >= 0.0) return ivec4(int(size), -1, 0, 0);
    int first = 1 - 4 * int(size);
    vec4 grid = texelFetch(source, first);
    ivec4 cells = ivec4(texelFetch(source, first + 1));
    ivec3 cell = ivec3(clamp((p - grid.xyz) * grid.w, vec3(0), vec3(cells.xyz - 1)));
    int offset = (cell.z * cells.y + cell.y) * cells.x + cell.x;
    return ivec4(texelFetch(source, cells.w + offset));
}

int lightRecord(samplerBuffer source, ivec4 span, int slot) {
    if (span.y < 0) return slot * 4 + 1;
    if (slot < 2) return slot == 0 ? span.z : span.w;
    int item = slot - 2;
    return int(texelFetch(source, span.y + (item >> 2))[item & 3]);
}
#endif

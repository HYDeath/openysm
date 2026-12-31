#version 330
#extension GL_ARB_separate_shader_objects : require

// YSM GPU skinning, vertex stage only. The fragment stage is vanilla's core/entity (ALPHA_CUTOUT, no PER_FACE_LIGHTING),
// so this stage must produce exactly the same varyings as minecraft:core/entity.vsh for that define set.
#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec3 Normal;
layout(location = 3) in uint BoneIdx;

uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

// 7 RGBA32F texels per bone: 4 for the model matrix columns (root pose * bone), 3 for the normal matrix columns.
// A bone that is hidden this frame is uploaded as all zeros.
uniform samplerBuffer BoneData;

layout(std140) uniform YsmDraw {
    vec4 Tint;
    ivec2 OverlayUV;
    ivec2 LightUV;
    // x = texture index (0..15, clamped), y = 1: skip the quads that need real blending in this texture
    // (they are drawn by the CPU translucent pass), 0: draw every quad,
    // z = first texel of this draw's bones in BoneData (OpenGL binds the whole buffer and ignores the slice offset)
    ivec4 Options;
};

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 4) out vec4 lightMapColor;
layout(location = 5) out vec4 overlayColor;
layout(location = 6) out vec2 texCoord0;

void main() {
    int bone = int(BoneIdx & 0xFFFFu);
    uint translucentBits = BoneIdx >> 16;
    int base = Options.z + bone * 7;
    mat4 boneMat = mat4(texelFetch(BoneData, base), texelFetch(BoneData, base + 1), texelFetch(BoneData, base + 2), texelFetch(BoneData, base + 3));

    bool translucentHere = Options.y != 0 && ((translucentBits >> uint(clamp(Options.x, 0, 15))) & 1u) != 0u;
    if (boneMat[3][3] == 0.0 || translucentHere) {
        // hidden bone, or a quad the CPU translucent pass draws: push the vertex far outside the clip volume so the triangle is discarded
        gl_Position = vec4(4.0, 4.0, 4.0, 1.0);
        sphericalVertexDistance = 0.0;
        cylindricalVertexDistance = 0.0;
        vertexColor = vec4(0.0);
        lightMapColor = vec4(0.0);
        overlayColor = vec4(0.0);
        texCoord0 = vec2(0.0);
        return;
    }

    mat3 boneNormal = mat3(texelFetch(BoneData, base + 4).xyz, texelFetch(BoneData, base + 5).xyz, texelFetch(BoneData, base + 6).xyz);
    vec3 worldPos = (boneMat * vec4(Position, 1.0)).xyz;
    vec3 worldNormal = boneNormal * Normal;
    float normalLength = length(worldNormal);
    if (normalLength > 1.0e-8) {
        worldNormal /= normalLength;
    }

    // Push GPU-drawn faces a hair further from the camera (0.01 % of their distance; the ray through each vertex is unchanged,
    // so nothing moves on screen). Semi-transparent faces of the same model are drawn by the CPU pass with slightly different
    // floating-point results; where such a layer lies exactly on an opaque face (hair sheen, blush, eye highlights) the two
    // used to win the depth test in turn from frame to frame, which flickered. With every face on the CPU they matched exactly
    // and the later translucent layer always won; this restores that.
    gl_Position = ProjMat * ModelViewMat * vec4(worldPos * 1.0001, 1.0);

    sphericalVertexDistance = fog_spherical_distance(worldPos);
    cylindricalVertexDistance = fog_cylindrical_distance(worldPos);
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, worldNormal, Tint);
    lightMapColor = sample_lightmap(Sampler2, LightUV);
    overlayColor = texelFetch(Sampler1, OverlayUV, 0);
    texCoord0 = UV0;
}

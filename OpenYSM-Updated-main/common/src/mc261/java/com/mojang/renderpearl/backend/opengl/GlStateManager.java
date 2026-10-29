package com.mojang.renderpearl.backend.opengl;

/**
 * 26.3 moved OpenGL state helpers into renderpearl and added a draw-buffer argument
 * to blend enable. 26.1.2 still has the same operations on blaze3d.
 */
public final class GlStateManager {
    private GlStateManager() {
    }

    public static void _enableBlend(int ignored) {
        com.mojang.blaze3d.opengl.GlStateManager._enableBlend();
    }

    public static void _disableBlend(int ignored) {
        com.mojang.blaze3d.opengl.GlStateManager._disableBlend();
    }

    public static void _blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        com.mojang.blaze3d.opengl.GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public static void _disableCull() {
        com.mojang.blaze3d.opengl.GlStateManager._disableCull();
    }

    public static void _disableDepthTest() {
        com.mojang.blaze3d.opengl.GlStateManager._disableDepthTest();
    }

    public static void _glUseProgram(int program) {
        com.mojang.blaze3d.opengl.GlStateManager._glUseProgram(program);
    }

    public static void _glBindVertexArray(int array) {
        com.mojang.blaze3d.opengl.GlStateManager._glBindVertexArray(array);
    }

    public static void _activeTexture(int texture) {
        com.mojang.blaze3d.opengl.GlStateManager._activeTexture(texture);
    }

    public static void _bindTexture(int texture) {
        com.mojang.blaze3d.opengl.GlStateManager._bindTexture(texture);
    }

    public static int _glGenBuffers() {
        return com.mojang.blaze3d.opengl.GlStateManager._glGenBuffers();
    }

    public static void _glBindBuffer(int target, int buffer) {
        com.mojang.blaze3d.opengl.GlStateManager._glBindBuffer(target, buffer);
    }

    public static void _glDeleteBuffers(int buffer) {
        com.mojang.blaze3d.opengl.GlStateManager._glDeleteBuffers(buffer);
    }
}

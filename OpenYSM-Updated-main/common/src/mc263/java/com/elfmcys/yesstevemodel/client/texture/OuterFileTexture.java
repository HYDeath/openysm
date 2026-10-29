package com.elfmcys.yesstevemodel.client.texture;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.GpuFormat;
import rip.ysm.compat.oculus.ShadersTextureType;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.minecraft.client.renderer.texture.AbstractTexture;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

public class OuterFileTexture extends AbstractTexture implements ITextureMap {
    private final byte[] data;
    private NativeImage loadedImage;

    private Map<ShadersTextureType, OuterFileTexture> suffixTextures = Reference2ReferenceMaps.emptyMap();

    public OuterFileTexture(byte[] data) {
        this.data = data;
    }

    public void load() {
        if (RenderSystem.isOnRenderThread()) {
            doLoad();
        } else {
            RenderSystem.queueFencedTask(this::doLoad);
        }
    }

    public void doLoad() {
        try {
            this.loadedImage = NativeImage.read(new ByteArrayInputStream(data));
            GpuDevice gpuDevice = RenderSystem.getDevice();
            this.texture = gpuDevice.createTexture("OutFileTexture", 5, GpuFormat.RGBA8_UNORM, loadedImage.getWidth(), loadedImage.getHeight(), 1, 1);
            this.textureView = gpuDevice.createTextureView(this.texture);
            gpuDevice.createCommandEncoder().writeToTexture(this.texture, loadedImage);
            this.sampler = RenderSystem.getSamplerCache().getSampler(
                AddressMode.REPEAT, AddressMode.REPEAT,
                FilterMode.NEAREST, FilterMode.NEAREST,
                false
            );
        } catch (IOException e) {
            // 诊断：打印前 16 字节帮助定位是否为 WebP/AVIF 压缩字节直接投喂到 NativeImage.read()
            StringBuilder hexDump = new StringBuilder("[YSM] Failed to upload outer texture; first 16 bytes: ");
            int dumpLength = data == null ? 0 : Math.min(16, data.length);
            for (int i = 0; i < dumpLength; i++) {
                hexDump.append(String.format("%02x ", data[i] & 0xff));
            }
            YesSteveModel.LOGGER.error(hexDump.toString(), e);
        }
    }

    public void closeImage() {
        NativeImage image = this.loadedImage;
        this.loadedImage = null;
        if (image != null) {
            image.close();
        }
        for (OuterFileTexture suffix : this.suffixTextures.values()) {
            if (suffix != null) {
                suffix.closeImage();
            }
        }
    }

    public NativeImage getLoadedImage() {
        return loadedImage;
    }

    public void setSuffixTextures(Map<ShadersTextureType, OuterFileTexture> map) {
        this.suffixTextures = Reference2ReferenceMaps.unmodifiable(new Reference2ReferenceOpenHashMap<>(map));
    }

    public Map<ShadersTextureType, ? extends AbstractTexture> getSuffixTextures() {
        return this.suffixTextures;
    }
}

package com.elfmcys.yesstevemodel.client.texture;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.PictureSize;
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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

public class OuterFileTexture extends AbstractTexture implements ITextureMap {
    private final byte[] data;

    /** Only while the picture is on its way from {@link #decodeAhead} to {@link #load}. */
    private CompletableFuture<NativeImage> decoded;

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
        CompletableFuture<NativeImage> ahead = this.decoded;
        this.decoded = null;
        if (this.texture != null) {
            closeWhenDone(ahead);
            return; // the same picture under another name: loading it again would leave the first one behind
        }
        try (NativeImage image = ahead == null ? decode() : ahead.join()) {
            upload(image);
        } catch (Throwable e) { // too large for the card, broken, or no memory: never worth the game
            YesSteveModel.LOGGER.error("[YSM] A picture of {} bytes cannot be shown, plain grey instead: {}", this.data == null ? 0 : this.data.length, e.toString());
            close();
            try (NativeImage grey = new NativeImage(1, 1, false)) {
                grey.setPixel(0, 0, 0xFF9A9A9A);
                upload(grey);
            } catch (Throwable again) {
                YesSteveModel.LOGGER.error("[YSM] Not even grey", again);
            }
        }
    }

    /** 16 MB of native memory for 2048 x 2048: whoever gets it closes it as soon as the card has it. */
    private NativeImage decode() {
        int[] size = PictureSize.of(this.data);
        if (size == null || !ModelLimits.pictureFits(size[0], size[1])) {
            throw new IllegalArgumentException(size == null ? "no PNG" : size[0] + " x " + size[1] + " pixels, at most " + ModelLimits.MAX_PICTURE_SIDE + " a side");
        }
        try {
            return NativeImage.read(this.data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Decodes the picture on another thread, so that {@link #load} only has to hand it to the card. */
    public void decodeAhead(Executor executor) {
        if (this.texture == null && this.decoded == null) {
            this.decoded = CompletableFuture.supplyAsync(this::decode, executor);
        }
    }

    /** Whether {@link #load} would have to wait for nothing. */
    public boolean isDecoded() {
        CompletableFuture<NativeImage> ahead = this.decoded;
        return this.texture != null || ahead != null && ahead.isDone();
    }

    private static void closeWhenDone(CompletableFuture<NativeImage> ahead) {
        if (ahead != null) {
            ahead.thenAccept(NativeImage::close);
        }
    }

    private void upload(NativeImage image) {
        GpuDevice gpuDevice = RenderSystem.getDevice();
        this.texture = gpuDevice.createTexture("OutFileTexture", 5, GpuFormat.RGBA8_UNORM, image.getWidth(), image.getHeight(), 1, 1);
        this.textureView = gpuDevice.createTextureView(this.texture);
        gpuDevice.createCommandEncoder().writeToTexture(this.texture, image);
        this.sampler = RenderSystem.getSamplerCache().getSampler(
                AddressMode.REPEAT, AddressMode.REPEAT,
                FilterMode.NEAREST, FilterMode.NEAREST,
                false
        );
    }

    public void setSuffixTextures(Map<ShadersTextureType, OuterFileTexture> map) {
        this.suffixTextures = Reference2ReferenceMaps.unmodifiable(new Reference2ReferenceOpenHashMap<>(map));
    }

    public Map<ShadersTextureType, ? extends AbstractTexture> getSuffixTextures() {
        return this.suffixTextures;
    }
}

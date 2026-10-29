package rip.ysm.gpu.skin;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Owns the {@link YsmSkinMesh} of every model that has been drawn on the GPU. The handle lives in GeoModel.gpuMeshHandle. */
public final class YsmSkinMeshes {
    private static final ConcurrentHashMap<Long, YsmSkinMesh> MESHES = new ConcurrentHashMap<>();
    // distinct range so a stale handle from the old GL mesh map can never be mistaken for ours
    private static final AtomicLong IDS = new AtomicLong(1L << 40);
    private static final Set<GeoModel> FAILED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private YsmSkinMeshes() {
    }

    /** Render thread only. Returns null when this model can't be drawn on the GPU (the caller then uses the CPU path). */
    @Nullable
    public static YsmSkinMesh getOrBuild(GeoModel model) {
        long handle = model.gpuMeshHandle;
        if (handle != 0L) {
            YsmSkinMesh existing = MESHES.get(handle);
            if (existing != null) {
                return existing;
            }
        }
        if (FAILED.contains(model)) {
            return null;
        }
        try {
            YsmSkinMesh mesh = YsmSkinMesh.build(model);
            if (mesh == null) {
                FAILED.add(model);
                return null;
            }
            long id = IDS.getAndIncrement();
            MESHES.put(id, mesh);
            model.gpuMeshHandle = id;
            return mesh;
        } catch (Throwable t) {
            FAILED.add(model);
            YesSteveModel.LOGGER.warn("[YSM] GPU mesh build failed, this model stays on the CPU path: {}", t.toString());
            return null;
        }
    }

    /** Called when a model is unloaded. The buffers are closed on the render thread. */
    public static void dispose(long handle) {
        YsmSkinMesh mesh = MESHES.remove(handle);
        if (mesh != null) {
            Minecraft.getInstance().execute(mesh::close);
        }
    }
}

package com.elfmcys.yesstevemodel.client.renderer.layer;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.geckolib3.core.processor.IBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.geckolib3.util.RenderUtils;
import com.mojang.blaze3d.vertex.PoseStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Hangs a vanilla cape or elytra on the animated torso, at the top of its back,
 * scaled to that torso. Locator bones stay on their own pivot.
 */
public final class WearableAnchor {
    public enum Kind {
        LOCATOR,
        BODY,
        VANILLA
    }

    private static final String[] NAME_FALLBACK = {"UpperBody", "Body", "Torso", "Chest"};
    private static final float FIT_MIN = 0.25f;
    private static final float FIT_MAX = 2.5f;
    private static final float HEAD_GAP_PX = 2.5f;
    /** One entry for all players with a model, so nothing of a single player may be in it; it goes away with the model. */
    private static final Map<GeoModel, Resolved> CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<GeoModel, Boolean> LOGGED = Collections.synchronizedMap(new WeakHashMap<>());

    private WearableAnchor() {
    }

    public static Kind place(PoseStack poseStack, AnimatedGeoModel model, List<? extends IBone> dedicated, boolean capeInset) {
        if (dedicated != null && !dedicated.isEmpty()) {
            RenderUtils.prepMatrixForLocator(poseStack, dedicated);
            logOnce(model, dedicated.get(dedicated.size() - 1).getName(), "locator", chainNames(dedicated), 1.0f, "locator", 0.0f, 0.0f);
            return Kind.LOCATOR;
        }
        Resolved resolved = CACHE.computeIfAbsent(model.getGeoModel(), ignored -> resolve(model));
        if (resolved.kind == Kind.VANILLA) {
            RenderUtils.prepareVanillaWearableSpace(poseStack);
            logOnce(model, "vanilla", resolved.joint, "vanilla", 1.0f, "vanilla", 0.0f, 0.0f);
            return Kind.VANILLA;
        }
        for (int id : resolved.chain) {
            IBone bone = model.bones().get(id);
            if (bone != null) {
                RenderUtils.prepMatrixForBone(poseStack, bone);
            }
        }
        float back = resolved.back;
        if (capeInset && resolved.applyCapeInset) {
            back -= (2.0f * resolved.fit) / 16.0f;
        }
        poseStack.translate(resolved.centerX, resolved.top, back);
        poseStack.scale(-1.0f, -1.0f, 1.0f);
        poseStack.scale(resolved.fit, resolved.fit, resolved.fit);
        logOnce(model, resolved.torso, resolved.joint, resolved.chainLabel, resolved.fit, resolved.fitSource, resolved.top * 16.0f, resolved.back * 16.0f);
        return Kind.BODY;
    }

    private static void logOnce(AnimatedGeoModel model, String torso, String joint, String chain, float fit, String source, float top, float back) {
        GeoModel geo = model.getGeoModel();
        if (LOGGED.putIfAbsent(geo, Boolean.TRUE) != null) {
            return;
        }
        YesSteveModel.LOGGER.info("[YSM] wear anchor torso={} joint={} chain={} fit={}({}) top={} back={}",
                torso, joint, chain, String.format(Locale.ROOT, "%.2f", fit), source,
                String.format(Locale.ROOT, "%.1f", top),
                String.format(Locale.ROOT, "%.1f", back));
    }

    private static Resolved resolve(AnimatedGeoModel model) {
        GeoBone head = findNamed(model, "Head");
        if (head == null && !model.headBones().isEmpty()) {
            IBone last = model.headBones().get(model.headBones().size() - 1);
            if (last != null) {
                head = findNamed(model, last.getName());
            }
        }
        if (head != null) {
            List<GeoBone> above = ancestors(model, head);
            if (!above.isEmpty() && head.getName().equals(above.get(above.size() - 1).getName())) {
                above.remove(above.size() - 1);
            }
            int[] chain = boneIds(model, above);
            if (chain.length > 0) {
                GeoBone torso = deepestBelow(above, head.getPivotY());
                Cube cube = torso == null ? null : largestCube(model, torso.getName());
                Fit fit = fitFromJoints(model, head);
                if (fit == null) {
                    fit = fitFromCube(cube);
                }
                if (fit == null) {
                    fit = new Fit(clamp(head.getPivotY() / 24.0f), "neck");
                }
                float neckZ = head.getPivotZ() / 16.0f;
                float back = neckZ + (2.0f * fit.value) / 16.0f;
                if (cube != null && cubeReasonable(cube, neckZ)) {
                    back = cube.maxZ;
                }
                Resolved resolved = new Resolved();
                resolved.kind = Kind.BODY;
                resolved.chain = chain;
                resolved.chainLabel = names(above);
                resolved.fit = fit.value;
                resolved.fitSource = fit.source;
                resolved.centerX = head.getPivotX() / 16.0f;
                resolved.top = head.getPivotY() / 16.0f;
                resolved.back = back;
                resolved.torso = torso != null ? torso.getName() : above.get(above.size() - 1).getName();
                resolved.joint = head.getName();
                resolved.applyCapeInset = cube != null && back == cube.maxZ;
                return resolved;
            }
        }
        for (String name : NAME_FALLBACK) {
            Resolved named = fromBone(model, findNamed(model, name), "name");
            if (named != null) {
                return named;
            }
        }
        Resolved vanilla = new Resolved();
        vanilla.kind = Kind.VANILLA;
        vanilla.joint = "none";
        vanilla.torso = "vanilla";
        vanilla.chainLabel = "vanilla";
        vanilla.fitSource = "vanilla";
        vanilla.fit = 1.0f;
        return vanilla;
    }

    private static boolean cubeReasonable(Cube cube, float neckZ) {
        float height = (cube.maxY - cube.minY) * 16.0f;
        float depth = (cube.maxZ - cube.minZ) * 16.0f;
        float behind = (cube.maxZ - neckZ) * 16.0f;
        return height >= 4.0f && height >= depth && behind >= -2.0f && behind <= Math.max(height, 8.0f);
    }

    private static Fit fitFromJoints(AnimatedGeoModel model, GeoBone head) {
        GeoBone leftArm = findNamed(model, "LeftArm");
        GeoBone rightArm = findNamed(model, "RightArm");
        GeoBone leftLeg = findNamed(model, "LeftLeg");
        GeoBone rightLeg = findNamed(model, "RightLeg");
        Float shoulder = null;
        if (leftArm != null && rightArm != null) {
            float span = Math.abs(leftArm.getPivotX() - rightArm.getPivotX()) / 10.0f;
            if (span > 0.0f) {
                shoulder = span;
            }
        }
        Float torso = null;
        if (head != null && leftLeg != null && rightLeg != null) {
            float hip = (leftLeg.getPivotY() + rightLeg.getPivotY()) * 0.5f;
            float span = (head.getPivotY() - hip) / 12.0f;
            if (span > 0.0f) {
                torso = span;
            }
        }
        if (shoulder != null && torso != null) {
            return new Fit(clamp((float) Math.sqrt(shoulder * torso)), "joints");
        }
        if (shoulder != null) {
            return new Fit(clamp(shoulder), "joints");
        }
        if (torso != null) {
            return new Fit(clamp(torso), "joints");
        }
        return null;
    }

    private static Fit fitFromCube(Cube cube) {
        if (cube == null) {
            return null;
        }
        float width = (cube.maxX - cube.minX) * 16.0f;
        float height = (cube.maxY - cube.minY) * 16.0f;
        if (width <= 0.0f || height <= 0.0f) {
            return null;
        }
        return new Fit(clamp((float) Math.sqrt((width / 8.0f) * (height / 12.0f))), "cubes");
    }

    private static Resolved fromBone(AnimatedGeoModel model, GeoBone torso, String joint) {
        if (torso == null) {
            return null;
        }
        Cube cube = largestCube(model, torso.getName());
        if (cube == null) {
            return null;
        }
        int[] chain = boneIds(model, ancestors(model, torso));
        if (chain.length == 0) {
            return null;
        }
        float width = (cube.maxX - cube.minX) * 16.0f;
        float height = (cube.maxY - cube.minY) * 16.0f;
        Resolved resolved = new Resolved();
        resolved.kind = Kind.BODY;
        resolved.chain = chain;
        resolved.chainLabel = names(ancestors(model, torso));
        resolved.fit = clamp((float) Math.sqrt(Math.max(0.0f, (width / 8.0f) * (height / 12.0f))));
        resolved.fitSource = "cubes";
        resolved.centerX = (cube.minX + cube.maxX) * 0.5f;
        resolved.top = cube.maxY;
        resolved.back = cube.maxZ;
        resolved.applyCapeInset = true;
        resolved.torso = torso.getName();
        resolved.joint = joint;
        return resolved;
    }

    private static GeoBone deepestBelow(List<GeoBone> chain, float headPivotY) {
        for (int i = chain.size() - 2; i >= 0; i--) {
            if (headPivotY - chain.get(i).getPivotY() > HEAD_GAP_PX) {
                return chain.get(i);
            }
        }
        return null;
    }

    private static List<GeoBone> ancestors(AnimatedGeoModel model, GeoBone target) {
        Map<String, GeoBone> byName = new java.util.HashMap<>();
        for (GeoBone bone : model.getGeoModel().bones) {
            byName.putIfAbsent(bone.getName(), bone);
        }
        List<GeoBone> stack = new ArrayList<>();
        GeoBone current = target;
        int guard = 0;
        while (current != null && guard++ < 64) {
            stack.add(current);
            String parent = current.parentName;
            current = parent == null || parent.isEmpty() ? null : byName.get(parent);
        }
        Collections.reverse(stack);
        return stack;
    }

    private static int[] boneIds(AnimatedGeoModel model, List<GeoBone> geos) {
        return geos.stream().mapToInt(GeoBone::getBoneId).filter(id -> model.bones().containsKey(id)).toArray();
    }

    private static GeoBone findNamed(AnimatedGeoModel model, String name) {
        GeoBone ignoreCase = null;
        for (GeoBone bone : model.getGeoModel().bones) {
            if (name.equals(bone.getName())) {
                return bone;
            }
            if (ignoreCase == null && name.equalsIgnoreCase(bone.getName())) {
                ignoreCase = bone;
            }
        }
        return ignoreCase;
    }

    private static Cube largestCube(AnimatedGeoModel model, String name) {
        List<GeoModel.BakedBone> baked = model.getGeoModel().bakedBones;
        if (baked == null) {
            return null;
        }
        Cube best = null;
        for (GeoModel.BakedBone bone : baked) {
            if (!name.equals(bone.name)) {
                continue;
            }
            for (GeoModel.BakedCube cube : bone.cubes) {
                Cube box = bounds(cube);
                if (box != null && (best == null || box.volume() > best.volume())) {
                    best = box;
                }
            }
        }
        return best;
    }

    private static Cube bounds(GeoModel.BakedCube cube) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        boolean any = false;
        for (GeoModel.BakedQuad quad : cube.quads) {
            if (quad.positions == null) {
                continue;
            }
            for (var position : quad.positions) {
                if (position == null) {
                    continue;
                }
                any = true;
                minX = Math.min(minX, position.x());
                minY = Math.min(minY, position.y());
                minZ = Math.min(minZ, position.z());
                maxX = Math.max(maxX, position.x());
                maxY = Math.max(maxY, position.y());
                maxZ = Math.max(maxZ, position.z());
            }
        }
        if (!any || maxX - minX < 1.0e-4f) {
            return null;
        }
        return new Cube(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static String names(List<GeoBone> bones) {
        StringBuilder builder = new StringBuilder();
        for (GeoBone bone : bones) {
            if (builder.length() > 0) {
                builder.append('>');
            }
            builder.append(bone.getName());
        }
        return builder.toString();
    }

    private static String chainNames(List<? extends IBone> bones) {
        StringBuilder builder = new StringBuilder();
        for (IBone bone : bones) {
            if (bone == null) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('>');
            }
            builder.append(bone.getName());
        }
        return builder.toString();
    }

    private static float clamp(float fit) {
        if (fit < FIT_MIN || Float.isNaN(fit)) {
            return FIT_MIN;
        }
        return Math.min(fit, FIT_MAX);
    }

    private static final class Resolved {
        Kind kind = Kind.VANILLA;
        int[] chain = {};
        float centerX;
        float top;
        float back;
        float fit = 1.0f;
        String fitSource = "vanilla";
        String chainLabel = "vanilla";
        String torso = "vanilla";
        String joint = "none";
        boolean applyCapeInset;
    }

    private record Fit(float value, String source) {
    }

    private record Cube(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        float volume() {
            return (maxX - minX) * (maxY - minY) * (maxZ - minZ);
        }
    }
}

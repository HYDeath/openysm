package com.elfmcys.yesstevemodel.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.common.EntityEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import rip.ysm.api.PlatformAPI;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class EntityJoinCallbackEvent {

    private static final Cache<Integer, List<Consumer<Entity>>> callbackCache = CacheBuilder.newBuilder().maximumSize(4096).expireAfterAccess(30, TimeUnit.SECONDS).build();

    /** Packets kept for an entity that is not here yet; of more than these the oldest go. */
    private static final int MAX_CALLBACKS = 256;

    /** Of these, scripts: many of them must not push the model packet out. */
    private static final int MAX_SCRIPTS = 64;

    private record Script(Consumer<Entity> action) implements Consumer<Entity> {
        @Override
        public void accept(Entity entity) {
            this.action.accept(entity);
        }
    }

    private EntityJoinCallbackEvent() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        EntityEvent.ADD.register((entity, level) -> {
            if (!YesSteveModel.isAvailable() || !level.isClientSide()) {
                return EventResult.pass();
            }
            List<Consumer<Entity>> list = callbackCache.getIfPresent(entity.getId());
            if (list != null) {
                for (Consumer<Entity> entityConsumer : list) {
                    entityConsumer.accept(entity);
                }
            }
            callbackCache.invalidate(entity.getId());
            return EventResult.pass();
        });
    }

    public static void addCallback(int i, Consumer<Entity> consumer) {
        Minecraft.getInstance().execute(() -> {
            ClientLevel clientLevel = Minecraft.getInstance().level;
            if (clientLevel != null) {
                Entity entity = clientLevel.getEntity(i);
                if (entity != null) {
                    consumer.accept(entity);
                } else {
                    addToCallbackList(i, consumer);
                }
            }
        });
    }

    /** Like {@link #addCallback}, for a molang script. */
    public static void addScript(int i, Consumer<Entity> consumer) {
        addCallback(i, new Script(consumer));
    }

    /**
     * Entity ids belong to one server: what still waits when the client leaves it must not reach whoever has the same id on the next one.
     * The quit event is not enough, it does not fire when a proxy moves the player to another server.
     */
    public static void forgetWaiting() {
        callbackCache.invalidateAll();
    }

    private static void addToCallbackList(int i, Consumer<Entity> consumer) {
        List<Consumer<Entity>> arrayList = callbackCache.getIfPresent(i);
        if (arrayList == null) {
            arrayList = new ArrayList<>(3);
            callbackCache.put(i, arrayList);
        }
        if (consumer instanceof Script && arrayList.stream().filter(Script.class::isInstance).count() >= MAX_SCRIPTS) {
            arrayList.remove(arrayList.stream().filter(Script.class::isInstance).findFirst().orElseThrow());
        } else if (arrayList.size() >= MAX_CALLBACKS) {
            arrayList.remove(0);
        }
        arrayList.add(consumer);
    }
}
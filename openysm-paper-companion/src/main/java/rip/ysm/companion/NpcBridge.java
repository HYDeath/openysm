package rip.ysm.companion;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * FancyNpcs 集成层：把 NPC 的 YSM 模型状态转交给 {@link OpenYSMCompanion} 发给代理。
 *
 * <p>全部通过反射调用 FancyNpcs 的公开 API（{@code de.oliver.fancynpcs.api.*}）。这样服务端可以完全不装
 * FancyNpcs 而不影响 YSM 的其余功能，本插件也不会因为 FancyNpcs 版本差异在类加载阶段直接抛错。</p>
 *
 * <p>NPC 在 FancyNpcs 里是「包级假 ServerPlayer」——从不加入世界，因此 Paper 的
 * {@code PlayerTrackEntityEvent} 永远不会为它触发。「某个观察者刚看到这个 NPC」的唯一可靠信号是
 * FancyNpcs 自己的 {@code NpcSpawnEvent(npc, viewer)}。</p>
 *
 * <p>模型值一律在「观察者看到 NPC」的那一刻从 {@code NpcData} 现读，而不是依赖属性 apply 回调的时机：
 * apply 发生在 {@code Npc.update()} 内，那时 {@code getEntityId()} 可能还是 -1，早读会漏掉。</p>
 */
final class NpcBridge implements Listener {

    /** 属性名：值格式 {@code modelId|textureId}，空串表示该 NPC 不使用 YSM 模型。 */
    static final String ATTRIBUTE_NAME = "ysm_model";

    /** 第二个属性：该 NPC 持续播放的 YSM 动作名（空串表示不播）。与模型分开存，便于单独清除。 */
    static final String ACTION_ATTRIBUTE_NAME = "ysm_action";

    /**
     * 第三个「属性」其实不是属性：点击动作走 FancyNpcs 原生的 {@code NpcAction} 机制
     * （{@code ysm_action_once}），由 {@link YsmClickAction} 实现。这样管理员能用现成的
     * {@code /npc action <npc> add right_click ysm_action_once <动作名>} 绑定，
     * 触发时机、冷却、ANY_CLICK 叠加顺序都由 FancyNpcs 负责，我们不用另造一套。
     */
    static final String CLICK_ACTION_NAME = YsmClickAction.ACTION_NAME;
    /** 存入 NpcData 的触发配置：ANY|动作 / RIGHT|动作 / LEFT|动作。 */
    static final String CLICK_ACTION_ATTRIBUTE_NAME = "ysm_click_action";

    /** 单个字段的长度上限，防止有人往属性里塞超长字符串。 */
    private static final int MAX_FIELD_LENGTH = 256;

    private final OpenYSMCompanion plugin;
    private final Logger logger;

    private boolean present;

    // ---- 反射句柄：init() 内解析一次，之后只做调用 ----
    /** {@code de.oliver.fancynpcs.api.NpcManager} 接口方法。 */
    private Method npcManagerGetAll;
    /** {@code de.oliver.fancynpcs.api.Npc} 接口方法。 */
    private Method npcGetData;
    private Method npcGetEntityId;
    /** {@code de.oliver.fancynpcs.api.NpcData} 接口/类方法。 */
    private Method npcDataGetName;
    private Method npcDataGetAttributes;
    private Method npcDataGetActions;
    private Method npcDataAddAttribute;
    private Method npcDataRemoveAttribute;
    private Method npcDataAddAction;
    private Method npcDataRemoveAction;
    private Class<?> actionTriggerClass;
    private Class<?> npcActionClass;

    // 已注册的三个属性实例：写回 NpcData 时要给出同一个对象，不能新建。
    private Object modelAttribute;
    private Object actionAttribute;
    private Object clickActionAttribute;
    /** 注册进 FancyNpcs 的 {@code ysm_action_once} 动作实例。 */
    private Object clickActionInstance;
    /** {@code Npc.updateForAll()}：改完属性让 FancyNpcs 重新推给所有观察者。 */
    private Method npcUpdateForAll;

    NpcBridge(OpenYSMCompanion plugin, Logger logger) {
        this.plugin = plugin;
        this.logger = logger;
    }

    /** @return true 表示 FancyNpcs 存在且集成已就绪。 */
    boolean init() {
        try {
            Class<?> apiClass = Class.forName("de.oliver.fancynpcs.api.FancyNpcsPlugin");
            Object api = apiClass.getMethod("get").invoke(null);
            if (api == null) {
                return false;
            }
            Object npcManager = api.getClass().getMethod("getNpcManager").invoke(api);
            Object attrManager = api.getClass().getMethod("getAttributeManager").invoke(api);

            // 一律在 API 声明类型上解析方法，避免实现类是非 public 或方法来自父类时 getMethod 失败。
            Class<?> npcManagerClass = Class.forName("de.oliver.fancynpcs.api.NpcManager");
            Class<?> npcClass = Class.forName("de.oliver.fancynpcs.api.Npc");
            Class<?> npcDataClass = Class.forName("de.oliver.fancynpcs.api.NpcData");
            Class<?> attrManagerClass = Class.forName("de.oliver.fancynpcs.api.AttributeManager");

            this.npcManagerGetAll = npcManagerClass.getMethod("getAllNpcs");
            this.npcGetData = npcClass.getMethod("getData");
            this.npcGetEntityId = npcClass.getMethod("getEntityId");
            this.npcDataGetName = npcDataClass.getMethod("getName");
            this.npcDataGetAttributes = npcDataClass.getMethod("getAttributes");
            this.npcDataGetActions = npcDataClass.getMethod("getActions");
            this.npcUpdateForAll = npcClass.getMethod("updateForAll");
            // addAttribute(NpcAttribute,String) / removeAttribute(NpcAttribute) 的第一个参数在
            // init() 末尾拿到属性实例后再绑定，这里只解析一次签名里的属性类型。
            this.npcDataClassRef = npcDataClass;
            this.actionTriggerClass = Class.forName("de.oliver.fancynpcs.api.actions.ActionTrigger");
            this.npcActionClass = Class.forName("de.oliver.fancynpcs.api.actions.NpcAction");

            // 保存实例以便 collectAll() 调用（getAllNpcs 是实例方法）。
            this.npcManagerInstance = npcManager;

            registerYsmAttribute(attrManagerClass, attrManager);
            registerClickAction(Class.forName("de.oliver.fancynpcs.api.actions.ActionManager")
                    .cast(api.getClass().getMethod("getActionManager").invoke(api)));
            registerSpawnListener();
            registerRemoveListener();
            this.present = true;
            logger.info("[OpenYSM] FancyNpcs detected, NPC YSM model integration enabled");
            return true;
        } catch (ClassNotFoundException e) {
            logger.info("[OpenYSM] FancyNpcs not installed, NPC model integration disabled");
            return false;
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] FancyNpcs present but incompatible, NPC model integration disabled: " + e);
            return false;
        }
    }

    private Object npcManagerInstance;
    /** {@code de.oliver.fancynpcs.api.NpcData} 的 Class，用于延迟绑定属性相关方法。 */
    private Class<?> npcDataClassRef;

    /**
     * 注册 {@code ysm_model} 属性。FancyNpcs 的 {@code NpcAttribute} 在 possibleValues 为空时
     * {@code isValidValue} 恒为 true，所以管理员可以用现成的
     * {@code /npc attribute <npc> set ysm_model <模型ID>|<材质>} 设置它，不需要我们再加命令。
     */
    private void registerYsmAttribute(Class<?> attrManagerClass, Object attrManager)
            throws ReflectiveOperationException {
        Class<?> attrClass = Class.forName("de.oliver.fancynpcs.api.NpcAttribute");
        this.modelAttribute = attrClass
                .getConstructor(String.class, List.class, List.class, java.util.function.BiConsumer.class)
                .newInstance(ATTRIBUTE_NAME, new ArrayList<String>(),
                        // 只有玩家类型的 NPC 才可能挂 YSM 模型：模型与皮肤都依附于假 ServerPlayer。
                        List.of(EntityType.PLAYER),
                        (java.util.function.BiConsumer<Object, String>) this::onAttributeApplied);
        this.actionAttribute = attrClass
                .getConstructor(String.class, List.class, List.class, java.util.function.BiConsumer.class)
                .newInstance(ACTION_ATTRIBUTE_NAME, new ArrayList<String>(),
                        List.of(EntityType.PLAYER),
                        (java.util.function.BiConsumer<Object, String>) this::onAttributeApplied);
        this.clickActionAttribute = attrClass
                .getConstructor(String.class, List.class, List.class, java.util.function.BiConsumer.class)
                .newInstance(CLICK_ACTION_ATTRIBUTE_NAME, new ArrayList<String>(),
                        List.of(EntityType.PLAYER),
                        (java.util.function.BiConsumer<Object, String>) this::onClickActionAttributeApplied);
        Method register = attrManagerClass.getMethod("registerAttribute", attrClass);
        register.invoke(attrManager, modelAttribute);
        register.invoke(attrManager, actionAttribute);
        register.invoke(attrManager, clickActionAttribute);

        // 写回 NpcData 用的方法：属性表以 NpcAttribute 实例为 key，必须传回同一个实例。
        this.npcDataAddAttribute = npcDataClassRef.getMethod("addAttribute", attrClass, String.class);
        this.npcDataRemoveAttribute = npcDataClassRef.getMethod("removeAttribute", attrClass);
        this.npcDataAddAction = npcDataClassRef.getMethod("addAction", actionTriggerClass, int.class,
                npcActionClass, String.class);
        this.npcDataRemoveAction = npcDataClassRef.getMethod("removeAction", actionTriggerClass, npcActionClass);
    }

    /**
     * 把「点一下就播这个动作」注册成 FancyNpcs 的原生动作 {@code ysm_action_once}。
     *
     * <p>复用它的动作系统而不是自己监听交互事件，好处是：管理员能用现成的
     * {@code /npc action <npc> add right_click ysm_action_once <动作名>} 绑定，
     * 而且触发时机、冷却、ANY_CLICK 的叠加顺序都由 FancyNpcs 负责，我们不用重写一遍。</p>
     */
    private void registerClickAction(Object actionManager) throws ReflectiveOperationException {
        Class<?> actionClass = Class.forName("de.oliver.fancynpcs.api.actions.NpcAction");
        Class<?> actionManagerClass = Class.forName("de.oliver.fancynpcs.api.actions.ActionManager");
        Object impl = new YsmClickAction(this);
        actionManagerClass.getMethod("registerAction", actionClass).invoke(actionManager, impl);
        this.clickActionInstance = impl;
    }

    /**
     * 属性应用回调。FancyNpcs 在 {@code Npc.update()} 里调用它。此刻实体 id 可能尚未分配，所以这里
     * 不依赖 id：若已分配就顺便上报，未分配则留给下一次 spawn 现读。
     */
    private void onAttributeApplied(Object npc, String value) {
        if (npc == null) {
            return;
        }
        NpcModel model = readNpc(npc);
        if (model == null || !model.usesYsm()) {
            return;
        }
        plugin.onNpcModelChanged(model.entityId(), model.name(), model.modelId(), model.textureId(),
                model.actionName(), model.clickAction());
    }

    private void onClickActionAttributeApplied(Object npc, String value) {
        if (npc == null) {
            return;
        }
        try {
            Object data = npcGetData.invoke(npc);
            updateClickAction(data, value == null ? "" : value);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] click action attribute failed: " + e);
        }
    }

    /** Sync the stored `TRIGGER|animationName` value into FancyNpcs' native action list. */
    private void updateClickAction(Object data, String encoded) throws ReflectiveOperationException {
        if (clickActionInstance == null || npcDataRemoveAction == null || npcDataAddAction == null || data == null) {
            return;
        }
        String value = encoded == null ? "" : encoded.trim();
        String triggerName = "RIGHT_CLICK";
        String animationName = value;
        int separator = value.indexOf('|');
        if (separator >= 0) {
            triggerName = value.substring(0, separator).trim().toUpperCase(java.util.Locale.ROOT);
            animationName = value.substring(separator + 1).trim();
        }
        triggerName = switch (triggerName) {
            case "RIGHT", "RIGHT_CLICK" -> "RIGHT_CLICK";
            case "LEFT", "LEFT_CLICK" -> "LEFT_CLICK";
            case "ANY", "ANY_CLICK" -> "ANY_CLICK";
            default -> "RIGHT_CLICK";
        };
        // This runs whenever the attribute is (re)applied, not only on a real change. Removing and re-adding the action every
        // time moved it to the end of the list with order 0, so the native action page kept reshuffling. Leave it alone when the
        // list already holds exactly the wanted binding.
        if (clickActionAlreadyIs(data, triggerName, animationName)) {
            return;
        }
        for (Object trigger : (Object[]) actionTriggerClass.getEnumConstants()) {
            npcDataRemoveAction.invoke(data, trigger, clickActionInstance);
        }
        if (animationName.isBlank()) {
            return;
        }
        Object trigger = actionTriggerClass.getMethod("getByName", String.class).invoke(null, triggerName);
        if (trigger != null) {
            npcDataAddAction.invoke(data, trigger, 0, clickActionInstance, animationName);
        }
    }

    /** True when the native actions hold exactly one YSM click action, on {@code triggerName} with {@code animationName}. */
    private boolean clickActionAlreadyIs(Object data, String triggerName, String animationName) throws ReflectiveOperationException {
        if (npcDataGetActions == null || !(npcDataGetActions.invoke(data) instanceof Map<?, ?> all)) {
            return false;
        }
        int matches = 0;
        for (Map.Entry<?, ?> entry : all.entrySet()) {
            if (!(entry.getValue() instanceof List<?> list)) {
                continue;
            }
            for (Object item : list) {
                if (item == null || item.getClass().getMethod("action").invoke(item) != clickActionInstance) {
                    continue;
                }
                Object value = item.getClass().getMethod("value").invoke(item);
                if (!String.valueOf(entry.getKey()).equals(triggerName) || !animationName.equals(value)) {
                    return false;
                }
                matches++;
            }
        }
        return animationName.isBlank() ? matches == 0 : matches == 1;
    }

    private String readClickAction(Object data) throws ReflectiveOperationException {
        return readAttributeValue(data, CLICK_ACTION_ATTRIBUTE_NAME);
    }

    /**
     * 点击触发的动作：让指定 NPC 立刻播一次动作（不改成常驻）。
     *
     * <p>与 {@code ysm_action} 的区别是它只播一次、不写入 NPC 的持久状态，因此点击完看的人会回到
     * 待机姿态，适合「打个招呼」这类交互。由 {@link YsmClickAction} 在 FancyNpcs 的动作线程上回调。</p>
     */
    void playActionOnce(Object npc, Player player, String actionName) {
        if (!present || player == null || actionName == null || actionName.isBlank()) {
            return;
        }
        if (!isSafe(actionName)) {
            return;
        }
        try {
            Object entityIdObj = npcGetEntityId.invoke(npc);
            int entityId = entityIdObj instanceof Integer i ? i : -1;
            if (entityId < 0) {
                return;
            }
            logger.fine(() -> "[OpenYSM] NPC click action '" + actionName + "' on entity " + entityId + " for " + player.getName());
            plugin.onNpcActionOnce(player, entityId, actionName.trim());
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.fine("[OpenYSM] click action failed: " + e);
        }
    }

    /**
     * 订阅 {@code NpcSpawnEvent}。它由 {@code Npc.spawn(Player)} 按观察者触发，是「这个玩家刚刚能看到
     * 这个 NPC」的唯一信号。
     */
    private void registerSpawnListener() throws ReflectiveOperationException {
        Class<?> spawnEventClass = Class.forName("de.oliver.fancynpcs.api.events.NpcSpawnEvent");
        Bukkit.getPluginManager().registerEvent(
                spawnEventClass.asSubclass(Event.class),
                this,
                EventPriority.MONITOR,
                (listener, event) -> handleSpawnEvent(event),
                plugin,
                true);
    }

    /** {@code /npc remove} and other plugins: the model must go with the NPC, or whoever gets its entity id next is shown as the NPC. */
    private void registerRemoveListener() {
        try {
            Bukkit.getPluginManager().registerEvent(
                    Class.forName("de.oliver.fancynpcs.api.events.NpcRemoveEvent").asSubclass(Event.class),
                    this,
                    EventPriority.MONITOR,
                    (listener, event) -> handleRemoveEvent(event),
                    plugin,
                    true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] the removal of NPCs is not noticed with this FancyNpcs version: " + e);
        }
    }

    private void handleRemoveEvent(Event event) {
        try {
            Object npc = event.getClass().getMethod("getNpc").invoke(event);
            if (npc != null && npcGetEntityId.invoke(npc) instanceof Integer entityId) {
                plugin.removeNpcModel(entityId);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] NPC removal hook failed: " + e);
        }
    }

    private void handleSpawnEvent(Event event) {
        try {
            Object npc = event.getClass().getMethod("getNpc").invoke(event);
            Object viewer = event.getClass().getMethod("getPlayer").invoke(event);
            if (!(viewer instanceof Player player) || npc == null) {
                return;
            }
            // 现读：spawn 时实体 id 一定已经分配，且属性值是最新的。
            NpcModel model = readNpc(npc);
            if (model == null || !model.usesYsm() || model.entityId() < 0) {
                return;
            }
            // one line for each NPC and each player who comes near: not for the normal log
            logger.fine(() -> "[OpenYSM] NPC '" + model.name() + "' (entity " + model.entityId() + ") shown to " + player.getName() + " with model " + model.modelId());
            plugin.onNpcShownTo(player, model);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // 一个坏 NPC 不该让整个事件链炸掉。
            logger.fine("[OpenYSM] NPC spawn hook failed: " + e);
        }
    }

    boolean isPresent() {
        return present;
    }

    /** 读取全部已加载 NPC 的 YSM 模型，用于代理重连后的状态重建。 */
    List<NpcModel> collectAll() {
        List<NpcModel> out = new ArrayList<>();
        if (!present || npcManagerInstance == null || npcManagerGetAll == null) {
            return out;
        }
        try {
            Object all = npcManagerGetAll.invoke(npcManagerInstance);
            if (!(all instanceof java.util.Collection<?> npcs)) {
                return out;
            }
            for (Object npc : npcs) {
                NpcModel model = readNpc(npc);
                if (model != null && model.entityId() >= 0) {
                    out.add(model);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] failed to enumerate NPCs: " + e);
        }
        return out;
    }

    Map<String, String> nativeSettings(String npcName) {
        try {
            Object npc = findByName(npcName);
            return npc == null ? Map.of() : NpcNativeEditor.snapshot(npc);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] failed to collect native NPC settings: " + e);
            return Map.of();
        }
    }

    String configure(Player player, String npcName, String key, String value) {
        if (!present) return "FancyNpcs 集成未就绪";
        try {
            String error = NpcNativeEditor.configure(player, npcName, key, value, plugin::removeNpcModel);
            if (error == null) {
                Object npc = findByName(npcName);
                NpcModel model = npc == null ? null : readNpc(npc);
                if (model != null) plugin.onNpcModelChanged(model.entityId(), model.name(), model.modelId(),
                        model.textureId(), model.actionName(), model.clickAction());
            }
            return error;
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] native NPC edit failed: " + e);
            return "原生 NPC 修改失败，请检查服务端日志";
        }
    }

    private NpcModel readNpc(Object npc) {
        try {
            Object data = npcGetData.invoke(npc);
            if (data == null) {
                return null;
            }
            Object entityIdObj = npcGetEntityId.invoke(npc);
            int entityId = entityIdObj instanceof Integer i ? i : -1;
            Object nameObj = npcDataGetName.invoke(data);
            String name = nameObj == null ? "" : nameObj.toString();
            ParsedModel parsed = parse(readAttributeValue(data, ATTRIBUTE_NAME));
            String action = readAttributeValue(data, ACTION_ATTRIBUTE_NAME);
            String clickAction = readAttributeValue(data, CLICK_ACTION_ATTRIBUTE_NAME);
            if (clickAction.isBlank()) {
                clickAction = readClickAction(data);
            }
            return new NpcModel(entityId, name, parsed.modelId(), parsed.textureId(),
                    action == null ? "" : action, clickAction);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.fine("[OpenYSM] failed to read NPC: " + e);
            return null;
        }
    }

    /**
     * 从 {@code NpcData.attributes} 取出某个属性的值。表的 key 是 {@code NpcAttribute} 实例，
     * 所以只能按 {@code getName()} 匹配，不能按字符串查。
     */
    private String readAttributeValue(Object data, String attributeName) throws ReflectiveOperationException {
        Object attributes = npcDataGetAttributes.invoke(data);
        if (!(attributes instanceof Map<?, ?> map)) {
            return "";
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object key = entry.getKey();
            if (key == null) {
                continue;
            }
            Object nameObj = key.getClass().getMethod("getName").invoke(key);
            if (nameObj != null && attributeName.equals(nameObj.toString())) {
                Object value = entry.getValue();
                return value == null ? "" : value.toString();
            }
        }
        return "";
    }

    /**
     * 写入一个 NPC 的 YSM 模型与动作，然后让 FancyNpcs 重新推送给所有观察者。
     * 空模型值表示移除该属性（回落为普通皮肤），空动作值表示清除动作。
     *
     * @return null 表示成功，否则是给管理员看的失败原因
     */
    String applyEdit(String npcName, String modelId, String textureId, String actionName) {
        return applyEdit(npcName, modelId, textureId, actionName, "");
    }

    /**
     * 写入一个 NPC 的 YSM 模型、待机动作与点击动作。
     *
     * @param clickAction 点击时播放的动作名；空表示移除该点击动作
     * @return null 表示成功，否则是给管理员看的失败原因
     */
    String applyEdit(String npcName, String modelId, String textureId,
                     String actionName, String clickAction) {
        if (!present) {
            return "FancyNpcs 集成未就绪";
        }
        try {
            String cannotSave = NpcNativeEditor.cannotSave();
            if (cannotSave != null) {
                return cannotSave;
            }
            Object npc = findByName(npcName);
            if (npc == null) {
                return "找不到名为 " + npcName + " 的 NPC";
            }
            Object data = npcGetData.invoke(npc);
            if (data == null) {
                return "无法读取 NPC 数据";
            }
            if (!isSafe(modelId) || !isSafe(textureId) || !isSafe(actionName) || !isSafe(clickAction)) {
                return "模型/材质/动作名过长或含非法字符";
            }
            String modelValue = modelId == null || modelId.isBlank()
                    ? "" : modelId.trim() + "|" + (textureId == null ? "" : textureId.trim());
            // 先写模型：模型变化会重建渲染，动作要跟着一起生效。
            writeAttribute(data, modelAttribute, modelValue, npc);
            writeAttribute(data, actionAttribute, actionName == null ? "" : actionName.trim(), npc);
            writeAttribute(data, clickActionAttribute, clickAction == null ? "" : clickAction.trim(), npc);
            // Clearing an attribute does not invoke its callback; explicitly clear the native action too.
            updateClickAction(data, clickAction);
            npcUpdateForAll.invoke(npc);
            npcManagerInstance.getClass().getMethod("saveNpcs", boolean.class).invoke(npcManagerInstance, false);
            NpcModel updated = readNpc(npc);
            if (updated != null) {
                plugin.onNpcModelChanged(updated.entityId(), updated.name(), updated.modelId(),
                        updated.textureId(), updated.actionName(), updated.clickAction());
            }
            return null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("[OpenYSM] NPC edit failed: " + e);
            return "服务端写入失败: " + e.getClass().getSimpleName();
        }
    }

    /** 空值走 removeAttribute，避免属性表里留下一个空串让 FancyNpcs 反复处理。 */
    private void writeAttribute(Object data, Object attribute, String value, Object npc)
            throws ReflectiveOperationException {
        if (value == null || value.isEmpty()) {
            npcDataRemoveAttribute.invoke(data, attribute);
            return;
        }
        npcDataAddAttribute.invoke(data, attribute, value);
    }

    private Object findByName(String npcName) throws ReflectiveOperationException {
        Object all = npcManagerGetAll.invoke(npcManagerInstance);
        if (!(all instanceof java.util.Collection<?> npcs)) {
            return null;
        }
        Object match = null;
        for (Object npc : npcs) {
            Object data = npcGetData.invoke(npc);
            if (data == null) {
                continue;
            }
            Object nameObj = npcDataGetName.invoke(data);
            if (nameObj != null && npcName.equals(nameObj.toString())) {
                if (match != null) return null; // The wire identifies by name: never guess between owners.
                match = npc;
            }
        }
        return match;
    }

    /** 解析 {@code modelId|textureId}；超长或含控制字符则视为空（不使用 YSM 模型）。 */
    static ParsedModel parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return ParsedModel.EMPTY;
        }
        int bar = raw.indexOf('|');
        String modelId = bar < 0 ? raw.trim() : raw.substring(0, bar).trim();
        String textureId = bar < 0 ? "" : raw.substring(bar + 1).trim();
        if (!isSafe(modelId) || !isSafe(textureId)) {
            return ParsedModel.EMPTY;
        }
        return new ParsedModel(modelId, textureId);
    }

    private static boolean isSafe(String value) {
        if (value.length() > MAX_FIELD_LENGTH) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** 一个 NPC 当前的 YSM 模型。{@code entityId} 是后端分配的数值 id，为 -1 表示尚未创建。 */
    record NpcModel(int entityId, String name, String modelId, String textureId,
                    String actionName, String clickAction) {
        boolean usesYsm() {
            return modelId != null && !modelId.isBlank();
        }
    }

    record ParsedModel(String modelId, String textureId) {
        static final ParsedModel EMPTY = new ParsedModel("", "");
    }
}

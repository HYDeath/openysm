package rip.ysm.companion;

import de.oliver.fancynpcs.api.FancyNpcsPlugin;
import de.oliver.fancynpcs.api.Npc;
import de.oliver.fancynpcs.api.NpcData;
import de.oliver.fancynpcs.api.NpcAttribute;
import de.oliver.fancynpcs.api.actions.ActionTrigger;
import de.oliver.fancynpcs.api.data.property.NpcVisibility;
import de.oliver.fancynpcs.api.actions.NpcAction;
import de.oliver.fancynpcs.api.events.NpcCreateEvent;
import de.oliver.fancynpcs.api.events.NpcModifyEvent;
import de.oliver.fancynpcs.api.events.NpcRemoveEvent;
import de.oliver.fancynpcs.api.skins.SkinData;
import de.oliver.fancynpcs.api.utils.NpcEquipmentSlot;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Loaded only after FancyNpcs has been detected. No command dispatcher is exposed to the client. */
final class NpcNativeEditor {
    private static final Set<String> SAFE_ACTIONS = Set.of("message", "play_sound", "wait",
            "need_permission", "need_item", "block_until_done", "execute_random_action",
            "send_to_server", "player_command", "console_command", "ysm_action_once");

    /** Extra CONFIGURE keys this companion understands; the client shows their rows only when listed here. */
    private static final String CAPABILITIES = "skinSlim|equipment.clearAll|action.set|action.moveUp|action.moveDown|rotate|center|fix";

    private NpcNativeEditor() {}

    static Map<String, String> snapshot(Object handle) {
        Npc npc = (Npc) handle;
        NpcData d = npc.getData();
        Map<String, String> out = new LinkedHashMap<>();
        put(out, "displayName", d.getDisplayName());
        put(out, "skin", d.getSkinData() == null ? "" : d.getSkinData().getIdentifier());
        put(out, "skinSlim", d.getSkinData() != null && d.getSkinData().getVariant() == SkinData.SkinVariant.SLIM);
        put(out, "capabilities", CAPABILITIES);
        put(out, "mirrorSkin", d.isMirrorSkin());
        put(out, "showInTab", d.isShowInTab());
        put(out, "turnToPlayer", d.isTurnToPlayer());
        put(out, "turnToPlayerDistance", d.getTurnToPlayerDistance());
        put(out, "visibilityDistance", d.getVisibilityDistance());
        put(out, "visibility", d.getVisibility().name());
        put(out, "visibilityOptions", "ALL|PERMISSION_REQUIRED|MANUAL");
        put(out, "typeOptions", java.util.Arrays.stream(EntityType.values())
                .filter(t -> t != EntityType.UNKNOWN && t.getEntityClass() != null).map(Enum::name).collect(Collectors.joining("|")));
        put(out, "glowingColorOptions", String.join("|", NamedTextColor.NAMES.keys()));
        put(out, "collidable", d.isCollidable());
        put(out, "glowing", d.isGlowing());
        put(out, "glowingColor", NamedTextColor.NAMES.key(d.getGlowingColor()));
        put(out, "type", d.getType().name());
        put(out, "scale", d.getScale());
        put(out, "interactionCooldown", d.getInteractionCooldown());
        Location l = d.getLocation();
        if (l != null && l.getWorld() != null) {
            put(out, "location.world", l.getWorld().getName());
            put(out, "location.x", l.x()); put(out, "location.y", l.y()); put(out, "location.z", l.z());
            put(out, "location.yaw", l.getYaw()); put(out, "location.pitch", l.getPitch());
        }
        for (NpcEquipmentSlot slot : NpcEquipmentSlot.values()) {
            ItemStack item = d.getEquipment().get(slot);
            put(out, "equipment." + slot.name(), item == null ? "AIR" : item.getType().name());
        }
        for (NpcAttribute a : api().getAttributeManager().getAllAttributesForEntityType(d.getType())) {
            if (a.getName().startsWith("ysm_")) continue; // Model controls remain in the original editor.
            put(out, "attribute." + a.getName(), d.getAttributes().getOrDefault(a, ""));
            put(out, "attributeOptions." + a.getName(), String.join("|", a.getPossibleValues()));
        }
        put(out, "actionTypes", api().getActionManager().getAllActions().stream()
                .map(NpcAction::getName).filter(SAFE_ACTIONS::contains).sorted().collect(Collectors.joining("|")));
        put(out, "actionTriggers", "ANY_CLICK|LEFT_CLICK|RIGHT_CLICK|CUSTOM");
        for (ActionTrigger t : ActionTrigger.values()) {
            List<NpcAction.NpcActionData> actions = d.getActions(t);
            for (int i = 0; i < actions.size(); i++) {
                NpcAction.NpcActionData a = actions.get(i);
                put(out, "action." + t.name() + "." + (i + 1), a.action().getName() + "|" + (a.value() == null ? "" : a.value()));
            }
        }
        return out;
    }

    private static void put(Map<String, String> out, String key, Object value) {
        // Bound output independently of arbitrary values installed by other plugins.
        if (out.size() >= 512 || key.length() > 128) return;
        String text = value == null ? "" : value.toString();
        out.put(key, text.length() > 4096 ? text.substring(0, 4096) : text);
    }

    /**
     * FancyNpcs saves nothing until it has read its whole file, and does not say so. When it stops at an entry (a name that is
     * there twice, for example) that lasts until the next start, and all that was changed in between is lost.
     *
     * @return why nothing can be changed now, or null
     */
    static String cannotSave() {
        return api().getNpcManager().isLoaded() ? null
                : "没有改：FancyNpcs 没读完 npcs.yml，存不了盘。请看控制台的报错（常见是两个 NPC 同名），改好后重启";
    }

    static String configure(Player player, String npcName, String key, String value,
                            Consumer<Integer> clearModel) {
        if (!player.hasPermission("openysm.npc.admin")) return "需要 openysm.npc.admin 权限";
        String cannotSave = key.equals("teleport") ? null : cannotSave(); // that one changes nothing
        if (cannotSave != null) return cannotSave;
        if (!safe(npcName, 128) || npcName.isBlank() || !safe(key, 128) || !safe(value, 4096)) return "字段过长或含控制字符";
        try {
            if (key.equals("create")) {
                permission(player, "create");
                if (!npcName.equals(value)) throw new IllegalArgumentException("创建时名称必须一致");
                create(player, npcName);
                return null;
            }
            // Name is the existing protocol's identifier. Refuse ambiguous names instead of editing another owner's NPC.
            List<Npc> matches = api().getNpcManager().getAllNpcs().stream()
                    .filter(n -> n.getData().getName().equals(npcName)).toList();
            if (matches.size() != 1) return matches.isEmpty() ? "找不到 NPC" : "NPC 名称重复，无法安全定位";
            Npc npc = matches.getFirst();
            NpcData d = npc.getData();
            boolean recreate = false;
            switch (key) {
                case "displayName" -> {
                    permission(player, "displayname");
                    change(player, npc, NpcModifyEvent.NpcModification.DISPLAY_NAME, value);
                    d.setDisplayName(value.isEmpty() || value.equalsIgnoreCase("@none") ? "<empty>" : value);
                }
                case "skin" -> {
                    permission(player, "skin"); requirePlayerType(d);
                    // Accept profile names/UUID only. Local file paths, arbitrary URLs and placeholders are not a remote API.
                    if (!value.equals("@none") && !value.matches("[A-Za-z0-9_]{1,16}|[0-9a-fA-F-]{36}"))
                        throw new IllegalArgumentException("皮肤请输入玩家名、UUID 或 @none");
                    change(player, npc, NpcModifyEvent.NpcModification.SKIN, value);
                    if (value.equals("@none")) d.setSkinData(null); else d.setSkin(value);
                    d.setMirrorSkin(false); recreate = true;
                }
                case "skinSlim" -> {
                    permission(player, "skin"); requirePlayerType(d);
                    boolean slim = bool(value);
                    if (d.getSkinData() == null || d.getSkinData().getIdentifier() == null || d.getSkinData().getIdentifier().isBlank())
                        throw new IllegalArgumentException("请先设置原生皮肤");
                    change(player, npc, NpcModifyEvent.NpcModification.SKIN, d.getSkinData().getIdentifier());
                    d.setSkin(d.getSkinData().getIdentifier(), slim ? SkinData.SkinVariant.SLIM : SkinData.SkinVariant.AUTO);
                    recreate = true;
                }
                case "equipment.clearAll" -> {
                    permission(player, "equipment.clear"); confirm(value);
                    for (NpcEquipmentSlot slot : NpcEquipmentSlot.values())
                        change(player, npc, NpcModifyEvent.NpcModification.EQUIPMENT, new Object[]{slot, new ItemStack(Material.AIR)});
                    takeOff(d);
                }
                case "rotate" -> {
                    permission(player, "rotate");
                    String[] p = value.split("\\|", -1);
                    if (p.length != 2) throw new IllegalArgumentException("朝向格式：yaw|pitch");
                    if (d.getLocation() == null) throw new IllegalArgumentException("NPC 没有有效位置");
                    Location rotated = d.getLocation().clone();
                    rotated.setYaw(number(p[0], -360, 360)); rotated.setPitch(number(p[1], -90, 90));
                    change(player, npc, NpcModifyEvent.NpcModification.LOCATION, rotated);
                    d.setLocation(rotated);
                }
                case "center" -> {
                    permission(player, "center");
                    if (d.getLocation() == null) throw new IllegalArgumentException("NPC 没有有效位置");
                    Location centered = d.getLocation().clone();
                    centered.setX(centered.getBlockX() + 0.5); centered.setZ(centered.getBlockZ() + 0.5);
                    change(player, npc, NpcModifyEvent.NpcModification.LOCATION, centered);
                    d.setLocation(centered);
                }
                case "fix" -> {
                    permission(player, "fix");
                    recreate = true;
                }
                case "mirrorSkin" -> {
                    permission(player, "skin"); requirePlayerType(d);
                    boolean enabled = bool(value);
                    change(player, npc, NpcModifyEvent.NpcModification.MIRROR_SKIN, enabled);
                    d.setMirrorSkin(enabled); recreate = true;
                }
                case "showInTab" -> {
                    permission(player, "show_in_tab"); requirePlayerType(d);
                    boolean enabled = bool(value); change(player, npc, NpcModifyEvent.NpcModification.SHOW_IN_TAB, enabled);
                    d.setShowInTab(enabled); recreate = true;
                }
                case "turnToPlayer" -> {
                    permission(player, "turn_to_player"); boolean enabled = bool(value);
                    change(player, npc, NpcModifyEvent.NpcModification.TURN_TO_PLAYER, enabled); d.setTurnToPlayer(enabled);
                }
                case "turnToPlayerDistance" -> {
                    permission(player, "turn_to_player_distance"); int distance = integer(value, -1, 4096);
                    change(player, npc, NpcModifyEvent.NpcModification.TURN_TO_PLAYER_DISTANCE, distance); d.setTurnToPlayerDistance(distance);
                }
                case "visibilityDistance" -> {
                    permission(player, "visibility_distance"); int distance = integer(value, -1, 4096);
                    change(player, npc, NpcModifyEvent.NpcModification.VISIBILITY_DISTANCE, distance); d.setVisibilityDistance(distance);
                }
                case "visibility" -> {
                    permission(player, "visibility"); NpcVisibility visibility = NpcVisibility.valueOf(value.toUpperCase(Locale.ROOT));
                    change(player, npc, NpcModifyEvent.NpcModification.VISIBILITY, visibility); d.setVisibility(visibility);
                }
                case "collidable" -> {
                    permission(player, "collidable"); boolean enabled = bool(value);
                    change(player, npc, NpcModifyEvent.NpcModification.COLLIDABLE, enabled); d.setCollidable(enabled);
                }
                case "glowing" -> {
                    permission(player, "glowing"); boolean enabled = bool(value);
                    change(player, npc, NpcModifyEvent.NpcModification.GLOWING, enabled); d.setGlowing(enabled);
                }
                case "glowingColor" -> {
                    permission(player, "glowing"); NamedTextColor color = NamedTextColor.NAMES.value(value.toLowerCase(Locale.ROOT));
                    if (color == null) throw new IllegalArgumentException("未知发光颜色");
                    change(player, npc, NpcModifyEvent.NpcModification.GLOWING_COLOR, color); d.setGlowingColor(color);
                }
                case "scale" -> {
                    permission(player, "scale"); float scale = number(value, 0.0625f, 16);
                    change(player, npc, NpcModifyEvent.NpcModification.SCALE, scale); d.setScale(scale);
                }
                case "interactionCooldown" -> {
                    permission(player, "interaction_cooldown"); float cooldown = number(value, 0, 86400);
                    change(player, npc, NpcModifyEvent.NpcModification.INTERACTION_COOLDOWN, cooldown); d.setInteractionCooldown(cooldown);
                }
                case "type" -> {
                    permission(player, "type"); EntityType type = EntityType.valueOf(value.toUpperCase(Locale.ROOT));
                    if (type == EntityType.UNKNOWN || type.getEntityClass() == null) throw new IllegalArgumentException("不支持此实体类型");
                    if (type == d.getType()) return null;
                    change(player, npc, NpcModifyEvent.NpcModification.TYPE, type);
                    clearModel.accept(npc.getEntityId());
                    // setType clears attributes per FancyNpcs. Skin stays stored as the explicit fallback.
                    d.setType(type);
                    if (type != EntityType.PLAYER) d.setShowInTab(false);
                    if (!type.isAlive()) takeOff(d);
                    recreate = true;
                }
                case "moveHere", "moveTo" -> {
                    permission(player, key.equals("moveHere") ? "move_here" : "move_to");
                    Location location = key.equals("moveHere") ? player.getLocation().clone() : location(value);
                    change(player, npc, NpcModifyEvent.NpcModification.LOCATION, location);
                    recreate = d.getLocation() == null || d.getLocation().getWorld() != location.getWorld();
                    d.setLocation(location);
                }
                case "teleport" -> {
                    permission(player, "teleport");
                    if (d.getLocation() == null) throw new IllegalArgumentException("NPC 没有有效位置");
                    player.teleportAsync(d.getLocation().clone());
                    return null;
                }
                case "copy" -> {
                    permission(player, "copy"); copy(player, d, value); return null;
                }
                case "delete" -> {
                    permission(player, "remove"); confirm(value);
                    if (!new NpcRemoveEvent(npc, player).callEvent()) return "其他插件取消删除";
                    clearModel.accept(npc.getEntityId()); npc.removeForAll(); api().getNpcManager().removeNpc(npc);
                    api().getNpcManager().saveNpcs(true); return null;
                }
                default -> {
                    if (key.startsWith("equipment.")) equipment(player, npc, key.substring(10), value);
                    else if (key.startsWith("attribute.")) attribute(player, npc, key.substring(10), value);
                    else if (key.startsWith("action.")) action(player, npc, key, value);
                    else return "未知原生设置";
                }
            }
            d.setDirty(true);
            if (recreate) { clearModel.accept(npc.getEntityId()); npc.removeForAll(); npc.create(); npc.spawnForAll(); }
            else { npc.updateForAll(); npc.checkAndUpdateVisibilityForAll(); }
            api().getNpcManager().saveNpcs(false);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage() == null ? "输入格式错误" : e.getMessage();
        }
    }

    private static FancyNpcsPlugin api() { return FancyNpcsPlugin.get(); }

    private static void permission(Player player, String suffix) {
        String permission = "fancynpcs.command.npc." + suffix;
        if (!player.hasPermission(permission)) throw new IllegalArgumentException("需要 " + permission + " 权限");
    }

    private static void change(Player player, Npc npc, NpcModifyEvent.NpcModification modification, Object value) {
        if (!new NpcModifyEvent(npc, modification, value, player).callEvent()) throw new IllegalArgumentException("其他插件取消修改");
    }

    private static void requirePlayerType(NpcData d) {
        if (d.getType() != EntityType.PLAYER) throw new IllegalArgumentException("此设置仅适用于 PLAYER 类型 NPC");
    }

    private static void create(Player player, String name) {
        if (!name.matches("[A-Za-z0-9/_-]{1,64}")) throw new IllegalArgumentException("NPC 名称仅支持字母、数字、/_-");
        if (api().getNpcManager().getAllNpcs().stream().anyMatch(n -> n.getData().getName().equals(name)))
            throw new IllegalArgumentException("NPC 名称已存在");
        Npc npc = api().getNpcAdapter().apply(new NpcData(name, player.getUniqueId(), player.getLocation().clone()));
        // FancyNpcs' own limit of NPCs per player listens to this event as well, as for its command
        if (!new NpcCreateEvent(npc, player).callEvent()) throw new IllegalArgumentException("创建被取消：达到 NPC 数量上限，或被其他插件禁止");
        npc.create(); api().getNpcManager().registerNpc(npc); npc.spawnForAll(); api().getNpcManager().saveNpcs(false);
    }

    private static void copy(Player player, NpcData original, String name) {
        if (!name.matches("[A-Za-z0-9/_-]{1,64}")) throw new IllegalArgumentException("NPC 名称仅支持字母、数字、/_-");
        if (api().getNpcManager().getAllNpcs().stream().anyMatch(n -> n.getData().getName().equals(name)))
            throw new IllegalArgumentException("NPC 名称已存在");
        NpcData copy = new NpcData(name, player.getUniqueId(), player.getLocation().clone());
        copy.setDisplayName(original.getDisplayName()).setSkinData(original.getSkinData())
                .setMirrorSkin(original.isMirrorSkin()).setType(original.getType())
                .setShowInTab(original.isShowInTab()).setSpawnEntity(original.isSpawnEntity())
                .setCollidable(original.isCollidable()).setGlowing(original.isGlowing())
                .setGlowingColor(original.getGlowingColor()).setTurnToPlayer(original.isTurnToPlayer())
                .setTurnToPlayerDistance(original.getTurnToPlayerDistance()).setScale(original.getScale())
                .setVisibilityDistance(original.getVisibilityDistance()).setInteractionCooldown(original.getInteractionCooldown())
                .setVisibility(original.getVisibility());
        original.getEquipment().forEach((slot, item) -> copy.addEquipment(slot, item.clone()));
        original.getAttributes().forEach(copy::addAttribute);
        for (ActionTrigger trigger : ActionTrigger.values()) copy.setActions(trigger, new ArrayList<>(original.getActions(trigger)));
        Npc npc = api().getNpcAdapter().apply(copy);
        if (!new NpcCreateEvent(npc, player).callEvent()) throw new IllegalArgumentException("复制被取消：达到 NPC 数量上限，或被其他插件禁止");
        npc.create(); api().getNpcManager().registerNpc(npc); npc.spawnForAll(); api().getNpcManager().saveNpcs(false);
    }

    /**
     * Air in every slot, as FancyNpcs' own clear command does it. FancyNpcs saves and sends only the slots that are in the map:
     * one that is gone from it stays in the file and is back after a restart, and who sees the NPC goes on seeing it.
     */
    private static void takeOff(NpcData d) {
        d.getEquipment().replaceAll((slot, item) -> new ItemStack(Material.AIR));
    }

    private static void equipment(Player player, Npc npc, String slotName, String value) {
        permission(player, value.equals("CLEAR") ? "equipment.clear" : "equipment.set");
        NpcEquipmentSlot slot = NpcEquipmentSlot.valueOf(slotName.toUpperCase(Locale.ROOT));
        ItemStack item;
        if (value.equals("HAND")) item = player.getInventory().getItemInMainHand().clone();
        else if (value.equals("CLEAR")) item = new ItemStack(Material.AIR);
        else {
            Material material = Material.matchMaterial(value);
            if (material == null || !material.isItem()) throw new IllegalArgumentException("无效物品类型");
            item = new ItemStack(material);
        }
        change(player, npc, NpcModifyEvent.NpcModification.EQUIPMENT, new Object[]{slot, item});
        npc.getData().addEquipment(slot, item);
    }

    private static void attribute(Player player, Npc npc, String name, String value) {
        permission(player, "attribute.set");
        if (name.startsWith("ysm_")) throw new IllegalArgumentException("YSM 属性请在模型页编辑");
        NpcAttribute attribute = api().getAttributeManager().getAttributeByName(npc.getData().getType(), name);
        if (attribute == null) throw new IllegalArgumentException("此实体不支持该属性");
        if (!value.isEmpty() && !attribute.isValidValue(value)) throw new IllegalArgumentException("属性值无效");
        change(player, npc, NpcModifyEvent.NpcModification.ATTRIBUTE, new Object[]{attribute, value});
        if (value.isEmpty()) npc.getData().removeAttribute(attribute); else npc.getData().addAttribute(attribute, value);
    }

    private static void action(Player player, Npc npc, String key, String value) {
        String[] parts = key.split("\\.");
        if (parts.length != 3) throw new IllegalArgumentException("动作键格式应为 action.add/set/moveUp/moveDown/remove/clear.TRIGGER");
        ActionTrigger trigger = ActionTrigger.valueOf(parts[2].toUpperCase(Locale.ROOT));
        List<NpcAction.NpcActionData> actions = new ArrayList<>(npc.getData().getActions(trigger));
        switch (parts[1]) {
            case "add" -> {
                permission(player, "action.add");
                if (actions.size() >= 32) throw new IllegalArgumentException("每个触发器最多 32 个动作");
                actions.add(newAction(player, npc, trigger, value, actions.size() + 1));
            }
            case "set" -> {
                permission(player, "action.set");
                int separator = value.indexOf('|');
                if (separator < 0) throw new IllegalArgumentException("格式：序号|类型|参数");
                int index = integer(value.substring(0, separator), 1, actions.size());
                NpcAction.NpcActionData old = actions.get(index - 1);
                NpcAction.NpcActionData replacement = newAction(player, npc, trigger, value.substring(separator + 1), index);
                if (old.action().getName().equals("ysm_action_once") && !replacement.action().getName().equals("ysm_action_once"))
                    removeClickBinding(npc, trigger);
                actions.set(index - 1, replacement);
            }
            case "moveUp", "moveDown" -> {
                permission(player, parts[1].equals("moveUp") ? "action.move_up" : "action.move_down");
                int index = integer(value, 1, actions.size());
                int other = parts[1].equals("moveUp") ? index - 2 : index;
                if (other < 0 || other >= actions.size()) throw new IllegalArgumentException("已经在" + (other < 0 ? "最前" : "最后"));
                java.util.Collections.swap(actions, index - 1, other);
            }
            case "remove" -> {
                permission(player, "action.remove"); int index = integer(value, 1, actions.size());
                NpcAction.NpcActionData removed = actions.remove(index - 1);
                if (removed.action().getName().equals("ysm_action_once")) removeClickBinding(npc, trigger);
            }
            case "clear" -> {
                permission(player, "action.clear"); confirm(value);
                removeClickBinding(npc, trigger); actions.clear();
            }
            default -> throw new IllegalArgumentException("不支持的动作操作");
        }
        List<NpcAction.NpcActionData> ordered = new ArrayList<>();
        for (int i = 0; i < actions.size(); i++) {
            NpcAction.NpcActionData a = actions.get(i);
            ordered.add(new NpcAction.NpcActionData(i + 1, a.action(), a.value()));
        }
        npc.getData().setActions(trigger, ordered);
    }

    /** Validates "type|argument" for one trigger and builds the action (shared by add and set). */
    private static NpcAction.NpcActionData newAction(Player player, Npc npc, ActionTrigger trigger, String value, int order) {
        int separator = value.indexOf('|');
        String type = separator < 0 ? value : value.substring(0, separator);
        String argument = separator < 0 ? "" : value.substring(separator + 1);
        if (!SAFE_ACTIONS.contains(type)) throw new IllegalArgumentException("此动作类型不允许从 GUI 配置");
        if (!player.hasPermission("fancynpcs.command.npc.action.add.*") && !player.hasPermission("fancynpcs.command.npc.action.add." + type))
            throw new IllegalArgumentException("没有添加此动作的权限");
        NpcAction action = api().getActionManager().getActionByName(type);
        if (action == null || action.requiresValue() && argument.isBlank()) throw new IllegalArgumentException("动作类型或参数无效");
        String blocked = BlockedCommands.find(api().getFancyNpcConfig().getBlockedCommands(), type, argument);
        if (blocked == BlockedCommands.UNREADABLE)
            throw new IllegalArgumentException("看不懂消息里点击运行的指令，所以不能保存。请写成 <click:run_command:'/指令'>，指令里不要有反斜杠和尖括号，消息不超过 " + BlockedCommands.MAX_MESSAGE + " 字");
        if (blocked != null) throw new IllegalArgumentException("FancyNpcs 的设置禁止 NPC 使用指令 " + blocked);
        // wait accepts integer seconds upstream; keep malformed values out of its executor.
        if (type.equals("wait")) integer(argument, 0, 3600);
        if (type.equals("ysm_action_once")) {
            requirePlayerType(npc.getData());
            if (trigger == ActionTrigger.CUSTOM || trigger.name().length() + 1 + argument.length() > 128 || argument.contains("|"))
                throw new IllegalArgumentException("YSM 点击动作仅支持左右/任意点击，名称不可过长或含 | ");
            // Model page and native action page share one authoritative click binding.
            NpcAttribute binding = api().getAttributeManager().getAttributeByName(EntityType.PLAYER, NpcBridge.CLICK_ACTION_ATTRIBUTE_NAME);
            if (binding == null) throw new IllegalArgumentException("YSM 点击动作属性未就绪");
            npc.getData().addAttribute(binding, trigger.name() + "|" + argument);
        }
        return new NpcAction.NpcActionData(order, action, argument);
    }

    private static void removeClickBinding(Npc npc, ActionTrigger trigger) {
        NpcAttribute binding = api().getAttributeManager().getAttributeByName(EntityType.PLAYER, NpcBridge.CLICK_ACTION_ATTRIBUTE_NAME);
        if (binding == null) return;
        String value = npc.getData().getAttributes().get(binding);
        if (value == null || value.isBlank()) return;
        int separator = value.indexOf('|');
        String name = separator < 0 ? "RIGHT_CLICK" : value.substring(0, separator).toUpperCase(Locale.ROOT);
        name = switch (name) { case "ANY" -> "ANY_CLICK"; case "LEFT" -> "LEFT_CLICK"; case "RIGHT" -> "RIGHT_CLICK"; default -> name; };
        if (name.equals(trigger.name())) npc.getData().removeAttribute(binding);
    }

    private static Location location(String value) {
        String[] p = value.split("\\|", -1);
        if (p.length != 6) throw new IllegalArgumentException("位置格式：世界|X|Y|Z|偏航|俯仰");
        var world = Bukkit.getWorld(p[0]);
        if (world == null) throw new IllegalArgumentException("世界未加载");
        double x = coordinate(p[1], -29999984, 29999984), y = coordinate(p[2], world.getMinHeight(), world.getMaxHeight());
        double z = coordinate(p[3], -29999984, 29999984);
        return new Location(world, x, y, z, number(p[4], -360, 360), number(p[5], -90, 90));
    }

    private static double coordinate(String text, double min, double max) {
        double value = Double.parseDouble(text);
        if (!Double.isFinite(value) || value < min || value > max) throw new IllegalArgumentException("数值超出范围 " + min + ".." + max);
        return value;
    }
    private static float number(String text, float min, float max) { return (float) coordinate(text, min, max); }
    private static int integer(String text, int min, int max) {
        int value = Integer.parseInt(text);
        if (value < min || value > max) throw new IllegalArgumentException("整数超出范围 " + min + ".." + max);
        return value;
    }
    private static boolean bool(String text) {
        if (!text.equals("true") && !text.equals("false")) throw new IllegalArgumentException("布尔值必须为 true 或 false");
        return Boolean.parseBoolean(text);
    }
    private static void confirm(String value) {
        if (!value.equals("CONFIRM")) throw new IllegalArgumentException("此操作需要明确确认 CONFIRM");
    }
    private static boolean safe(String text, int max) {
        return text != null && text.length() <= max && text.chars().noneMatch(Character::isISOControl);
    }
}

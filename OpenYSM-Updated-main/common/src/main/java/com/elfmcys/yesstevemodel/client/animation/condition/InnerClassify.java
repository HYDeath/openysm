package com.elfmcys.yesstevemodel.client.animation.condition;

import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import rip.ysm.compat.touhoulittlemaid.TouhouLittleMaidCompat;
import rip.ysm.compat.slashblade.SlashBladeCompat;
import com.elfmcys.yesstevemodel.util.ItemTagsConstants;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;

public class InnerClassify {

    private static final String EMPTY = "";

    public static String doClassifyTest(String str, LivingEntity livingEntity, InteractionHand interactionHand) {
        String itemType = getItemType(livingEntity.getItemInHand(interactionHand));
        if (!itemType.equals("")) {
            return str + itemType;
        }
        return "";
    }

    public static String getItemType(ItemStack itemStack) {
        Item item = itemStack.getItem();
        if (SlashBladeCompat.isSlashBladeItem(itemStack)) {
            return "slashblade";
        }
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        String path = key == null ? "" : key.getPath();
        if (isTool(itemStack, path, "_sword", ItemTags.SWORDS, ItemTagsConstants.SWORDS)) {
            return "sword";
        }
        if (item instanceof MaceItem || itemStack.is(ItemTagsConstants.MACE)) {
            return "mace";
        }
        if (TouhouLittleMaidCompat.isMaidItem(item)) {
            return "gohei";
        }
        if (isTool(itemStack, path, "_axe", ItemTags.AXES, ItemTagsConstants.AXES)) {
            return "axe";
        }
        if (isTool(itemStack, path, "_pickaxe", ItemTags.PICKAXES, ItemTagsConstants.PICKAXES)) {
            return "pickaxe";
        }
        if (isTool(itemStack, path, "_shovel", ItemTags.SHOVELS, ItemTagsConstants.SHOVELS)) {
            return "shovel";
        }
        if (isTool(itemStack, path, "_hoe", ItemTags.HOES, ItemTagsConstants.HOES)) {
            return "hoe";
        }
        if ((item instanceof ShieldItem) || itemStack.is(ItemTagsConstants.SHIELDS)) {
            return "shield";
        }
        if ((item instanceof CrossbowItem) || itemStack.is(ItemTagsConstants.CROSSBOWS)) {
            return "crossbow";
        }
        if ((item instanceof BowItem) || itemStack.is(ItemTagsConstants.BOWS)) {
            return "bow";
        }
        if ((item instanceof FishingRodItem) || itemStack.is(ItemTagsConstants.FISHING_RODS)) {
            return "fishing_rod";
        }
        if ((item instanceof TridentItem) || itemStack.is(ItemTagsConstants.TRIDENTS)) {
            return "spear";
        }
        if (isTool(itemStack, path, "_spear", ItemTags.SPEARS, ItemTagsConstants.PIKE)) {
            return "lance";
        }
        if ((item instanceof ThrowablePotionItem) || itemStack.is(ItemTagsConstants.THROWABLE_POTION)) {
            return "throwable_potion";
        }
        return "";
    }

    /** Our own tags come with the mod on the server; a server that has only the plugin sends none of them, but always those of the game. */
    static boolean isTool(ItemStack itemStack, String path, String ending, TagKey<Item> ofTheGame, TagKey<Item> ofTheMod) {
        return path.endsWith(ending) || itemStack.is(ofTheGame) || itemStack.is(ofTheMod);
    }
}

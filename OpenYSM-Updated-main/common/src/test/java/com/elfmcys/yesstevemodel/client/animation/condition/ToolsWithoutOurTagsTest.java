package com.elfmcys.yesstevemodel.client.animation.condition;

import com.elfmcys.yesstevemodel.util.ItemTagsConstants;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Rows A4 and A11: axe, shovel, hoe and spear were known by our own tags only, and a server with the plugin sends none of these. */
class ToolsWithoutOurTagsTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BuiltInRegistries.ITEM.listElements().forEach(item -> item.bindComponents(DataComponentMap.EMPTY));
        List<Holder<Item>> stick = List.of(Items.STICK.builtInRegistryHolder()); // stands for a tool of another mod with a name of its own
        BuiltInRegistries.ITEM.prepareTagReload(new TagLoader.LoadResult<>(Registries.ITEM, Map.of(ItemTags.AXES, stick))).apply();
    }

    private static boolean tool(Item item, String ending, TagKey<Item> game, TagKey<Item> mod) {
        return InnerClassify.isTool(new ItemStack(item), BuiltInRegistries.ITEM.getKey(item).getPath(), ending, game, mod);
    }

    @Test
    void eachToolIsKnownOnAServerWithoutOurTags() {
        assertTrue(tool(Items.DIAMOND_AXE, "_axe", ItemTags.AXES, ItemTagsConstants.AXES));
        assertTrue(tool(Items.IRON_SHOVEL, "_shovel", ItemTags.SHOVELS, ItemTagsConstants.SHOVELS));
        assertTrue(tool(Items.NETHERITE_HOE, "_hoe", ItemTags.HOES, ItemTagsConstants.HOES));
        assertTrue(tool(Items.DIAMOND_SPEAR, "_spear", ItemTags.SPEARS, ItemTagsConstants.PIKE));
        assertTrue(tool(Items.STICK, "_axe", ItemTags.AXES, ItemTagsConstants.AXES));
    }

    @Test
    void aPickaxeIsNoAxe() {
        assertFalse(tool(Items.DIAMOND_PICKAXE, "_axe", ItemTags.AXES, ItemTagsConstants.AXES));
        assertFalse(tool(Items.STONE, "_axe", ItemTags.AXES, ItemTagsConstants.AXES));
    }
}

package com.elfmcys.yesstevemodel.client.renderer.layer;

import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Row A11: a pumpkin or a head was taken for armour and not drawn. */
class HeadsOnTheHeadTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BuiltInRegistries.ITEM.listElements().forEach(item -> item.bindComponents(DataComponentMap.EMPTY));
    }

    private static ItemStack worn(Equippable how) {
        ItemStack stack = new ItemStack(Items.STONE);
        if (how != null) stack.set(DataComponents.EQUIPPABLE, how);
        return stack;
    }

    @Test
    void onlyAHelmetIsArmour() {
        assertTrue(CustomPlayerArmorLayer.isArmorItem(worn(Equippable.builder(EquipmentSlot.HEAD).setAsset(EquipmentAssets.IRON).build())));
        assertFalse(CustomPlayerArmorLayer.isArmorItem(worn(Equippable.builder(EquipmentSlot.HEAD).build())));
        assertFalse(CustomPlayerArmorLayer.isArmorItem(worn(null)));
    }
}

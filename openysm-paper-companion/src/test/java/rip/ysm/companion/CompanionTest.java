package rip.ysm.companion;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompanionTest {

    /** An arrow or a ride that another plugin forbade is no reason to tell the proxy about it. */
    @Test
    void whatAnotherPluginForbadeDidNotHappen() throws Exception {
        for (Method method : new Method[]{OpenYSMCompanion.class.getMethod("onProjectileLaunch", ProjectileLaunchEvent.class),
                OpenYSMCompanion.class.getMethod("onVehicleEnter", VehicleEnterEvent.class)}) {
            EventHandler handler = method.getAnnotation(EventHandler.class);
            assertTrue(handler.ignoreCancelled(), method.getName());
            assertEquals(EventPriority.MONITOR, handler.priority(), method.getName());
        }
    }

    /** Without the file an owner cannot find the switch. */
    @Test
    void theSettingsFileIsBrought() throws Exception {
        try (var in = CompanionTest.class.getResourceAsStream("/config.yml")) {
            assertTrue(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("\nchinese-language: true\n"));
        }
    }
}

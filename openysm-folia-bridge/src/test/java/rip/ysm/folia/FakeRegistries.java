package rip.ysm.folia;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Keyed;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;

import java.lang.reflect.Proxy;

/** The API asks for this service when the class {@link Attribute} is used for the first time. Every attribute it wants exists, without content. */
public final class FakeRegistries implements RegistryAccess {

    @Override
    @SuppressWarnings({"unchecked", "deprecation", "removal"})
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        return (Registry<T>) registry();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
        return (Registry<T>) registry();
    }

    private static Object registry() {
        ClassLoader loader = FakeRegistries.class.getClassLoader();
        Object attribute = Proxy.newProxyInstance(loader, new Class<?>[]{Attribute.class}, (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> null;
        });
        return Proxy.newProxyInstance(loader, new Class<?>[]{Registry.class}, (proxy, method, args) -> method.getName().startsWith("get") ? attribute : null);
    }
}

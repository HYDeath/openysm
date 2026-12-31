package rip.ysm.compat.gun.tacz;

import java.lang.reflect.Method;

/**
 * Asks another mod, if it is there, for the real item behind a stand-in. Looked up once: without that mod every item in a hand used
 * to end in a new ClassNotFoundException, for every player and in every frame.
 */
final class ProxyItems<T> {
    private final Class<T> type;

    private final Method rebuild;

    ProxyItems(Class<T> type, String owner, String method) {
        this.type = type;
        Method found;
        try {
            found = Class.forName(owner).getMethod(method, type);
        } catch (Throwable missing) {
            found = null;
        }
        this.rebuild = found;
    }

    T rebuild(T item) {
        if (this.rebuild == null) {
            return item;
        }
        try {
            Object rebuilt = this.rebuild.invoke(null, item);
            return this.type.isInstance(rebuilt) ? this.type.cast(rebuilt) : item;
        } catch (Throwable ignored) {
            return item;
        }
    }
}

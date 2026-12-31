package rip.ysm.compat.gun.tacz;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Classes and methods of an optional mod, each looked up once. They are asked for many times for every player and frame, and a class
 * that is not there costs a new exception at every try. What is missing is remembered too, and thrown again as it was the first time.
 */
public final class Lookups {
    private static final Map<String, Object> TYPES = new ConcurrentHashMap<>();

    private static final ClassValue<Map<String, Object>> METHODS = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    private Lookups() {
    }

    public static Class<?> type(String name) throws ClassNotFoundException {
        Object known = TYPES.get(name);
        if (known == null) {
            try {
                known = Class.forName(name);
            } catch (ClassNotFoundException missing) {
                known = missing;
            }
            TYPES.put(name, known);
        }
        if (known instanceof ClassNotFoundException missing) {
            throw missing;
        }
        return (Class<?>) known;
    }

    /** The name alone is the key: nothing here asks one class for two methods of the same name. */
    public static Method method(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
        Map<String, Object> methods = METHODS.get(owner);
        Object known = methods.get(name);
        if (known == null) {
            try {
                known = owner.getMethod(name, parameters);
            } catch (NoSuchMethodException missing) {
                known = missing;
            }
            methods.put(name, known);
        }
        if (known instanceof NoSuchMethodException missing) {
            throw missing;
        }
        return (Method) known;
    }
}

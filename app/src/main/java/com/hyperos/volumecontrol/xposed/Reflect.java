package com.hyperos.volumecontrol.xposed;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Minimal reflection helpers; all failures are swallowed by callers. */
final class Reflect {
    private Reflect() {
    }

    static Class<?> loadClass(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Method findMethod(Class<?> cls, String name, int paramCount) {
        if (cls == null) return null;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(name) && m.getParameterCount() == paramCount) {
                        return m;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Method findMethodExact(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Field findField(Class<?> cls, String name) {
        if (cls == null) return null;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Object getField(Object target, String name) {
        if (target == null) return null;
        try {
            Field f = findField(target.getClass(), name);
            return f == null ? null : f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
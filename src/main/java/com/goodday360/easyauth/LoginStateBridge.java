package com.goodday360.easyauth;

import java.lang.reflect.Field;

/** Reads and changes the private login state enum without referencing its package-private type. */
public final class LoginStateBridge {
    private LoginStateBridge() {}

    public static boolean isHello(Object listener) {
        return "HELLO".equals(stateName(listener));
    }

    public static void setState(Object listener, String constant) {
        try {
            Field field = field(listener);
            field.setAccessible(true);
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object value = Enum.valueOf((Class<? extends Enum>) field.getType(), constant);
            field.set(listener, value);
        } catch (Exception e) {
            throw new IllegalStateException("Could not set login state " + constant, e);
        }
    }

    private static String stateName(Object listener) {
        try {
            Field field = field(listener);
            field.setAccessible(true);
            return String.valueOf(field.get(listener));
        } catch (Exception e) {
            return "";
        }
    }

    private static Field field(Object listener) throws NoSuchFieldException {
        Class<?> type = listener.getClass();
        while (type != null) {
            try {
                return type.getDeclaredField("state");
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException("state");
    }
}

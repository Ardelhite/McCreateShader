package com.novacraftshader.integration.sodium;

import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * One internal Sodium member an adapter depends on.
 *
 * <p>An anchor is a claim that can be falsified: "this class exists, and it
 * declares this method". Checking it against the running Sodium is what turns a
 * version range in a table into something the build can be wrong about. Sodium
 * renames and moves internals freely between versions -- it publishes no API for
 * this -- so a version number on its own says very little.
 *
 * @param point      what this member is needed for
 * @param className  binary name of the class
 * @param methodName the method, or null to check only that the class is there
 * @param parameters binary names of the parameter types, in order
 */
public record SodiumAnchor(SodiumIntegrationPoint point,
                           String className,
                           String methodName,
                           String... parameters) {

    /** An anchor on a type alone, where the members are not needed yet. */
    public static SodiumAnchor type(SodiumIntegrationPoint point, String className) {
        return new SodiumAnchor(point, className, null);
    }

    /**
     * Whether the running Sodium has this member.
     *
     * <p>Parameters are compared by name rather than by resolving them, because
     * an argument type that has itself been moved should read as this anchor
     * failing, not as a separate failure of its own.
     *
     * @param loader the class loader Sodium was loaded by
     * @return null when the anchor holds, otherwise what was missing
     */
    public String check(ClassLoader loader) {
        Class<?> type;
        try {
            // Not initialised: touching Sodium's static state during our own
            // startup would run its code at a time it does not expect.
            type = Class.forName(className, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return "class " + className + " is missing";
        }

        if (methodName == null) {
            return null;
        }

        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(methodName) && parametersMatch(method)) {
                return null;
            }
        }
        return className + " has no method " + methodName
                + "(" + String.join(", ", parameters) + ")";
    }

    private boolean parametersMatch(Method method) {
        Class<?>[] actual = method.getParameterTypes();
        if (actual.length != parameters.length) {
            return false;
        }
        for (int i = 0; i < actual.length; i++) {
            if (!actual[i].getName().equals(parameters[i])) {
                return false;
            }
        }
        return true;
    }

    /** A description that identifies the member without the parameter noise. */
    public String describe() {
        String simple = className.substring(className.lastIndexOf('.') + 1);
        return methodName == null ? simple : simple + "." + methodName;
    }

    // Records with an array component need these written out; the generated
    // ones compare arrays by identity, which would make two equal anchors
    // unequal.

    @Override
    public boolean equals(Object other) {
        return other instanceof SodiumAnchor anchor
                && point == anchor.point
                && className.equals(anchor.className)
                && java.util.Objects.equals(methodName, anchor.methodName)
                && Arrays.equals(parameters, anchor.parameters);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(point, className, methodName)
                * 31 + Arrays.hashCode(parameters);
    }

    @Override
    public String toString() {
        return describe();
    }
}

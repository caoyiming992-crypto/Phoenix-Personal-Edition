package de.robv.android.xposed;

import java.lang.reflect.Member;

/** Compile-only legacy LSPosed signatures. */
public final class XposedBridge {
    private XposedBridge() {}

    public static void log(String text) { throw new UnsupportedOperationException("Compile-only stub"); }
    public static void log(Throwable failure) { throw new UnsupportedOperationException("Compile-only stub"); }
    public static XC_MethodHook.Unhook hookMethod(Member method, XC_MethodHook callback) {
        throw new UnsupportedOperationException("Compile-only stub");
    }
}

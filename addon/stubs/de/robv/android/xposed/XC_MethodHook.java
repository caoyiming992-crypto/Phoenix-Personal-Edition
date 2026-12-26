package de.robv.android.xposed;

/** PE03-R1 build-only signatures. LSPosed provides these definitions at runtime. */
public abstract class XC_MethodHook {
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}

    public static final class MethodHookParam {
        public java.lang.reflect.Member method;
        public Object thisObject;
        public Object[] args;
        public boolean hasThrowable() { throw new UnsupportedOperationException("Compile-only stub"); }
        public Throwable getThrowable() { throw new UnsupportedOperationException("Compile-only stub"); }
        public Object getResult() { throw new UnsupportedOperationException("Compile-only stub"); }
        public void setThrowable(Throwable error) { throw new UnsupportedOperationException("Compile-only stub"); }
        public void setResult(Object result) { throw new UnsupportedOperationException("Compile-only stub"); }
    }

    public final class Unhook {
        public void unhook() { throw new UnsupportedOperationException("Compile-only stub"); }
    }
}

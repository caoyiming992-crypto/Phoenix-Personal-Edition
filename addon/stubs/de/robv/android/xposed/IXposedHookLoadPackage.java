package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Compile-only declaration. The framework defines this type at runtime. */
public interface IXposedHookLoadPackage {
    void handleLoadPackage(LoadPackageParam load) throws Throwable;
}

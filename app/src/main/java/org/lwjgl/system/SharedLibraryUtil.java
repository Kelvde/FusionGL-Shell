package org.lwjgl.system;

/** EMUI iterator mitigation：native RegisterNatives getLibraryPath (JJI)I */
public final class SharedLibraryUtil {
    private SharedLibraryUtil() {}
    public static native int getLibraryPath(long a, long b, int c);
}

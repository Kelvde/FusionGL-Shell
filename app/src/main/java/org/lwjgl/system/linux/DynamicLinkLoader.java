package org.lwjgl.system.linux;

/** lwjgl_dlopen_hook.c RegisterNatives ndlopen (JI)J */
public final class DynamicLinkLoader {
    private DynamicLinkLoader() {}
    public static native long ndlopen(long path, int flags);
}

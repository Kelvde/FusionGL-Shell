package com.fusiongl.shell.core.utils.device;

import java.util.List;
import java.util.Map;

/**
 * vulkan_checker.c 通过 FindClass + GetMethodID("<init>", "(IIILjava/util/List;Ljava/util/Map;)V")
 * 构造本类，因此构造函数签名必须严格一致。
 */
public class VulkanCapabilities {
    public final int apiVersionMajor;
    public final int apiVersionMinor;
    public final int apiVersionPatch;
    public final List<?> extensions;
    public final Map<?, ?> features;

    public VulkanCapabilities(int apiVersionMajor, int apiVersionMinor, int apiVersionPatch,
                              List<?> extensions, Map<?, ?> features) {
        this.apiVersionMajor = apiVersionMajor;
        this.apiVersionMinor = apiVersionMinor;
        this.apiVersionPatch = apiVersionPatch;
        this.extensions = extensions;
        this.features = features;
    }
}

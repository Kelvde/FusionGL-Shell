package com.fusiongl.shell;

import java.util.List;
import java.util.Map;

/**
 * Vulkan 能力描述（native 侧 vulkan_checker.c 通过 FindClass + 构造器写入）。
 * 构造签名必须保持 (III,List,Map) —— 与 native 的 GetMethodID 一致。
 */
public class VulkanCapabilities {

    public final int vulkanVersion;
    public final int vulkanDriverVersion;
    public final int vulkanApiVersion;
    public List<String> extensions;
    public Map<String, String> properties;

    public VulkanCapabilities(int vulkanVersion, int vulkanDriverVersion, int vulkanApiVersion,
                              List<String> extensions, Map<String, String> properties) {
        this.vulkanVersion = vulkanVersion;
        this.vulkanDriverVersion = vulkanDriverVersion;
        this.vulkanApiVersion = vulkanApiVersion;
        this.extensions = extensions;
        this.properties = properties;
    }
}

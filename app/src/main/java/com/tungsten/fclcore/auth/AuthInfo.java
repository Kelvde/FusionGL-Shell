package com.tungsten.fclcore.auth;

import com.tungsten.fclcore.game.Arguments;
import com.tungsten.fclcore.game.LaunchOptions;

import java.util.UUID;

/**
 * FusionGL 替身：FCL 的账号信息。
 *
 * 上游有微软 / 离线 / Yggdrasil 多种实现，各自返回额外启动参数。
 * 我们目前只有离线账号，因此 {@link #getLaunchArguments} 返回 null
 * （等价于「无附加参数」），占位符由 DefaultLauncher 统一替换。
 */
public class AuthInfo {

    private final String username;
    private final UUID uuid;
    private final String accessToken;
    private final String userProperties;

    public AuthInfo(String username, UUID uuid, String accessToken, String userProperties) {
        this.username = username;
        this.uuid = uuid;
        this.accessToken = accessToken == null ? "0" : accessToken;
        this.userProperties = userProperties == null ? "{}" : userProperties;
    }

    public String getUsername() {
        return username;
    }

    public UUID getUUID() {
        return uuid;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public String getUserProperties() {
        return userProperties;
    }

    /** 账号类型特有的额外参数；离线账号没有 */
    public Arguments getLaunchArguments(LaunchOptions options) {
        return null;
    }

    public void logIn() {
        // 离线账号无需登录
    }
}

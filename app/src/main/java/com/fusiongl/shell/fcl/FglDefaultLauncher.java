package com.fusiongl.shell.fcl;

import android.content.Context;

import com.tungsten.fclcore.auth.AuthInfo;
import com.tungsten.fclcore.game.GameRepository;
import com.tungsten.fclcore.game.LaunchOptions;
import com.tungsten.fclcore.game.Version;
import com.tungsten.fclcore.launch.DefaultLauncher;

import java.util.HashMap;
import java.util.Map;

/**
 * DefaultLauncher 的最小扩展：补齐 FCL 未定义的占位符。
 *
 * FCL 的 getConfigurations() 不含 ${launcher_name} / ${launcher_version} /
 * ${clientid} / ${auth_xuid}，1.20+ 的 arguments 会原样留下字面量。
 * 这里补上，避免游戏读到 "${clientid}" 这样的字符串。
 */
public class FglDefaultLauncher extends DefaultLauncher {

    public FglDefaultLauncher(Context context, GameRepository repository, Version version,
                              AuthInfo authInfo, LaunchOptions options) {
        super(context, repository, version, authInfo, options);
    }

    @Override
    protected Map<String, String> getConfigurations() {
        Map<String, String> m = new HashMap<>(super.getConfigurations());
        m.put("${launcher_name}", "FusionGL");
        m.put("${launcher_version}", "1.0");
        // 离线账号没有这两个值。必须给非空串：DefaultLauncher.launch() 会用
        // StringUtils.isBlank 校验整条命令行，空串会直接抛 IllegalStateException。
        m.put("${clientid}", "0");
        m.put("${auth_xuid}", "0");
        return m;
    }
}

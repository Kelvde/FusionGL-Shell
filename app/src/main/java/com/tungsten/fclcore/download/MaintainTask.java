package com.tungsten.fclcore.download;

import com.tungsten.fclcore.game.GameRepository;
import com.tungsten.fclcore.game.Version;

/**
 * FusionGL 替身：FCL 的版本维护任务。
 *
 * 上游会修正老版本 JSON 的缺失字段（如 1.7.10 的 logging、assets 等）。
 * 我们启动的都是已扁平化的实例，版本对象本身已完整，
 * 因此这里直接返回入参；若后续需要修复逻辑再补。
 */
public final class MaintainTask {

    public static Version maintain(GameRepository repository, Version version) {
        return version;
    }

    private MaintainTask() {
    }
}

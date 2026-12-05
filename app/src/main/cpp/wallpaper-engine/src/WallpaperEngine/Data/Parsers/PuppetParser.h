// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <vector>

#include "WallpaperEngine/Data/Model/Puppet.h"

namespace WallpaperEngine::Data::Parsers {
class PuppetParser {
public:
    /**
     * 解析 .mdl（MDLV0023）骨骼动画模型
     * @param data 文件全部字节
     * @return 解析结果；失败抛 std::runtime_error
     */
    [[nodiscard]] static Model::PuppetModel parse (const std::vector<char>& data);
};
} // namespace WallpaperEngine::Data::Parsers

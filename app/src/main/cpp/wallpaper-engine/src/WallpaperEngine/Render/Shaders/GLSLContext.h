#pragma once

#include <memory>
#include <ostream>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

namespace WallpaperEngine::Render::Shaders {
class GLSLContext {
public:
    /**
     * Types of shaders
     */
    enum UnitType { UnitType_Vertex = 0, UnitType_Fragment = 1 };

    GLSLContext ();
    ~GLSLContext ();

    [[nodiscard]] std::pair<std::string, std::string> toGlsl (const std::string& vertex, const std::string& fragment);

    [[nodiscard]] static GLSLContext& get ();

private:
    static std::unique_ptr<GLSLContext> sInstance;
    // shader 转换结果缓存：壁纸有大量 pass 复用同一 shader（179 次编译只有 23 个唯一 shader），
    // 缓存后相同源码只走一次 glslang→SPIRV→SPIRV-Cross 转换，避免半分钟级黑屏。
    std::unordered_map<std::string, std::pair<std::string, std::string>> m_cache;
};
} // namespace WallpaperEngine::Render::Shaders
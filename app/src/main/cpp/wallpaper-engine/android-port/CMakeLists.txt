# SPDX-License-Identifier: GPL-3.0-or-later
# android-port/CMakeLists.txt
# Wallpaper Engine 场景渲染器 Android 原生移植。
# 上游：https://github.com/Almamu/linux-wallpaperengine (GPLv3)
cmake_minimum_required(VERSION 3.22)
project(wengine CXX C)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_C_STANDARD 11)
set(WPE_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/..)
set(WPE_PORT ${CMAKE_CURRENT_SOURCE_DIR})
set(WPE_GEN ${CMAKE_CURRENT_BINARY_DIR}/generated)
add_definitions(-DANDROID_WPE=1 -DGLES3_WPE=1 -DGL_GLEXT_PROTOTYPES=1)
add_compile_options(-Wno-unused-parameter -Wno-unused-variable -Wno-deprecated-declarations -Wno-error=narrowing -Wno-narrowing)
set(WPENGINE_BUILTINS_JS "${WPE_ROOT}/src/WallpaperEngine/Scripting/resources/builtins.js")
file(READ "${WPENGINE_BUILTINS_JS}" WPENGINE_SCRIPT_BUILTINS)
configure_file(
    "${WPE_ROOT}/src/WallpaperEngine/Scripting/resources/Builtins.generated.h.in"
    "${WPE_GEN}/WallpaperEngine/Scripting/Builtins.generated.h"
    @ONLY)
include_directories(
    ${WPE_PORT}
    ${WPE_GEN}
    ${WPE_ROOT}/src
    ${WPE_ROOT}/src/External/json/single_include
    ${WPE_ROOT}/src/External/stb
    ${WPE_ROOT}/src/External/kissfft
    ${WPE_ROOT}/src/External/glslang-WallpaperEngine
    ${WPE_ROOT}/src/External/glslang-WallpaperEngine/glslang/Include
    ${WPE_ROOT}/src/External/SPIRV-Cross-WallpaperEngine
    ${WPE_ROOT}/src/External/quickjs
    ${WPE_ROOT}/src/External/glm
    ${WPE_ROOT}/src/External/argparse/include
    ${WPE_ROOT}/src/External/lz4/lib
    ${WPE_ROOT}/src/External/freetype/include
    ${WPE_ROOT}/src/WallpaperEngine/WebBrowser   # CEF stub: include/cef_*.h
)
set(WPE_SOURCES
    ${WPE_ROOT}/src/External/MimeTypes/MimeTypes.cpp
    ${WPE_ROOT}/src/Steam/FileSystem/FileSystem.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Logging/Log.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Application/ApplicationContext.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Application/WallpaperApplication.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Assets/AssetLoadException.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Assets/AssetLocator.cpp
    ${WPE_ROOT}/src/WallpaperEngine/FileSystem/Container.cpp
    ${WPE_ROOT}/src/WallpaperEngine/FileSystem/Adapters/Directory.cpp
    ${WPE_ROOT}/src/WallpaperEngine/FileSystem/Adapters/Package.cpp
    ${WPE_ROOT}/src/WallpaperEngine/FileSystem/Adapters/Virtual.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Audio/Drivers/Detectors/AudioPlayingDetector.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Input/InputContext.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Variables/ShaderVariable.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Variables/ShaderVariableFloat.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Variables/ShaderVariableInteger.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Variables/ShaderVariableVector2.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Variables/ShaderVariableVector3.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Variables/ShaderVariableVector4.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/Shader.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/ShaderUnit.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Shaders/GLSLContext.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Helpers/ContextAware.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Drivers/VideoFactories.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Drivers/Detectors/FullScreenDetector.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Drivers/Output/Output.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Drivers/Output/OutputViewport.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Drivers/VideoDriver.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/RenderContext.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/TextureCache.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/FBOProvider.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Helpers/ContextAware.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/CWallpaper.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/WallpaperState.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Wallpapers/CScene.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Camera.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/CObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/CTexture.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/AlbumTexture.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Objects/CRenderable.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Objects/CImage.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Objects/CSound.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Objects/CParticle.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Objects/CText.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/CFBO.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Render/Objects/Effects/CPass.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Model/DynamicValue.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Utils/BinaryReader.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/DynamicValueParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/EffectParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/ProjectParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/WallpaperParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/UserSettingParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/ObjectParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/MaterialParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/ModelParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/ShaderConstantParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/PackageParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/PropertyParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/TextureParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Builders/ColorBuilder.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Builders/VectorBuilder.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/Dumpers/StringPrinter.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Data/JSON.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/Adapters/ObjectAdapter.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/Adapters/VectorAdapter.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/Adapters/ScriptableObjectAdapter.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/Modules/ColorModule.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/Modules/MathModule.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/Modules/ScriptModule.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/ConsoleObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/EngineObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/InputObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/SceneObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/ScriptPropertiesObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/ScriptEngine.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Scripting/ScriptableObject.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Maths.cpp
)
set(WPE_PORT_SOURCES
    ${WPE_PORT}/AndroidVideoDriver.cpp
    ${WPE_PORT}/AndroidStubs.cpp
    ${WPE_PORT}/AndroidDesktopStubs.cpp
    ${WPE_PORT}/wp_jni.cpp
)
# ---- 上游基础组件（验证无桌面库依赖，必须编进库）----
set(WPE_BASE_SOURCES
    ${WPE_ROOT}/src/WallpaperEngine/Data/Parsers/PuppetParser.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Media/MediaSource.cpp
    ${WPE_ROOT}/src/WallpaperEngine/FileSystem/Adapters/MediaCover.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Audio/Drivers/AudioDriver.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Audio/Drivers/Detectors/AudioPlayingDetector.cpp
    ${WPE_ROOT}/src/WallpaperEngine/Audio/Drivers/Recorders/PlaybackRecorder.cpp
)
file(GLOB QUICKJS_SRCS
    ${WPE_ROOT}/src/External/quickjs/quickjs.c
    ${WPE_ROOT}/src/External/quickjs/cutils.c
    ${WPE_ROOT}/src/External/quickjs/libbf.c
    ${WPE_ROOT}/src/External/quickjs/libunicode.c
    ${WPE_ROOT}/src/External/quickjs/dtoa.c
    ${WPE_ROOT}/src/External/quickjs/libregexp.c
)
# ---- glslang + SPIRV-Cross（effect shader GLSL330→SPIRV→GLES300es 转换管线）----
set(ENABLE_OPT OFF CACHE BOOL "" FORCE)
set(ENABLE_CTEST OFF CACHE BOOL "" FORCE)
set(ENABLE_GLSLANG_BINARIES OFF CACHE BOOL "" FORCE)
set(SPIRV_CROSS_CLI OFF CACHE BOOL "" FORCE)
set(SPIRV_CROSS_ENABLE_TESTS OFF CACHE BOOL "" FORCE)
set(SPIRV_CROSS_ENABLE_HLSL OFF CACHE BOOL "" FORCE)
set(SPIRV_CROSS_ENABLE_MSL OFF CACHE BOOL "" FORCE)
set(SPIRV_CROSS_ENABLE_C_API OFF CACHE BOOL "" FORCE)
set(SPIRV_CROSS_STATIC ON CACHE BOOL "" FORCE)
add_subdirectory(${WPE_ROOT}/src/External/glslang-WallpaperEngine ${CMAKE_CURRENT_BINARY_DIR}/glslang EXCLUDE_FROM_ALL)
add_subdirectory(${WPE_ROOT}/src/External/SPIRV-Cross-WallpaperEngine ${CMAKE_CURRENT_BINARY_DIR}/spirv-cross EXCLUDE_FROM_ALL)

# FreeType（文字图层 CText 依赖）—— 精简配置
set(FT_DISABLE_ZLIB ON CACHE BOOL "" FORCE)
set(FT_DISABLE_BZIP2 ON CACHE BOOL "" FORCE)
set(FT_DISABLE_PNG ON CACHE BOOL "" FORCE)
set(FT_DISABLE_HARFBUZZ ON CACHE BOOL "" FORCE)
set(FT_DISABLE_BROTLI ON CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
# Android bionic：unix ftsystem.c 需要 unistd/fcntl，强制预包含
add_subdirectory(${WPE_ROOT}/src/External/freetype ${CMAKE_CURRENT_BINARY_DIR}/freetype EXCLUDE_FROM_ALL)
# FreeType unix ftsystem.c 需要 POSIX 头（Android bionic）
if (TARGET freetype)
    target_compile_options(freetype PRIVATE "-include" "${WPE_PORT}/freetype_prelude.h")
endif()

add_library(wengine SHARED
    ${WPE_SOURCES}
    ${WPE_BASE_SOURCES}
    ${WPE_PORT_SOURCES}
    ${QUICKJS_SRCS}
    ${WPE_ROOT}/src/External/lz4/lib/lz4.c
)
# 上游头文件漏 include <typeinfo>（std::bad_cast），仅对 C++ 强制预包含
target_compile_options(wengine PRIVATE $<$<COMPILE_LANGUAGE:CXX>:-include> $<$<COMPILE_LANGUAGE:CXX>:${WPE_PORT}/wpe_prelude.h>)
find_library(log-lib log)
find_library(android-lib android)
find_library(EGL-lib EGL)
find_library(GLESv2-lib GLESv2)
find_library(z-lib z)
target_link_libraries(wengine
    ${log-lib} ${android-lib} ${EGL-lib} ${GLESv2-lib} ${z-lib} freetype spirv-cross-core spirv-cross-glsl spirv-cross-util glslang glslang-default-resource-limits
)
set_target_properties(wengine PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
)

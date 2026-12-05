// SPDX-License-Identifier: GPL-3.0-or-later
// Wallpaper Engine puppet（骨骼动画）模型数据结构。
// 格式由 .mdl 实测逆向 + 官方 libscenejni.so 符号交叉确认。
#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include <glm/vec2.hpp>
#include <glm/vec3.hpp>
#include <glm/vec4.hpp>
#include <glm/mat4x4.hpp>

namespace WallpaperEngine::Data::Model {
/** 一根骨骼的绑定姿态信息 */
struct PuppetBone {
    /** 父骨骼索引，-1 表示根 */
    int parent = -1;
    /** 绑定姿态（模型空间绝对矩阵，列主序，第 4 列平移） */
    glm::mat4 bind = glm::mat4 (1.0f);
    /** 绑定姿态局部矩阵（由 bind 相对父骨骼换算而来） */
    glm::mat4 bindLocal = glm::mat4 (1.0f);

    // ---- 物理约束（来自 MDLS 每根骨骼的约束 JSON，全部可缺省）----
    /** 角度限制（度）：lamax/lamin 为绕主轴的上下限 */
    float angleMin = 0.0f;
    float angleMax = 0.0f;
    /** 旋转轴（rax/ray/raz），零向量表示未启用物理 */
    glm::vec3 rotationAxis { 0.0f };
    /** 约束缩放系数 s */
    float constraintScale = 0.0f;
    /** 时间参数 tm / tp */
    float timeMax = 0.0f;
    glm::vec3 timeParams { 0.0f };

    /** @return 该骨骼是否启用物理模拟 */
    [[nodiscard]] bool hasPhysics () const {
	return glm::length (this->rotationAxis) > 0.0f;
    }
};

/** 一个顶点的蒙皮数据 */
struct PuppetVertex {
    glm::vec3 position { 0.0f };
    /** 4 个骨骼索引 */
    glm::uvec4 boneIndices { 0 };
    /** 4 个骨骼权重（和为 1） */
    glm::vec4 weights { 0.0f };
    glm::vec2 texCoord { 0.0f };
    /** 原始法线（不做光照时可忽略） */
    glm::vec3 normal { 0.0f };
};

/** 单个关键帧：模型空间的 origin + 欧拉角度 + 缩放 */
struct PuppetKeyframe {
    glm::vec3 origin { 0.0f };
    glm::vec3 angles { 0.0f };
    glm::vec3 scale { 1.0f };
};

/** 一段动画（.mdl 内可有多段） */
struct PuppetClip {
    uint32_t id = 0;
    std::string name;
    bool loop = false;
    float duration = 0.0f;
    /** [骨骼][关键帧] */
    std::vector<std::vector<PuppetKeyframe>> boneFrames;

    /** @return 该段动画的关键帧数（取第一根骨骼） */
    [[nodiscard]] size_t frameCount () const {
	return this->boneFrames.empty () ? 0 : this->boneFrames.front ().size ();
    }
};

/** 一个完整的 puppet 模型 */
struct PuppetModel {
    std::vector<PuppetBone> bones;
    std::vector<PuppetVertex> vertices;
    std::vector<uint16_t> indices;
    std::vector<PuppetClip> clips;

    /** @return 指定 id 的动画段，找不到返回 nullptr */
    [[nodiscard]] const PuppetClip* findClip (uint32_t id) const {
	for (const auto& clip : this->clips) {
	    if (clip.id == id) {
		return &clip;
	    }
	}
	return nullptr;
    }
};
} // namespace WallpaperEngine::Data::Model

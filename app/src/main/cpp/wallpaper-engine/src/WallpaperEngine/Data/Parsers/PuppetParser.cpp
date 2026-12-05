// SPDX-License-Identifier: GPL-3.0-or-later
// MDLV0023 解析器。格式由实测逆向确认：
//   97 字节文件头
//   mesh 块： [u32 ?][u32 vertexBytes] 顶点 [u32 indexBytes] 索引(ushort)
//     顶点 80 字节： pos(3f)@0 | ... | boneIndices(4×u32)@40 | weights(4×f32)@56 | uv(2f)@72
//   MDLS0004：[9 magic][u32 next][u32 boneCount]，之后每根骨骼 77 字节：
//      u8 flags | u32 | i32 parent@5 | u32@9 | mat4 bind@13（第 4 列平移）
//   MDLA0006：若干动画段，每段：
//      name\0 loop\0 | f32 duration | u32 lastFrame | u32 | u32 boneCount
//      之后每根骨骼： u32 pad | u32 byteSize | 关键帧（36 字节：origin3+angles3+scale3）
#include "PuppetParser.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <string>

#include <nlohmann/json.hpp>

#include <glm/glm.hpp>
#include <glm/gtc/matrix_transform.hpp>

using namespace WallpaperEngine::Data::Model;
using namespace WallpaperEngine::Data::Parsers;

namespace {
constexpr size_t VERTEX_STRIDE = 80;
constexpr size_t BONE_RECORD_SIZE = 77;
constexpr size_t KEYFRAME_SIZE = 36;

uint32_t readU32 (const std::vector<char>& d, size_t off) {
    if (off + 4 > d.size ()) {
	throw std::runtime_error ("MDLV: read u32 out of bounds");
    }
    uint32_t v = 0;
    std::memcpy (&v, d.data () + off, 4);
    return v;
}

int32_t readI32 (const std::vector<char>& d, size_t off) {
    int32_t v = 0;
    std::memcpy (&v, d.data () + off, 4);
    return v;
}

float readF32 (const std::vector<char>& d, size_t off) {
    float v = 0;
    std::memcpy (&v, d.data () + off, 4);
    return v;
}

size_t findBytes (const std::vector<char>& d, const char* needle, size_t needleLen, size_t from) {
    if (from >= d.size () || needleLen == 0) {
	return std::string::npos;
    }
    const char* base = d.data ();
    const void* found = ::memmem (base + from, d.size () - from, needle, needleLen);
    if (found == nullptr) {
	return std::string::npos;
    }
    return static_cast<size_t> (static_cast<const char*> (found) - base);
}

/** 从 off 开始读取 NUL 结尾字符串，返回 {string, 结束后的偏移} */
std::pair<std::string, size_t> readCString (const std::vector<char>& d, size_t off) {
    size_t end = off;
    while (end < d.size () && d[end] != '\0') {
	++end;
    }
    if (end >= d.size ()) {
	throw std::runtime_error ("MDLV: unterminated string");
    }
    return { std::string (d.data () + off, end - off), end + 1 };
}

/** 关键帧 → 局部变换矩阵（列向量约定：M * v） */
glm::mat4 keyframeToMatrix (const PuppetKeyframe& kf) {
    glm::mat4 m = glm::translate (glm::mat4 (1.0f), kf.origin);
    // 欧拉角顺序取 Z * Y * X（Wallpaper Engine 的 HLSL 侧惯例）
    if (kf.angles.z != 0.0f) {
	m = glm::rotate (m, kf.angles.z, glm::vec3 (0.0f, 0.0f, 1.0f));
    }
    if (kf.angles.y != 0.0f) {
	m = glm::rotate (m, kf.angles.y, glm::vec3 (0.0f, 1.0f, 0.0f));
    }
    if (kf.angles.x != 0.0f) {
	m = glm::rotate (m, kf.angles.x, glm::vec3 (1.0f, 0.0f, 0.0f));
    }
    return glm::scale (m, kf.scale);
}
} // namespace

PuppetModel PuppetParser::parse (const std::vector<char>& data) {
    if (data.size () < 128) {
	throw std::runtime_error ("MDLV: file too small");
    }
    if (std::memcmp (data.data (), "MDLV002", 7) != 0) {
	throw std::runtime_error ("MDLV: bad magic");
    }

    PuppetModel model;

    // ---- 网格 ----
    // 头部 97 字节后： [u32 ?][u32 vertexBytes][vertices][u32 indexBytes][indices]
    const size_t meshHeader = 97;
    const uint32_t vertexBytes = readU32 (data, meshHeader + 4);
    const size_t verticesOffset = meshHeader + 8;
    if (vertexBytes == 0 || vertexBytes % VERTEX_STRIDE != 0 || verticesOffset + vertexBytes + 4 > data.size ()) {
	throw std::runtime_error ("MDLV: invalid vertex block");
    }
    const size_t vertexCount = vertexBytes / VERTEX_STRIDE;
    const uint32_t indexBytes = readU32 (data, verticesOffset + vertexBytes);
    const size_t indicesOffset = verticesOffset + vertexBytes + 4;
    if (indexBytes == 0 || indexBytes % 2 != 0 || indicesOffset + indexBytes > data.size ()) {
	throw std::runtime_error ("MDLV: invalid index block");
    }

    model.vertices.reserve (vertexCount);
    for (size_t i = 0; i < vertexCount; ++i) {
	const size_t p = verticesOffset + i * VERTEX_STRIDE;
	PuppetVertex v;
	v.position = { readF32 (data, p + 0), readF32 (data, p + 4), readF32 (data, p + 8) };
	v.normal = { readF32 (data, p + 12), readF32 (data, p + 16), readF32 (data, p + 20) };
	v.boneIndices = { readU32 (data, p + 40), readU32 (data, p + 44), readU32 (data, p + 48),
			  readU32 (data, p + 52) };
	v.weights = { readF32 (data, p + 56), readF32 (data, p + 60), readF32 (data, p + 64),
		      readF32 (data, p + 68) };
	v.texCoord = { readF32 (data, p + 72), readF32 (data, p + 76) };
	model.vertices.push_back (v);
    }

    const size_t indexCount = indexBytes / 2;
    model.indices.resize (indexCount);
    std::memcpy (model.indices.data (), data.data () + indicesOffset, indexBytes);

    // ---- 骨骼 ----
    const size_t mdls = findBytes (data, "MDLS000", 7, 0);
    const size_t mdla = findBytes (data, "MDLA000", 7, 0);
    if (mdls == std::string::npos) {
	throw std::runtime_error ("MDLV: MDLS section missing");
    }

    const uint32_t boneCount = readU32 (data, mdls + 13);
    if (boneCount == 0 || boneCount > 4096) {
	throw std::runtime_error ("MDLV: invalid bone count");
    }
    // 骨骼记录与约束 JSON 交错存放：[77 字节记录][NUL 结尾 JSON][77 字节记录]...
    size_t bonesOffset = mdls + 17;

    model.bones.resize (boneCount);
    size_t cursor = bonesOffset;
    for (uint32_t b = 0; b < boneCount; ++b) {
	if (cursor + BONE_RECORD_SIZE > data.size ()) {
	    throw std::runtime_error ("MDLV: bone block out of bounds");
	}
	PuppetBone& bone = model.bones[b];
	bone.parent = readI32 (data, cursor + 5);
	if (bone.parent >= static_cast<int> (boneCount)) {
	    throw std::runtime_error ("MDLV: bone parent out of range: bone " + std::to_string (b) + " parent "
				      + std::to_string (bone.parent) + " count " + std::to_string (boneCount));
	}
	glm::mat4 bind (1.0f);
	std::memcpy (&bind[0][0], data.data () + cursor + 13, 64);
	bone.bind = bind;
	cursor += BONE_RECORD_SIZE;
	// 解析该骨骼的约束 JSON（字段缺省时保持默认值，不启用物理）
	{
	    size_t jsonEnd = cursor;
	    while (jsonEnd < data.size () && data[jsonEnd] != '\0') {
		++jsonEnd;
	    }
	    if (jsonEnd > cursor) {
		try {
		    const auto json = nlohmann::json::parse (std::string (data.data () + cursor, jsonEnd - cursor));
		    auto readVec3 = [] (const nlohmann::json& v, bool& ok) -> glm::vec3 {
			ok = false;
			if (v.is_string ()) {
			    const std::string text = v.get<std::string> ();
			    float x = 0, y = 0, z = 0;
			    if (std::sscanf (text.c_str (), "%f %f %f", &x, &y, &z) >= 1) {
				ok = true;
				return { x, y, z };
			    }
			} else if (v.is_number ()) {
			    ok = true;
			    const float x = v.get<float> ();
			    return { x, x, x };
			}
			return { 0.0f, 0.0f, 0.0f };
		    };
		    bool ok = false;
		    if (json.contains ("rax") || json.contains ("ray") || json.contains ("raz")) {
			glm::vec3 axis (0.0f);
			if (json.contains ("rax") && json["rax"].is_string ()) {
			    axis.x = readVec3 (json["rax"], ok).x;
			}
			if (json.contains ("ray") && json["ray"].is_string ()) {
			    axis.y = readVec3 (json["ray"], ok).x;
			}
			if (json.contains ("raz") && json["raz"].is_string ()) {
			    axis.z = readVec3 (json["raz"], ok).x;
			}
			bone.rotationAxis = axis;
		    }
		    if (json.contains ("lamax") && !json["lamax"].is_null ()) {
			bone.angleMax = readVec3 (json["lamax"], ok).x;
		    }
		    if (json.contains ("lamin") && !json["lamin"].is_null ()) {
			bone.angleMin = readVec3 (json["lamin"], ok).x;
		    }
		    if (json.contains ("s") && !json["s"].is_null ()) {
			bone.constraintScale = readVec3 (json["s"], ok).x;
		    }
		    if (json.contains ("tm") && json["tm"].is_number ()) {
			bone.timeMax = json["tm"].get<float> ();
		    }
		    if (json.contains ("tp") && json["tp"].is_string ()) {
			bone.timeParams = readVec3 (json["tp"], ok);
		    }
		} catch (const std::exception&) {
		    // 约束 JSON 解析失败不影响骨骼本身
		}
	    }
	    cursor = jsonEnd + 1;
	}
    }

    // 绑定姿态转局部空间（模型空间 → 相对父骨骼）
    for (uint32_t b = 0; b < boneCount; ++b) {
	PuppetBone& bone = model.bones[b];
	if (bone.parent < 0) {
	    bone.bindLocal = bone.bind;
	} else {
	    bone.bindLocal = glm::inverse (model.bones[bone.parent].bind) * bone.bind;
	}
    }

    // ---- 动画 ----
    if (mdla != std::string::npos) {
	// 逐段定位：以 "loop\0" / "once\0" 作为锚点，向前回溯名字，向后解析数据。
	// 这样不依赖语言（动画名可能是任意语言）。
	const char* loopTags[] = { "loop", "once" };
	size_t searchFrom = mdla;
	std::vector<size_t> nameStarts;

	for (const char* tag : loopTags) {
	    size_t p = mdla;
	    const size_t tagLen = std::strlen (tag);
	    while (true) {
		const size_t hit = findBytes (data, tag, tagLen, p);
		if (hit == std::string::npos) {
		    break;
		}
		// 要求紧跟 NUL
		if (hit + tagLen < data.size () && data[hit + tagLen] == '\0') {
		    // 名字结束于 hit-1 的 NUL；向前回溯名字起点
		    if (hit >= 1 && data[hit - 1] == '\0') {
			size_t nameStart = hit - 1;
			while (nameStart > mdla && data[nameStart - 1] != '\0') {
			    --nameStart;
			}
			// 名字必须非空且可打印
			if (nameStart < hit - 1) {
			    nameStarts.push_back (nameStart);
			}
		    }
		}
		p = hit + tagLen;
	    }
	}
	std::sort (nameStarts.begin (), nameStarts.end ());
	nameStarts.erase (std::unique (nameStarts.begin (), nameStarts.end ()), nameStarts.end ());

	for (const size_t nameStart : nameStarts) {
	    try {
		size_t p = nameStart;
		auto [clipName, afterName] = readCString (data, p);
		p = afterName;
		auto [loopTag, afterLoop] = readCString (data, p);
		p = afterLoop;

		PuppetClip clip;
		clip.name = clipName;
		clip.loop = (loopTag == "loop");
		clip.duration = readF32 (data, p);
		p += 4;
		const uint32_t lastFrame = readU32 (data, p);
		p += 4;
		p += 4; // 未知字段
		const uint32_t clipBones = readU32 (data, p);
		p += 4;

		if (clipBones != boneCount) {
		    continue;
		}
		// id 位于名字前 8 字节
		if (nameStart >= 8) {
		    clip.id = readU32 (data, nameStart - 8);
		}
		clip.boneFrames.resize (clipBones);
		bool ok = true;
		for (uint32_t b = 0; b < clipBones; ++b) {
		    p += 4; // pad
		    const uint32_t blockSize = readU32 (data, p);
		    p += 4;
		    if (blockSize == 0 || blockSize % KEYFRAME_SIZE != 0 || p + blockSize > data.size ()) {
			ok = false;
			break;
		    }
		    const size_t frames = blockSize / KEYFRAME_SIZE;
		    auto& out = clip.boneFrames[b];
		    out.resize (frames);
		    for (size_t f = 0; f < frames; ++f) {
			const size_t fp = p + f * KEYFRAME_SIZE;
			out[f].origin = { readF32 (data, fp + 0), readF32 (data, fp + 4), readF32 (data, fp + 8) };
			out[f].angles = { readF32 (data, fp + 12), readF32 (data, fp + 16),
					  readF32 (data, fp + 20) };
			out[f].scale = { readF32 (data, fp + 24), readF32 (data, fp + 28), readF32 (data, fp + 32) };
		    }
		    p += blockSize;
		}
		if (!ok) {
		    continue;
		}
		if (lastFrame + 1 != clip.frameCount ()) {
		    // 帧数与记录不符时仍接受，以实际记录为准
		}
		model.clips.push_back (std::move (clip));
	    } catch (const std::exception&) {
		continue;
	    }
	}
    }

    if (model.clips.empty ()) {
	throw std::runtime_error ("MDLV: no animation clips found");
    }

    return model;
}

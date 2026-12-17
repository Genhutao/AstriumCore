// ============================================================================
//  模组方块持久化侧车（modblocks.dat）
//
//  背景：运行时方块 state ∈ 29671..32767，超出原版方块注册表（0..29670），
//  原版区块调色板（Name: "minecraft:xxx"）无法表示。exit 写回时若把运行时 state
//  直接交给区块编码会报 "not representable" 并导致整个 dirty 区块不落盘（第 24 轮
//  big-globe/fish 实测）。本模块提供侧车文件：区块内运行时方块写回时降级为空气，
//  同时在 `<world>/modblocks.dat` 记录 `cx cz x y z block_id`；加载时（以及模组注册
//  该方块后）把条目还原为运行时 state（见 store.cpp 的 modblocks_apply_*）。
//
//  文件格式（UTF-8 文本）：
//      # mcchajian-modblocks-v1
//      <cx> <cz> <x> <y> <z> <namespace:path>
//  说明：只记录"运行时方块"；原版方块仍走区块 NBT 本体。条目按区块归属重建：
//  每次保存世界时，被保存区块的旧条目全部作废、按当前区块状态重建；未保存区块的
//  旧条目保留（这些区块可能未装载，只能沿用上次快照）。损坏/不可读时明确报错并
//  返回空集（不静默覆盖：上层在保存时会合并旧文件内容，读失败时保留原文件语义由
//  调用方处理）。
// ============================================================================
#pragma once

#include <string>
#include <vector>

namespace mc::modblocks {

struct Entry {
    int cx = 0;
    int cz = 0;
    int x = 0;
    int y = 0;
    int z = 0;
    std::string name; // 运行时方块完整 id（namespace:path）
};

/** 由 region 目录推侧车路径：`<world>/region` -> `<world>/modblocks.dat`；其它目录 -> `<dir>/modblocks.dat`。 */
std::string sidecar_path_for_region_dir(const std::string& region_dir);

/**
 * 读取侧车。文件不存在 → 返回 true 且 out 为空、err 为空；IO/格式损坏 → 返回 false 并填 err。
 * 单行格式错误会被跳过并在 err 里给出诊断（不中断其它行）。
 */
bool load(const std::string& path, std::vector<Entry>& out, std::string& err);

/** 原子写回侧车（先写 `.tmp` 再替换；父目录自动创建）。失败返回 false 并填 err。 */
bool save(const std::string& path, const std::vector<Entry>& entries, std::string& err);

} // namespace mc::modblocks

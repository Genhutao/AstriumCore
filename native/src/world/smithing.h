#pragma once

#include <atomic>
#include <cstdint>
#include <span>

namespace mc::smithing {

inline constexpr int kTemplate = 0;
inline constexpr int kBase = 1;
inline constexpr int kAddition = 2;
inline constexpr int kResult = 3;

// 只发布能在服务端完整执行的配方。纹饰需要独立的组件写入器，不能退化为改 ID。
enum class Operation { transform, trim };
struct Recipe {
    Operation operation;
    int output;
};

// 没有方块实体的锻造台没有持久代次。记录开窗期间同坐标的中间变更，防止拆掉再放回。
class TableWatch {
public:
    TableWatch(int x, int y, int z, std::uint32_t state, int dimension = 0);
    ~TableWatch();
    TableWatch(const TableWatch&) = delete;
    TableWatch& operator=(const TableWatch&) = delete;
    [[nodiscard]] bool valid() const noexcept { return valid_.load(std::memory_order_acquire); }

private:
    friend void observe_block_update(int, int, int, std::uint32_t, int) noexcept;
    int x_, y_, z_, dimension_;
    std::uint32_t state_;
    std::atomic<bool> valid_{true};
};

void observe_block_update(int x, int y, int z, std::uint32_t state, int dimension = 0) noexcept;

// ---------------------------------------------------------------- 盔甲纹饰
// 原版 smithing_trim 配方：模板 + 可纹饰盔甲 + 纹饰材料 -> 同一件盔甲加上 trim 组件。
// 产物不是新物品 id，所以这里只回答"这次组合是否合法、对应哪个 pattern/material"，
// 组件写入由 Java 侧 InventoryBridge.smithingTrimPayload 完成。
struct TrimMatch {
    // trim_pattern 线缆表零基索引（0..17），-1 = 未命中。
    int pattern = -1;
    // trim_material 线缆表零基索引（0..10），-1 = 未命中。
    int material = -1;
    [[nodiscard]] bool matched() const noexcept { return pattern >= 0 && material >= 0; }
};

// trim_material 线缆表（11 项，顺序与 data/minecraft/trim_material 一致）。
[[nodiscard]] std::span<const char* const> trim_materials() noexcept;
// trim_pattern 线缆表（18 项，顺序与 data/minecraft/trim_pattern 一致）。
[[nodiscard]] std::span<const char* const> trim_patterns() noexcept;

// 模板/底材/材料 -> pattern+material 索引。material 项是原版标签 #minecraft:trim_materials，
// 由调用方按真实材料物品解析后传入；未知模板或非可纹饰底材返回未命中。
[[nodiscard]] TrimMatch match_trim(int template_item, int base_item, int material_item) noexcept;

// 该物品能否放进锻造台的某个槽（槽 0 模板 / 1 基座 / 2 材料）。
// 合金升级和纹饰共用一个台面：只要任一配方接受该物品即可放置。
[[nodiscard]] bool trim_may_place(int slot, int item) noexcept;
[[nodiscard]] std::span<const int> ingredients(int slot) noexcept;
[[nodiscard]] bool may_place(int slot, int item) noexcept;
[[nodiscard]] const Recipe* match(int pattern, int base, int addition) noexcept;

}  // namespace mc::smithing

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
    TableWatch(int x, int y, int z, std::uint32_t state);
    ~TableWatch();
    TableWatch(const TableWatch&) = delete;
    TableWatch& operator=(const TableWatch&) = delete;
    [[nodiscard]] bool valid() const noexcept { return valid_.load(std::memory_order_acquire); }

private:
    friend void observe_block_update(int, int, int, std::uint32_t) noexcept;
    int x_, y_, z_;
    std::uint32_t state_;
    std::atomic<bool> valid_{true};
};

void observe_block_update(int x, int y, int z, std::uint32_t state) noexcept;
[[nodiscard]] std::span<const int> ingredients(int slot) noexcept;
[[nodiscard]] bool may_place(int slot, int item) noexcept;
[[nodiscard]] const Recipe* match(int pattern, int base, int addition) noexcept;

}  // namespace mc::smithing

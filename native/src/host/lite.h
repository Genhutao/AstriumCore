#pragma once

#include <cstdlib>
#include <cstring>

namespace astrium::lite {

// 只接受明确的 1，避免环境中遗留的 0 或其他值改变默认启动策略。
inline bool enabled() noexcept {
    const char* value = std::getenv("ASTRIUM_LITE");
    return value != nullptr && std::strcmp(value, "1") == 0;
}

} // namespace astrium::lite

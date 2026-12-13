// ============================================================================
//  注册表自检（冻结接口；实现由 native/src/bridge/registry_selftest.cpp 提供）
// ============================================================================
#pragma once

#include <cstddef>

#ifdef __cplusplus
extern "C" {
#endif

// 遍历全量 state、校验区间、名字查找；成功返回 0 并写摘要到 msg（可含换行）
int mc_reg_selftest(char* msg, std::size_t n);

#ifdef __cplusplus
}
#endif
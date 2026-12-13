// ============================================================================
//  编译期探针：证明 native/src/astrium/host.h 可以被"桥侧"翻译单元（mcchajian_bridge.dll，
//  网络层）以 /W4 /permissive- 包含，并拿到三个动态解析器。
//
//  这不是运行期测试（宿主 exe 的导出表只在 mcchajian_host.exe 进程里才可解析）；
//  它只验证"接线代码能编译、函数指针类型正确"，真正的接线点见 tools/astrium-sdk/README.md
//  §10 与 native/src/net/acceptor.cpp 的两处调用（由网络层 owner 落地）。
// ============================================================================
#include <cstdint>

#include "../../../native/src/astrium/host.h"

int astrium_hook_probe_compile_check() {
    AstriumHostPlayerEventFn join = astrium_host_lookup_player_join();
    AstriumHostPlayerEventFn leave = astrium_host_lookup_player_leave();
    AstriumHostPlayerMoveFn move = astrium_host_lookup_player_move();
    // 只做类型/可调用性检查，不实际调用（本 TU 不在宿主 exe 里运行）。
    if (join != nullptr && leave != nullptr && move != nullptr) {
        join(1, "probe");
        leave(1, "probe");
        move(1, 0.0, 64.0, 0.0);
    }
    return 0;
}

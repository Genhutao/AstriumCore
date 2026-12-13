// ============================================================================
//  负例 1：bad_abi —— 导出齐全，但声明期望 ABI = 2。
//  期望行为：宿主明确拒绝并说明"插件期望 2，宿主提供 1"，进程不崩、其它插件继续加载。
// ============================================================================
#include <stdint.h>

#include "astrium/plugin.h"

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    if (api == NULL || info == NULL) {
        return -1;
    }
    info->id          = "bad_abi";
    info->name        = "Deliberately Wrong ABI";
    info->version     = "0.0.1";
    info->api_version = 2u; // << 故意与 ASTRIUM_ABI_VERSION(1) 不符
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    (void) self;
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    (void) self;
    return 0;
}

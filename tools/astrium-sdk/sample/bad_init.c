// ============================================================================
//  负例 3：bad_init —— 导出齐全、ABI 正确，但 init 明确返回错误码 7。
//  期望行为：宿主报"astrium_plugin_init 返回 7"，按失败处理（不进 enable），不崩。
// ============================================================================
#include <stdint.h>

#include "astrium/plugin.h"

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    if (api == NULL || info == NULL) {
        return -1;
    }
    info->id          = "bad_init";
    info->name        = "Always Fails To Init";
    info->version     = "0.0.1";
    info->api_version = ASTRIUM_ABI_VERSION;
    return 7; // << 故意失败
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    (void) self;
    return 0;
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    (void) self;
    return 0;
}

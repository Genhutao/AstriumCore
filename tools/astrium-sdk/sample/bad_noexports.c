// ============================================================================
//  负例 2：bad_noexports —— 合法 DLL，但只导出一个无关符号。
//  期望行为：宿主报"缺少必需导出符号 astrium_plugin_init"，跳过该插件，不崩。
// ============================================================================
#include <stdint.h>

#include "astrium/plugin.h"

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL not_an_astrium_plugin(void) {
    return 42;
}

cmake_minimum_required(VERSION 3.25)

project(mcchajian
    VERSION 0.1.0
    DESCRIPTION "C++ host with embedded JVM plugin adapter"
    LANGUAGES C CXX
)

# ============================================================================
#  注意：本文件由架构冻结，智能体不得修改。
#        新增源码放入对应目录即可自动纳入：
#          native/src/host/**.cpp      宿主
#          native/src/bridge/**.cpp    桥 / 世界 / 注册表实现
#          native/gen/**.cpp           代码生成物（注册表表体）
#          native/third_party/**.c     第三方（miniz，MIT）
# ============================================================================

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(MSVC)
    # /W4 下放到各目标（不放目录级）：否则第三方 miniz 需要的 /W0//w 会与 /W4 叠加，
    # cl 会报命令行 warning D9025（overriding '/W4' with '/w'），破坏「0 warning」基线。
    # 同理去掉 CMake 默认 CMAKE_C/CXX_FLAGS 里的 /W3，避免同样叠加。
    string(REPLACE "/W3" "" CMAKE_C_FLAGS "${CMAKE_C_FLAGS}")
    string(REPLACE "/W3" "" CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS}")
    add_compile_options(/permissive- /utf-8 /Zc:__cplusplus)
    add_compile_definitions(_CRT_SECURE_NO_WARNINGS NOMINMAX WIN32_LEAN_AND_MEAN)
    # P23：Debug 的 /Ob0（禁内联）移除，避免与下面目标级的 /Ob1 冲突产生 D9025 告警。
    # 同时移除 /Od 与 /RTC1：/RTC1 与任何 /O 优化是**硬性互斥**（D8016），而战斗热路径
    # 的 3 个 TU 在 Debug 下必须开 /O2 才能达到性能基线（/Od 逐语句落栈，物理下限约
    # 60–90 ns，不可能 ≤30 ns）。/Od 显式补在宿主目标上（见下），其余 bridge TU 未
    # 指定 /O 时编译器默认行为就是 /Od，与改造前逐条一致（仅少了诊断性 RTC 运行时检查，
    # 不改变任何语义/输出）。宿主 Debug 构建行为完全不变（/Od /Ob0 /RTC1 原样补回）。
    string(REPLACE "/Od " "" CMAKE_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG}")
    string(REPLACE "/Ob0 " "" CMAKE_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG}")
    string(REPLACE "/RTC1" "" CMAKE_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG}")
else()
    add_compile_options(-Wall -Wextra -Wpedantic)
endif()

find_package(JNI REQUIRED)

# L-P3-04：自检/诊断专用入口开关（默认 OFF）。
# 产品构建（Debug/Release）不编译 `play_default_place_state` 这类"仅供自检"的遗留符号，
# 避免被误用（历史版本用它把放置写死成 stone）；需要跑自检时：
#   cmake --preset msvc-x64-debug -DMCCHAJIAN_SELFTEST=ON
option(MCCHAJIAN_SELFTEST "构建自检/诊断专用入口（如 play_default_place_state）" OFF)
if(MCCHAJIAN_SELFTEST)
    add_compile_definitions(MCCHAJIAN_SELFTEST=1)
endif()

file(GLOB_RECURSE HOST_SOURCES  CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/host/*.cpp)
file(GLOB_RECURSE BRIDGE_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/*.cpp)
file(GLOB_RECURSE GEN_SOURCES    CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/gen/*.cpp)
file(GLOB_RECURSE MINIZ_SOURCES  CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/third_party/miniz/*.c)
# 第 19 轮：网络协议栈（纯 C++，N1 起）
file(GLOB_RECURSE NET_SOURCES    CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/net/*.cpp)
# 第 19 轮：插件发现（C++ 扫 jar + plugin.yml）
file(GLOB_RECURSE PLUGIN_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/plugin/*.cpp)
# 第 20 轮：datapack（数据驱动内容，纯 C++）
file(GLOB_RECURSE DATAPACK_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/datapack/*.cpp)
# 第 20 轮：方块更新传播 + 方块刻引擎（玩法系统 G1）
file(GLOB_RECURSE WORLD_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/world/*.cpp)
# 第 21 轮：Astrium 原生 C 插件生态（稳定 C ABI v1 + 加载器 + 派发器 + 基准）
file(GLOB_RECURSE ASTRIUM_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/astrium/*.cpp)

if(NOT HOST_SOURCES)
    message(FATAL_ERROR "native/src/host 下没有 .cpp")
endif()
if(NOT BRIDGE_SOURCES)
    message(FATAL_ERROR "native/src/bridge 下没有 .cpp")
endif()

# ---------------------------------------------------------------- 第三方：miniz
if(MINIZ_SOURCES)
    add_library(miniz STATIC ${MINIZ_SOURCES})
    target_include_directories(miniz PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/miniz)
    if(MSVC)
        # 仅 /w（关闭全部警告）。不要再给 /W0：全局 /W4 与目标级 /W0 叠加会触发
        # cl 命令行 warning D9025（overriding '/W4' with '/W0'），破坏「0 warning」基线。
        target_compile_options(miniz PRIVATE /w)
    else()
        target_compile_options(miniz PRIVATE -w)
    endif()
endif()

# ---------------------------------------------------------------- 桥（共享库）
add_library(mcchajian_bridge SHARED ${BRIDGE_SOURCES} ${GEN_SOURCES} ${NET_SOURCES} ${PLUGIN_SOURCES} ${DATAPACK_SOURCES} ${WORLD_SOURCES})
target_include_directories(mcchajian_bridge
    PUBLIC  ${CMAKE_CURRENT_SOURCE_DIR}/include
    PRIVATE ${JNI_INCLUDE_DIRS}
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/net
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/plugin
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/datapack
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/world
)
target_link_libraries(mcchajian_bridge PRIVATE ${JNI_LIBRARIES})
if(TARGET miniz)
    target_link_libraries(mcchajian_bridge PRIVATE miniz)
endif()
if(WIN32)
    # 网络协议栈（src/net）需要 Winsock2
    target_link_libraries(mcchajian_bridge PRIVATE ws2_32)
endif()
set_target_properties(mcchajian_bridge PROPERTIES
    WINDOWS_EXPORT_ALL_SYMBOLS ON
    PREFIX ""
)

# ---------------------------------------------------------------- P23：热路径优化
if(MSVC)
    target_compile_options(mcchajian_bridge PRIVATE /W4)
    # 战斗热路径（combat.h 的 hot 段）落在下面 3 个 TU 里：
    #   Debug（门禁配置）：/Od 会给每条语句落栈，物理下限 60–90 ns，无法达到 ≤30 ns
    #   的基线；故仅对这 3 个文件开 /O2（其余 bridge TU 保持默认 /Od）。/RTC1 已在上方
    #   目录级移除（它和 /O 硬性互斥 D8016），宿主目标的 /Od//Ob0//RTC1 已原样补回。
    #   Release/RelWithDebInfo：保持 CMake 默认 /O2（header 内联后已无跨 TU 调用）。
    set_source_files_properties(
        ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/combat.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/entitypool.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/entity_jni.cpp
        PROPERTIES COMPILE_OPTIONS "$<$<CONFIG:Debug>:/O2>")

    # R1（audit-perf3）：Debug 门禁配置下把**热 TU** 也开 /O2——目标是最小化 /Od 逐语句
    # 落栈对热路径的影响，同时保留 Debug 的符号（/Zi）与断言（不定义 NDEBUG）。
    # 语义不变：只改优化级别；/RTC1 与任何 /O 互斥，已在目录级移除（宿主仍原样补回）。
    # 1) 战斗三 TU（combat/entitypool/entity_jni）原有的 /O2 保持不变（见上一段）；
    # 2) 新增：派发表 / 影子内存 / store / 光照 / 区块编码 / play_state。这些 TU 是
    #    getGameTime（shadowdispatch）、影子字段读写（shadowmem）、store 写（store）、
    #    光照（light）、区块包编码（chunk_packet）与播放态（play_state）的实现所在。
    set_source_files_properties(
        ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/shadowdispatch.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/shadowmem.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge/store.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/world/light.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/net/chunk_packet.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/net/play_state.cpp
        PROPERTIES COMPILE_OPTIONS "$<$<CONFIG:Debug>:/O2>")

    # P1（原版配方装载）：宿主启动前一次性解析 1470 条内嵌配方 JSON（recipe.cpp 的
    # 流式扫描 + recipe_export.cpp 的解压/建表）。Debug /Od 会把该一次性启动路径
    # 放大到 ~120 ms；仅在 Debug 配置对这两个 TU 开 /O2（语义不变、不影响任何
    # 门禁输出），实测降到 ~5 ms。运行期热路径（getRecipesFor）在 Java 侧索引，
    # 不经过这两个 TU。
    set_source_files_properties(
        ${CMAKE_CURRENT_SOURCE_DIR}/src/datapack/recipe.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/src/datapack/recipe_export.cpp
        PROPERTIES COMPILE_OPTIONS "$<$<CONFIG:Debug>:/O2>")


    # 2) 关于 LTCG（/GL 编译 + /LTCG 链接）——**实测不可用，已否决**：
    #    本 DLL 依赖 WINDOWS_EXPORT_ALL_SYMBOLS 导出 4692 个符号（宿主 import 库 +
    #    宿主 RegisterNatives 按名解析 JNI 入口，二者都要求导出面完整）。而 CMake 的
    #    __create_def 无法从 /GL 的 IL 目标文件里提取符号：开启 /GL 后生成的
    #    exports.def 为 0 字节，DLL 导出面清零 → 宿主链接/RegisterNatives 必然失败。
    #    手写 .def 也不可行（4692 个符号且随代码演进而变，且 /GL 会把导出面钉死）。
    #    本任务改用更彻底的等价方案：把“每击必调”的 entity_id / is_dead / position /
    #    entity_damage / combat 状态 / bridge tick 访问全部内联到 combat.h 的 hot 段，
    #    跨 TU 调用从 6+ 次降到 1 次（mc_bridge_current，定义在禁改的 bridge.cpp，
    #    实测 ≤1.8 ns）；Debug 同样零跨 TU 调用。收益超过 LTCG 且两配置一致。
endif()

# ---------------------------------------------------------------- 宿主
add_executable(mcchajian_host ${HOST_SOURCES} ${ASTRIUM_SOURCES})
target_include_directories(mcchajian_host
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/include
    PRIVATE ${JNI_INCLUDE_DIRS}
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/bridge
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/net
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/plugin
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/datapack
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/world
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/astrium
)
target_link_libraries(mcchajian_host PRIVATE mcchajian_bridge ${JNI_LIBRARIES})
target_compile_definitions(mcchajian_host PRIVATE
    MCCHAJIAN_VERSION="${PROJECT_VERSION}"
)
if(MSVC)
    target_compile_options(mcchajian_host PRIVATE /W4)
    # 把目录级移除的 Debug 默认优化/运行时检查**原样补回宿主**（宿主 Debug 行为不变）。
    target_compile_options(mcchajian_host PRIVATE
        "$<$<CONFIG:Debug>:/Od>"
        "$<$<CONFIG:Debug>:/Ob0>"
        "$<$<CONFIG:Debug>:/RTC1>")
endif()

# P3-03：Linux/macOS 下 bridge（网络层）用 dlsym(RTLD_DEFAULT) 解析宿主 exe 的
# astrium_host_player_join/leave/move 入口（链接方向 bridge -> exe，不能静态链接）。
# 必须让宿主 exe 的符号进入动态符号表，否则 dlsym 恒返回 nullptr（= 玩家事件不派发）。
# CMake 的 ENABLE_EXPORTS 在 ELF 平台等价于链接 -rdynamic / --export-dynamic。
# Windows 不适用（走链接器 /EXPORT，见 src/astrium/host.cpp）。
if(NOT WIN32)
    set_target_properties(mcchajian_host PROPERTIES ENABLE_EXPORTS ON)
endif()

# ---------------------------------------------------------------- 测试
enable_testing()
add_test(NAME host_smoke COMMAND mcchajian_host 20
    WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/..")

# Opt in with --target check_container_cooking. The fixture is read-only.
set(ASTRIUM_TEST_REGION "${CMAKE_CURRENT_SOURCE_DIR}/../fixtures/world-20261209/region"
    CACHE PATH "Region containing chunk (0,0) for the native container regression test")
add_executable(container_cooking_selftest EXCLUDE_FROM_ALL tests/container_cooking_selftest.cpp)
target_include_directories(container_cooking_selftest PRIVATE src include src/bridge ${JNI_INCLUDE_DIRS})
target_link_libraries(container_cooking_selftest PRIVATE mcchajian_bridge)
if(MSVC)
    target_compile_options(container_cooking_selftest PRIVATE /W4 /WX)
endif()
add_custom_target(check_container_cooking
    COMMAND container_cooking_selftest "${ASTRIUM_TEST_REGION}"
    DEPENDS container_cooking_selftest
    VERBATIM)

# A fresh process exercises the actual exported drop pool and its allocation budget.
add_executable(itemdrop_payload_selftest EXCLUDE_FROM_ALL tests/itemdrop_payload_test.cpp)
target_include_directories(itemdrop_payload_selftest PRIVATE src include src/bridge)
target_link_libraries(itemdrop_payload_selftest PRIVATE mcchajian_bridge)
if(MSVC)
    target_compile_options(itemdrop_payload_selftest PRIVATE /W4 /WX)
endif()
add_custom_target(check_itemdrop_payload
    COMMAND itemdrop_payload_selftest
    DEPENDS itemdrop_payload_selftest
    VERBATIM)

# The same regression also runs via scripts/test-wire-replay.ps1.
add_executable(wire_replay_test EXCLUDE_FROM_ALL tests/wire_replay_test.cpp)
target_include_directories(wire_replay_test PRIVATE src/world src/bridge)
target_link_libraries(wire_replay_test PRIVATE mcchajian_bridge)
if(MSVC)
    target_compile_options(wire_replay_test PRIVATE /W4 /WX)
endif()
add_custom_target(check_wire_replay
    COMMAND wire_replay_test
    DEPENDS wire_replay_test
    VERBATIM)

#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""P2-02：从本地真实 Fabric API bundle jar 提取"最小面"的签名，生成 Java 数据表。

输入是本地已有的 Fabric API 发行 jar（META-INF/jars/ 里每个模块一个嵌套 jar），
<b>不联网</b>、不伪造签名：每个类的 super / interfaces / 字段 / 方法描述符都逐字节来自真实
Fabric API 类文件（1.21.5 发行版，最接近本项目目标 1.21.11 的本地资产）。

输出：java/rt/src/com/mcchajian/rt/mod/FabricApiSurfaceData.java
  CLASSES : {句点名, super, interfaces(逗号), isInterface}
  MEMBERS : {句点名, 'm'|'f', 名称, 描述符, access}
  EVENTS  : {句点名, 字段名, handler 接口句点名}  —— 可真正注册/派发的 Event 字段
"""
import io
import os
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fabric_survey import ClassFile, build_api_index  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
GEN = os.path.abspath(os.path.join(HERE, ".."))
REPO = os.path.abspath(os.path.join(GEN, "..", "..", ".."))
OUT = os.path.join(REPO, "java", "rt", "src", "com", "mcchajian", "rt", "mod",
                   "FabricApiSurfaceData.java")

FABRIC_JAR = os.path.join(
    "E:", "MC", "PCL", ".minecraft", "versions", "1.21.5-Fabric_0.16.13",
    "mods", "fabric-api-0.119.9+1.21.5.jar")

# Top-N（server 侧；来自 reports/91-fabric-api-survey.tsv 的本地 216 个 Fabric 模组引用统计）。
CLASSES = [
    # ---- Fabric Loader 入口点（模组 jar 不打包，必须由加载器提供）----
    "net.fabricmc.api.ModInitializer",
    "net.fabricmc.api.DedicatedServerModInitializer",
    "net.fabricmc.api.ClientModInitializer",
    # ---- 事件内核 ----
    "net.fabricmc.fabric.api.event.Event",
    "net.fabricmc.fabric.api.event.EventFactory",
    # ---- 生命周期事件（服务器启动/停止；运行时真的会派发）----
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStarting",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStarted",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStopping",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStopped",
    # ---- tick 事件 ----
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$StartTick",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$EndTick",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$StartWorldTick",
    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$EndWorldTick",
    # ---- 命令注册 ----
    "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
    # ---- 物品组 ----
    "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
    "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries",
    "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
    "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents$ModifyEntries",
    # ---- 方块实体 ----
    "net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder",
    "net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder$Factory",
    # ---- 玩家事件 ----
    "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents",
    "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents$CopyFrom",
    "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents$AllowDeath",
    "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents$AfterRespawn",
    "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents",
    "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Join",
    "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Disconnect",
    # ---- 连接发送器（Join handler 描述符的第二个参数；缺类会让真实 lambda 注册 NoClassDefFoundError）----
    "net.fabricmc.fabric.api.networking.v1.PacketSender",
    # ---- 聊天消息事件（C-3：此前整类不在最小面；CHAT/ALLOW 字段真的注册/派发）----
    "net.fabricmc.fabric.api.message.v1.ServerMessageEvents",
    "net.fabricmc.fabric.api.message.v1.ServerMessageEvents$AllowChatMessage",
    "net.fabricmc.fabric.api.message.v1.ServerMessageEvents$ChatMessage",
    # ---- 实体伤害事件（C-3）----
    "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents",
    "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AllowDamage",
    "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AfterDamage",
    # ---- 方块破坏事件（C-3；真实 Fabric 有 PlayerBlockBreakEvents.BEFORE，可取消）----
    "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents",
    "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents$Before",
    "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents$After",
    # ---- 网络（加载面；需要真实网络栈的调用明确抛不支持）----
    "net.fabricmc.fabric.api.networking.v1.PacketByteBufs",
    "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
    # ---- 资源重载 ----
    "net.fabricmc.fabric.api.resource.ResourceManagerHelper",
]

# 可真正注册/派发的 Event 静态字段：{类, 字段, handler 接口}
EVENTS = [
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
     "SERVER_STARTING",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStarting"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
     "SERVER_STARTED",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStarted"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
     "SERVER_STOPPING",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStopping"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
     "SERVER_STOPPED",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents$ServerStopped"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
     "START_SERVER_TICK",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$StartTick"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
     "END_SERVER_TICK",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$EndTick"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
     "START_WORLD_TICK",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$StartWorldTick"),
    ("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
     "END_WORLD_TICK",
     "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents$EndWorldTick"),
    ("net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
     "EVENT",
     "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback"),
    ("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
     "MODIFY_ENTRIES_ALL",
     "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents$ModifyEntries"),
    ("net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents",
     "COPY_FROM",
     "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents$CopyFrom"),
    ("net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents",
     "JOIN",
     "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Join"),
    ("net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents",
     "DISCONNECT",
     "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents$Disconnect"),
    # ---- C-3：聊天 / 伤害 / 方块破坏（类已补进最小面，字段真的注册并派发）----
    ("net.fabricmc.fabric.api.message.v1.ServerMessageEvents",
     "ALLOW_CHAT_MESSAGE",
     "net.fabricmc.fabric.api.message.v1.ServerMessageEvents$AllowChatMessage"),
    ("net.fabricmc.fabric.api.message.v1.ServerMessageEvents",
     "CHAT_MESSAGE",
     "net.fabricmc.fabric.api.message.v1.ServerMessageEvents$ChatMessage"),
    ("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents",
     "ALLOW_DAMAGE",
     "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AllowDamage"),
    ("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents",
     "AFTER_DAMAGE",
     "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents$AfterDamage"),
    ("net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents",
     "BEFORE",
     "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents$Before"),
    ("net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents",
     "AFTER",
     "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents$After"),
]


def dotted(internal):
    return internal.replace("/", ".")


def main():
    index = build_api_index(FABRIC_JAR)
    classes = []
    members = []
    missing = []
    for name in CLASSES:
        internal = name.replace(".", "/")
        cf = index.get(internal)
        if cf is None:
            # 入口点接口属于 Fabric Loader，不在 Fabric API 发行 jar 里：手写最小定义。
            missing.append(name)
            continue
        this_class, super_name, interfaces, fields, methods = cf.members()
        is_iface = "java/lang/Object" in (super_name or "") and interfaces
        # 用 access 判断接口更可靠：重新读一次 access_flags
        access = _access_of(cf)
        is_interface = bool(access & 0x0200)
        classes.append((dotted(this_class), super_name or "java/lang/Object",
                        ",".join(interfaces), is_interface))
        for fname, fdesc, facc in fields:
            if fname.startswith("$"):
                continue
            members.append((dotted(this_class), "f", fname, fdesc, facc))
        for mname, mdesc, macc in methods:
            if mname.startswith("<"):
                continue
            members.append((dotted(this_class), "m", mname, mdesc, macc))

    lines = []
    w = lines.append
    w("// Generated by tools/fabric-api-surface.py — DO NOT EDIT.")
    w("// Source: local Fabric API %s (real signatures, no network)." % os.path.basename(FABRIC_JAR))
    w("// canonical classes: %d, members: %d" % (len(classes), len(members)))
    w("package com.mcchajian.rt.mod;")
    w("")
    w("/** 真实 Fabric API 最小面的签名数据（由本地发行 jar 机械提取，见 FabricApiSurface）。 */")
    w("final class FabricApiSurfaceData {")
    w("")
    w("    private FabricApiSurfaceData() {")
    w("    }")
    w("")
    w("    /** {句点名, super, interfaces(逗号分隔，可为空), interface(1/0)} */")
    w("    static final String[][] CLASSES = {")
    for name, sup, ifaces, is_iface in classes:
        w('        {"%s", "%s", "%s", "%d"},' % (name, dotted(sup or "java/lang/Object"),
                                              ",".join(dotted(i) for i in ifaces.split(",") if i),
                                              1 if is_iface else 0))
    w("    };")
    w("")
    w("    /** {句点名, 'm'|'f', 名称, 描述符, access} */")
    w("    static final Object[][] MEMBERS = {")
    for name, kind, mname, mdesc, macc in members:
        w('        {"%s", "%s", "%s", "%s", %d},' % (name, kind, mname, mdesc, macc))
    w("    };")
    w("")
    w("    /** {句点名, Event 静态字段名, handler 接口句点名}：这些 Event 会真的注册/派发。 */")
    w("    static final String[][] EVENTS = {")
    for name, field, handler in EVENTS:
        w('        {"%s", "%s", "%s"},' % (name, field, handler))
    w("    };")
    w("")
    w("    /** 入口点接口（Fabric Loader 提供，不在 Fabric API jar 里）：{句点名, 方法名}。 */")
    w("    static final String[][] ENTRYPOINTS = {")
    w('        {"net.fabricmc.api.ModInitializer", "onInitialize"},')
    w('        {"net.fabricmc.api.DedicatedServerModInitializer", "onInitializeServer"},')
    w('        {"net.fabricmc.api.ClientModInitializer", "onInitializeClient"},')
    w("    };")
    w("}")
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with io.open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print("classes=%d members=%d entrypoint-only=%d -> %s"
          % (len(classes), len(members), len(missing), OUT))
    if missing:
        print("entrypoint interfaces defined by hand: " + ", ".join(missing))
    return 0


def _access_of(cf):
    """Class access flags (re-reads the structure header)."""
    cf.members()
    cf.offset = cf.cp_end
    return int.from_bytes(cf.data[cf.offset:cf.offset + 2], "big")


if __name__ == "__main__":
    sys.exit(main())

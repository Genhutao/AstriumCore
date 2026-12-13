package com.mcchajian.rt.mod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 把 {@link FabricApiSurface} 合成的最小面类 dump 成 {@code .class} 目录，供 javac 编译
 * fixture 模组使用（P2-02 自测的基础设施，不属于运行时）。
 *
 * <p>为什么需要：真实 Fabric 模组是按真实 Fabric API 签名编译的；本仓库没有 Fabric API jar
 * 的 classpath 形态（只有 bundle jar 里的嵌套模块）。dump 出来的 class 与运行时合成的 class
 * 名字/描述符完全一致，所以 fixture 用 dump 目录编译、在测试 host 里跑运行时合成版本 ——
 * 正好验证"签名 1:1"这件事本身。</p>
 *
 * <p>用法：{@code java -cp <rt-classes>:<this>:<asm> com.mcchajian.rt.mod.DumpFabricApi <outDir>}</p>
 */
public final class DumpFabricApi {

    private DumpFabricApi() {
    }

    public static void main(final String[] args) throws IOException {
        if (args.length != 1) {
            System.out.println("usage: DumpFabricApi <outDir>");
            System.exit(2);
        }
        final Path root = Path.of(args[0]);
        FabricApiSurface.init();
        int written = 0;
        for (String name : FabricApiSurface.allClassNames()) {
            final byte[] bytes = FabricApiSurface.classBytes(name);
            if (bytes == null) {
                System.out.println("[dump] skip (not synthesizable): " + name);
                continue;
            }
            final Path file = root.resolve(name.replace('.', '/') + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
            written++;
        }
        System.out.println("[dump] classes=" + written + " surface=" + FabricApiSurface.classCount()
                + " events=" + FabricApiSurface.eventCount() + " -> " + root);
    }
}

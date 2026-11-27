// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.dev.asm;

import com.leafia.overwrite_contents.MixinConfigPlugin;
import com.leafia.overwrite_contents.asm.NestedModLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 启动自检（报告第四节）：preInit 里一次性把用户真正需要的信息打出来 ——
 * HBM 版本、Cleanroom 版本/是否启用、四个渲染后端的方法级探测、nested 两个包状态、
 * 用的哪条 ModDiscoverer hook、mixin 汇总。
 *
 * <p>日志量刻意压在 7 行以内：报告里 350 行 mixin 报错里刨问题的痛苦就是这条需求的来源。</p>
 */
public final class LeafiaStartupReport {
    private static final Logger LOG = LogManager.getLogger("leafia");
    public static final String MODID = "leafia";

    private static boolean logged;

    private LeafiaStartupReport() {
    }

    public static void log() {
        if (logged) return;
        logged = true;
        try {
            // 1) HBM / Cleanroom 版本
            var hbm = LeafiaPlatform.modVersion("hbm");
            var cleanroom = LeafiaPlatform.isCleanroom()
                    ? LeafiaPlatform.cleanroomVersion()
                    : "未启用（Forge）";
            LOG.info("[Leafia] HBM {} / Cleanroom {}", hbm != null ? hbm : "未安装", cleanroom);

            // 2)/3) 渲染后端（方法存在性探测）
            for (var line : LeafiaPlatform.rendererLines()) LOG.info(line);

            // 4) nested 两个分包的状态
            LOG.info(LeafiaSelfHeal.describe());

            // 5) 加载器 + 我们最终用的是哪条 hook
            if (LeafiaPlatform.isCleanroom()) {
                var state = NestedModLoader.cleanroomHookState();
                var used = state == NestedModLoader.HookState.INSTALLED
                        ? NestedModLoader.cleanroomHookSite()
                        : "无可用注入点（state=" + state + "）→ 已降级为自愈兜底";
                LOG.info("[Leafia] Cleanroom 检测: 已启用（依据：{}），Forge ModDiscoverer hook 不可用 → 已改用 {}",
                        LeafiaPlatform.detectionEvidence(), used);
            } else {
                LOG.info("[Leafia] Cleanroom 检测: 未启用（依据：{}），走 Forge 路径（hook state={}）",
                        LeafiaPlatform.detectionEvidence(), NestedModLoader.forgeHookState());
            }

            // 6) 自身版本（崩溃报告里显示 Unknown 的那个字段）
            LOG.info("[Leafia] 版本 {}（来源：{}）", resolveVersion(), versionSource());

            // 7) 自愈兜底结果
            if (LeafiaSelfHeal.restartRequired()) {
                LOG.warn("[Leafia] 依赖未注册，已自动释放到 mods/，请重启游戏（位置见上方 warn）");
            } else {
                LOG.info("[Leafia] 自愈兜底: {}", LeafiaSelfHeal.lastReport());
            }
            var hookError = NestedModLoader.lastError();
            if (hookError != null) LOG.warn("[Leafia] nested hook 备注: {}", hookError);

            // 8) mixin 汇总（AddonBase 也会再调一次，logSummary 内部只输出一次）
            MixinConfigPlugin.logSummary();
        } catch (Throwable throwable) {
            // 自检本身绝不能成为崩溃源
            try {
                LOG.warn("[Leafia] 启动自检异常（已忽略）：{}: {}", throwable.getClass().getSimpleName(),
                        throwable.getMessage());
            } catch (Throwable ignored) {
                // 无话可说
            }
        }
    }

    /** Loader 里登记的版本 → jar manifest 的 Implementation-Version → 生成的 Tags.VERSION。 */
    public static String resolveVersion() {
        var fromLoader = LeafiaPlatform.modVersion(MODID);
        if (fromLoader != null && !fromLoader.isEmpty()) return fromLoader;
        var fromManifest = manifestVersion();
        if (fromManifest != null) return fromManifest;
        try {
            return com.leafia.Tags.VERSION;
        } catch (Throwable ignored) {
            return "Unknown";
        }
    }

    private static String versionSource() {
        var fromLoader = LeafiaPlatform.modVersion(MODID);
        if (fromLoader != null && !fromLoader.isEmpty()) return "@Mod/Tags.VERSION";
        if (manifestVersion() != null) return "MANIFEST Implementation-Version";
        return "无法解析";
    }

    private static String manifestVersion() {
        try {
            var source = NestedModLoader.selfSource();
            if (source == null) return null;
            if (source.isDirectory()) {
                var manifest = source.toPath().resolve("META-INF/MANIFEST.MF");
                if (!java.nio.file.Files.exists(manifest)) return null;
                try (var stream = java.nio.file.Files.newInputStream(manifest)) {
                    return readManifestVersion(stream);
                }
            }
            try (var jar = new java.util.jar.JarFile(source)) {
                var manifest = jar.getManifest();
                if (manifest == null) return null;
                var value = manifest.getMainAttributes().getValue("Implementation-Version");
                return value == null || value.isEmpty() ? null : value;
            }
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static String readManifestVersion(java.io.InputStream stream) throws java.io.IOException {
        var manifest = new java.util.jar.Manifest(stream);
        var value = manifest.getMainAttributes().getValue("Implementation-Version");
        return value == null || value.isEmpty() ? null : value;
    }
}

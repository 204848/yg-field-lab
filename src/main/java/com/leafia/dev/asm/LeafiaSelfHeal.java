// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.dev.asm;

import com.leafia.overwrite_contents.asm.NestedModLoader;
import net.minecraftforge.fml.common.FMLLog;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 自愈兜底（报告第三节方案 C）：nested mod 没注册上时，把 jar 内 {@code META-INF/jarjar/}
 * 下的两个 LGPL 分包直接释放到 {@code mods/}，并给玩家一句人话。
 *
 * <p>触发时机：{@code AddonBase} 构造（FML CONSTRUCTING 阶段），远早于 preInit，
 * 也远早于任何业务代码引用 {@code com.custom_hbm.*}。</p>
 *
 * <p>触发条件（三条同时满足）：</p>
 * <ol>
 *   <li>{@code Loader.instance()} 已经可用（状态不是 UNKNOWN，否则宁可不动，避免重复释放）；</li>
 *   <li>{@code leafia_lgpl_code} 或 {@code leafia_lgpl_assets} 至少一个没被加载；</li>
 *   <li>本 jar 内部确实带这两个分包（读 {@code META-INF/leafia/nested-mods.json}）。</li>
 * </ol>
 *
 * <p>任何 IO 失败都只打 warn —— 报告原话：“绝不因为解压失败而崩”。</p>
 */
public final class LeafiaSelfHeal {
    public static final String CODE_ID = "leafia_lgpl_code";
    public static final String ASSETS_ID = "leafia_lgpl_assets";

    private static volatile boolean ran;
    private static volatile boolean restartRequired;
    private static volatile String report = "未运行";

    private LeafiaSelfHeal() {
    }

    /** 幂等；重复调用只生效一次（静态初始化、构造函数、事件里重复调用都安全）。 */
    public static void runEarly() {
        if (ran) return;
        ran = true;
        try {
            var code = LeafiaPlatform.modState(CODE_ID);
            var assets = LeafiaPlatform.modState(ASSETS_ID);
            if (code == LeafiaPlatform.ModState.LOADED && assets == LeafiaPlatform.ModState.LOADED) {
                report = "无需自愈：两个 LGPL 分包均已加载";
                return;
            }
            if (code == LeafiaPlatform.ModState.UNKNOWN || assets == LeafiaPlatform.ModState.UNKNOWN) {
                // Loader 还没起来时问不出结果；此时若强行释放，下次重启就会出现两份同名 mod
                report = "跳过自愈：Loader 尚未就绪，无法判断依赖状态";
                FMLLog.log.warn("[Leafia] {}（不会释放任何文件）", report);
                return;
            }
            var source = NestedModLoader.selfSource();
            if (source == null) {
                report = "跳过自愈：定位不到自身 jar";
                FMLLog.log.warn("[Leafia] {}", report);
                return;
            }
            var entries = NestedModLoader.readCatalog(source);
            if (entries.isEmpty()) {
                report = "跳过自愈：jar 内没有 META-INF/leafia/nested-mods.json";
                FMLLog.log.warn("[Leafia] {}", report);
                return;
            }
            var mods = resolveModsDirectory();
            if (mods == null) {
                report = "跳过自愈：找不到 mods 目录";
                FMLLog.log.warn("[Leafia] {}", report);
                return;
            }
            var released = new ArrayList<String>();
            var kept = new ArrayList<String>();
            for (var entry : entries) {
                if (LeafiaPlatform.modState(entry.modId) == LeafiaPlatform.ModState.LOADED) continue;
                var target = mods.resolve(entry.modId + ".jar");
                if (Files.exists(target)) {
                    kept.add(entry.modId + ".jar（已存在，未覆盖）");
                    continue;
                }
                if (extract(source, entry, target)) released.add(entry.modId + ".jar");
            }
            if (!kept.isEmpty()) FMLLog.log.warn("[Leafia] mods/ 下已有 {}", String.join(" / ", kept));
            if (released.isEmpty()) {
                report = "自愈未释放新文件（目标已存在或全部已加载）→ " + mods;
                FMLLog.log.warn("[Leafia] {}", report);
                return;
            }
            restartRequired = true;
            report = "已释放 " + String.join(" / ", released) + " → " + mods;
            // 玩家能看懂的那一句（报告要求的原话）
            FMLLog.log.warn("[Leafia] 检测到依赖未注册，已自动释放 {} 到 mods/，请重启游戏",
                    String.join(" / ", released));
            FMLLog.log.warn("[Leafia] 释放位置：{}", mods);
        } catch (Throwable throwable) {
            report = "自愈异常（已忽略）：" + throwable.getClass().getSimpleName() + ": " + throwable.getMessage();
            try {
                FMLLog.log.warn("[Leafia] {}", report);
            } catch (Throwable ignored) {
                // 连日志都打不出来就算了，绝不能崩
            }
        }
    }

    public static boolean restartRequired() {
        return restartRequired;
    }

    public static String lastReport() {
        return report;
    }

    /**
     * mods 目录解析顺序（每一步都可能失败，失败就下一档）：
     * <ol>
     *   <li>本 jar 自己所在的目录如果叫 {@code mods} —— 这是最可靠的，直接就是当前实例的 mods；</li>
     *   <li>{@code -Djava.class.path} 里某个条目的父目录叫 {@code mods}；</li>
     *   <li>{@code FMLInjectionData.data()[6]} / {@code FMLLoader.getLaunchHandler().getLaunchDirectory()}
     *       推出来的游戏目录 + {@code mods}（不存在就创建）；</li>
     *   <li>最后的兜底：相对当前工作目录的 {@code mods/}。</li>
     * </ol>
     */
    private static Path resolveModsDirectory() {
        var source = NestedModLoader.selfSource();
        if (source != null) {
            var parent = source.getParentFile();
            if (parent != null && "mods".equalsIgnoreCase(parent.getName()) && parent.isDirectory()) {
                return parent.toPath();
            }
        }
        var classPath = System.getProperty("java.class.path", "");
        for (var entry : classPath.split(File.pathSeparator)) {
            if (entry.isEmpty()) continue;
            var parent = new File(entry).getParentFile();
            if (parent != null && "mods".equalsIgnoreCase(parent.getName()) && parent.isDirectory()) {
                return parent.toPath();
            }
        }
        try {
            var game = NestedModLoader.gameDirectory();
            if (game != null) {
                var mods = game.resolve("mods");
                try {
                    Files.createDirectories(mods);
                } catch (IOException ignored) {
                    // 目录建不出来也先返回，后面写文件时再失败
                }
                return mods;
            }
        } catch (Throwable ignored) {
            // 落到最后一档
        }
        var fallback = new File("mods").getAbsoluteFile().toPath();
        try {
            Files.createDirectories(fallback);
        } catch (IOException ignored) {
            // 同上
        }
        return fallback;
    }

    private static boolean extract(File source, NestedModLoader.NestedJarEntry entry, Path target) {
        var temporary = target.resolveSibling(target.getFileName() + ".leafia-tmp");
        try (var input = NestedModLoader.openEntry(source, entry)) {
            if (input == null) {
                FMLLog.log.warn("[Leafia] 自愈：jar 内缺少 {}（{}）", entry.modId, entry.path);
                return false;
            }
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Throwable throwable) {
            FMLLog.log.warn("[Leafia] 自愈：释放 {} 失败（已忽略）：{}", entry.modId,
                    throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // 无所谓
            }
            return false;
        }
    }

    /** 给自检日志用的一行状态。 */
    public static String describe() {
        var code = LeafiaPlatform.modState(CODE_ID);
        var assets = LeafiaPlatform.modState(ASSETS_ID);
        return "[Leafia] nested mods: " + mark(CODE_ID, code) + " / " + mark(ASSETS_ID, assets);
    }

    private static String mark(String modId, LeafiaPlatform.ModState state) {
        var suffix = NestedModLoader.nestedRegistered(modId) ? "(nested)" : "(独立 jar)";
        switch (state) {
            case LOADED:
                return modId + " ✔" + suffix;
            case ABSENT:
                return modId + " ✘";
            default:
                return modId + " ?";
        }
    }

    /** 未使用的保留入口：以后想把自愈改成“命令手动触发”时直接复用。 */
    public static List<String> missingModIds() {
        var missing = new ArrayList<String>();
        if (LeafiaPlatform.modState(CODE_ID) != LeafiaPlatform.ModState.LOADED) missing.add(CODE_ID);
        if (LeafiaPlatform.modState(ASSETS_ID) != LeafiaPlatform.ModState.LOADED) missing.add(ASSETS_ID);
        return missing;
    }
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-FileCopyrightText: 2025-2026 movblock <admin@movblock.mov>
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents;

import com.leafia.dev.asm.LeafiaPlatform;
import com.leafia.settings.AddonConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Mixin 配置插件。
 *
 * <p>相比旧版本改了三件事（报告第三节第 3 条）：</p>
 * <ol>
 *   <li>每个 mixin 一行 INFO 改成 DEBUG —— 以前上千行 APPLYING MIXIN 会把
 *       {@code PACKAGE_TRANSFORMER_EXCLUSION} 这种真错误淹掉；</li>
 *   <li>新增 applied / skipped 计数与 {@link #logSummary()}，启动末尾汇总成一行；</li>
 *   <li>Cleanroom 下命中 PACKAGE_TRANSFORMER_EXCLUSION 的目标包（{@code net.minecraftforge.fml.*}、
 *       {@code net.minecraft.client.renderer.chunk.*} 等）提前返回 false 并打一条 WARN，
 *       而不是让 Cleanroom 自己刷一堆 ERROR。</li>
 * </ol>
 *
 * <p>注意：{@code @Unique} 只在 mixin 类内部有合并语义，本类是 {@code IMixinConfigPlugin}，
 * 加在这里只是标明“这些计数器是本插件私有状态”，不参与任何合并。</p>
 */
public class MixinConfigPlugin implements IMixinConfigPlugin {
    private static final Logger LOG = LogManager.getLogger("leafia");

    @Unique
    private static final AtomicInteger APPLIED = new AtomicInteger();
    @Unique
    private static final AtomicInteger SKIPPED = new AtomicInteger();
    private static final Map<String, AtomicInteger> SKIPPED_BY_REASON = new ConcurrentHashMap<>();
    private static final Set<String> WARNED_PACKAGES = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean SUMMARY_LOGGED = new AtomicBoolean();

    /**
     * Cleanroom 用包级 classloader 限制（PACKAGE_TRANSFORMER_EXCLUSION）把这些前缀的类挡在
     * Mixin 之外。在这里提前认输并说明原因，比让 Cleanroom 每个 mixin 抛一次 ERROR 好读得多。
     */
    private static final String[] CLEANROOM_TRANSFORMER_EXCLUSIONS = {
            "net.minecraftforge.fml.",
            "net.minecraft.launchwrapper.",
            "net.minecraft.client.renderer.chunk.",
            "com.cleanroommc.",
            "top.outlands.foundation."
    };

    @Override
    public void onLoad(String s) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    String shorten(String fullName) { // get class name from full name
        String[] array = fullName.split("\\.");
        return array[array.length - 1];
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simple = shorten(mixinClassName);

        String excludedPackage = cleanroomExclusion(targetClassName);
        if (excludedPackage != null) {
            if (WARNED_PACKAGES.add(excludedPackage)) {
                LOG.warn("[Leafia] Cleanroom 的 {} 属于 PACKAGE_TRANSFORMER_EXCLUSION 包，"
                                + "该包下的 Mixin 在 Cleanroom 上不会被应用（本次命中示例：{}）。"
                                + "后续同一包内的 mixin 将静默跳过，不再逐条刷日志。",
                        targetClassName, simple);
            }
            skip(simple, "cleanroom-transformer-exclusion");
            return false;
        }

        boolean cancel = false;
        // Celeritas 兼容：目标类是别的渲染后端的内部类，不存在时整段跳过，绝不能因此崩启动。
        if (simple.startsWith("MixinCeleritas")) {
            if (!celeritasRenderSectionManagerPresent()) {
                LOG.debug("[Leafia] 未检测到 Celeritas 的 RenderSectionManager，跳过 mixin {}",
                        simple);
                skip(simple, "celeritas-missing");
                return false;
            }
        }
        switch (simple) {
            case "MixinGuiMainMenu_WackySplashes" -> cancel = !AddonConfig.enableWackySplashes;
            case "MixinEntityRenderer_AcidRAin" -> cancel = !AddonConfig.enableAcidRainRender;
            case "MixinTileEntityReactorZIRNOX" -> cancel = AddonConfig.disableAddonZIRNOX;
            case "MixinCoreComponent", "MixinCoreCore", "MixinTileEntityCore", "MixinTileEntityCoreEmitter",
                 "MixinTileEntityCoreInjector", "MixinTileEntityCoreReceiver", "MixinTileEntityCoreReceiverOC",
                 "MixinTileEntityCoreStabilizer" -> cancel = AddonConfig.disableAddonDFC;
            case "MixinHazardSystem" -> cancel = !AddonConfig.enableHealthMod;
            default -> {
                // 其余 mixin 没有开关
            }
        }
        if (simple.startsWith("Bullshit"))
            cancel = !AddonConfig.bullshitUnits;
        if (cancel) {
            LOG.debug("[Leafia] 配置禁用 mixin {} ({})", simple, targetClassName);
            skip(simple, "config-disabled");
            return false;
        }
        APPLIED.incrementAndGet();
        LOG.debug("[Leafia] applying mixin {} ({})", simple, targetClassName);
        return true;
    }

    /**
     * Celeritas 的 RenderSectionManager 是否存在。
     * <p>
     * 用<b>类存在性</b>判断而不是版本号字符串：2.6.0-dev 这种版本号完全不可靠，而且用户可能装的是
     * 别的 Embeddium 移植（包名相同、构建不同）。
     */
    private static boolean celeritasRenderSectionManagerPresent() {
        try {
            Class.forName("org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", false,
                    MixinConfigPlugin.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 命中返回匹配到的包前缀，否则 null。非 Cleanroom 一律 null。 */
    private static String cleanroomExclusion(String targetClassName) {        if (targetClassName == null) return null;
        boolean cleanroom;
        try {
            cleanroom = LeafiaPlatform.isCleanroom();
        } catch (Throwable throwable) {
            cleanroom = false;
        }
        if (!cleanroom) return null;
        for (var prefix : CLEANROOM_TRANSFORMER_EXCLUSIONS) {
            if (targetClassName.startsWith(prefix)) return prefix;
        }
        return null;
    }

    private static void skip(String simple, String reason) {
        SKIPPED.incrementAndGet();
        SKIPPED_BY_REASON.computeIfAbsent(reason, key -> new AtomicInteger()).incrementAndGet();
        if (LOG.isDebugEnabled()) LOG.debug("[Leafia] 跳过 mixin {}（{}）", simple, reason);
    }

    /**
     * 启动末尾（由 {@code AddonBase} / {@code LeafiaStartupReport} 调用）打一行汇总：
     * <pre>
     * [Leafia] mixins: 141/150 applied, 9 skipped (config-disabled=9)
     * </pre>
     * 只会输出一次；重复调用直接返回。
     */
    public static void logSummary() {
        if (!SUMMARY_LOGGED.compareAndSet(false, true)) return;
        int applied = APPLIED.get();
        int skipped = SKIPPED.get();
        int total = applied + skipped;
        if (total == 0) {
            // 一个都没被问过，说明这段统计和 Mixin 实际用的那份插件不是同一个实例
            // （两个 classloader 各加载了一份）；打出来至少不会让人以为“mixin 全死了”。
            LOG.warn("[Leafia] mixins: 没有任何 mixin 经过本插件统计（可能被不同 classloader 各加载了一份）");
            return;
        }
        var breakdown = new StringBuilder();
        for (var entry : SKIPPED_BY_REASON.entrySet()) {
            if (breakdown.length() > 0) breakdown.append(", ");
            breakdown.append(entry.getKey()).append('=').append(entry.getValue().get());
        }
        if (breakdown.length() == 0) breakdown.append("none");
        LOG.info("[Leafia] mixins: {}/{} applied, {} skipped ({})", applied, total, skipped, breakdown);
    }

    /** 给需要程序化读数的代码（比如将来的 /leafia status 命令）。 */
    public static int appliedCount() {
        return APPLIED.get();
    }

    public static int skippedCount() {
        return SKIPPED.get();
    }

    public static Map<String, Integer> skippedByReason() {
        var snapshot = new java.util.LinkedHashMap<String, Integer>();
        for (var entry : SKIPPED_BY_REASON.entrySet()) snapshot.put(entry.getKey(), entry.getValue().get());
        return snapshot;
    }

    @Override
    public void acceptTargets(Set<String> set, Set<String> set1) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String s, ClassNode classNode, String s1, IMixinInfo iMixinInfo) {
    }

    @Override
    public void postApply(String s, ClassNode classNode, String s1, IMixinInfo iMixinInfo) {
    }
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.dev.asm;

import net.minecraftforge.fml.common.Loader;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 加载器 / 渲染后端探测。全部走「存在性 + 反射」，不比版本号字符串
 * （报告第二节 C 明确要求：{@code 2.6.0-dev} 这种版本号完全不可靠）。
 *
 * <p>刻意不 import 任何 Cleanroom 的类：Cleanroom 不在编译期 classpath 上，
 * 所有 Cleanroom 相关的判断一律 {@code Class.forName}。</p>
 *
 * <p>本类会被 Mixin 配置插件在极早期调用（那时 {@code Loader.instance()} 可能还是 null），
 * 所以每个探测都自带 try/catch，宁可回答“不知道”也不抛。</p>
 */
public final class LeafiaPlatform {
    /** Cleanroom 目前并不会把自己注册成一个 mod（builtInMods 里只有 MixinBooter 与 ConfigAnytime），
     *  所以这条探测基本永远为 false —— 留着只是为了将来 Cleanroom 真注册了自己。 */
    public static final String CLEANROOM_MODID = "cleanroom";

    private static final String CLEANROOM_DISCOVERER = "com.cleanroommc.discovery.CleanroomModDiscoverer";
    private static final String CLEANROOM_BOOT = "com.cleanroommc.boot.Main";

    private static Boolean cleanroom;
    private static String cleanroomEvidence = "未检测";

    private LeafiaPlatform() {
    }

    /* ------------------------------------------------------------------ */
    /* Cleanroom 探测（三重）                                               */
    /* ------------------------------------------------------------------ */

    /**
     * 三重探测，任意一条命中即认定是 Cleanroom：
     * <ol>
     *   <li>{@code Loader.isModLoaded("cleanroom")}；</li>
     *   <li>{@code Launch.blackboard} 里的 Cleanroom 标记
     *       （反射读，Foundation 把 launchwrapper 换成了自己的实现，硬引用会炸）；</li>
     *   <li>类存在性：{@code com.cleanroommc.discovery.CleanroomModDiscoverer} /
     *       {@code com.cleanroommc.boot.Main}。</li>
     * </ol>
     */
    public static boolean isCleanroom() {
        var cached = cleanroom;
        if (cached != null) return cached;
        boolean result;
        if (modLoaded(CLEANROOM_MODID)) {
            cleanroomEvidence = "Loader.isModLoaded(\"cleanroom\")";
            result = true;
        } else if (hasBlackboardMarker()) {
            cleanroomEvidence = "Launch.blackboard 标记";
            result = true;
        } else if (hasClass(CLEANROOM_DISCOVERER)) {
            cleanroomEvidence = CLEANROOM_DISCOVERER + " 类存在";
            result = true;
        } else if (hasClass(CLEANROOM_BOOT)) {
            cleanroomEvidence = CLEANROOM_BOOT + " 类存在";
            result = true;
        } else {
            cleanroomEvidence = "三重探测均未命中（视为 Forge）";
            result = false;
        }
        cleanroom = result;
        return result;
    }

    /** 是三重里的哪一条命中的，自检日志用它说明理由。 */
    public static String detectionEvidence() {
        isCleanroom();
        return cleanroomEvidence;
    }

    private static boolean hasBlackboardMarker() {
        try {
            Class<?> launch = Class.forName("net.minecraft.launchwrapper.Launch", false, loader());
            Field field = launch.getField("blackboard");
            Object value = field.get(null);
            if (!(value instanceof java.util.Map)) return false;
            var board = (java.util.Map<?, ?>) value;
            for (var key : new String[]{"cleanroom", "cleanroom.version", "cleanroom.loader"}) {
                if (board.containsKey(key)) return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Cleanroom 版本号：从 cleanroom jar 的文件名里取（maven 布局 cleanroom-<version>.jar）。 */
    public static String cleanroomVersion() {
        if (!hasClass(CLEANROOM_DISCOVERER) && !hasClass(CLEANROOM_BOOT)) return "未安装";
        for (var name : new String[]{CLEANROOM_DISCOVERER, CLEANROOM_BOOT}) {
            var version = versionFromJar(name, "cleanroom-");
            if (version != null) return version;
        }
        return "未知版本";
    }

    private static String versionFromJar(String className, String prefix) {
        try {
            var source = Class.forName(className, false, loader()).getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) return null;
            var name = new File(source.getLocation().toURI()).getName();
            if (name.endsWith(".jar")) name = name.substring(0, name.length() - 4);
            if (prefix != null && name.startsWith(prefix)) name = name.substring(prefix.length());
            return name.isEmpty() ? null : name;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* ------------------------------------------------------------------ */
    /* mod 状态                                                            */
    /* ------------------------------------------------------------------ */

    public enum ModState {
        LOADED,
        ABSENT,
        /** Loader 还没起来，问不出结果 —— 这时绝不能当成“没装”去做自愈。 */
        UNKNOWN
    }

    public static ModState modState(String modId) {
        try {
            if (Loader.instance() == null) return ModState.UNKNOWN;
            return Loader.isModLoaded(modId) ? ModState.LOADED : ModState.ABSENT;
        } catch (Throwable throwable) {
            return ModState.UNKNOWN;
        }
    }

    public static boolean modLoaded(String modId) {
        return modState(modId) == ModState.LOADED;
    }

    public static String modVersion(String modId) {
        try {
            var instance = Loader.instance();
            if (instance == null) return null;
            var container = instance.getIndexedModList().get(modId);
            return container == null ? null : container.getVersion();
        } catch (Throwable throwable) {
            return null;
        }
    }

    /* ------------------------------------------------------------------ */
    /* 渲染后端探测（方法存在性，不看版本号）                                */
    /* ------------------------------------------------------------------ */

    /** 每个后端一个“锚点方法”：只要这个方法还在，我们对它的注入点就是安全的。 */
    private enum Backend {
        CELERITAS("celeritas", "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager",
                "updateCameraPosition", 1),
        NOTHIRIUM("nothirium", "meldexun.nothirium.api.renderer.chunk.IRenderChunkProvider",
                "repositionCamera", 3),
        // Neonium 没有可确认的公开锚点类名，这里只做尽力而为的探测（modid 命中为主）
        NEONIUM("neonium", "neonium.Neonium", null, -1),
        OPTIFINE("optifine", "net.optifine.Config", "isShaders", -1);

        final String modId;
        final String anchorClass;
        final String anchorMethod;
        final int paramCount;

        Backend(String modId, String anchorClass, String anchorMethod, int paramCount) {
            this.modId = modId;
            this.anchorClass = anchorClass;
            this.anchorMethod = anchorMethod;
            this.paramCount = paramCount;
        }
    }

    /**
     * 渲染后端状态的字符串（两行，直接进自检日志）：
     * <pre>
     * [Leafia] 渲染后端: celeritas 2.6.0-dev (RenderSectionManager.updateCameraPosition: 找到)
     * [Leafia] 其余后端: nothirium 未安装 | neonium 未安装 | optifine 未安装
     * </pre>
     */
    public static String[] rendererLines() {
        Backend primary = null;
        for (var backend : Backend.values()) {
            if (isPresent(backend)) {
                primary = backend;
                break;
            }
        }
        var others = new StringBuilder();
        for (var backend : Backend.values()) {
            if (backend == primary) continue;
            if (others.length() > 0) others.append(" | ");
            others.append(describe(backend));
        }
        var head = primary != null ? describe(primary) : "未检测到已知后端（原版渲染）";
        return new String[]{"[Leafia] 渲染后端: " + head, "[Leafia] 其余后端: " + others};
    }

    private static boolean isPresent(Backend backend) {
        return modLoaded(backend.modId) || hasClass(backend.anchorClass);
    }

    private static String describe(Backend backend) {
        var loaded = modLoaded(backend.modId);
        var classPresent = hasClass(backend.anchorClass);
        if (!loaded && !classPresent) return backend.modId + " 未安装";
        var version = modVersion(backend.modId);
        var head = backend.modId + (version != null ? " " + version : "");
        if (backend.anchorMethod == null) return head + (classPresent ? " (锚点类存在)" : " (仅 modid 命中，无锚点)");
        var methodOk = hasMethod(backend.anchorClass, backend.anchorMethod, backend.paramCount);
        return head + " (" + simpleName(backend.anchorClass) + "." + backend.anchorMethod
                + (methodOk ? ": 找到)" : ": 未找到)");
    }

    private static String simpleName(String className) {
        var index = className.lastIndexOf('.');
        return index < 0 ? className : className.substring(index + 1);
    }

    /* ------------------------------------------------------------------ */
    /* 反射工具                                                            */
    /* ------------------------------------------------------------------ */

    public static boolean hasClass(String className) {
        try {
            Class.forName(className, false, loader());
            return true;
        } catch (Throwable throwable) {
            return false;
        }
    }

    /** paramCount &lt; 0 表示只看方法名，不校验参数个数。 */
    public static boolean hasMethod(String className, String methodName, int paramCount) {
        try {
            for (Class<?> type = Class.forName(className, false, loader()); type != null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (!method.getName().equals(methodName)) continue;
                    if (paramCount < 0 || method.getParameterCount() == paramCount) return true;
                }
            }
            return false;
        } catch (Throwable throwable) {
            return false;
        }
    }

    private static ClassLoader loader() {
        var context = Thread.currentThread().getContextClassLoader();
        if (context != null) return context;
        var own = LeafiaPlatform.class.getClassLoader();
        return own != null ? own : ClassLoader.getSystemClassLoader();
    }
}

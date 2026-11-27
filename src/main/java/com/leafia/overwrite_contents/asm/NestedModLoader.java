// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-FileCopyrightText: 2026 movblock <admin@movblock.mov>
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.asm;

import com.google.gson.JsonParser;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ContainerType;
import net.minecraftforge.fml.common.discovery.ModCandidate;
import net.minecraftforge.fml.common.discovery.ModDiscoverer;
import net.minecraftforge.fml.relauncher.FMLInjectionData;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;

/**
 * 把 {@code META-INF/jarjar/} 里随本 jar 一起分发的两个 LGPL 分包注册成真正的 Forge mod。
 *
 * <p>历史上这里只有一条路径：{@code NestedModTransformer} 改写 Forge 的
 * {@code ModDiscoverer#identifyMods()}，在返回前把 nested ModContainer 塞进返回值。
 * Cleanroom 完全不调用那个方法（它走自带的 {@code com.cleanroommc.discovery.CleanroomModDiscoverer}），
 * 所以本条路径在 Cleanroom 下永远不执行 —— 于是有了本类里的第二条路径。</p>
 *
 * <p>Cleanroom 路径的注入点（用 javap 对 cleanroom-0.6.13-alpha.jar 核对过，不是猜的）：</p>
 * <pre>
 * public com.cleanroommc.discovery.IdentifiedMods
 *     identifyMods(ModClassLoader, List&lt;String&gt;, List&lt;ModContainer&gt;)
 * </pre>
 * <p>注意报告里写的 {@code discover()} 其实是 {@code private void discover()}（无返回值），
 * 它的职责是扫描 mods 目录并填充 discoverer 的内部表，并不能“返回 List”，所以改在
 * {@code identifyMods} 的返回点注入：把原 IdentifiedMods 解包，追加 nested ModContainer，
 * 再重新构造一个新的 IdentifiedMods 返回。</p>
 *
 * <p>{@code IdentifiedMods} 是 Cleanroom 的类，我们编译期 classpath 上没有它，因此这里
 * 全程走反射（{@code Class.forName} + {@code getDeclaredMethod}），不存在硬引用。</p>
 *
 * <p>任何一步失败都只打 warn 并原样返回，绝不阻止启动。</p>
 */
public final class NestedModLoader {
    public static final String CATALOG = "META-INF/leafia/nested-mods.json";

    /** Cleanroom 的 IdentifiedMods（编译期不可见，只能按名字摸）。 */
    private static final String CLEANROOM_IDENTIFIED_MODS = "com.cleanroommc.discovery.IdentifiedMods";

    /** Hook 装配状态，给启动自检用。 */
    public enum HookState {
        /** 还没见过对应的字节码。 */
        PENDING,
        /** 已经打上补丁，nested 机制在这条加载器上应当可用。 */
        INSTALLED,
        /** 类加载到了，但找不到注入点（版本不匹配），已降级。 */
        MISSING,
        /** 注入点找到了，但运行期注入失败，已降级。 */
        FAILED
    }

    private static volatile HookState forgeHook = HookState.PENDING;
    private static volatile HookState cleanroomHook = HookState.PENDING;
    private static volatile String cleanroomHookSite = "未安装";
    private static volatile String lastError = null;
    private static final Set<String> registeredIds = Collections.synchronizedSet(new LinkedHashSet<>());

    private NestedModLoader() {
    }

    /* ------------------------------------------------------------------ */
    /* 状态上报（给启动自检 / MixinConfigPlugin 读）                        */
    /* ------------------------------------------------------------------ */

    public static void reportForgeHook(boolean installed, String detail) {
        forgeHook = installed ? HookState.INSTALLED : HookState.MISSING;
        if (!installed && detail != null) lastError = detail;
    }

    public static void reportCleanroomHook(HookState state, String site) {
        cleanroomHook = state;
        if (site != null) cleanroomHookSite = site;
    }

    public static HookState forgeHookState() {
        return forgeHook;
    }

    public static HookState cleanroomHookState() {
        return cleanroomHook;
    }

    public static String cleanroomHookSite() {
        return cleanroomHookSite;
    }

    public static String lastError() {
        return lastError;
    }

    /** 这个 mod 是否已经由 nested 机制注册成功（不是“文件存在”，而是“真的进了 mod 列表”）。 */
    public static boolean nestedRegistered(String modId) {
        return registeredIds.contains(modId);
    }

    public static List<String> nestedModIds() {
        synchronized (registeredIds) {
            return new ArrayList<>(registeredIds);
        }
    }

    /** 一句话描述当前用的是哪条 hook，自检日志直接打印它。 */
    public static String describeHook() {
        if (cleanroomHook == HookState.INSTALLED) return "CleanroomModDiscoverer [ " + cleanroomHookSite + " ]";
        if (forgeHook == HookState.INSTALLED) {
            if (cleanroomHook == HookState.MISSING || cleanroomHook == HookState.FAILED) {
                // Cleanroom 类在加载器里出现过，但注入失败 —— 此时 Forge 那条根本不会被调用
                return "Forge ModDiscoverer#identifyMods()（注意：Cleanroom 注入 " + cleanroomHook + "，已降级为自愈兜底）";
            }
            return "Forge ModDiscoverer#identifyMods()";
        }
        if (cleanroomHook == HookState.FAILED || forgeHook == HookState.FAILED) return "注入失败（已降级，仅依赖自愈兜底）";
        if (cleanroomHook == HookState.MISSING || forgeHook == HookState.MISSING) return "未找到注入点（已降级，仅依赖自愈兜底）";
        return "尚未运行到 Mod 发现阶段";
    }

    /* ------------------------------------------------------------------ */
    /* 路径 1：Forge（保持原有行为，不动）                                  */
    /* ------------------------------------------------------------------ */

    /**
     * 由 {@link NestedModTransformer} 注入到 Forge {@code ModDiscoverer#identifyMods()} 的返回点。
     */
    public static List<ModContainer> discover(List<ModContainer> externalMods, ASMDataTable table) {
        return discover(externalMods, table, gameDirectory(), (File[]) null);
    }

    static List<ModContainer> discover(List<ModContainer> externalMods, ASMDataTable table, Path gameDirectory) {
        return discover(externalMods, table, gameDirectory, (File[]) null);
    }

    /**
     * @param extraSources 额外的扫描种子（Cleanroom 路径会把本 jar 自己塞进来：正常情况它已经
     *                     在 mod 列表里，但万一列出来的容器不含它，也不能让 nested 静默消失）
     */
    static List<ModContainer> discover(List<ModContainer> externalMods, ASMDataTable table, Path gameDirectory,
                                       File... extraSources) {
        var result = new ArrayList<>(externalMods);
        var externalIds = new HashSet<String>();
        var sources = new ArrayDeque<File>();
        var visited = new HashSet<File>();
        var selected = new HashMap<String, String>();
        for (var mod : externalMods) {
            externalIds.add(mod.getModId());
            sources.add(mod.getSource());
        }
        if (extraSources != null) {
            for (var extra : extraSources) {
                if (extra != null) sources.add(extra);
            }
        }
        while (!sources.isEmpty()) {
            var source = sources.remove();
            try {
                if (!visited.add(source.getCanonicalFile())) continue;
                loadFrom(source, externalIds, selected, sources, result, table, gameDirectory);
            } catch (IOException | RuntimeException exception) {
                throw new IllegalStateException("Cannot load nested mods from " + source, exception);
            }
        }
        return result;
    }

    /* ------------------------------------------------------------------ */
    /* 路径 2：Cleanroom                                                   */
    /* ------------------------------------------------------------------ */

    /**
     * 由 {@link NestedModTransformer} 注入到
     * {@code com.cleanroommc.discovery.CleanroomModDiscoverer#identifyMods(ModClassLoader, List, List)}
     * 的每一条 ARETURN 之前。
     *
     * <p>字节码形状：栈顶是原 {@code IdentifiedMods}，我们把它和 this 一起交给这里，
     * 返回一个（可能）追加了 nested mod 的新 {@code IdentifiedMods}。返回值在字节码里
     * 会被 CHECKCAST 回 {@code com/cleanroommc/discovery/IdentifiedMods}，所以本方法
     * 只能声明成 Object —— 编译期不允许引用 Cleanroom 的类。</p>
     *
     * @param discoverer {@code CleanroomModDiscoverer} 实例（编译期按 Object 对待）
     * @param original   原始返回值
     * @return 新的 IdentifiedMods；任何异常都原样返回 {@code original}
     */
    public static Object wrapIdentifiedMods(Object discoverer, Object original) {
        if (original == null) return null;
        try {
            var mods = readList(original, "mods");
            var nonModLibs = readList(original, "nonModLibs");
            if (mods == null || nonModLibs == null) {
                FMLLog.log.warn("[Leafia] Cleanroom IdentifiedMods 结构不符合预期（缺 mods()/nonModLibs()），"
                        + "跳过 nested 注入；启动不受影响");
                cleanroomHook = HookState.FAILED;
                return original;
            }
            ASMDataTable table = discoverer instanceof ModDiscoverer ? ((ModDiscoverer) discoverer).getASMTable() : null;
            if (table == null) {
                FMLLog.log.warn("[Leafia] 拿不到 Cleanroom 的 ASMDataTable，跳过 nested 注入；启动不受影响");
                cleanroomHook = HookState.FAILED;
                return original;
            }
            var typed = new ArrayList<ModContainer>(mods.size());
            for (var mod : mods) {
                if (mod instanceof ModContainer) typed.add((ModContainer) mod);
            }
            List<ModContainer> merged;
            try {
                merged = discover(typed, table, gameDirectory(), selfSource());
            } catch (RuntimeException | LinkageError exception) {
                // nested 包本身有问题（缺文件/哈希不符）时不要拖累整个启动，交给自愈兜底
                lastError = describe(exception);
                FMLLog.log.warn("[Leafia] nested mod 注册失败，已降级（不会阻止启动）：{}", lastError);
                cleanroomHook = HookState.FAILED;
                return original;
            }
            if (merged.size() == typed.size()) {
                cleanroomHook = HookState.INSTALLED;
                return original; // 没有新增（例如两个分包已经作为独立 jar 装在 mods/ 里），保持原对象
            }
            var rebuilt = rebuildIdentifiedMods(merged, nonModLibs);
            if (rebuilt == null) {
                cleanroomHook = HookState.FAILED;
                return original;
            }
            cleanroomHook = HookState.INSTALLED;
            return rebuilt;
        } catch (Throwable throwable) {
            // 反射/结构变化/链接错误…… 一律吞掉，启动优先
            lastError = describe(throwable);
            FMLLog.log.warn("[Leafia] Cleanroom nested-mod 注入异常，已降级（不会阻止启动）：{}", lastError);
            cleanroomHook = HookState.FAILED;
            return original;
        }
    }

    /**
     * 备选注入点：{@code CleanroomModDiscoverer#exploreModCandidates(List, List)} 的入口。
     * 只有在主注入点找不到时才会被装上（{@link NestedModTransformer} 决定）。
     *
     * <p>这条路径把 nested jar 伪装成普通 {@link ModCandidate}，由 Cleanroom 自己去 explore，
     * 语义上和它扫描 mods 目录完全一致；代价是此时还拿不到最终 mod 列表，去重只能靠
     * “扫每个候选 jar 的 mcmod.info”这种近似手段（见 {@link #declaredModIds}）。</p>
     */
    public static void injectCandidates(List<ModCandidate> candidates) {
        try {
            var source = selfSource();
            if (source == null) {
                FMLLog.log.warn("[Leafia] 定位不到自身 jar，无法走 Cleanroom 候选注入；启动不受影响");
                cleanroomHook = HookState.FAILED;
                return;
            }
            var entries = readCatalog(source);
            if (entries.isEmpty()) return;
            var existing = declaredModIds(candidates);
            int added = 0;
            for (var entry : entries) {
                if (existing.contains(entry.modId)) {
                    FMLLog.log.info("[Leafia] 外部已提供 {}，跳过 nested 副本", entry.modId);
                    continue;
                }
                var file = extractEntry(source, entry, gameDirectory());
                if (file == null) continue;
                var candidate = new ModCandidate(file.toFile(), file.toFile(), ContainerType.JAR);
                candidates.add(candidate);
                registeredIds.add(entry.modId);
                added++;
            }
            cleanroomHook = HookState.INSTALLED;
            if (added > 0) {
                FMLLog.log.info("[Leafia] 已向 Cleanroom 注入 {} 个 nested mod 候选（{}）",
                        added, cleanroomHookSite);
            }
        } catch (Throwable throwable) {
            lastError = describe(throwable);
            FMLLog.log.warn("[Leafia] Cleanroom 候选注入失败，已降级（不会阻止启动）：{}", lastError);
            cleanroomHook = HookState.FAILED;
        }
    }

    /** 从候选 jar 的 mcmod.info 里读出 modid，用于候选注入时的近似去重。 */
    private static Set<String> declaredModIds(List<ModCandidate> candidates) {
        var ids = new HashSet<String>();
        for (var candidate : candidates) {
            var file = candidate.getModContainer();
            if (file == null || !file.isFile()) continue;
            try (var jar = new JarFile(file)) {
                var info = jar.getJarEntry("mcmod.info");
                if (info == null) continue;
                try (var stream = jar.getInputStream(info)) {
                    var parsed = new JsonParser().parse(new InputStreamReader(stream, StandardCharsets.UTF_8));
                    if (parsed.isJsonArray()) {
                        for (var element : parsed.getAsJsonArray()) {
                            var object = element.getAsJsonObject();
                            if (object.has("modid") && !object.get("modid").isJsonNull()) {
                                ids.add(object.get("modid").getAsString());
                            }
                        }
                    } else if (parsed.isJsonObject()) {
                        var object = parsed.getAsJsonObject();
                        if (object.has("modid") && !object.get("modid").isJsonNull()) {
                            ids.add(object.get("modid").getAsString());
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // 读不出来就算了，靠 jar 名字兜底
            }
            var name = file.getName().toLowerCase(java.util.Locale.ROOT);
            ids.add(name.endsWith(".jar") ? name.substring(0, name.length() - 4) : name);
        }
        return ids;
    }

    /** 反射调用无参访问器（record 的 mods() / nonModLibs()）。 */
    private static List<?> readList(Object target, String accessor) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(accessor);
                method.setAccessible(true);
                Object value = method.invoke(target);
                return value instanceof List ? (List<?>) value : null;
            } catch (NoSuchMethodException ignored) {
                // 继续往上找
            } catch (Throwable throwable) {
                lastError = describe(throwable);
                return null;
            }
        }
        return null;
    }

    /** {@code new IdentifiedMods(List<ModContainer>, List<File>)} —— 全反射，编译期不引用 Cleanroom。 */
    private static Object rebuildIdentifiedMods(List<ModContainer> mods, List<?> nonModLibs) {
        try {
            Class<?> type = Class.forName(CLEANROOM_IDENTIFIED_MODS, false, classLoader());
            Constructor<?> constructor = type.getDeclaredConstructor(List.class, List.class);
            constructor.setAccessible(true);
            return constructor.newInstance(mods, new ArrayList<>(nonModLibs));
        } catch (Throwable throwable) {
            lastError = describe(throwable);
            FMLLog.log.warn("[Leafia] 无法重建 Cleanroom IdentifiedMods（{}），nested mod 未注册；"
                    + "启动继续，请按提示使用自愈兜底", describe(throwable));
            return null;
        }
    }

    private static ClassLoader classLoader() {
        var loader = NestedModLoader.class.getClassLoader();
        if (loader != null) return loader;
        var context = Thread.currentThread().getContextClassLoader();
        return context != null ? context : ClassLoader.getSystemClassLoader();
    }

    /* ------------------------------------------------------------------ */
    /* 目录解析                                                            */
    /* ------------------------------------------------------------------ */

    /**
     * 游戏目录：{@code FMLInjectionData.data()[6]} 是 minecraftHome（javap 核对：data() 依次是
     * major/minor/rev/build/mccversion/mcpversion/minecraftHome）。
     * 拿不到再试 {@code FMLLoader.getLaunchHandler().getLaunchDirectory()}（反射，Cleanroom 换了
     * LaunchHandler 实现也不硬引用），最后退到进程工作目录。
     */
    public static Path gameDirectory() {
        try {
            Object[] data = FMLInjectionData.data();
            if (data != null && data.length > 6 && data[6] instanceof File) {
                return ((File) data[6]).toPath();
            }
        } catch (Throwable ignored) {
            // 不是 launchwrapper 环境
        }
        try {
            Class<?> loader = Class.forName("net.minecraftforge.fml.relauncher.FMLLoader", false, classLoader());
            Object handler = loader.getMethod("getLaunchHandler").invoke(null);
            if (handler != null) {
                Object directory = handler.getClass().getMethod("getLaunchDirectory").invoke(handler);
                if (directory instanceof File) return ((File) directory).toPath();
            }
        } catch (Throwable ignored) {
            // Cleanroom / 非标准启动器
        }
        return new File(".").getAbsoluteFile().toPath();
    }

    /** 本类的来源（jar 或目录）。自愈兜底要靠它找回 {@code META-INF/jarjar/}。 */
    public static File selfSource() {
        try {
            var source = NestedModLoader.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                return new File(source.getLocation().toURI());
            }
        } catch (Throwable ignored) {
            // 走下面的兜底
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* 目录读取 / 解包（Forge 与 Cleanroom 共用，自愈兜底也复用）             */
    /* ------------------------------------------------------------------ */

    /** 读取某个来源（jar 或解包目录）里的 nested 目录表；没有就返回空列表。 */
    public static List<NestedJarEntry> readCatalog(File source) {
        if (source == null || !source.exists()) return Collections.emptyList();
        try {
            return readCatalogFrom(source);
        } catch (IOException | RuntimeException exception) {
            lastError = describe(exception);
            FMLLog.log.warn("[Leafia] 读取 nested 目录表失败（{}）：{}", source, describe(exception));
            return Collections.emptyList();
        }
    }

    private static List<NestedJarEntry> readCatalogFrom(File source) throws IOException {
        if (source.isDirectory()) {
            var catalog = source.toPath().resolve(CATALOG);
            if (!Files.exists(catalog)) return Collections.emptyList();
            try (var stream = Files.newInputStream(catalog)) {
                return parseCatalog(stream);
            }
        }
        try (var jar = new JarFile(source)) {
            var entry = jar.getJarEntry(CATALOG);
            if (entry == null) return Collections.emptyList();
            try (var stream = jar.getInputStream(entry)) {
                return parseCatalog(stream);
            }
        }
    }

    /** 从来源里取出一个 nested jar 的字节流（不存在则返回 null）。 */
    public static InputStream openEntry(File source, NestedJarEntry entry) throws IOException {
        if (source == null || !source.exists()) return null;
        if (source.isDirectory()) {
            var path = source.toPath().resolve(entry.path);
            return Files.exists(path) ? Files.newInputStream(path) : null;
        }
        var jar = new JarFile(source);
        var nested = jar.getJarEntry(entry.path);
        if (nested == null) {
            jar.close();
            return null;
        }
        // JarFile 随流关闭
        var stream = jar.getInputStream(nested);
        return new java.io.FilterInputStream(stream) {
            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    jar.close();
                }
            }
        };
    }

    private static Path extractEntry(File source, NestedJarEntry entry, Path gameDirectory) throws IOException {
        try (var input = openEntry(source, entry)) {
            if (input == null) {
                FMLLog.log.warn("[Leafia] jar 内缺少 nested 包 {}（{}）", entry.modId, entry.path);
                return null;
            }
            return extract(entry, input, gameDirectory);
        }
    }

    private static void loadFrom(File source, Set<String> externalIds, Map<String, String> selected,
                                 ArrayDeque<File> sources, List<ModContainer> result,
                                 ASMDataTable table, Path gameDirectory) throws IOException {
        if (source.isDirectory()) {
            var catalog = source.toPath().resolve(CATALOG);
            if (!Files.exists(catalog)) return;
            try (var stream = Files.newInputStream(catalog)) {
                for (var nested : parseCatalog(stream)) {
                    if (!shouldLoad(nested, externalIds, selected, source)) continue;
                    var bundled = source.toPath().resolve(nested.path);
                    try (var input = Files.newInputStream(bundled)) {
                        add(nested, input, gameDirectory, table, sources, result);
                    }
                }
            }
        } else {
            try (var jar = new JarFile(source)) {
                var catalog = jar.getJarEntry(CATALOG);
                if (catalog == null) return;
                List<NestedJarEntry> nestedJars;
                try (var stream = jar.getInputStream(catalog)) {
                    nestedJars = parseCatalog(stream);
                }
                for (var nested : nestedJars) {
                    if (!shouldLoad(nested, externalIds, selected, source)) continue;
                    var entry = jar.getJarEntry(nested.path);
                    if (entry == null) throw new IllegalStateException("Missing bundled JAR " + nested.path);
                    try (var input = jar.getInputStream(entry)) {
                        add(nested, input, gameDirectory, table, sources, result);
                    }
                }
            }
        }
    }

    private static boolean shouldLoad(NestedJarEntry nested, Set<String> externalIds,
                                      Map<String, String> selected, File source) {
        if (externalIds.contains(nested.modId)) {
            FMLLog.log.info("Using external mod {} instead of its bundle in {}", nested.modId, source);
            return false;
        }
        var previous = selected.putIfAbsent(nested.modId, nested.sha256);
        if (previous == null) return true;
        if (!previous.equals(nested.sha256)) {
            throw new IllegalStateException("Conflicting bundled JARs for mod " + nested.modId);
        }
        return false;
    }

    private static void add(NestedJarEntry nested, InputStream input, Path gameDirectory,
                            ASMDataTable table, ArrayDeque<File> sources, List<ModContainer> result) throws IOException {
        var file = extract(nested, input, gameDirectory);
        try (var jar = new JarFile(file.toFile())) {
            var manifest = jar.getManifest();
            if (manifest != null) {
                var attributes = manifest.getMainAttributes();
                for (var unsupported : new String[]{"FMLCorePlugin", "TweakClass", "ContainedDeps"}) {
                    if (attributes.getValue(unsupported) != null) {
                        throw new IllegalStateException("Nested mod " + nested.modId
                                + " requires early bootstrap via " + unsupported);
                    }
                }
            }
        }
        var candidate = new ModCandidate(file.toFile(), file.toFile(), ContainerType.JAR);
        var discovered = candidate.explore(table);
        if (discovered.size() != 1 || !nested.modId.equals(discovered.get(0).getModId())) {
            throw new IllegalStateException("Bundled JAR " + nested.path
                    + " must discover exactly the declared mod " + nested.modId);
        }
        result.addAll(discovered);
        registeredIds.add(nested.modId);
        // nested 包自己也可能带 nested（目前没有，但保留递归能力）
        sources.add(file.toFile());
        FMLLog.log.info("Loaded nested mod {} from {}", nested.modId, file);
    }

    private static Path extract(NestedJarEntry nested, InputStream input, Path gameDirectory) throws IOException {
        var directory = gameDirectory.resolve("libraries/leafia/nested-mods");
        Files.createDirectories(directory);
        var target = directory.resolve(nested.sha256 + ".jar");
        if (Files.exists(target)) {
            try (var cached = Files.newInputStream(target)) {
                verify(nested, hash(cached));
            }
            return target;
        }
        var temporary = Files.createTempFile(directory, nested.modId + "-", ".tmp");
        try {
            var digest = sha256();
            try (var hashing = new DigestInputStream(input, digest)) {
                Files.copy(hashing, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            verify(nested, hex(digest.digest()));
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static List<NestedJarEntry> parseCatalog(InputStream stream) {
        var catalog = new JsonParser().parse(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        if (catalog.get("formatVersion").getAsInt() != 1) {
            throw new IllegalStateException("Unsupported nested mod catalog version");
        }
        var result = new ArrayList<NestedJarEntry>();
        for (var element : catalog.getAsJsonArray("jars")) {
            var entry = element.getAsJsonObject();
            result.add(new NestedJarEntry(entry.get("modid").getAsString(),
                    entry.get("path").getAsString(), entry.get("sha256").getAsString()));
        }
        return result;
    }

    private static void verify(NestedJarEntry nested, String hash) {
        if (!nested.sha256.equals(hash)) {
            throw new IllegalStateException("SHA-256 mismatch for bundled mod " + nested.modId);
        }
    }

    private static String hash(InputStream input) throws IOException {
        var digest = sha256();
        var buffer = new byte[65536];
        int count;
        while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        return hex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private static String hex(byte[] bytes) {
        var result = new StringBuilder(bytes.length * 2);
        for (var value : bytes) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    private static String describe(Throwable throwable) {
        var text = throwable.getClass().getSimpleName() + ": " + throwable.getMessage();
        var cause = throwable.getCause();
        if (cause != null && cause != throwable) text += " <- " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        return text;
    }

    /** nested 目录表里的一条记录。 */
    public static final class NestedJarEntry {
        public final String modId;
        public final String path;
        public final String sha256;

        NestedJarEntry(String modId, String path, String sha256) {
            if (!modId.matches("[a-z][a-z0-9_]{0,63}") || !sha256.matches("[0-9a-f]{64}")
                    || !path.equals("META-INF/jarjar/" + modId + "-" + sha256 + ".jar")) {
                throw new IllegalStateException("Invalid nested mod catalog entry for " + modId);
            }
            this.modId = modId;
            this.path = path;
            this.sha256 = sha256;
        }
    }
}

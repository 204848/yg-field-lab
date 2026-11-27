// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-FileCopyrightText: 2026 movblock <admin@movblock.mov>
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.asm;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * 两条 hook，覆盖两种 Forge 系加载器的 mod 发现入口：
 *
 * <ol>
 *   <li><b>Forge</b>：{@code net.minecraftforge.fml.common.discovery.ModDiscoverer#identifyMods()}，
 *       在每条 ARETURN 之前把返回值交给 {@link NestedModLoader#discover}。这条是历史路径，行为不变。</li>
 *   <li><b>Cleanroom</b>：{@code com.cleanroommc.discovery.CleanroomModDiscoverer}。
 *       Cleanroom 的 {@code Loader} 压根不调 Forge 的 {@code identifyMods()}（javap 核对过
 *       cleanroom-0.6.13-alpha 的 {@code Loader#loadMods}，它调的是三参数的
 *       {@code identifyMods(ModClassLoader, List, List)} 并取 {@code IdentifiedMods.mods()}），
 *       所以这里补两条注入点，按可用性择一：
 *       <ul>
 *         <li>主注入点：上面那个三参数 {@code identifyMods} 的每条 ARETURN → 包装 IdentifiedMods；</li>
 *         <li>备注入点：private {@code exploreModCandidates(List, List)} 入口 → 直接塞 ModCandidate。</li>
 *       </ul>
 *   </li>
 * </ol>
 *
 * <p>找不到注入点、类结构变化、反射失败 —— 一律只打 warn 并原样返回字节码，绝不抛异常阻断启动
 * （报告第三节点名了旧代码那句 {@code IllegalStateException("hook is missing")}：在 Cleanroom 下它
 * 根本没机会抛，静默失败比崩溃更难查，所以现在两条路径都要显式上报状态）。</p>
 */
public final class NestedModTransformer implements IClassTransformer {
    private static final String FORGE_DISCOVERER = "net.minecraftforge.fml.common.discovery.ModDiscoverer";
    private static final String CLEANROOM_DISCOVERER = "com.cleanroommc.discovery.CleanroomModDiscoverer";
    private static final String LOADER_OWNER = "com/leafia/overwrite_contents/asm/NestedModLoader";

    /** Cleanroom 三参数 identifyMods 的前缀（只看参数，返回类型从描述符里现取）。 */
    private static final String CLEANROOM_IDENTIFY_PREFIX =
            "(Lnet/minecraftforge/fml/common/ModClassLoader;Ljava/util/List;Ljava/util/List;)";
    private static final String CANDIDATE_DESC = "(Ljava/util/List;Ljava/util/List;)Ljava/util/List;";

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) return null;
        try {
            if (FORGE_DISCOVERER.equals(transformedName)) return hookForge(basicClass);
            if (CLEANROOM_DISCOVERER.equals(transformedName)) return hookCleanroom(basicClass);
        } catch (Throwable throwable) {
            // 字节码层面的任何意外都不能影响启动：只报告，不抛
            if (FORGE_DISCOVERER.equals(transformedName)) {
                NestedModLoader.reportForgeHook(false,
                        "转换 ModDiscoverer 时抛出 " + throwable.getClass().getSimpleName());
            } else if (CLEANROOM_DISCOVERER.equals(transformedName)) {
                NestedModLoader.reportCleanroomHook(NestedModLoader.HookState.FAILED,
                        "转换 CleanroomModDiscoverer 时抛出 " + throwable.getClass().getSimpleName());
            }
            warn("NestedModTransformer 处理 " + transformedName + " 失败，已跳过："
                    + throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
        }
        return basicClass;
    }

    /* ------------------------------------------------------------------ */
    /* Forge 路径                                                          */
    /* ------------------------------------------------------------------ */

    private byte[] hookForge(byte[] basicClass) {
        var node = read(basicClass);
        if (alreadyPatched(node)) return basicClass;
        boolean installed = false;
        for (var method : node.methods) {
            if (!method.name.equals("identifyMods") || !method.desc.equals("()Ljava/util/List;")) continue;
            for (var instruction : method.instructions.toArray()) {
                if (instruction.getOpcode() != Opcodes.ARETURN) continue;
                var hook = new InsnList();
                hook.add(new VarInsnNode(Opcodes.ALOAD, 0));
                hook.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, FORGE_DISCOVERER.replace('.', '/'),
                        "getASMTable", "()Lnet/minecraftforge/fml/common/discovery/ASMDataTable;", false));
                hook.add(new MethodInsnNode(Opcodes.INVOKESTATIC, LOADER_OWNER, "discover",
                        "(Ljava/util/List;Lnet/minecraftforge/fml/common/discovery/ASMDataTable;)Ljava/util/List;", false));
                method.instructions.insertBefore(instruction, hook);
                installed = true;
            }
        }
        NestedModLoader.reportForgeHook(installed, installed ? null
                : "Forge ModDiscoverer#identifyMods()Ljava/util/List; 未找到（版本变化？）");
        if (!installed) {
            // 旧代码在这里 throw IllegalStateException：静默失败比崩溃更难查，但崩掉更糟 —— 改成 warn
            warn("Forge ModDiscoverer#identifyMods() 上没有找到 ARETURN，nested mod 不会注册；"
                    + "已降级，自愈兜底会在 AddonBase 构造时接管");
            return basicClass;
        }
        return write(node, basicClass);
    }

    /* ------------------------------------------------------------------ */
    /* Cleanroom 路径                                                      */
    /* ------------------------------------------------------------------ */

    private byte[] hookCleanroom(byte[] basicClass) {
        var node = read(basicClass);
        if (alreadyPatched(node)) return basicClass;

        MethodNode identify = null;
        MethodNode candidates = null;
        for (var method : node.methods) {
            if (method.name.equals("identifyMods") && method.desc.startsWith(CLEANROOM_IDENTIFY_PREFIX)) {
                identify = method;
            } else if (method.name.equals("exploreModCandidates") && method.desc.equals(CANDIDATE_DESC)) {
                candidates = method;
            }
        }

        if (identify != null && patchIdentifyMods(identify)) {
            NestedModLoader.reportCleanroomHook(NestedModLoader.HookState.INSTALLED,
                    "CleanroomModDiscoverer#identifyMods(ModClassLoader, List, List) -> IdentifiedMods 包装");
            return write(node, basicClass);
        }
        if (candidates != null && patchCandidates(candidates)) {
            NestedModLoader.reportCleanroomHook(NestedModLoader.HookState.INSTALLED,
                    "CleanroomModDiscoverer#exploreModCandidates(List, List) -> 追加 ModCandidate（近似去重）");
            return write(node, basicClass);
        }
        NestedModLoader.reportCleanroomHook(NestedModLoader.HookState.MISSING,
                "CleanroomModDiscoverer 里没有任何已知注入点（identifyMods / exploreModCandidates）");
        warn("Cleanroom 的 CleanroomModDiscoverer 上找不到已知注入点（identifyMods / exploreModCandidates），"
                + "nested mod 在本次启动中不会注册；已降级，自愈兜底会在 AddonBase 构造时接管");
        return basicClass;
    }

    /**
     * 在 {@code identifyMods(...)} 的每条 ARETURN 之前插入：
     * <pre>
     *   this + 返回值 -&gt; NestedModLoader.wrapIdentifiedMods(Object, Object) -&gt; CHECKCAST 真实返回类型
     * </pre>
     * 栈序：ARETURN 前栈顶是返回值，先 ALOAD 0 再 SWAP 得到 [this, value]，
     * 调用后是 Object，必须 CHECKCAST 回真实返回类型，否则校验器会拒绝 ARETURN。
     * CHECKCAST 的目标类型直接取自方法描述符 —— 不写死 Cleanroom 的类名。
     */
    private boolean patchIdentifyMods(MethodNode method) {
        var returnType = Type.getReturnType(method.desc);
        if (returnType.getSort() != Type.OBJECT) return false;
        var internalName = returnType.getInternalName();
        boolean patched = false;
        for (var instruction : method.instructions.toArray()) {
            if (instruction.getOpcode() != Opcodes.ARETURN) continue;
            var hook = new InsnList();
            hook.add(new VarInsnNode(Opcodes.ALOAD, 0));
            hook.add(new InsnNode(Opcodes.SWAP));
            hook.add(new MethodInsnNode(Opcodes.INVOKESTATIC, LOADER_OWNER, "wrapIdentifiedMods",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false));
            hook.add(new TypeInsnNode(Opcodes.CHECKCAST, internalName));
            method.instructions.insertBefore(instruction, hook);
            patched = true;
        }
        return patched;
    }

    /** 在 {@code exploreModCandidates(candidates, nonModLibs)} 入口插入候选注入。 */
    private boolean patchCandidates(MethodNode method) {
        var hook = new InsnList();
        hook.add(new VarInsnNode(Opcodes.ALOAD, 1));
        hook.add(new MethodInsnNode(Opcodes.INVOKESTATIC, LOADER_OWNER, "injectCandidates",
                "(Ljava/util/List;)V", false));
        method.instructions.insert(hook);
        return true;
    }

    /* ------------------------------------------------------------------ */
    /* 工具                                                                */
    /* ------------------------------------------------------------------ */

    private static ClassNode read(byte[] basicClass) {
        var node = new ClassNode();
        new ClassReader(basicClass).accept(node, 0);
        return node;
    }

    private static byte[] write(ClassNode node, byte[] fallback) {
        try {
            var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            return writer.toByteArray();
        } catch (Throwable throwable) {
            warn("重写字节码失败，回退为原始类：" + throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
            return fallback;
        }
    }

    /** 同一个类可能被多个 classloader 各转换一次，避免重复插入 hook。 */
    private static boolean alreadyPatched(ClassNode node) {
        for (var method : node.methods) {
            for (AbstractInsnNode instruction = method.instructions.getFirst();
                 instruction != null; instruction = instruction.getNext()) {
                if (!(instruction instanceof MethodInsnNode)) continue;
                var call = (MethodInsnNode) instruction;
                if (LOADER_OWNER.equals(call.owner)) return true;
            }
        }
        return false;
    }

    private static void warn(String message) {
        System.err.println("[Leafia] " + message);
    }
}

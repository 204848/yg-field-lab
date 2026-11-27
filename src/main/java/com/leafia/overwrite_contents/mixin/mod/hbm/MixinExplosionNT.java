// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionNT;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Explosion;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link ExplosionNT} 的护盾保护。
 * <p>
 * {@code ExplosionNT.func_77278_a()}（doExplosionA）确实会调用
 * {@code ForgeEventFactory.onExplosionDetonate}，但那次调用包在 {@code if(!has(ExAttrib.NOHURT))} 里，
 * 而 {@code ExplosionNT.nukeAttribs}（核爆常用组合）正好带 {@code NOHURT}——也就是说"NOHURT 的爆炸照样
 * 炸地形，却完全不发 Detonate 事件"。因此这里不能只靠事件层，必须自己把破坏点堵住。
 * <p>
 * 注入点选在 {@code doExplosionB}（{@code func_77279_a}）里的方块处理循环，而不是在 doExplosionA 结束时
 * 过滤 {@code affectedBlockPositions}，因为：① 直接拦"真正的破坏调用"，最小改动；② 不用碰
 * {@code net.minecraft.world.Explosion} 的字段（该字段在 jar 里是 SRG 名，无法从本地 javap 复核）。
 */
@Mixin(value = ExplosionNT.class, remap = false)
public class MixinExplosionNT {

	/**
	 * 注入点：{@code doExplosionB}（jar 里是 {@code func_77279_a(boolean)}，字节码 offset 664）里的
	 * {@code Block.onBlockExploded(World, BlockPos, Explosion)}。
	 * 理由：这是本体真正把方块抹掉的那一次调用；跳过它，方块与地形原样保留。
	 * <p>
	 * 关于 remap：外层 {@code remap = true} 是给<b>方法选择器</b> {@code "doExplosionB"} 用的
	 * （MCP 名，靠 refmap 在生产环境映射成 {@code func_77279_a}，开发环境则原样匹配）；
	 * 而这里 {@code @At} 的 target 是 <b>Forge 后加的成员 {@code onBlockExploded}</b>——
	 * javap 显示它在 jar 里就叫这个名字（没有 SRG 名），所以显式写 {@code remap = false}，
	 * 避免被任何映射规则碰到。下面"掉落"那条用的是真正的 MC 成员（{@code func_180653_a}），
	 * 因此那里必须是 {@code remap = true}。两处不同是刻意的，不是笔误。
	 */
	@Redirect(method = "doExplosionB",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;onBlockExploded(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/world/Explosion;)V", remap = false),
			remap = true, require = 1)
	private void leafia$skipProtectedBlock(Block block, World world, BlockPos pos, Explosion explosion) {
		if (ForceFieldCore.tryProtect(world, pos, 1.0D)) {
			return;
		}
		block.onBlockExploded(world, pos, explosion);
	}

	/**
	 * 注入点：{@code doExplosionB} 里的 {@code Block.dropBlockAsItemWithChance(World, BlockPos, IBlockState, float, int)}。
	 * 理由：本体先掉物品再 onBlockExploded；只堵破坏不堵掉落，护盾里就会凭空刷矿物。
	 * 该方法是 MC 成员（SRG func_180653_a），所以 @At 上必须显式 {@code remap = true} 走 refmap。
	 */
	@Redirect(method = "doExplosionB",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;dropBlockAsItemWithChance(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;FI)V", remap = true),
			remap = true, require = 1)
	private void leafia$skipProtectedDrops(Block block, World world, BlockPos pos, IBlockState state, float chance, int fortune) {
		if (ForceFieldCore.tryProtect(world, pos, 1.0D))
			return;
		block.dropBlockAsItemWithChance(world, pos, state, chance, fortune);
	}
}

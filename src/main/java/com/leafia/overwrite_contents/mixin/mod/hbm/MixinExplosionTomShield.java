// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionTom;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link ExplosionTom}（SA 系 Tom 弹的逐列破坏器）的护盾防护。
 * <p>
 * javap 确认：{@code ExplosionTom.breakColumn(int,int)} 里有两处方块写入，且都不经 Forge 事件：
 * <pre>
 *   offset 328  World.setBlockState(BlockPos, IBlockState, int)  jar 名 func_180501_a
 *   offset 472  World.setBlockToAir(BlockPos)                    jar 名 func_175698_g
 * </pre>
 * 两处都 {@code require = 1}（各自只出现一次）。
 * <p>
 * 与 {@code ExplosionBalefire} 的区别（重要）：后者已被 {@code MixinExplosionBalefire} 用
 * {@code @Overwrite} 整体重写了 {@code breakColumn}，如果在这里再对同一方法做 {@code @Redirect}，
 * 命中与否取决于两个 mixin 的应用顺序（{@code priority}），属于"能编过但可能启动即崩"的写法，
 * 所以本类只处理 {@code ExplosionTom}（无已有 mixin）。
 * <p>
 * remap 说明：方法选择器 {@code breakColumn} 是模组自有私有方法 → {@code remap = false}；
 * {@code @At} 里的 {@code World.setBlockState/setBlockToAir} 是 MC 成员
 * （jar 名 {@code func_180501_a}/{@code func_175698_g}）→ 这两处 {@code remap = true} 走 refmap。
 */
@Mixin(value = ExplosionTom.class, remap = false)
public class MixinExplosionTomShield {

	/** 注入点：{@code breakColumn} 里的 {@code World.setBlockState(BlockPos, IBlockState, int)}，期望命中 1 次。 */
	@Redirect(method = "breakColumn",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;I)Z", remap = true),
			remap = false, require = 1)
	private boolean leafia$guardTomColumnState(World world, BlockPos pos, IBlockState state, int flags) {
		if (world == null)
			return false;
		if (!world.isRemote && ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.setBlockState(pos, state, flags);
	}

	/** 注入点：{@code breakColumn} 里的 {@code World.setBlockToAir(BlockPos)}，期望命中 1 次。 */
	@Redirect(method = "breakColumn",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockToAir(Lnet/minecraft/util/math/BlockPos;)Z", remap = true),
			remap = false, require = 1)
	private boolean leafia$guardTomColumnAir(World world, BlockPos pos) {
		if (world == null)
			return false;
		if (!world.isRemote && ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.setBlockToAir(pos);
	}
}

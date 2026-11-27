// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionThermo;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link ExplosionThermo}（"SA 类"里的热能/低温弹：烧灼与冻结）的护盾防护。
 * <p>
 * javap 确认这三个方法是<b>每格子调用一次</b>的静态落点，且内部是自己直接改方块
 * （{@code scorchDest} 20 处写、{@code freezeDest} 14 处写、{@code scorchDestLight} 17 处写，
 * 全部是 {@code World.setBlockState/setBlockToAir}，不经 Forge 事件、也不经 {@code ExplosionNT}）：
 * <pre>
 *   scorchDest      (World, BlockPos) -> void   烧焦
 *   scorchDestLight (World, BlockPos) -> void   轻度烧焦
 *   freezeDest      (World, BlockPos) -> void   冻结
 * </pre>
 * 所以在这三个 HEAD 上"护盾覆盖就整格跳过"即可，无需逐条 {@code @Redirect} 那 50 多处写。
 * <p>
 * 没有覆盖的：{@code freezer}/{@code snow}（区域圈地用的一次性循环，内部写法是"转换"而不是"破坏"）
 * 与 {@code setEntitiesOnFire}（点燃实体，属于实体效果，走 {@code LivingHurtEvent}/火焰 tick）。
 * <p>
 * remap 说明：{@code ExplosionThermo} 与方法名都是模组自有成员，{@code remap = false}。
 */
@Mixin(value = ExplosionThermo.class, remap = false)
public class MixinExplosionThermoShield {

	/** 烧焦：每格 {@code cost = 1.0}。 */
	@Inject(method = "scorchDest", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardScorchDest(World world, BlockPos pos, CallbackInfo ci) {
		if (leafia$blocked(world, pos))
			ci.cancel();
	}

	/** 轻度烧焦：每格 {@code cost = 1.0}。 */
	@Inject(method = "scorchDestLight", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardScorchDestLight(World world, BlockPos pos, CallbackInfo ci) {
		if (leafia$blocked(world, pos))
			ci.cancel();
	}

	/** 冻结：每格 {@code cost = 1.0}。 */
	@Inject(method = "freezeDest", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardFreezeDest(World world, BlockPos pos, CallbackInfo ci) {
		if (leafia$blocked(world, pos))
			ci.cancel();
	}

	@org.spongepowered.asm.mixin.Unique
	private static boolean leafia$blocked(World world, BlockPos pos) {
		if (world == null || world.isRemote || pos == null)
			return false;
		if (!ShieldRegistry.hasAnyShield(world))
			return false;
		return ForceFieldCore.tryProtect(world, pos, 1.0D);
	}
}

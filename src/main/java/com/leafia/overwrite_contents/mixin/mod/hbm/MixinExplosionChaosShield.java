// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionChaos;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link ExplosionChaos} 的护盾防护——"混乱/病毒/浮空/酸液"这一族弹头的地形落点。
 * <p>
 * javap 确认：{@code ExplosionChaos} 里真正抹掉方块的<b>每格子</b>落点是
 * {@code destruction(World, Entity, BlockPos)}（{@code explode()} 对球内每个坐标调它，
 * 内部走 {@code World.setBlockToAir}）；其它 {@code spawnEntity} 分支
 * （{@code cluster/frag/schrab/pDestruction/levelDown/zomg/tauMeSinPi}）只是生成子弹/碎片实体，
 * 那些实体落地后仍然回到 {@code ExplosionNT} / {@code LCEExplosionNT} / 原版爆炸，已被别的层覆盖。
 * 病毒/火焰 λ（{@code lambda$spreadVirus$0} 等）是"方块转换"而不是"破坏"，
 * 且方法名是 javac 合成出来的（{@code lambda$...$N}，随时会因改动本体源码而变号），
 * 按"宁可不拦也不硬拦"的原则不注入。
 * <p>
 * remap 说明：{@code ExplosionChaos.destruction} 是模组自有成员，{@code remap = false}。
 */
@Mixin(value = ExplosionChaos.class, remap = false)
public class MixinExplosionChaosShield {

	/**
	 * 注入点：{@code destruction(World, Entity, BlockPos)} 的 HEAD（javap 确认签名，private static）。
	 * <p>
	 * 每格 {@code cost = 1.0}。
	 */
	@Inject(method = "destruction", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardChaosDestruction(World world, Entity source, BlockPos pos, CallbackInfo ci) {
		if (world == null || world.isRemote || pos == null)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;
		if (ForceFieldCore.tryProtect(world, pos, 1.0D))
			ci.cancel();
	}
}

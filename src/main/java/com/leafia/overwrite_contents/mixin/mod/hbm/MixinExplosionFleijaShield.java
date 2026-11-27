// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionFleija;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link ExplosionFleija}（SA 系 Fleija 弹的逐列破坏器）的护盾防护。
 * <p>
 * javap 确认：{@code ExplosionFleija} 自己<b>不</b>走 {@code ExplosionNT}，也不发 Forge 爆炸事件；
 * {@code update()} 每 tick 调 {@code breakColumn(int,int)}，列内唯一的方块抹除调用是
 * {@code World.setBlockToAir(BlockPos)}（jar 名 {@code func_175698_g}，offset 158，全类仅此一处）。
 * <p>
 * 与已有 {@code MixinExplosionSolinium}/{@code MixinExplosionBalefire} 不同，{@code ExplosionFleija}
 * 目前没有任何已有 mixin（{@code glob} 确认），所以这里可以安全地直接 {@code @Redirect}。
 * <p>
 * remap 说明：方法选择器 {@code breakColumn} 是<b>模组自有</b>私有方法 → {@code remap = false}；
 * {@code @At} 里的 {@code World.setBlockToAir} 是 <b>MC 成员</b>，生产环境是 SRG 名
 * （{@code func_175698_g}），所以那一处写 {@code remap = true} 走 refmap。两者刻意不同。
 */
@Mixin(value = ExplosionFleija.class, remap = false)
public class MixinExplosionFleijaShield {

	/**
	 * 注入点：{@code breakColumn(int, int)} 里的 {@code World.setBlockToAir(BlockPos)}。
	 * <p>
	 * 期望命中 1 次。护盾覆盖（且还有能量）时直接跳过这次抹除，列内后续逻辑照常
	 * （它会继续读该方块的状态做判定，方块还在反而更安全）。
	 */
	@Redirect(method = "breakColumn",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockToAir(Lnet/minecraft/util/math/BlockPos;)Z", remap = true),
			remap = false, require = 1)
	private boolean leafia$guardFleijaColumn(World world, BlockPos pos) {
		if (world == null || world.isRemote)
			return world != null && world.setBlockToAir(pos);
		if (ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.setBlockToAir(pos);
	}
}

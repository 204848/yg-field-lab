// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.projectile.EntityBulletBeamBase;
import com.leafia.contents.machines.forcefield.core.ForceFieldProtection;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 光束类弹头（Sedna 体系的 {@code ProjectileType.BEAM}，也就是玩家口中的"激光枪"）进入护盾即消散。
 * <p>
 * javap 确认：{@code EntityBulletBeamBase extends net.minecraft.entity.Entity}，
 * 结构是 {@code onUpdate()}（jar {@code func_70071_h_}）→ offset 335 调 {@code performHitscan()}
 * → {@code performHitscan} 里 {@code World.rayTraceBlocks} + 实体 AABB 求交 + {@code onImpact}。
 * 也就是说这束光<b>根本不飞</b>，它是"生成即命中"的 hitscan；
 * 只在 {@code func_70071_h_} 或 {@code onImpact} 上拦，命中早已发生。
 * <p>
 * 所以这里注两个点：
 * <ol>
 *   <li>{@code performHitscan()} 的 HEAD —— 冷却整次射线判定，护盾内目标一下都吃不到；</li>
 *   <li>{@code onUpdate()} 的 HEAD —— 光束实体本身若已经落在罩子里（例如炮口就在罩内边界），
 *       连"每 tick 重复 hitscan"都不做。</li>
 * </ol>
 * {@code performHitscanExternal(double)} 也是转调 {@code performHitscan()}，被第 1 点自动覆盖。
 * <p>
 * remap 说明：{@code performHitscan} 是<b>模组自有</b>方法（jar 里就是这个名字）→ {@code remap = false}；
 * 而 {@code onUpdate} 是 <b>MC 覆写</b>方法（jar {@code func_70071_h_}）→ 那一处 {@code remap = true}。
 * 两者刻意不同，不是笔误。
 */
@Mixin(value = EntityBulletBeamBase.class, remap = false)
public class MixinEntityBulletBeamBaseShield {

	/**
	 * 注入点：{@code performHitscan()} HEAD，javap 确认（{@code protected void performHitscan();}）。
	 * <p>
	 * 取消 = 这次不出射线：没有 {@code rayTraceBlocks}、没有实体命中、没有 {@code onImpact}
	 * （方块破坏与实弹伤害一起消失）。
	 */
	@Inject(method = "performHitscan", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private void leafia$cancelHitscanInsideShield(CallbackInfo ci) {
		if (ForceFieldProtection.interceptProjectile((Entity) (Object) this))
			ci.cancel();
	}

	/**
	 * 注入点：{@code onUpdate()}（jar 名 {@code func_70071_h_}）HEAD，javap 确认该方法在本类里被覆写。
	 */
	@Inject(method = "onUpdate", at = @At("HEAD"), remap = true, require = 1, cancellable = true)
	private void leafia$stopBeamOnShieldEntry(CallbackInfo ci) {
		if (ForceFieldProtection.interceptProjectile((Entity) (Object) this))
			ci.cancel();
	}
}

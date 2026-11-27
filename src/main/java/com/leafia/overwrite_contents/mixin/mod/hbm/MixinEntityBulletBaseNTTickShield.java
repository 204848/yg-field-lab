// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.projectile.EntityBulletBaseNT;
import com.leafia.contents.machines.forcefield.core.ForceFieldProtection;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 枪弹（含 Sedna 体系里所有激光/等离子/普通弹头）进入护盾即消散。
 * <p>
 * 为什么不能只靠 {@link MixinEntityThrowableNTShield}：javap 确认
 * {@code EntityBulletBaseNT.onUpdate}（jar 名 {@code func_70071_h_}）里对父类
 * {@code EntityThrowableInterp.onUpdate} 的调用在 <b>offset 466</b>——也就是这颗弹自己先把
 * 移动、命中判定（{@code onImpact} / 方块影响）全做完了才轮到父类。若只在父类 HEAD 拦，
 * 子弹当 tick 的伤害与方块破坏已经发生，用户看到的仍然是"穿透"。
 * <p>
 * 所以这里单独注到 {@code EntityBulletBaseNT.onUpdate} 的 HEAD：此时弹还没动，
 * {@code setDead()} 之后本 tick 的 {@code onImpact}、{@code onBlockImpact} 全部不会发生。
 * <p>
 * 覆盖范围（javap 继承链）：{@code EntityBulletBaseNT} 的所有子类，即本体枪械里
 * {@code ProjectileType.BULLET} / {@code BULLET_CHUNKLOADING} 两种弹头，
 * 包括 {@code BulletConfig} 里 {@code LASER}/{@code PLASMA} 那类"看着像光束、其实是带激光外观的弹丸"的配置。
 * <p>
 * remap 说明：模组类 {@code @Mixin(remap = false)}；{@code onUpdate} 是 MC 覆写方法
 * （jar {@code func_70071_h_}）→ {@code @Inject(remap = true)} 走 refmap。
 */
@Mixin(value = EntityBulletBaseNT.class, remap = false)
public class MixinEntityBulletBaseNTTickShield {

	/**
	 * 注入点：{@code onUpdate()}（jar 名 {@code func_70071_h_}）HEAD，javap 确认该方法在本类里被覆写。
	 * <p>
	 * 同一颗弹如果本 tick 前面已经被别的入口打掉（{@code interceptProjectile} 会先看
	 * {@code isDead}），这里直接返回 false，不会重复扣护盾能量。
	 */
	@Inject(method = "onUpdate", at = @At("HEAD"), remap = true, require = 1, cancellable = true)
	private void leafia$stopBulletOnShieldEntry(CallbackInfo ci) {
		if (ForceFieldProtection.interceptProjectile((Entity) (Object) this))
			ci.cancel();
	}
}

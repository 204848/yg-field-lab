// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.projectile.EntityBulletBaseMK4;
import com.leafia.contents.machines.forcefield.core.ForceFieldProtection;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * MK4 弹头（{@code EntityBulletBaseMK4} 及子类 {@code EntityBulletBaseMK4CL}）进入护盾即消散。
 * <p>
 * javap 确认：{@code EntityBulletBaseMK4 extends EntityThrowableInterp}，
 * 自己覆写了 {@code onUpdate}（jar 名 {@code func_70071_h_}），对父类
 * {@code EntityThrowableInterp.onUpdate} 的调用在 offset 52 —— 早，但仍在本类自己的
 * 移动/命中代码之前不保证成立，所以按"HEAD 一刀切"处理最稳：
 * {@code setDead()} 之后本 tick 的位移与命中判定都跑不到。
 * <p>
 * 为什么 {@code EntityBulletBaseMK4CL} 不需要单独写：javap 里它只覆写了
 * {@code func_70106_y()}（setDead），{@code onUpdate} 是从 {@code EntityBulletBaseMK4} 继承的，
 * 所以这个 mixin 自动覆盖它（新式激光/晶体激光弹就走这条链）。
 * <p>
 * remap 说明：模组类 {@code @Mixin(remap = false)}；{@code onUpdate} 是 MC 覆写方法
 * （jar {@code func_70071_h_}）→ {@code @Inject(remap = true)} 走 refmap。
 */
@Mixin(value = EntityBulletBaseMK4.class, remap = false)
public class MixinEntityBulletBaseMK4TickShield {

	/** 注入点：{@code onUpdate()}（jar 名 {@code func_70071_h_}）HEAD。 */
	@Inject(method = "onUpdate", at = @At("HEAD"), remap = true, require = 1, cancellable = true)
	private void leafia$stopMk4OnShieldEntry(CallbackInfo ci) {
		if (ForceFieldProtection.interceptProjectile((Entity) (Object) this))
			ci.cancel();
	}
}

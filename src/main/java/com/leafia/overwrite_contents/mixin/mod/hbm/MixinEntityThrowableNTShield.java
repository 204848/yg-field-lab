// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.projectile.EntityThrowableNT;
import com.leafia.contents.machines.forcefield.core.ForceFieldProtection;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 投射物"进护盾即消散"——{@link EntityThrowableNT} 这条链的总闸。
 * <p>
 * javap 确认的继承结构（jar = NTM-CE-1.12.2-2.6.1.0）：
 * <pre>
 *   EntityThrowableNT  (abstract, extends net.minecraft.entity.Entity, implements IProjectile/IThrowable)
 *     ├─ EntityThrowableInterp      （offset 11 就 super.onUpdate()，本类注入能覆盖它）
 *     │    ├─ EntityBulletBaseNT / EntityBulletBaseMK4 / EntityGrenadeUniversal
 *     │    └─ EntitySawblade / EntityCoin / EntityCog / EntityMissileBaseNT / EntitySatellitePod
 *     ├─ EntityArtilleryShell / EntityArtilleryRocket / EntityChemical
 *     └─ ...
 * </pre>
 * 也就是说手榴弹、炮弹、火箭弹、导弹、锯片、甚至 DFC 的子母弹，只要那个类<b>没有自己覆写</b>
 * {@code onUpdate}，或者覆写了但在开头调 {@code super.onUpdate()}，都会走到这里。
 * <p>
 * 为什么放在 {@code onUpdate} 的 HEAD 而不是 {@code onImpact}：本体是在自己的 tick 里
 * 先 {@code world.rayTraceBlocks} 再 {@code onImpact}，等到 {@code onImpact} 已经晚了——
 * 方块已经被判定命中过。HEAD 时这颗弹还没有动过，直接 {@code setDead()} 就是"撞在罩子上消散"。
 * <p>
 * remap 说明：{@code EntityThrowableNT} 是模组类 → {@code @Mixin(remap = false)}；
 * 方法选择器 {@code onUpdate} 是 <b>MC 覆写方法</b>（jar 里是 {@code func_70071_h_}），
 * 所以 {@code @Inject(remap = true)} 让 refmap 把 MCP 名映射成 SRG。
 */
@Mixin(value = EntityThrowableNT.class, remap = false)
public class MixinEntityThrowableNTShield {

	/**
	 * 注入点：{@code onUpdate()}（jar 名 {@code func_70071_h_}）HEAD，javap 确认存在的公开方法。
	 * <p>
	 * 命中即取消本 tick 剩余逻辑：不移动、不做射线检测、不触发 {@code onImpact}。
	 */
	@Inject(method = "onUpdate", at = @At("HEAD"), remap = true, require = 1, cancellable = true)
	private void leafia$stopOnShieldEntry(CallbackInfo ci) {
		if (ForceFieldProtection.interceptProjectile((Entity) (Object) this))
			ci.cancel();
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import com.hbm.entity.logic.EntityDeathBlast;
import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 死光（{@link EntityDeathBlast}）被护盾吃掉。
 * <p>
 * 本体在 {@code ticksExisted >= 60} 那一 tick 才真正生成核爆（{@code EntityNukeExplosionMK5}）与一圈
 * 激光弹；所以在 {@code onUpdate} 的 HEAD 就判一次，命中护盾直接 {@code setDead()} + cancel，
 * 这一发死光从头到尾都不会发生——比事后拦截地形破坏便宜得多，也不会留下粒子/音效残留。
 */
@Mixin(value = EntityDeathBlast.class, remap = false)
public class MixinEntityDeathBlast {

	/**
	 * 注入点：{@code onUpdate()} HEAD（{@code Entity.func_70071_h_}），cancellable。
	 * 理由：整个 {@code EntityDeathBlast} 只有这一个 tick 入口，HEAD 拦下等于让实体消失于第一 tick。
	 */
	@Inject(method = "onUpdate", at = @At("HEAD"), cancellable = true, remap = true, require = 1)
	private void leafia$shieldEatsDeathBlast(CallbackInfo ci) {
		Entity self = (Entity) (Object) this;
		World world = self.world;
		if (world == null || world.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;
		if (!ShieldRegistry.isProtected(world, self.posX, self.posY, self.posZ))
			return;

		// 记一笔吸收：死光强度 40 的核爆，用 40*40 作为显示用的量级
		ForceFieldCore.creditShield(world, self.posX, self.posY, self.posZ, 40D * 40D);
		self.setDead();
		ci.cancel();
		ForceFieldCore.LOG.debug("[LeafiaShield] death blast absorbed at {}, {}, {}", self.posX, self.posY, self.posZ);
	}
}

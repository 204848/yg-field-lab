// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.effect.EntityFalloutRain;
import com.hbm.entity.logic.EntityExplosionChunkloading;
import com.hbm.entity.logic.EntityNukeExplosionMK5;
import com.leafia.overwrite_contents.interfaces.IMixinEntityFalloutRain;
import com.leafia.overwrite_contents.interfaces.IMixinEntityNukeExploisonMK5;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = EntityNukeExplosionMK5.class)
public abstract class MixinEntityNukeExplosionMK5 extends EntityExplosionChunkloading implements IMixinEntityNukeExploisonMK5 {
	public MixinEntityNukeExplosionMK5(World world) {
		super(world);
	}
	@Unique boolean digammaFallout = false;
	@Override
	public void setDigammaFallout() {
		digammaFallout = true;
	}
	@Inject(method = "readEntityFromNBT",at = @At(value = "HEAD"),require = 1)
	public void onReadEntityFromNBT(NBTTagCompound nbt,CallbackInfo ci) {
		digammaFallout = nbt.getBoolean("digammaFallout");
	}
	@Inject(method = "writeEntityToNBT",at = @At(value = "HEAD"),require = 1)
	public void onWriteEntityFromNBT(NBTTagCompound nbt,CallbackInfo ci) {
		nbt.setBoolean("digammaFallout",digammaFallout);
	}
	@Redirect(method = "onUpdate",at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;spawnEntity(Lnet/minecraft/entity/Entity;)Z"),require = 1)
	public boolean onUpdate(World world,Entity entity) {
		if (entity instanceof IMixinEntityFalloutRain rain && digammaFallout) {
			rain.leafia$setDigammaFallout();
			EntityFalloutRain fallout = (EntityFalloutRain)rain;
			fallout.setScale(fallout.getScale()*5);
		}
		return world.spawnEntity(entity);
	}

	@org.spongepowered.asm.mixin.Shadow(remap = false)
	private int algorithm;
	@org.spongepowered.asm.mixin.Shadow(remap = false)
	private com.hbm.interfaces.IExplosionRay explosion;

	/**
	 * 护盾存在时，把由 {@code BombConfig.explosionAlgorithm} 选定的"并行射线"强制换成"分批射线"。
	 * <p>
	 * 原因：{@code ExplosionNukeRayParallelized} 在 worker 线程里直接改 {@code ExtendedBlockStorage}
	 * 的位掩码，既不调 {@code setBlockState} 也不调 {@code setBlockToAir}，护盾没有任何可注入的点；
	 * 而 {@code ExplosionNukeRayBatched} 的挖块点在 {@code processChunkBlocks -> World.setBlockToAir}，
	 * 已被 {@code MixinExplosionNukeRayBatched} 拦下（并按能量预算扣能）。
	 * <p>
	 * 只在爆炸实体还没创建射线（{@code explosion == null}）且世界里有生效护盾时生效，
	 * 没有护盾时行为与本体完全一致。alg 取值：1/2 = 并行，其它 = 分批（见 MK5 字节码 337~393）。
	 */
	@Inject(method = "func_70071_h_", at = @At("HEAD"), require = 1, remap = false)
	private void leafia$forceBatchedRayWhenShielded(CallbackInfo ci) {
		try {
			if (explosion != null)
				return;
			net.minecraft.world.World w = ((EntityNukeExplosionMK5) (Object) this).world;
			if (w == null || !com.leafia.contents.machines.forcefield.core.ShieldRegistry.hasAnyShield(w))
				return;
			if (algorithm == 1 || algorithm == 2)
				algorithm = 0;
		} catch (Throwable ignored) {
		}
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.render.tileentity.RenderMachineForceField;
import com.hbm.tileentity.machine.TileEntityForceField;
import com.leafia.contents.machines.forcefield.client.LeafiaFieldSphere;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 力场球体渲染优化（客户端）。
 * <p>
 * 原版 {@code generateSphere} 每条经线一次 begin/draw（半径 64 时 48 次 draw call，
 * 半径 1040 时接近 300 次），并且每次都做一次 GL 旋转。这里把整个调用重定向到
 * {@link LeafiaFieldSphere}：单次 batch + 视距 LOD + alpha 混合。
 * <p>
 * 只替换球体绘制，底座/顶盖模型与贴图绑定保持原样，风险低。
 * 需要注册到 {@code leafia.mod.mixin.json} 的 <b>client</b> 列表。
 */
@Mixin(value = RenderMachineForceField.class, remap = false)
public abstract class MixinRenderMachineForceField {

	@Unique
	private TileEntityForceField leafia$field;

	/** 抓住当前正在渲染的力场 TE，供重定向使用（重定向本身拿不到 render 的参数）。 */
	@Inject(method = "render", at = @At(value = "HEAD"), require = 1, remap = false)
	private void leafia$captureField(TileEntityForceField ff, double x, double y, double z,
									 float partialTicks, int destroyStage, float alpha, CallbackInfo ci) {
		this.leafia$field = ff;
	}

	@Redirect(
			method = "render",
			at = @At(value = "INVOKE", target = "Lcom/hbm/render/tileentity/RenderMachineForceField;generateSphere(IIFI)V"),
			require = 1,
			remap = false
	)
	private void leafia$generateSphereOptimized(RenderMachineForceField self, int lat, int lon, float radius, int hex) {
		TileEntityForceField ff = this.leafia$field;
		double cx = 0D, cy = 0D, cz = 0D;
		int blink = 0;
		float healthRatio = 1F, powerRatio = 1F;
		if (ff != null) {
			if (ff.getPos() != null) {
				cx = ff.getPos().getX() + 0.5D;
				cy = ff.getPos().getY() + 1.0D;
				cz = ff.getPos().getZ() + 0.5D;
			}
			blink = ff.blink;
			healthRatio = ff.maxHealth <= 0 ? 0F : (ff.health / (float) ff.maxHealth);
			long cap = 1L;
			try {
				cap = Math.max(1L, TileEntityForceField.maxPower);
			} catch (Throwable ignored) {
			}
			powerRatio = Math.max(0F, Math.min(1F, ff.power / (float) cap));
		}
		// 顶点是在"已平移到方块中心"的渲染坐标系里画的，所以球心就是原点；
		// cx/cy/cz 只用于算视距 LOD 与菲涅尔方向。
		LeafiaFieldSphere.render(radius, hex, cx, cy, cz, blink, healthRatio, powerRatio);
	}
}

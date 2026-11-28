// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.celeritas;

import com.hbm.render.chunk.ChunkSpanningTesrHelper;
import com.hbm.render.chunk.IExtraExtentsHolder;
import net.minecraft.tileentity.TileEntity;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.data.BuiltRenderSectionData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * <b>替代 HBM 自己的 {@code com.hbm.mixin.mod.celeritas.MixinRenderSectionManager}</b>。
 * <p>
 * 为什么需要这个类：HBM 那个 mixin 同时做四件事，其中三件是把
 * {@code RenderSectionManager.update} 里对 {@code CameraTransform.x/y/z} 的<b>字段读取</b>
 * 重定向到 Unsafe 读同一个字段（{@code CeleritasCameraTransformAccess.getX()} 的字节码就是
 * {@code U.getDouble(this, X_OFFSET)}，读的是同一个 double，等于空操作）。
 * 但它写的是 {@code require = 1}，而 Celeritas 2.6.0-dev 把相机计算挪进了
 * {@code updateCameraPosition(Viewport)}，于是一条都抓不到 → {@code InjectionError} → 启动即崩。
 * <p>
 * 社区做法是把整个 mixin 从 {@code hbm.mod.mixin.json} 里删掉——但那会连<b>有实际作用</b>的两条一起丢掉：
 * <ul>
 *   <li>{@code updateSectionInfo}：把"跨区块的 TESR"（HBM 的大型多方块/DFC 之类）登记进
 *       {@link ChunkSpanningTesrHelper}，让它们在所属区块之外的可见性判断里也算数；</li>
 *   <li>{@code destroy}：区块渲染器销毁时清空那份登记表。</li>
 * </ul>
 * 本类把这两条按"稳定注入点 + {@code require = 0}"重新实现：只要 Celeritas 还叫这两个方法就生效，
 * 改名/重构也只是静默跳过，不会崩。方法名用 javap 对 {@code celeritas 2.6.0-dev} 核对过：
 * {@code protected boolean updateSectionInfo(RenderSection, BuiltRenderSectionData)}、{@code public void destroy()}。
 * <p>
 * 注册位置：{@code leafia.celeritas.mixin.json}（client、{@code required:false}），
 * 并由 {@code MixinConfigPlugin} 在"类不存在 / celeritas 未加载"时整段跳过。
 */
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", remap = false)
public abstract class MixinCeleritasRenderSectionManager {

	/**
	 * 区块重建完成后，比较"重建前后"该区块登记的跨区块 TESR 集合，有变化就更新全局表。
	 * 逻辑与 HBM 原实现等价：两侧都为空时直接返回（绝大多数区块走这条路径，零开销）。
	 */
	@Inject(method = "updateSectionInfo", at = @At("RETURN"), require = 0, remap = false)
	private void leafia$updateChunkSpanningTesrs(RenderSection section, BuiltRenderSectionData built,
												  CallbackInfoReturnable<Boolean> cir) {
		try {
			TileEntity[] before = built instanceof IExtraExtentsHolder holder
					? holder.hbm$getChunkSpanningTesrs()
					: IExtraExtentsHolder.EMPTY_TE_ARR;
			BuiltRenderSectionData current = section == null ? null : section.getBuiltContext();
			TileEntity[] after = current instanceof IExtraExtentsHolder holder2
					? holder2.hbm$getChunkSpanningTesrs()
					: IExtraExtentsHolder.EMPTY_TE_ARR;
			if (before.length == 0 && after.length == 0)
				return;
			ChunkSpanningTesrHelper.updateChunkSpanningTesrs(before, after);
		} catch (Throwable ignored) {
			// 渲染线程里宁可丢一次登记也不要抛
		}
	}

	/** 渲染器销毁（换维度/退出世界）时清空登记表，避免持有失效的 TileEntity。 */
	@Inject(method = "destroy", at = @At("HEAD"), require = 0, remap = false)
	private void leafia$clearChunkSpanningTesrs(CallbackInfo ci) {
		try {
			ChunkSpanningTesrHelper.clear();
		} catch (Throwable ignored) {
		}
	}
}

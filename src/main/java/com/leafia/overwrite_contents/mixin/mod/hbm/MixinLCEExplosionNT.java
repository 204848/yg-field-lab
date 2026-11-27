// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.custom_hbm.explosion.LCEExplosionNT;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Iterator;
import java.util.List;

/**
 * {@link LCEExplosionNT}（{@code com.custom_hbm.explosion.LCEExplosionNT}）的护盾防护。
 * <p>
 * 为什么必须单独处理这一类：它 <b>不是</b> {@code com.hbm.explosion.ExplosionNT} 的子类，而是
 * {@code extends net.minecraft.world.Explosion}（源码第 48 行），所以既不吃
 * {@code MixinExplosionNT}（拦 {@code ExplosionNT.doExplosionB}）的 {@code @Redirect}，
 * 也<b>不会</b>把方块挂到原版 {@code Explosion.affectedBlockPositions} 上——
 * 它用自己的 {@code affectedBlockPositions} 字段（源码第 68 行）。
 * <p>
 * 它是 DFC 的主力爆炸类：{@code MixinTileEntityCore} 里 DFC 过载/坍塌/脉冲全部走
 * {@code new LCEExplosionNT(...).explode()}；本体的 {@code ExplosionNT} 包装的也不是它。
 * 也就是说，不加这个 mixin，DFC 那一发 150/波次 的爆炸对护盾是完全透明的。
 * <p>
 * 注入点选择：不去逐条 {@code @Redirect} {@code onBlockExploded}/{@code setBlockState}/
 * {@code dropBlockAsItemWithChance}/{@code setBlockToAir}（{@code doNTExplosionB} 里有 20+ 处，
 * 而且"方块保住了但 FIRE/BALEFIRE/DIGAMMA 分支又把它覆盖成灰烬"这种组合要一个个堵），
 * 而是在 {@code doNTExplosionB} 的 HEAD 直接把护盾覆盖的坐标从
 * {@code affectedBlockPositions} / {@code fallBlocks} 里摘掉——后面的所有循环（破坏、掉落、
 * DIGAMMA 灰烬、LAVA_V、点燃、DFC_FALL 下坠）自然全部看不到这些坐标，一处注入全流程生效。
 * <p>
 * 实体伤害不需要在这里管：{@code doNTExplosionA} 在 {@code !has(NOHURT)} 分支里会调
 * {@code ForgeEventFactory.onExplosionDetonate}（源码第 239 行），
 * {@link com.leafia.contents.machines.forcefield.core.ForceFieldProtection#onExplosionDetonate}
 * 已经会把护盾内的实体从那个列表里剔除。
 * <p>
 * remap 说明：{@code LCEExplosionNT} 与 {@code doNTExplosionB} 都是<b>模组自有</b>成员
 * （jar 里就是这个名字，见 {@code modules/lgpl-code/.../LCEExplosionNT.java}），
 * 所以 {@code @Mixin(remap = false)} + {@code @Inject(remap = false)}，不做任何映射。
 */
@Mixin(value = LCEExplosionNT.class, remap = false)
public class MixinLCEExplosionNT {

	@Shadow(remap = false)
	private World worldObj;

	/** 源码第 68 行：{@code public final List<BlockPos> affectedBlockPositions;} */
	@Shadow(remap = false)
	@Final
	public List<BlockPos> affectedBlockPositions;

	/** 源码第 72 行：{@code public List<BlockPos> fallBlocks;}（只有 DFC_FALL 属性才非 null） */
	@Shadow(remap = false)
	public List<BlockPos> fallBlocks;

	/**
	 * 注入点：{@code doNTExplosionB()} 的 HEAD（模组自有方法名，jar 原名，{@code remap = false}）。
	 * <p>
	 * 客户端也会调这个方法（{@code ExplosionNTSyncPacket.decode} 里回放），所以第一行就把
	 * {@code isRemote} 挡掉——客户端不登记护盾，跑过滤既没意义也白花性能。
	 * <p>
	 * 每摘掉一个坐标按 {@code cost = 1.0} 扣护盾能量：DFC 一发 150 当量的爆炸能把一个小护盾直接抽干，
	 * 抽干后剩下的坐标照常被炸掉，符合"能量预算制地形防护"的设计（同 {@code MixinExplosionNT}）。
	 */
	@Inject(method = "doNTExplosionB", at = @At("HEAD"), remap = false, require = 1)
	private void leafia$shieldFilterBlocks(CallbackInfo ci) {
		if (worldObj == null || worldObj.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(worldObj))
			return;

		int blocked = leafia$strip(affectedBlockPositions, 1.0D);
		// fallBlocks 里的坐标是"要被挖空变成下坠方块"的位置，和上面那批往往重叠，
		// 能量已经在上一步扣过，所以这里用 cost = 0（只做"护盾里还有能量吗"的判定，不重复计费）。
		if (fallBlocks != null && !fallBlocks.isEmpty())
			leafia$strip(fallBlocks, 0.0D);

		if (blocked > 0)
			ForceFieldCore.LOG.debug("[LeafiaShield] LCE explosion blocked {} positions", blocked);
	}

	/**
	 * 原地剔除被护盾覆盖的坐标。
	 * <p>
	 * 列表可能来自外部（{@code affectedBlockPositions} 是构造器塞进来的引用，客户端回放时甚至是
	 * {@code Lists.newArrayList()}），因此对不可变列表做兜底，不让它把爆炸流程整个抛崩。
	 *
	 * @return 剔除的坐标数
	 */
	@Unique
	private int leafia$strip(List<BlockPos> list, double cost) {
		if (list == null || list.isEmpty())
			return 0;
		int removed = 0;
		try {
			for (Iterator<BlockPos> it = list.iterator(); it.hasNext(); ) {
				BlockPos pos = it.next();
				if (pos == null)
					continue;
				if (ForceFieldCore.tryProtect(worldObj, pos, cost)) {
					it.remove();
					removed++;
				}
			}
		} catch (UnsupportedOperationException e) {
			ForceFieldCore.LOG.debug("[LeafiaShield] LCE affected position list is immutable, skipped filtering");
		}
		return removed;
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionNukeRayBatched;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import com.leafia.overwrite_contents.interfaces.IMixinExplosionRay;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.BitSet;

/**
 * {@link ExplosionNukeRayBatched} 的挖块入口：护盾保护 + 最低高度统计。
 * <p>
 * <b>全部签名以 2.6.1.0 jar 的 javap 为准（不是源码树）</b>：
 * <ul>
 *   <li>{@code destructionTick(int)} 只是"循环调用 processChunkBlocks"的壳子，里头一次写方块都没有；</li>
 *   <li>真正的挖块点是 {@code processChunkBlocks(long,int)} 里唯一一次
 *       {@code World.func_175698_g(BlockPos)Z}，即 {@code World.setBlockToAir(BlockPos)}；</li>
 *   <li>该类<b>没有</b> LocalVariableTable（{@code javap -l} 为空），所以原先
 *       {@code @Local(name = "pos")} 那种写法在本 jar 上拿不到局部变量；这里改用 {@code @Redirect}，
 *       位置直接由调用实参给出，不依赖 LVT、也不猜槽位。</li>
 * </ul>
 */
@Mixin(value = ExplosionNukeRayBatched.class)
public class MixinExplosionNukeRayBatched implements IMixinExplosionRay {

	/** 当前正在处理的区块位图（jar 里是包级私有字段 {@code hitArray}）。 */
	@Shadow(remap = false) BitSet hitArray;
	/** 是否需要换到下一个区块（jar 里是包级私有字段 {@code needsNewHitArray}）。 */
	@Shadow(remap = false) boolean needsNewHitArray;

	@Unique
	int lowestHeight = Integer.MAX_VALUE;

	@Override
	public int leafia$getLowestHeight() {
		return lowestHeight;
	}

	/**
	 * 注入点：{@code processChunkBlocks(long,int)} 内 {@code World.setBlockToAir(BlockPos)}。
	 * <p>
	 * 理由：
	 * <ol>
	 *   <li>这是该实现里唯一的方块移除点，堵住它等于整发核弹在护盾内一个方块都挖不掉；</li>
	 *   <li>{@code @Redirect} 能拿到接收者 {@code world} 与实参 {@code pos}，还能直接决定返回值
	 *       （本体对这一行 {@code pop} 掉返回值，所以返回 false 没有任何副作用）；</li>
	 *   <li>不能用"@Inject 到 INVOKE + ci.cancel()"的方案：cancel 会中断整个 {@code processChunkBlocks}，
	 *       而外层 {@code destructionTick} 是 {@code while (未到时间预算) processChunkBlocks(...)} 死循环，
	 *       一旦每个方块都被挡，就会把整帧预算烧空（每 tick 空转到 deadline）。</li>
	 * </ol>
	 * 性能：先 {@link ShieldRegistry#hasAnyShield(World)} 早退，无护盾时只多一次 map 查询。
	 */
	@Redirect(method = "processChunkBlocks",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockToAir(Lnet/minecraft/util/math/BlockPos;)Z", remap = true),
			require = 1, remap = false)
	private boolean leafia$shieldGuard(World world, BlockPos pos) {
		// 注意：重定向的是实例方法调用，handler 必须是实例方法（不能 static），
		// 否则 Mixin 会在应用期直接报 "handler must not be static"。
		if (com.leafia.contents.machines.forcefield.core.ForceFieldCore.tryProtect(world, pos, 2.0D)) {
			com.leafia.contents.machines.forcefield.core.ForceFieldCore.creditShield(world,
					pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 1D);
			return false;
		}
		return world.setBlockToAir(pos);
	}

	/**
	 * 注入点：{@code processChunkBlocks(long,int)} HEAD。
	 * <p>
	 * 理由：原实现靠 {@code @Local(name = "pos")} 在每个 INVOKE 前记一次 y，但本 jar 没有 LVT，
	 * 那条注入根本无法解析（且它和上面的 {@code @Redirect} 抢同一个指令，两者不能共存）。
	 * 这里改成在 HEAD 一次性算出"本区块位图里剩余方块的最低 y"：
	 * 位图编码为 {@code y = 255 - (bit >> 8)}（与 jar 里 {@code sipush 255 / ishr 8} 一致），
	 * 因此 {@code 255 - ((hitArray.length() - 1) >> 8)} 就是该区块当前最低剩余层。
	 * 由于外层会跨 tick 反复调用并取最小值，累积结果与原实现等价。
	 */
	@Inject(method = "processChunkBlocks", at = @At("HEAD"), remap = false, require = 1)
	private void leafia$trackLowestHeight(long start, int time, CallbackInfo ci) {
		if (needsNewHitArray || hitArray == null)
			return; // 还没切到有效位图，下一轮再统计
		int length = hitArray.length();
		if (length <= 0)
			return;
		int lowest = 255 - ((length - 1) >> 8);
		if (lowest < lowestHeight)
			lowestHeight = lowest;
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.ExplosionNukeGeneric;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@link ExplosionNukeGeneric} 的护盾防护——SA 系（Solinium / Balefire / Fleija / Tom / 废土）地形破坏的主闸门。
 * <p>
 * 为什么是这一层：javap 确认 {@code ExplosionSolinium.breakColumn} <b>自己不改方块</b>，
 * 它把每个格子的处理整个外包给 {@code ExplosionNukeGeneric.solinium(World, BlockPos)}；
 * 同理 SA 全家（挖坑 / 汽化 / 废土化 / 无镪废土化）都是"每格子调一次一个静态小函数"的结构：
 * <pre>
 *   destruction   (World, BlockPos) -> int    普通破坏（不产生废土）
 *   vaporDest     (World, BlockPos) -> int    汽化
 *   wasteDest     (World, BlockPos) -> void   废土化（带镪）
 *   wasteDestNoSchrab (World, BlockPos) -> void 废土化（不带镪）
 *   solinium      (World, BlockPos) -> void   Solinium 弹的方块转化
 * </pre>
 * 所以只要在这 5 个函数的 HEAD 上做"护盾覆盖就整格跳过"，SA 系的地形破坏就被一次性堵住，
 * 不用去每个 {@code breakColumn} 里逐个 {@code @Redirect}。
 * <p>
 * 与已有 {@code MixinExplosionNukeGeneric} 的关系：那个 mixin 也在 {@code solinium} 上注入，
 * 但注的是 {@code getMaterial()} 的 INVOKE 点（用于废土→泥土之类的方块替换），
 * 这里是 HEAD 整格取消，两者不冲突（HEAD 先执行；护盾外仍然照常走它的替换逻辑）。
 * <p>
 * remap 说明：{@code ExplosionNukeGeneric} 和这 5 个方法名都是<b>模组自有</b>成员（jar 里就是原名），
 * 一律 {@code remap = false}，不做映射。
 */
@Mixin(value = ExplosionNukeGeneric.class, remap = false)
public class MixinExplosionNukeGenericShield {

	/** 普通破坏：每格 {@code cost = 1.0}。 */
	@Inject(method = "destruction", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardDestruction(World world, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
		if (leafia$blocked(world, pos))
			cir.setReturnValue(0);
	}

	/** 汽化：每格 {@code cost = 1.0}。 */
	@Inject(method = "vaporDest", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardVaporDest(World world, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
		if (leafia$blocked(world, pos))
			cir.setReturnValue(0);
	}

	/** 废土化（带镪）：每格 {@code cost = 1.0}。 */
	@Inject(method = "wasteDest", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardWasteDest(World world, BlockPos pos, CallbackInfo ci) {
		if (leafia$blocked(world, pos))
			ci.cancel();
	}

	/** 废土化（不带镪）：每格 {@code cost = 1.0}。 */
	@Inject(method = "wasteDestNoSchrab", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardWasteDestNoSchrab(World world, BlockPos pos, CallbackInfo ci) {
		if (leafia$blocked(world, pos))
			ci.cancel();
	}

	/**
	 * Solinium 方块转化：每格 {@code cost = 1.0}。
	 * <p>
	 * 这是 SA Solinium 弹（{@code ExplosionSolinium.breakColumn} → 这里）的唯一落点，
	 * 也是 {@code EntityCloudSolinium} 落地后啃地形的落点。
	 */
	@Inject(method = "solinium", at = @At("HEAD"), remap = false, require = 1, cancellable = true)
	private static void leafia$guardSolinium(World world, BlockPos pos, CallbackInfo ci) {
		if (leafia$blocked(world, pos))
			ci.cancel();
	}

	/**
	 * 统一的"这一格是否被护盾挡住"判定。
	 * <p>
	 * 早退顺序刻意是 {@code hasAnyShield} → {@code tryProtect}：
	 * 没有护盾时（绝大多数世界）这里只有一次 {@code ConcurrentHashMap} 查询，
	 * 而 {@code destruction/vaporDest} 是每格调一次的热路径。
	 */
	@org.spongepowered.asm.mixin.Unique
	private static boolean leafia$blocked(World world, BlockPos pos) {
		if (world == null || world.isRemote || pos == null)
			return false;
		if (!ShieldRegistry.hasAnyShield(world))
			return false;
		return ForceFieldCore.tryProtect(world, pos, 1.0D);
	}
}

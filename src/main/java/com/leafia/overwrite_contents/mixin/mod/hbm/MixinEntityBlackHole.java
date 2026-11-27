// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.effect.EntityBlackHole;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ForceFieldProtection;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

/**
 * 黑洞（{@code com.hbm.entity.effect.EntityBlackHole}）的护盾防护。
 * <p>
 * javap 确认（{@code jarapi.ps1 com.hbm.entity.effect.EntityBlackHole}，jar = NTM-CE-1.2.2-2.6.1.0）：
 * 整个黑洞只有 {@code onUpdate}（jar 名 {@code func_70071_h_}）一个方法干活，里面依次是：
 * <ul>
 *   <li>{@code offset 248}：{@code World.setBlockState(pos, air)} —— 把沿途方块清成空气（地形破坏）；</li>
 *   <li>{@code offset 349}：{@code World.spawnEntity(EntityRubble)} —— 把被吃掉的方块变成碎块实体；</li>
 *   <li>{@code offset 437}：{@code World.getEntitiesWithinAABBExcludingEntity(null, aabb)} ——
 *       <b>黑洞唯一的实体来源</b>，之后 {@code offset 576} 非生物 {@code setDead()}、
 *       {@code offset 828} {@code attackEntityFrom(ModDamageSource.blackhole, 1000F)} 都作用在这个列表上；</li>
 *   <li>{@code offset 920}：{@code World.newExplosion(...5F)} —— 吃掉反物质弹丸/火焰小马时的小爆炸，
 *       走原版 {@code Explosion} 会发 {@code ExplosionEvent.Detonate}，已被
 *       {@link ForceFieldProtection#onExplosionDetonate} 覆盖，这里不重复拦。</li>
 * </ul>
 * <p>
 * 关键取舍：黑洞的<b>吸引</b>是直接写 {@code entity.motionX/Y/Z} 字段（{@code putfield}），字段写入没法用
 * {@code @Redirect} 拦，也没有 {@code LivingHurtEvent} 之外的钩子。所以这里不逐点硬拦，而是把
 * {@code getEntitiesWithinAABBExcludingEntity} 的返回值过滤一遍——护盾内的实体根本不进那个循环，
 * 吸引 / 1000 点伤害 / {@code setDead()} 三件事同时消失，一次注入解决。
 * <p>
 * remap 说明：{@code @Mixin(remap = false)} 表示"模组类名/模组方法名不要被映射"（本体类不在映射表里）；
 * 而 {@code @At} 里的 {@code World.getEntitiesWithinAABBExcludingEntity}、{@code setBlockState}、
 * {@code spawnEntity} 都是 <b>MC 成员</b>，生产环境是 SRG 名，所以这三处显式写 {@code remap = true} 走 refmap。
 * 方法选择器 {@code onUpdate} 同理是 MC 覆写方法（jar 里的 {@code func_70071_h_}），也走 {@code remap = true}。
 */
@Mixin(value = EntityBlackHole.class, remap = false)
public class MixinEntityBlackHole {

	/**
	 * 注入点：{@code onUpdate} 里的 {@code World.getEntitiesWithinAABBExcludingEntity(Entity, AxisAlignedBB)}。
	 * <p>
	 * 期望命中 1 次（javap 确认整个方法只有 offset 437 这一处）。返回值被替换成过滤后的列表，
	 * 护盾内的实体不参与吸引、不会被 1000 点黑洞伤害打死、非生物也不会被 {@code setDead()}。
	 */
	@Redirect(method = "onUpdate",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getEntitiesWithinAABBExcludingEntity(Lnet/minecraft/entity/Entity;Lnet/minecraft/util/math/AxisAlignedBB;)Ljava/util/List;", remap = true),
			remap = true, require = 1)
	private List<Entity> leafia$filterProtectedFromPull(World world, Entity self, AxisAlignedBB box) {
		List<Entity> list = world.getEntitiesWithinAABBExcludingEntity(self, box);
		return ForceFieldProtection.filteredEntities(world, list);
	}

	/**
	 * 注入点：{@code onUpdate} 里的 {@code World.setBlockState(BlockPos, IBlockState)}（jar 名 {@code func_175656_a}）。
	 * <p>
	 * 期望命中 2 次（javap：offset 248 = 可替换方块先清成空气，offset 364 = 生成碎块后再清一次），
	 * 所以 {@code require = 2}。每一处都按 {@code cost = 1.0} 记到护盾能量上：
	 * 护盾能量耗尽后黑洞照样能啃穿地形，这是刻意保留的"限时防护"语义。
	 */
	@Redirect(method = "onUpdate",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;)Z", remap = true),
			remap = true, require = 2)
	private boolean leafia$guardBlackHoleTerrain(World world, BlockPos pos, IBlockState state) {
		if (ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.setBlockState(pos, state);
	}

	/**
	 * 注入点：{@code onUpdate} 里的 {@code World.spawnEntity(Entity)}（jar 名 {@code func_72838_d}）。
	 * <p>
	 * 期望命中 2 次（javap：offset 349 方块→碎块实体，offset 650 下坠方块→碎块实体），{@code require = 2}。
	 * <p>
	 * 为什么也要拦：本体是"先生成碎块实体、再把原方块清成空气"。只拦 {@code setBlockState} 而不管碎块，
	 * 护盾里就会凭空多出一堆 {@code EntityRubble}（视觉碎片，也是实体数炸弹）。
	 * 这里用 {@code cost = 0}：碎块生成不额外扣能量（能量已经在方块那一步扣过了），
	 * 只要护盾里还有能量就一起挡掉，保持"要么整块保住、要么整块被吃掉"的一致性。
	 */
	@Redirect(method = "onUpdate",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;spawnEntity(Lnet/minecraft/entity/Entity;)Z", remap = true),
			remap = true, require = 2)
	private boolean leafia$guardBlackHoleRubble(World world, Entity entity) {
		BlockPos pos = new BlockPos(entity.posX, entity.posY, entity.posZ);
		if (ForceFieldCore.tryProtect(world, pos, 0.0D))
			return false;
		return world.spawnEntity(entity);
	}
}

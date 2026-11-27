// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.projectile.EntitySiegeLaser;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link EntitySiegeLaser}（攻城激光 / 区域火力支援的激光弹）的护盾防护。
 * <p>
 * javap 确认：命中判定在 {@code onImpact(RayTraceResult)}（jar 名 {@code func_70184_a}），
 * 里面除了对实体 {@code attackEntityFrom}（已被 {@code LivingHurtEvent}/{@code LivingAttackEvent} 覆盖）
 * 之外，还有两处<b>裸的地形写入</b>，都不经 Forge 事件、也不经任何 {@code Explosion*} 类：
 * <pre>
 *   offset 247  World.setBlockState(BlockPos, IBlockState)   jar 名 func_175656_a
 *   offset 275  World.destroyBlock(BlockPos, boolean)         jar 名 func_175655_b
 * </pre>
 * 这就是"能量武器打穿护盾地形"的直接来源，所以两处都 {@code @Redirect}（各 {@code require = 1}）。
 * <p>
 * 实体伤害不需要在这里拦：{@code attackEntityFrom} 会正常发
 * {@code LivingAttackEvent}/{@code LivingHurtEvent}，护盾够强时整击被取消，
 * 否则按 {@code ShieldRegistry.damageMultiplier} 削伤——和普通爆炸口径一致。
 * <p>
 * remap 说明：方法选择器 {@code onImpact} 是 MC 覆写方法（jar 里是 {@code func_70184_a}），
 * 所以 {@code remap = true} 让 refmap 把 MCP 名映射成 SRG；{@code @At} 里的
 * {@code World.setBlockState/destroyBlock} 同样是 MC 成员（{@code func_175656_a}/{@code func_175655_b}），
 * 同样 {@code remap = true}。类本身是模组类 → {@code @Mixin(remap = false)}。
 */
@Mixin(value = EntitySiegeLaser.class, remap = false)
public class MixinEntitySiegeLaserShield {

	/** 注入点：{@code onImpact} 里的 {@code World.setBlockState(BlockPos, IBlockState)}，期望命中 1 次。 */
	@Redirect(method = "onImpact",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;)Z", remap = true),
			remap = true, require = 1)
	private boolean leafia$guardSiegeLaserState(World world, BlockPos pos, IBlockState state) {
		if (world == null)
			return false;
		if (!world.isRemote && ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.setBlockState(pos, state);
	}

	/** 注入点：{@code onImpact} 里的 {@code World.destroyBlock(BlockPos, boolean)}，期望命中 1 次。 */
	@Redirect(method = "onImpact",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;destroyBlock(Lnet/minecraft/util/math/BlockPos;Z)Z", remap = true),
			remap = true, require = 1)
	private boolean leafia$guardSiegeLaserDestroy(World world, BlockPos pos, boolean dropBlock) {
		if (world == null)
			return false;
		if (!world.isRemote && ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.destroyBlock(pos, dropBlock);
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.entity.projectile.EntityBulletBaseNT;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link EntityBulletBaseNT} 的护盾防护——能量枪 / 激光枪 / 爆破弹的<b>弹道落点地形破坏</b>。
 * <p>
 * 为什么是这里：本体的枪械/能量武器伤害都走
 * {@code EntityDamageUtil.attackEntityFromNT/attackEntityFromIgnoreIFrame}
 * （javap 确认两者内部都是 {@code EntityLivingBase.attackEntityFrom}），
 * 所以<b>实体</b>那一侧已经被 {@code LivingHurtEvent}（削伤）和 {@code LivingAttackEvent}（整击取消）覆盖，
 * 不需要额外注入。
 * <p>
 * 真正漏的是<b>方块</b>：{@code onBlockImpact(int,int,int,int)} 里有两处裸写入
 * （javap 确认，javac 的 {@code onBlockImpact} 是模组自有私有方法，方法体约 1500 字节码 offset）：
 * <pre>
 *   offset 203   World.setBlockState(BlockPos, IBlockState)  jar 名 func_175656_a
 *   offset 1480  World.destroyBlock(BlockPos, boolean)        jar 名 func_175655_b
 * </pre>
 * 这两处对应"弹头在方块上炸开"的实现（挖坑 / 放火），走不到任何 {@code ExplosionEvent}，
 * 所以护盾内必须自己堵。各 {@code require = 1}。
 * <p>
 * remap 说明：方法选择器 {@code onBlockImpact} 是模组自有方法（不是 MC 覆写，jar 里就是这个拼写）
 * → {@code remap = false}；{@code @At} 里的 {@code World.setBlockState/destroyBlock} 是 MC 成员
 * （{@code func_175656_a}/{@code func_175655_b}）→ 这两处 {@code remap = true}。
 */
@Mixin(value = EntityBulletBaseNT.class, remap = false)
public class MixinEntityBulletBaseNTShield {

	/** 注入点：{@code onBlockImpact} 里的 {@code World.setBlockState(BlockPos, IBlockState)}，期望命中 1 次。 */
	@Redirect(method = "onBlockImpact",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;)Z", remap = true),
			remap = false, require = 1)
	private boolean leafia$guardBulletBlockState(World world, BlockPos pos, IBlockState state) {
		if (world == null)
			return false;
		if (!world.isRemote && ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.setBlockState(pos, state);
	}

	/** 注入点：{@code onBlockImpact} 里的 {@code World.destroyBlock(BlockPos, boolean)}，期望命中 1 次。 */
	@Redirect(method = "onBlockImpact",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;destroyBlock(Lnet/minecraft/util/math/BlockPos;Z)Z", remap = true),
			remap = false, require = 1)
	private boolean leafia$guardBulletDestroyBlock(World world, BlockPos pos, boolean dropBlock) {
		if (world == null)
			return false;
		if (!world.isRemote && ShieldRegistry.hasAnyShield(world) && ForceFieldCore.tryProtect(world, pos, 1.0D))
			return false;
		return world.destroyBlock(pos, dropBlock);
	}
}

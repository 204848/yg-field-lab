// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.explosion.vanillant.standard.BlockProcessorStandard;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Explosion;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link BlockProcessorStandard}（{@code ExplosionVNT} 系的方块处理器）的护盾保护。
 * <p>
 * 为什么需要单独处理：{@code ExplosionVNT} <b>不是</b> {@code net.minecraft.world.Explosion} 的子类，
 * 它<b>完全不发</b> {@code ForgeEventFactory.onExplosionDetonate}（已用 javap 确认：整个类里没有
 * 该调用点），所以任务 B 的 {@code ExplosionEvent.Detonate} 事件根本碰不到它；它的方块破坏全部发生在
 * {@code BlockProcessorStandard.process(...)} 里。
 * <p>
 * 该类里没有 {@code World.setBlockToAir/setBlockState} 通路（javap 确认），只有
 * {@code Block.onBlockExploded} 与 {@code Block.dropBlockAsItemWithChance} 两个调用点，两个都堵住即可。
 */
@Mixin(value = BlockProcessorStandard.class, remap = false)
public class MixinBlockProcessorStandard {

	/**
	 * 注入点：{@code process} 里的 {@code Block.onBlockExploded(World, BlockPos, Explosion)}。
	 * 理由：本体就是靠这一次调用把方块抹掉；跳过即等于"这个方块没被炸到"。
	 */
	@Redirect(method = "process",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;onBlockExploded(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/world/Explosion;)V", remap = false),
			remap = false, require = 1)
	private void leafia$skipProtectedBlock(Block block, World world, BlockPos pos, Explosion explosion) {
		if (ForceFieldCore.tryProtect(world, pos, 1.0D)) {
			return;
		}
		block.onBlockExploded(world, pos, explosion);
	}

	/**
	 * 注入点：{@code process} 里的 {@code Block.dropBlockAsItemWithChance(...)}。
	 * 理由：掉落发生在破坏之前，只堵破坏不堵掉落会让护盾内凭空刷物品。
	 */
	@Redirect(method = "process",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;dropBlockAsItemWithChance(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;FI)V", remap = true),
			remap = false, require = 1)
	private void leafia$skipProtectedDrops(Block block, World world, BlockPos pos, IBlockState state, float chance, int fortune) {
		if (ForceFieldCore.tryProtect(world, pos, 1.0D))
			return;
		block.dropBlockAsItemWithChance(world, pos, state, chance, fortune);
	}
}

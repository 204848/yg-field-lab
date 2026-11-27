// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

import com.hbm.items.ModItems;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 力场附属的核心杂项：
 * <ul>
 *   <li>{@link #applyTweaks()}：把两个升级件的堆叠上限从 16 提到 64（需在 {@code AddonBase} 的
 *       初始化流程里由主类调用一次，本类不会自己触发）；</li>
 *   <li>{@link #creditShield}：把一次被挡下的爆炸/光束能量记到真正覆盖该点的那个力场 TE 上，
 *       供 GUI / OpenComputers / 控制面板读数。</li>
 * </ul>
 */
public final class ForceFieldCore {

	public static final Logger LOG = LogManager.getLogger("LeafiaShield");

	private ForceFieldCore() {
	}

	/**
	 * 升级件堆叠 64。<b>不要在静态初始化里调用</b>——{@link ModItems} 的字段需要本体先完成注册，
	 * 请在 {@code AddonBase#preInit} / {@code #init} 里显式调一次。
	 * 全程 try/catch：本体若改名或改类型，这里只会打一条警告，不会拖垮加载。
	 */
	public static void applyTweaks() {
		try {
			ModItems.upgrade_radius.setMaxStackSize(64);
		} catch (Throwable t) {
			LOG.warn("[LeafiaShield] failed to raise upgrade_radius stack size: {}", t.toString());
		}
		try {
			ModItems.upgrade_health.setMaxStackSize(64);
		} catch (Throwable t) {
			LOG.warn("[LeafiaShield] failed to raise upgrade_health stack size: {}", t.toString());
		}
	}

	/**
	 * 把能量记到覆盖 (x,y,z) 的最强护盾上。客户端与无护盾时直接跳过。
	 */
	public static void creditShield(World world, double x, double y, double z, double energy) {
		if (world == null || world.isRemote || energy <= 0D)
			return;
		creditShield(world, ShieldRegistry.strongestAt(world, x, y, z), energy);
	}

	/**
	 * 把能量记到指定护盾上（{@code shield} 为 null 时什么都做）。
	 */
	public static void creditShield(World world, ShieldRegistry.Shield shield, double energy) {
		if (world == null || world.isRemote || shield == null || energy <= 0D)
			return;
		TileEntity te = world.getTileEntity(shield.pos);
		if (te instanceof IForceFieldControl) {
			try {
				((IForceFieldControl) te).leafia$onIntercept(energy);
			} catch (Throwable t) {
				LOG.debug("[LeafiaShield] shield credit failed at {}: {}", shield.pos, t.toString());
			}
		}
	}

	/** 该点是否有生效护盾（供其它子系统做廉价判定，语义同 {@link ShieldRegistry#isProtected}）。 */
	public static boolean isProtected(World world, double x, double y, double z) {
		return ShieldRegistry.isProtected(world, x, y, z);
	}

	/**
	 * 地形防护的"按能量抵挡"入口。
	 * <p>
	 * 每挡下一个方块要花 {@code cost} 点护盾能量；能量不够就挡不住（方块照常被炸掉），
	 * 这样护盾不是无限盾——挨一发大当量核弹会被耗干，然后从缺口继续被破坏。
	 * <p>
	 * 服务端专用：客户端不登记护盾，这里会直接返回 false。
	 *
	 * @param world 世界
	 * @param pos   被保护判定点
	 * @param cost  本次要花的能量（普通爆炸 1.0，核爆射线 2.0）
	 * @return true = 挡住（调用方应跳过破坏/掉落）
	 */
	public static boolean tryProtect(World world, net.minecraft.util.math.BlockPos pos, double cost) {
		if (world == null || world.isRemote || pos == null)
			return false;
		if (!ShieldRegistry.hasAnyShield(world))
			return false;
		ShieldRegistry.Shield shield = ShieldRegistry.strongestAt(world,
				pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D);
		if (shield == null)
			return false;
		if (!shield.trySpend(cost))
			return false;
		creditShield(world, shield, cost);
		return true;
	}

	/** 供 GUI / OC / 调试读取：某点护盾剩余能量（没有护盾返回 -1）。 */
	public static double shieldEnergyAt(World world, double x, double y, double z) {
		ShieldRegistry.Shield shield = ShieldRegistry.strongestAt(world, x, y, z);
		return shield == null ? -1D : shield.getEnergy();
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全场护盾登记表。
 * <p>
 * 设计要点：
 * <ul>
 *   <li>每个维度一张 {@link ArrayList} 快照，读多写少，读的时候完全无锁（写时整体替换引用）；</li>
 *   <li>{@link #hasAnyShield(World)} 是给"热路径"用的极廉价早退：没有护盾时，
 *       爆炸/伤害拦截的开销只有一次 map 查询；</li>
 *   <li>护盾由 {@code TileEntityForceField} 每 tick 自行登记/注销（见 MixinTileEntityForceField），
 *       管理器只负责改参数。</li>
 * </ul>
 */
public final class ShieldRegistry {

	/** 一个生效中的球形护盾。 */
	public static final class Shield {
		public final int dim;
		public final BlockPos pos;
		/** 球心（可被控制器偏移，默认 = pos + 0.5）。 */
		public final double cx, cy, cz;
		public final double radius;
		public final double radiusSq;
		/** 强度倍率，1.0 = 基准；半径越小越高。爆炸吸收 = 强度。 */
		public final float strength;
		/** 护盾的能量预算：地形防护要花能量，花完就挡不住了。 */
		public final double capacity;
		private double energy;

		public Shield(int dim, BlockPos pos, double cx, double cy, double cz, double radius, float strength) {
			this.dim = dim;
			this.pos = pos.toImmutable();
			this.cx = cx;
			this.cy = cy;
			this.cz = cz;
			this.radius = radius;
			this.radiusSq = radius * radius;
			this.strength = strength;
			this.capacity = capacityFor(strength);
			this.energy = this.capacity;
		}

		/** 容量随强度线性增长：R=16 → 3000，R=4 → 10200，R=64 → 1200。 */
		public static double capacityFor(float strength) {
			return 600D + 2400D * Math.max(0.05F, strength);
		}

		public boolean contains(double x, double y, double z) {
			double dx = cx - x;
			double dy = cy - y;
			double dz = cz - z;
			return dx * dx + dy * dy + dz * dz <= radiusSq;
		}

		public boolean contains(BlockPos p) {
			return contains(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
		}

		/** 剩余能量（0..capacity）。 */
		public synchronized double getEnergy() {
			return energy;
		}

		public synchronized void setEnergy(double value) {
			this.energy = Math.max(0D, Math.min(capacity, value));
		}

		/** 尝试花掉一份能量；不够就返回 false（= 这次挡不住）。 */
		public synchronized boolean trySpend(double cost) {
			if (cost <= 0D)
				return energy > 0D;
			if (energy < cost)
				return false;
			energy -= cost;
			return true;
		}

		/** 每 tick 回充：约 250 tick 充满。 */
		public synchronized void regen(double ticks) {
			if (ticks <= 0D)
				return;
			energy = Math.min(capacity, energy + capacity * 0.004D * ticks);
		}
	}

	private static final Map<Integer, List<Shield>> SHIELDS = new ConcurrentHashMap<>();

	private ShieldRegistry() {
	}

	/** 登记/更新一个护盾（同一坐标覆盖）。 */
	/** 登记/更新一个护盾（球心 = 方块中心）。 */
	public static void register(int dim, BlockPos pos, double radius, float strength) {
		register(dim, pos, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, radius, strength);
	}

	/** 登记/更新一个护盾（球心可偏移）。同一方块坐标视为同一个护盾。 */
	public static void register(int dim, BlockPos pos, double cx, double cy, double cz, double radius, float strength) {
		if (radius <= 0)
			return;
		List<Shield> list = SHIELDS.computeIfAbsent(dim, k -> Collections.emptyList());
		List<Shield> copy = null;
		for (int i = 0; i < list.size(); i++) {
			Shield s = list.get(i);
			if (s.pos.equals(pos)) {
				boolean same = s.radius == radius && s.strength == strength
						&& Math.abs(s.cx - cx) < 1.0E-4D && Math.abs(s.cy - cy) < 1.0E-4D && Math.abs(s.cz - cz) < 1.0E-4D;
				if (same) {
					// 参数没变：不重建对象（保护已消耗的能量预算），顺便按 tick 回充。
					// 力场 TE 每 tick 调一次 register，所以这里就是"每秒 20 次"的回充节拍。
					s.regen(1D);
					return;
				}
				if (copy == null)
					copy = new ArrayList<>(list);
				Shield fresh = new Shield(dim, pos, cx, cy, cz, radius, strength);
				// 改半径/强度/位置时保留已有能量比例，避免调一下滑条就白送满能量
				double ratio = s.capacity <= 0D ? 1D : s.getEnergy() / s.capacity;
				fresh.setEnergy(fresh.capacity * Math.max(0D, Math.min(1D, ratio)));
				copy.set(i, fresh);
				SHIELDS.put(dim, Collections.unmodifiableList(copy));
				return;
			}
		}
		if (copy == null)
			copy = new ArrayList<>(list);
		copy.add(new Shield(dim, pos, cx, cy, cz, radius, strength));
		SHIELDS.put(dim, Collections.unmodifiableList(copy));
	}

	public static void unregister(int dim, BlockPos pos) {
		List<Shield> list = SHIELDS.get(dim);
		if (list == null || list.isEmpty())
			return;
		List<Shield> copy = null;
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i).pos.equals(pos)) {
				if (copy == null)
					copy = new ArrayList<>(list);
				copy.remove(i);
				break;
			}
		}
		if (copy != null)
			SHIELDS.put(dim, Collections.unmodifiableList(copy));
	}

	/** 换维度/卸载世界时清空该维度。 */
	public static void clearDimension(int dim) {
		SHIELDS.remove(dim);
	}

	public static void clearAll() {
		SHIELDS.clear();
	}

	public static List<Shield> getShields(int dim) {
		List<Shield> list = SHIELDS.get(dim);
		return list == null ? Collections.emptyList() : list;
	}

	/** 热路径早退：该维度有没有任何生效护盾。 */
	public static boolean hasAnyShield(World world) {
		if (world == null)
			return false;
		List<Shield> list = SHIELDS.get(world.provider.getDimension());
		return list != null && !list.isEmpty();
	}

	/** 该坐标是否被任意护盾覆盖。 */
	public static boolean isProtected(World world, BlockPos pos) {
		if (world == null)
			return false;
		List<Shield> list = SHIELDS.get(world.provider.getDimension());
		if (list == null || list.isEmpty())
			return false;
		for (Shield s : list) {
			if (s.contains(pos))
				return true;
		}
		return false;
	}

	public static boolean isProtected(World world, double x, double y, double z) {
		if (world == null)
			return false;
		List<Shield> list = SHIELDS.get(world.provider.getDimension());
		if (list == null || list.isEmpty())
			return false;
		for (Shield s : list) {
			if (s.contains(x, y, z))
				return true;
		}
		return false;
	}

	/**
	 * 伤害倍率：0 = 完全吸收，1 = 无保护。
	 * 取覆盖该点的最强护盾：strength 1.0 时吸收 60%，strength 4.0 时吸收 95%，strength 0.25 时吸收 30%。
	 */
	public static float damageMultiplier(World world, double x, double y, double z) {
		if (world == null)
			return 1F;
		List<Shield> list = SHIELDS.get(world.provider.getDimension());
		if (list == null || list.isEmpty())
			return 1F;
		float best = 0F;
		for (Shield s : list) {
			if (s.contains(x, y, z) && s.strength > best)
				best = s.strength;
		}
		if (best <= 0F)
			return 1F;
		// 60% 基准吸收，随强度提升，最高 97%
		float absorb = (float) Math.min(0.97, 0.60 * Math.sqrt(best));
		return 1F - absorb;
	}

	/** 覆盖该点的护盾（取最强的那个），没有则 null。 */
	public static Shield strongestAt(World world, double x, double y, double z) {
		if (world == null)
			return null;
		List<Shield> list = SHIELDS.get(world.provider.getDimension());
		if (list == null || list.isEmpty())
			return null;
		Shield best = null;
		for (Shield s : list) {
			if (s.contains(x, y, z) && (best == null || s.strength > best.strength))
				best = s;
		}
		return best;
	}

	public static int shieldCount() {
		int n = 0;
		for (List<Shield> l : SHIELDS.values())
			n += l.size();
		return n;
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

import net.minecraft.util.math.BlockPos;

/**
 * 力场（TileEntityForceField）的可控接口。由 MixinTileEntityForceField 在运行时注入实现。
 * <p>
 * 任何外部代码（力场管理器 GUI、OpenComputers 组件、控制面板 IControllable、护盾保护层）
 * 都应先 {@code instanceof IForceFieldControl} 再调用，绝不要直接强转 TileEntityForceField 的字段。
 */
public interface IForceFieldControl {

	/** 是否启用了自定义半径（不受升级件影响）。 */
	boolean leafia$hasCustomRadius();

	/** 自定义半径，单位格。未启用时返回 -1。 */
	float leafia$getCustomRadius();

	/**
	 * 设置自定义半径。
	 *
	 * @param radius 2..64 之间的半径；传 &lt;= 0 表示"跟随升级件"（恢复原版行为）
	 */
	void leafia$setCustomRadius(float radius);

	/** 当前实际生效的半径（自定义优先，否则 = 原版 16 + 16*升级件数）。 */
	float leafia$getEffectiveRadius();

	/** 当前护盾强度倍率：半径越小越强（1.0 = 原版满半径基准）。 */
	float leafia$getShieldStrength();

	/** 手动开关；null 表示跟随原版 isOn。 */
	Boolean leafia$getManualEnabled();

	void leafia$setManualEnabled(Boolean enabled);

	/** 当前绑定它的管理器坐标，未绑定为 null。 */
	BlockPos leafia$getManagerPos();

	void leafia$setManagerPos(BlockPos pos);

	/** 累计吸收的伤害（护盾吃下的爆炸/冲击/光束能量，用于 GUI 与 OC 显示）。 */
	double leafia$getAbsorbedDamage();

	/** 让护盾吸收一次伤害；返回 true 表示被完全吸收（不再传递）。 */
	boolean leafia$absorbDamage(double amount);

	/** 一次爆炸/冲击事件被护盾挡下时调用，用于"吸收"统计与视觉反馈。 */
	void leafia$onIntercept(double energy);

	/** 强制标记护盾脏数据（管理器改了参数后调用，让 TE 立刻重算）。 */
	void leafia$markShieldDirty();

	// ───────────────────────── 球心偏移（覆盖位置可搬） ─────────────────────────
	// 全部给默认实现：这样即使某个实现（例如老 mixin）还没跟上，也不会打断编译；
	// MixinTileEntityForceField 会覆写成真正读写 NBT 的版本。

	/** 球心相对方块中心的偏移（格，可为小数/负数）。 */
	default double leafia$getOffsetX() {
		return 0D;
	}

	default double leafia$getOffsetY() {
		return 0D;
	}

	default double leafia$getOffsetZ() {
		return 0D;
	}

	/** 设置球心偏移；实现方应 clamp 到合理范围（建议 ±64 格）并 markShieldDirty。 */
	default void leafia$setOffset(double x, double y, double z) {
	}

	/** 一键归零（球心回到方块中心）。 */
	default void leafia$resetOffset() {
		leafia$setOffset(0D, 0D, 0D);
	}

	/** 实际生效的球心世界坐标（= 方块中心 + 偏移）。 */
	default double leafia$getCenterX() {
		return 0D;
	}

	default double leafia$getCenterY() {
		return 0D;
	}

	default double leafia$getCenterZ() {
		return 0D;
	}
}

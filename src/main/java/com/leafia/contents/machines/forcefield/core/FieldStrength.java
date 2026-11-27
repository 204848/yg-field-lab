// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

/**
 * 力场数值中枢：半径 ↔ 强度 ↔ 承伤/能耗 的唯一权威公式。
 * <p>
 * 设计目标（用户需求）：<b>范围越小，防护强度越高</b>；范围拉大则变脆、变费电。
 * <pre>
 * strength = clamp(BASE_RADIUS / radius, MIN_STRENGTH, MAX_STRENGTH)
 * 吸收率    = min(MAX_ABSORB, ABSORB_BASE * sqrt(strength))
 * 承伤倍率  = 1 - 吸收率
 * 能耗系数  = POWER_BASE + POWER_SLOPE * strength
 * </pre>
 * 基准半径 {@link #BASE_RADIUS} = 16（原版无升级件时的半径），此时 strength = 1.0、吸收 60%。
 */
public final class FieldStrength {

	/** 基准半径：原版力场不加升级件时的半径。 */
	public static final float BASE_RADIUS = 16F;
	/** 半径可调范围（管理器滑条）。 */
	public static final float MIN_RADIUS = 2F;
	public static final float MAX_RADIUS = 64F;
	public static final float MIN_STRENGTH = 0.25F;
	public static final float MAX_STRENGTH = 4.0F;
	public static final double ABSORB_BASE = 0.60D;
	public static final double MAX_ABSORB = 0.97D;
	public static final float POWER_BASE = 0.6F;
	public static final float POWER_SLOPE = 0.4F;

	private FieldStrength() {
	}

	public static float clampRadius(float radius) {
		return Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, radius));
	}

	/** 半径 → 强度倍率。半径越小越强。 */
	public static float strengthFor(float radius) {
		if (radius <= 0F)
			return MIN_STRENGTH;
		float s = BASE_RADIUS / radius;
		return Math.max(MIN_STRENGTH, Math.min(MAX_STRENGTH, s));
	}

	/** 强度 → 伤害吸收比例（0..0.97）。 */
	public static double absorptionFor(float strength) {
		if (strength <= 0F)
			return 0D;
		return Math.min(MAX_ABSORB, ABSORB_BASE * Math.sqrt(strength));
	}

	/** 强度 → 承伤倍率（0.03..1）。 */
	public static float damageMultiplierFor(float strength) {
		return (float) (1D - absorptionFor(strength));
	}

	/** 强度 → 能耗系数。 */
	public static float powerFactorFor(float strength) {
		return POWER_BASE + POWER_SLOPE * strength;
	}

	/** 强度 → 回血/修复速度系数。 */
	public static float regenFactorFor(float strength) {
		return Math.max(0.25F, Math.min(4F, strength));
	}

	/** 半径 → 单 tick 掉血减免后的实际值。 */
	public static int mitigateDamage(int rawDamage, float strength) {
		if (rawDamage <= 0)
			return 0;
		int out = (int) Math.ceil(rawDamage / Math.max(MIN_STRENGTH, strength));
		return Math.max(1, out);
	}

	/** 给 GUI / OC / 文档用的一行摘要。 */
	public static String describe(float radius) {
		float s = strengthFor(radius);
		return String.format("R=%.1f  S=%.2f  absorb=%.1f%%  power=x%.2f", radius, s, absorptionFor(s) * 100D, powerFactorFor(s));
	}
}

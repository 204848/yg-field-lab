// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;

/**
 * 「力场控制器」物品的标记接口。
 * <p>
 * 存在的意义是让客户端渲染（3D 预览）与输入处理不必依赖具体物品类：
 * 只要玩家手里拿的物品实现了这个接口，就能取出它绑定的力场坐标。
 * 服务端与客户端都要能安全调用（客户端读的是物品 NBT 的同步副本）。
 */
public interface IFieldControllerItem {

	/** 绑定的力场方块坐标；未绑定返回 null。 */
	BlockPos leafia$getBoundField(ItemStack stack);

	/** 绑定的力场所在维度；未绑定返回 Integer.MIN_VALUE。 */
	int leafia$getBoundDim(ItemStack stack);

	/** 是否绑定着一个有效目标（客户端可用它快速早退）。 */
	default boolean leafia$isBound(ItemStack stack) {
		return leafia$getBoundField(stack) != null;
	}
}

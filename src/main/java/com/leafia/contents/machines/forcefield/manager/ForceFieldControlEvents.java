// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import com.hbm.inventory.control_panel.ControlEvent;

/**
 * 控制面板事件登记。
 * <p>
 * 控制面板的 {@code ControlEvent} 名字表在本体里是硬编码的：{@code NodeEventBroadcast} 调
 * {@code ControlEvent.newEvent(name)} 时找不到名字就会抛异常。原来这段登记挂在
 * {@code TileForceFieldManager} 的静态初始化里，方块版被换成物品版之后没有 TE 了，
 * 但"存档里的控制面板仍然可能引用这几个事件名"这件事没变，所以保留成独立工具类，
 * 由 {@code TEInit} 在 preInit 显式调一次（幂等）。
 */
public final class ForceFieldControlEvents {

	public static final String EVENT_SET_RADIUS = "ffm_set_radius";
	public static final String EVENT_SET_ENABLED = "ffm_set_enabled";
	public static final String EVENT_BIND = "ffm_bind";

	private static boolean registered = false;

	private ForceFieldControlEvents() {
	}

	/** 幂等：重复调用只会做一次登记。 */
	public static void registerControlEvents() {
		if (registered)
			return;
		registered = true;
		ControlEvent.register(new ControlEvent(EVENT_SET_RADIUS).setVar("radius", 16F));
		ControlEvent.register(new ControlEvent(EVENT_SET_ENABLED).setVar("enabled", true));
		ControlEvent.register(new ControlEvent(EVENT_BIND).setVar("x", 0F).setVar("y", 0F).setVar("z", 0F));
	}
}

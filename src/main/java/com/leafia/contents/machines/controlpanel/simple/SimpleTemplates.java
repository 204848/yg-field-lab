// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.controlpanel.simple;

import com.hbm.inventory.control_panel.Control;
import com.hbm.inventory.control_panel.ControlEvent;
import com.hbm.inventory.control_panel.controls.ControlType;
import com.hbm.inventory.control_panel.types.DataValue;
import com.hbm.inventory.control_panel.types.DataValue.DataType;
import com.leafia.contents.machines.controlpanel.simple.SimpleBinding.SimpleTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 控件类型 -> 可用显示目标 + 推荐模板 的规则表。
 * <p>
 * 权威数据是运行时的 {@code Control#vars}（那就是真正能写的变量），
 * 这张表只负责<b>排序</b>和<b>兜底</b>：把 value / isLit / text 这类常用目标排前面。
 */
public final class SimpleTemplates {

	private SimpleTemplates() {
	}

	/** 节点系统内部用的变量名，不能当成「显示目标」。 */
	private static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
			"from index", "to index", "tag", "receiver_id"
	));

	/** 数值型「开关类」目标，命中它们时推荐阈值开关模板。 */
	private static final Set<String> BOOLEANISH = new HashSet<>(Arrays.asList(
			"isLit", "isOn", "isPushed", "isCoverOpen"
	));

	/** 各控件类型的推荐顺序（匹配 ControlType#name）。 */
	private static final Map<String, List<String>> PREFERRED = new HashMap<>();

	private static void preferred(String typeName, String... vars) {
		PREFERRED.put(typeName, Arrays.asList(vars));
	}

	static {
		// 本体控件
		preferred("Button", "isPushed", "isLit");
		preferred("Switch", "isOn", "position");
		preferred("Slider", "value", "position");
		preferred("Knob", "value");
		preferred("Dial", "value");
		preferred("Display", "value", "text", "isLit");
		preferred("Indicator", "isLit", "red", "green", "blue");
		preferred("Meter", "value");
		preferred("Label", "isLit");
		// 附属控件
		preferred("Lever", "position");
		preferred("Graph", "minValue", "maxValue");
		preferred("RBMK Display", "value", "text");
	}

	/** 控件类型名，取不到就返回空串。 */
	public static String typeName(Control ctrl) {
		if (ctrl == null) return "";
		try {
			ControlType type = ctrl.getControlType();
			return type == null || type.name == null ? "" : type.name;
		} catch (Throwable t) {
			return "";
		}
	}

	/** 是否是图表控件（曲线记录模板只能给图表用）。 */
	public static boolean isGraphControl(Control ctrl) {
		return "Graph".equals(typeName(ctrl));
	}

	/** 界面上显示的控件名。 */
	public static String controlLabel(Control ctrl) {
		if (ctrl == null) return "?";
		try {
			if (ctrl.name != null && !ctrl.name.isEmpty()) return ctrl.name;
			if (ctrl.registryName != null && !ctrl.registryName.isEmpty()) return ctrl.registryName;
		} catch (Throwable ignored) {
		}
		return "?";
	}

	/** 变量能否作为显示目标：非内部变量，且是数值或字符串。 */
	private static boolean isWritable(Control ctrl, String var) {
		if (ctrl == null || var == null || var.isEmpty()) return false;
		if (RESERVED.contains(var)) return false;
		DataType type = targetType(ctrl, var);
		return type == DataType.NUMBER || type == DataType.STRING || type == DataType.GENERIC;
	}

	/** 目标变量类型；ENUM / COMPOSITE 会被排除在目标之外（写进去会让控件渲染崩）。 */
	public static DataType targetType(Control ctrl, String var) {
		if (ctrl == null || var == null || ctrl.vars == null) return DataType.GENERIC;
		DataValue value = ctrl.vars.get(var);
		if (value == null) return DataType.GENERIC;
		try {
			DataType type = value.getType();
			return type == null ? DataType.GENERIC : type;
		} catch (Throwable t) {
			return DataType.GENERIC;
		}
	}

	public static boolean isTextTarget(Control ctrl, String var) {
		return targetType(ctrl, var) == DataType.STRING;
	}

	/** 该控件所有可写的显示目标，常用变量排在前面。 */
	public static List<String> writableTargets(Control ctrl) {
		List<String> out = new ArrayList<>();
		if (ctrl == null || ctrl.vars == null) return out;

		List<String> preferred = PREFERRED.getOrDefault(typeName(ctrl), Collections.emptyList());
		for (String name : preferred) {
			if (isWritable(ctrl, name) && !out.contains(name)) out.add(name);
		}
		try {
			for (String name : ctrl.vars.keySet()) {
				if (isWritable(ctrl, name) && !out.contains(name)) out.add(name);
			}
		} catch (Throwable ignored) {
		}
		return out;
	}

	/** 按模板过滤后的目标列表（阈值开关只保留数值变量）。 */
	public static List<String> targetsFor(Control ctrl, SimpleTemplate template) {
		List<String> all = writableTargets(ctrl);
		if (template != SimpleTemplate.THRESHOLD) return all;
		List<String> filtered = new ArrayList<>();
		for (String name : all) {
			DataType type = targetType(ctrl, name);
			if (type == DataType.NUMBER || type == DataType.GENERIC) filtered.add(name);
		}
		return filtered.isEmpty() ? all : filtered;
	}

	/** 选好目标后推荐一个模板。 */
	public static SimpleTemplate recommend(Control ctrl, String var) {
		if (isGraphControl(ctrl)) return SimpleTemplate.GRAPH;
		if (isTextTarget(ctrl, var)) return SimpleTemplate.READONLY;
		if (var != null && BOOLEANISH.contains(var)) return SimpleTemplate.THRESHOLD;
		return SimpleTemplate.READONLY;
	}

	/** 这个控件能用的模板。 */
	public static List<SimpleTemplate> templatesFor(Control ctrl) {
		List<SimpleTemplate> out = new ArrayList<>();
		out.add(SimpleTemplate.READONLY);
		if (!isGraphControl(ctrl)) out.add(SimpleTemplate.THRESHOLD);
		if (isGraphControl(ctrl)) out.add(SimpleTemplate.GRAPH);
		out.add(SimpleTemplate.EVENT);
		return out;
	}

	/**
	 * 控件能收到的事件名。
	 * <p>
	 * 注意：{@code Control#getInEvents()} 默认返回 {@code Arrays.asList(...)}（定长不可变），
	 * 不要往里 add；tick 一定存在，所以默认事件固定用 tick。
	 */
	public static List<String> events(Control ctrl) {
		Set<String> out = new LinkedHashSet<>();
		if (ctrl != null) {
			try {
				List<String> in = ctrl.getInEvents();
				if (in != null) {
					for (String s : in) {
						if (s != null && !s.isEmpty()) out.add(s);
					}
				}
			} catch (Throwable ignored) {
			}
		}
		out.add("tick");
		List<String> list = new ArrayList<>(out);
		// tick 放最前面，方便界面第一个就显示它
		list.remove("tick");
		list.add(0, "tick");
		return list;
	}

	/** 默认事件：恒为 tick（按钮的 ctrl_press 由玩家自己用事件按钮切换）。 */
	public static String defaultEvent(Control ctrl) {
		return "tick";
	}

	/** 事件转发模板里可以广播的事件列表（至少一个，否则 NodeEventBroadcast 会越界）。 */
	public static List<ControlEvent> broadcastableEvents(Control ctrl) {
		Set<String> names = new LinkedHashSet<>();
		if (ctrl != null) {
			try {
				List<String> outs = ctrl.getOutEvents();
				if (outs != null) {
					for (String s : outs) {
						if (s != null && !s.isEmpty()) names.add(s);
					}
				}
			} catch (Throwable ignored) {
			}
			try {
				List<String> ins = ctrl.getInEvents();
				if (ins != null) {
					for (String s : ins) {
						if (s != null && !s.isEmpty()) names.add(s);
					}
				}
			} catch (Throwable ignored) {
			}
		}
		names.add("ctrl_press");
		List<ControlEvent> out = new ArrayList<>();
		for (String name : names) {
			try {
				ControlEvent evt = ControlEvent.getRegisteredEvent(name);
				if (evt != null) out.add(evt);
			} catch (Throwable t) {
				// 未注册的事件名直接跳过
			}
		}
		return out;
	}

	/** 控件是否有任何可写目标（没有的话界面直接提示 notarget）。 */
	public static boolean hasAnyTarget(Control ctrl) {
		return !writableTargets(ctrl).isEmpty();
	}
}

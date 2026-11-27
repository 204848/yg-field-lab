// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.controlpanel.simple;

import com.hbm.inventory.control_panel.Control;
import com.hbm.inventory.control_panel.ControlEvent;
import com.hbm.inventory.control_panel.IControllable;
import com.hbm.inventory.control_panel.NodeConnection;
import com.hbm.inventory.control_panel.NodeSystem;
import com.hbm.inventory.control_panel.nodes.Node;
import com.hbm.inventory.control_panel.nodes.NodeCompositeRead;
import com.hbm.inventory.control_panel.nodes.NodeEventBroadcast;
import com.hbm.inventory.control_panel.nodes.NodeInput;
import com.hbm.inventory.control_panel.nodes.NodeMath;
import com.hbm.inventory.control_panel.nodes.NodeQueryBlock;
import com.hbm.inventory.control_panel.nodes.NodeSetVar;
import com.hbm.inventory.control_panel.types.DataValue;
import com.hbm.inventory.control_panel.types.DataValue.DataType;
import com.hbm.inventory.control_panel.types.DataValueFloat;
import com.hbm.inventory.control_panel.types.DataValueString;
import com.leafia.contents.machines.controlpanel.nodes.NodeGraphAdd;
import com.leafia.contents.machines.controlpanel.nodes.string.NodeSIPfx;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;

/**
 * 「简化绑定」的数据描述 + 节点生成逻辑。
 * <p>
 * 一条绑定 = 一个数据源（某台已连接机器上的某个 {@link IControllable#getQueryData()} 键）
 * + 一个目标变量（控件自身的可写变量，例如 value / text / isLit）
 * + 一个模板（只读数值 / 阈值开关 / 曲线记录 / 事件转发）。
 * <p>
 * 生成时把节点写进该控件 <b>receiveNodeMap</b> 的对应事件图（默认 tick）。
 * 之所以写 receive 而不是 send：{@code Control#receiveEvent} 只执行 receiveNodeMap，
 * 而我们要改的是控件自己的变量（显示用），这是唯一会跑起来的方向。
 */
public class SimpleBinding {

	public static final Logger LOGGER = LogManager.getLogger("LeafiaSimpleBind");

	/** 节点横向间距（节点本体宽 40，留点空）。 */
	private static final float STEP = 56F;

	/** 简化模板。langKey 必须在 lang 文件里存在。 */
	public enum SimpleTemplate {
		READONLY("leafia.simple.tpl.readonly"),
		THRESHOLD("leafia.simple.tpl.bool"),
		GRAPH("leafia.simple.tpl.graph"),
		EVENT("leafia.simple.tpl.event");

		public final String langKey;

		SimpleTemplate(String langKey) {
			this.langKey = langKey;
		}
	}

	/** 一个可用的数据源。subKey 非 null 表示这是一个打包(COMPOSITE)数据的子项。 */
	public static class SimpleSource {
		/** 绑定到的方块坐标（用于生成时补 tag）。 */
		public final BlockPos pos;
		/** 该方块在 Control#taggedLinks 里的标签（NodeQueryBlock 靠它找方块）。 */
		public final String tag;
		/** 方块显示名。 */
		public final String blockLabel;
		/** getQueryData() 的键。 */
		public final String key;
		/** 打包数据的子键，可为 null。 */
		public final String subKey;
		/** 值类型，可能为 null（未知）。 */
		public final DataType type;

		public SimpleSource(BlockPos pos, String tag, String blockLabel, String key, String subKey, DataType type) {
			this.pos = pos;
			this.tag = tag == null ? "" : tag;
			this.blockLabel = blockLabel == null ? "?" : blockLabel;
			this.key = key == null ? "" : key;
			this.subKey = subKey;
			this.type = type;
		}

		public boolean isPacked() {
			return subKey != null && !subKey.isEmpty();
		}

		/** 界面上显示的名字。 */
		public String display() {
			return blockLabel + " · " + key + (isPacked() ? "[" + subKey + "]" : "");
		}

		public boolean sameAs(SimpleSource other) {
			if (other == null) return false;
			return Objects.equals(tag, other.tag)
					&& Objects.equals(key, other.key)
					&& Objects.equals(subKey, other.subKey)
					&& Objects.equals(pos, other.pos);
		}
	}

	// ==================================================================================
	// 数据
	// ==================================================================================

	public SimpleSource source;
	public String targetVar = "";
	public SimpleTemplate template = SimpleTemplate.READONLY;
	public float threshold = 1F;
	public String eventName = "tick";

	/** 上一次 generate 的结果：langKey（leafia.simple.ok / .nodata / .notarget / .nolink）。 */
	public String lastReason = "leafia.simple.hint";
	/** 上一次 generate 生成的节点数。 */
	public int lastCount = 0;

	/** 生成时实际使用的 tag（可能是从坐标补出来的）。 */
	private String resolvedTag = "";

	// ==================================================================================
	// 数据源收集
	// ==================================================================================

	/**
	 * 遍历控件已连接的方块，列出所有可读数据。
	 *
	 * @param ctrl       当前编辑的控件
	 * @param world      客户端世界（可为 null，此时返回空表）
	 * @param extraLinks 额外的「坐标 -> 标签」表（SubElementLinker#tags，还没落到 taggedLinks 的连接）
	 */
	public static List<SimpleSource> collectSources(Control ctrl, World world, Map<BlockPos, String> extraLinks) {
		List<SimpleSource> out = new ArrayList<>();
		if (ctrl == null || world == null) return out;

		// 先按顺序去重收集 坐标 -> 标签（taggedLinks 优先，linker 作为补充）
		Map<BlockPos, String> tagsByPos = new LinkedHashMap<>();
		List<BlockPos> order = new ArrayList<>();
		if (ctrl.taggedLinks != null) {
			for (Entry<String, BlockPos> e : ctrl.taggedLinks.entrySet()) {
				BlockPos p = e.getValue();
				if (p == null) continue;
				if (tagsByPos.containsKey(p)) continue;
				tagsByPos.put(p, e.getKey() == null ? "" : e.getKey());
				order.add(p);
			}
		}
		if (extraLinks != null) {
			for (Entry<BlockPos, String> e : extraLinks.entrySet()) {
				BlockPos p = e.getKey();
				if (p == null || tagsByPos.containsKey(p)) continue;
				tagsByPos.put(p, e.getValue() == null ? "" : e.getValue());
				order.add(p);
			}
		}

		for (BlockPos pos : order) {
			TileEntity te;
			try {
				te = world.getTileEntity(pos);
			} catch (Throwable t) {
				LOGGER.warn("[LeafiaSimpleBind] getTileEntity failed at {}", pos, t);
				te = null;
			}
			if (!(te instanceof IControllable ctb)) continue;

			String tag = tagsByPos.get(pos);
			if (tag == null) tag = "";
			String label = blockLabel(world, pos);

			Map<String, DataValue> data;
			try {
				data = ctb.getQueryData();
			} catch (Throwable t) {
				LOGGER.warn("[LeafiaSimpleBind] getQueryData failed for {} at {}", label, pos, t);
				continue;
			}
			if (data == null || data.isEmpty()) continue;

			for (Entry<String, DataValue> e : data.entrySet()) {
				String key = e.getKey();
				if (key == null || key.isEmpty()) continue;
				DataValue value = e.getValue();
				if (value == null) {
					out.add(new SimpleSource(pos, tag, label, key, null, DataType.GENERIC));
					continue;
				}
				DataType type;
				try {
					type = value.getType();
				} catch (Throwable t) {
					type = DataType.GENERIC;
				}
				if (type == DataType.COMPOSITE) {
					// 打包数据：拆成 key[子键] 一个个可选项
					try {
						for (String sub : value.values()) {
							if (sub == null || sub.isEmpty()) continue;
							out.add(new SimpleSource(pos, tag, label, key, sub, DataType.STRING));
						}
					} catch (Throwable t) {
						LOGGER.warn("[LeafiaSimpleBind] failed to expand packed value {}", key, t);
					}
					continue;
				}
				out.add(new SimpleSource(pos, tag, label, key, null, type));
			}
		}
		return out;
	}

	private static String blockLabel(World world, BlockPos pos) {
		try {
			Block block = world.getBlockState(pos).getBlock();
			if (block == null) return "?";
			String name = block.getLocalizedName();
			if (name == null || name.isEmpty()) name = block.getTranslationKey();
			return name == null ? "?" : name;
		} catch (Throwable t) {
			return "?";
		}
	}

	// ==================================================================================
	// 图
	// ==================================================================================

	/** 取得（必要时创建）某事件在 receiveNodeMap 里的节点图。 */
	public static NodeSystem graphFor(Control ctrl, String event) {
		if (ctrl == null || ctrl.receiveNodeMap == null) return null;
		String key = (event == null || event.isEmpty()) ? "tick" : event;
		NodeSystem sys = ctrl.receiveNodeMap.get(key);
		if (sys == null) {
			sys = new NodeSystem(ctrl);
			ctrl.receiveNodeMap.put(key, sys);
		}
		return sys;
	}

	/** 避免和已有节点重叠。 */
	private static float[] nextSlot(NodeSystem sys) {
		float maxX = 0F;
		int count = 0;
		if (sys.nodes != null) {
			for (Node n : sys.nodes) {
				if (n == null) continue;
				if (n.posX > maxX) maxX = n.posX;
				count++;
			}
		}
		float x = count == 0 ? 120F : Math.min(maxX + 140F, 4000F);
		float y = 60F + (count % 6) * 50F;
		return new float[]{x, y};
	}

	private static void attach(NodeSystem sys, Node node, List<Node> made) {
		sys.addNode(node);
		made.add(node);
	}

	private static void rollback(NodeSystem sys, List<Node> made) {
		for (Node n : made) {
			try {
				sys.nodes.remove(n);
				sys.outputNodes.remove(n);
			} catch (Throwable ignored) {
			}
		}
	}

	private static void link(NodeConnection input, Node from, int fromIdx) {
		if (input == null || from == null) return;
		if (fromIdx < 0 || fromIdx >= from.outputs.size()) fromIdx = 0;
		if (fromIdx >= from.outputs.size()) return;
		input.setData(from, fromIdx, true);
	}

	/** 保证 taggedLinks 里存在这个标签，否则 NodeQueryBlock 找不到方块。 */
	private boolean ensureLink(Control ctrl) {
		resolvedTag = "";
		if (ctrl == null || source == null) return false;
		if (ctrl.taggedLinks == null) return false;

		String tag = source.tag == null ? "" : source.tag.trim();
		BlockPos pos = source.pos;
		if (tag.isEmpty()) {
			if (pos == null) return false;
			tag = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
		}
		if (pos == null) {
			pos = ctrl.taggedLinks.get(tag);
			if (pos == null || !ctrl.taggedLinks.containsKey(tag)) return false;
		} else if (!ctrl.taggedLinks.containsKey(tag)) {
			ctrl.taggedLinks.put(tag, pos);
		}
		resolvedTag = tag;
		return ctrl.taggedLinks.containsKey(tag);
	}

	// ==================================================================================
	// 生成
	// ==================================================================================

	/**
	 * 生成节点链。
	 *
	 * @return 实际生成的节点数，0 表示失败（原因见 {@link #lastReason}）
	 */
	public int generate(Control ctrl) {
		lastCount = 0;
		if (ctrl == null) {
			lastReason = "leafia.simple.notarget";
			return 0;
		}
		if (source == null) {
			lastReason = "leafia.simple.nodata";
			return 0;
		}

		SimpleTemplate tpl = template == null ? SimpleTemplate.READONLY : template;

		// 事件模板且没有目标变量 -> 走广播模式，仍然合法
		boolean needsTarget = tpl != SimpleTemplate.GRAPH;
		if (needsTarget && (targetVar == null || targetVar.isEmpty()) && tpl != SimpleTemplate.EVENT) {
			lastReason = "leafia.simple.notarget";
			return 0;
		}
		if (tpl == SimpleTemplate.GRAPH && !SimpleTemplates.isGraphControl(ctrl)) {
			lastReason = "leafia.simple.notarget";
			return 0;
		}

		String evt = (eventName == null || eventName.isEmpty()) ? "tick" : eventName;

		// 事件模板要先把事件变量取出来，事件没注册就没法做
		Map<String, DataValue> eventVars = null;
		if (tpl == SimpleTemplate.EVENT) {
			try {
				eventVars = ControlEvent.newEvent(evt).vars;
			} catch (Throwable t) {
				LOGGER.error("[LeafiaSimpleBind] event '{}' is not registered", evt, t);
				lastReason = "leafia.simple.nodata";
				return 0;
			}
			if (eventVars == null || eventVars.isEmpty()) {
				lastReason = "leafia.simple.nodata";
				return 0;
			}
		}

		if (!ensureLink(ctrl)) {
			lastReason = "leafia.simple.nolink";
			return 0;
		}

		NodeSystem sys;
		try {
			sys = graphFor(ctrl, evt);
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to obtain node system for event '{}'", evt, t);
			lastReason = "leafia.simple.notarget";
			return 0;
		}
		if (sys == null) {
			lastReason = "leafia.simple.notarget";
			return 0;
		}

		List<Node> made = new ArrayList<>();
		float[] slot = nextSlot(sys);
		float y = slot[1];
		float cx = slot[0];

		try {
			// ---------- 0. 查询方块 ----------
			NodeQueryBlock query = new NodeQueryBlock(cx, y, ctrl);
			query.setData(resolvedTag);
			query.dataName = source.key;
			refreshQueryDropdowns(query, ctrl, resolvedTag, source.key);
			DataType valueType = source.type == null ? DataType.GENERIC : source.type;
			if (!source.isPacked() && query.outputs.get(0) != null) {
				query.outputs.get(0).type = valueType;
			}
			attach(sys, query, made);
			Node cur = query;
			int curIdx = 0;

			// ---------- 1. 打包数据先解包 ----------
			if (source.isPacked()) {
				cx += STEP;
				NodeCompositeRead read = new NodeCompositeRead(cx, y);
				read.inputs.get(1).setDefault(new DataValueString(source.subKey));
				link(read.inputs.get(0), cur, curIdx);
				read.outputs.get(0).type = DataType.STRING;
				attach(sys, read, made);
				cur = read;
				curIdx = 0;
				valueType = DataType.STRING;
			}

			// ---------- 2. 按模板接下去 ----------
			switch (tpl) {
				case READONLY: {
					DataType targetType = SimpleTemplates.targetType(ctrl, targetVar);
					boolean needFormat = targetType == DataType.STRING && valueType != DataType.STRING;
					if (needFormat) {
						cx += STEP;
						NodeSIPfx sipfx = new NodeSIPfx(cx, y);
						sipfx.inputs.get(1).setDefault(new DataValueFloat(0));
						link(sipfx.inputs.get(0), cur, curIdx);
						attach(sys, sipfx, made);
						cur = sipfx;
						curIdx = 0;
					}
					cx += STEP;
					NodeSetVar set = new NodeSetVar(cx, y, ctrl);
					if (targetVar != null && !targetVar.isEmpty()) set.setData(targetVar, false);
					link(set.inputs.get(0), cur, curIdx);
					attach(sys, set, made);
					break;
				}
				case THRESHOLD: {
					cx += STEP;
					NodeMath math = new NodeMath(cx, y).setData(NodeMath.Operation.GREATER);
					link(math.inputs.get(0), cur, curIdx);
					if (math.inputs.size() > 1) {
						math.inputs.get(1).setDefault(new DataValueFloat(threshold));
					}
					attach(sys, math, made);
					cx += STEP;
					NodeSetVar set = new NodeSetVar(cx, y, ctrl);
					if (targetVar != null && !targetVar.isEmpty()) set.setData(targetVar, false);
					link(set.inputs.get(0), math, 0);
					attach(sys, set, made);
					break;
				}
				case GRAPH: {
					cx += STEP;
					NodeGraphAdd graph = new NodeGraphAdd(cx, y, ctrl);
					link(graph.inputs.get(0), cur, curIdx);
					attach(sys, graph, made);
					break;
				}
				case EVENT: {
					cx += STEP;
					NodeInput input = new NodeInput(cx, y, evt);
					input.setVars(eventVars);
					attach(sys, input, made);
					int outIdx = pickEventOutput(input, eventVars);
					if (targetVar != null && !targetVar.isEmpty()) {
						cx += STEP;
						NodeSetVar set = new NodeSetVar(cx, y, ctrl);
						set.setData(targetVar, false);
						link(set.inputs.get(0), input, outIdx);
						attach(sys, set, made);
					} else {
						List<ControlEvent> able = SimpleTemplates.broadcastableEvents(ctrl);
						if (able.isEmpty()) {
							rollback(sys, made);
							lastReason = "leafia.simple.nodata";
							return 0;
						}
						cx += STEP;
						NodeEventBroadcast broadcast = new NodeEventBroadcast(cx, y, able);
						for (NodeConnection c : broadcast.inputs) {
							if (c == null || "Cancel".equals(c.name)) continue;
							int idx = indexOfOutput(input, c.name);
							if (idx >= 0) c.setData(input, idx, true);
						}
						attach(sys, broadcast, made);
					}
					break;
				}
				default:
					break;
			}
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to build binding nodes for control '{}'", safeName(ctrl), t);
			rollback(sys, made);
			lastReason = "leafia.simple.notarget";
			return 0;
		}

		lastCount = made.size();
		lastReason = "leafia.simple.ok";
		LOGGER.debug("[LeafiaSimpleBind] generated {} nodes into receiveNodeMap['{}'] of '{}'", lastCount, evt, safeName(ctrl));
		return lastCount;
	}

	/**
	 * NodeQueryBlock 的下拉列表是在构造时按「当时的 tag」填充的，我们是构造后才塞 tag/dataName，
	 * 所以这里手动把下拉内容补齐，免得玩家进高级模式看到一个空下拉框。
	 */
	private static void refreshQueryDropdowns(NodeQueryBlock query, Control ctrl, String tag, String key) {
		if (query == null) return;
		try {
			if (query.tagSelector != null && query.tagSelector.list != null
					&& query.tagSelector.list.itemNames != null
					&& !tag.isEmpty() && !query.tagSelector.list.itemNames.contains(tag)) {
				query.tagSelector.list.itemNames.add(tag);
			}
		} catch (Throwable t) {
			LOGGER.warn("[LeafiaSimpleBind] failed to refresh tag dropdown", t);
		}
		try {
			if (query.dataSelector == null || query.dataSelector.list == null
					|| query.dataSelector.list.itemNames == null) return;
			List<String> names = query.dataSelector.list.itemNames;
			names.clear();
			if (ctrl != null && ctrl.panel != null && ctrl.panel.parent != null && ctrl.taggedLinks != null) {
				World world = ctrl.panel.parent.getControlWorld();
				BlockPos pos = ctrl.taggedLinks.get(tag);
				if (world != null && pos != null) {
					TileEntity te = world.getTileEntity(pos);
					if (te instanceof IControllable ctb) {
						Map<String, DataValue> data = ctb.getQueryData();
						if (data != null) names.addAll(data.keySet());
					}
				}
			}
			if (key != null && !key.isEmpty() && !names.contains(key)) names.add(key);
		} catch (Throwable t) {
			LOGGER.warn("[LeafiaSimpleBind] failed to refresh data dropdown", t);
		}
	}

	private static String safeName(Control ctrl) {
		if (ctrl == null) return "null";
		try {
			if (ctrl.registryName != null) return ctrl.registryName;
			return String.valueOf(ctrl.name);
		} catch (Throwable t) {
			return "?";
		}
	}

	/** 事件模板：优先挑最像数值的那些变量。 */
	private static int pickEventOutput(Node node, Map<String, DataValue> eventVars) {
		if (node == null || node.outputs.isEmpty()) return 0;
		String[] preferred = {"isPushed", "isOn", "value", "state", "power", "level", "isLit", "time"};
		for (String want : preferred) {
			int idx = indexOfOutput(node, want);
			if (idx >= 0) return idx;
		}
		return 0;
	}

	private static int indexOfOutput(Node node, String name) {
		if (node == null || name == null || node.outputs == null) return -1;
		for (int i = 0; i < node.outputs.size(); i++) {
			NodeConnection c = node.outputs.get(i);
			if (c != null && name.equals(c.name)) return i;
		}
		return -1;
	}

	// ==================================================================================
	// 预览
	// ==================================================================================

	/** 模板的通用链路说明（纯调试预览，不走 lang key）。 */
	public static String describeChain(SimpleTemplate t) {
		SimpleTemplate tpl = t == null ? SimpleTemplate.READONLY : t;
		switch (tpl) {
			case THRESHOLD:
				return "Query Block(key) -> Math(>value) -> Set Variable(target)";
			case GRAPH:
				return "Query Block(key) -> Graph Add";
			case EVENT:
				return "Event Input(name) -> Set Variable(target) / Broadcast";
			case READONLY:
			default:
				return "Query Block(key) -> [SIPfx] -> Set Variable(target)";
		}
	}

	/** 按当前选择拼出真实链路，给界面底部做预览。 */
	public String describeChain(Control ctrl) {
		String src = source == null ? "?"
				: (source.key + (source.isPacked() ? "[" + source.subKey + "]" : ""));
		String tgt = (targetVar == null || targetVar.isEmpty()) ? "?" : targetVar;
		String evt = (eventName == null || eventName.isEmpty()) ? "tick" : eventName;
		SimpleTemplate tpl = template == null ? SimpleTemplate.READONLY : template;
		switch (tpl) {
			case THRESHOLD:
				return "Query(" + src + ") -> Math(>" + num(threshold) + ") -> SetVar(" + tgt + ") @ " + evt;
			case GRAPH:
				return "Query(" + src + ") -> Graph Add @ " + evt;
			case EVENT:
				if (targetVar == null || targetVar.isEmpty())
					return "Event(" + evt + ") -> Broadcast";
				return "Event(" + evt + ") -> SetVar(" + tgt + ")";
			case READONLY:
			default:
				return "Query(" + src + ") -> " + (needsSipfx(ctrl) ? "SIPfx -> " : "")
						+ "SetVar(" + tgt + ") @ " + evt;
		}
	}

	/** 生成时会不会插 NodeSIPfx（目标要字符串、源是数值）。 */
	public boolean needsSipfx(Control ctrl) {
		if (targetVar == null || targetVar.isEmpty() || source == null) return false;
		boolean textTarget = SimpleTemplates.targetType(ctrl, targetVar) == DataType.STRING;
		DataType srcType = source.type == null ? DataType.GENERIC : source.type;
		return textTarget && srcType != DataType.STRING;
	}

	private static String num(float value) {
		if (value == Math.round(value)) return String.valueOf((long) value);
		return String.valueOf(value);
	}

	public boolean isSuccessful() {
		return "leafia.simple.ok".equals(lastReason);
	}
}

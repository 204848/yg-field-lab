// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.controlpanel.simple;

import com.hbm.inventory.control_panel.Control;
import com.hbm.inventory.control_panel.ControlEvent;
import com.hbm.inventory.control_panel.GuiControlEdit;
import com.hbm.inventory.control_panel.NodeSystem;
import com.hbm.inventory.control_panel.SubElementNodeEditor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;

/**
 * 简化界面和本体节点编辑器之间的桥。
 * <p>
 * 本体的 {@code SubElementNodeEditor#setData(Map, ControlEvent, List)} 是 <b>protected</b>，
 * 跨包调不到；但它依赖的那批字段（currentSystem / currentEvent / sendEvents / gridX...）
 * 和 {@code NodeSystem} 的 nodeEditor / gui / activeNode / selectedNodes 全是 public，
 * 所以这里直接按 setData 的实现顺序手动摆一遍，不做反射（对混淆/模块系统更稳）。
 */
public final class SimpleBindHooks {

	private static final Logger LOGGER = LogManager.getLogger("LeafiaSimpleBind");

	private SimpleBindHooks() {
	}

	/** 把某个子界面压栈（本体方法本身就是 public，这里只是包一层方便调用）。 */
	public static void push(GuiControlEdit gui, com.hbm.inventory.control_panel.SubElement element) {
		if (gui == null || element == null) return;
		gui.pushElement(element);
	}

	/** 出栈。 */
	public static void pop(GuiControlEdit gui) {
		if (gui == null) return;
		gui.popElement();
	}

	/**
	 * 直接进入原版节点编辑器，打开 该控件 / 该事件 的 receive 图。
	 *
	 * @return 成功与否；失败时调用方应留在简化界面并提示
	 */
	public static boolean openAdvanced(GuiControlEdit gui, String eventName) {
		if (gui == null) return false;
		SubElementNodeEditor editor = gui.nodeEditor;
		if (editor == null) {
			LOGGER.error("[LeafiaSimpleBind] gui.nodeEditor is null, cannot open advanced mode");
			return false;
		}
		Control ctrl = gui.currentEditControl;
		if (ctrl == null) {
			LOGGER.warn("[LeafiaSimpleBind] currentEditControl is null, cannot open advanced mode");
			return false;
		}

		String evtName = (eventName == null || eventName.isEmpty()) ? "tick" : eventName;
		ControlEvent event;
		try {
			event = ControlEvent.getRegisteredEvent(evtName);
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] event '{}' is not registered", evtName, t);
			return false;
		}

		NodeSystem sys;
		try {
			sys = SimpleBinding.graphFor(ctrl, evtName);
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to obtain node system for '{}'", evtName, t);
			return false;
		}
		if (sys == null) {
			LOGGER.error("[LeafiaSimpleBind] node system for '{}' is null", evtName);
			return false;
		}

		try {
			// 等价于 SubElementNodeEditor#setData(ctrl.receiveNodeMap, event, sendEvents)
			sys.nodeEditor = editor;
			sys.gui = gui;
			sys.activeNode = null;
			sys.connectionInProgress = null;
			sys.currentTypingBox = null;
			if (sys.selectedNodes == null) sys.selectedNodes = new ArrayList<>();
			else sys.selectedNodes.clear();

			if (editor.systemHistoryStack != null) editor.systemHistoryStack.clear();
			editor.currentSystem = sys;
			editor.currentEvent = event;
			// 非 null = receive 语义（本体用 sendEvents == null 来判定 send 图）
			editor.sendEvents = new ArrayList<>();
			editor.gridX = 0;
			editor.gridY = 0;
			editor.gridScale = 1;
			editor.gridGrabbed = false;
			editor.prevMouseX = gui.mouseX;
			editor.prevMouseY = gui.mouseY;
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to prepare node editor", t);
			return false;
		}

		gui.pushElement(editor);
		return true;
	}
}

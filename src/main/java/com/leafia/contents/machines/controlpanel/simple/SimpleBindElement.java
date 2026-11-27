// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.controlpanel.simple;

import com.hbm.inventory.control_panel.Control;
import com.hbm.inventory.control_panel.ControlEvent;
import com.hbm.inventory.control_panel.GuiControlEdit;
import com.hbm.inventory.control_panel.SubElement;
import com.leafia.contents.machines.controlpanel.simple.SimpleBinding.SimpleSource;
import com.leafia.contents.machines.controlpanel.simple.SimpleBinding.SimpleTemplate;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 「简化绑定」界面。
 * <p>
 * 玩家不用碰节点图：左边选数据源（已连接机器的 getQueryData 键），
 * 右边选要显示的变量（控件自己的可写变量），下面选模板，点「生成」就把节点链写进
 * 该控件的 receiveNodeMap（默认 tick 事件）。想细调点「高级模式」直接进原节点编辑器。
 * <p>
 * 挂在 GuiControlEdit 的子界面栈上，生命周期：
 * open() -> initGui() 建按钮 -> pushElement 让它 enableButtons(true) -> drawScreen/actionPerformed
 * -> popElement 时 enableButtons(false)，按钮常驻 buttonList（每次 open 复用同一个实例）。
 */
public class SimpleBindElement extends SubElement {

	private static final Logger LOGGER = LogManager.getLogger("LeafiaSimpleBind");

	/** 每个 GuiControlEdit 上次创建的实例，用于复用时清掉旧按钮。 */
	private static final Map<GuiControlEdit, SimpleBindElement> LAST = new WeakHashMap<>();

	// ---------------- 布局常量（相对 guiLeft/guiTop） ----------------
	private static final int LIST_ROWS = 4;
	private static final int ROW_H = 20;
	private static final int OFF_LEFT = 40;
	private static final int COL_W = 106;
	private static final int OFF_TGT = 154;
	private static final int TGT_W = 66;
	private static final int ROW0_Y = 96;
	private static final int HEAD_Y = 86;
	private static final int ARROW_Y = 74;
	private static final int EVENT_Y = 54;
	private static final int TPL_HDR_Y = 180;
	private static final int TPL_Y = 188;
	private static final int GEN_Y = 210;
	private static final int STATUS_Y = 232;
	private static final int PREVIEW_Y = 242;

	// ---------------- 控件 ----------------
	public GuiButton btnBack;
	public GuiButton btnAdvanced;
	public GuiButton btnEvent;
	public GuiButton btnSrcUp;
	public GuiButton btnSrcDown;
	public GuiButton btnTgtUp;
	public GuiButton btnTgtDown;
	public GuiButton btnGenerate;
	public GuiButton btnThreshold;
	public final GuiButton[] srcRows = new GuiButton[LIST_ROWS];
	public final GuiButton[] tgtRows = new GuiButton[LIST_ROWS];
	public final GuiButton[] tplButtons = new GuiButton[4];
	private final List<GuiButton> owned = new ArrayList<>();

	// ---------------- 状态 ----------------
	public Control ctrl;
	public final SimpleBinding binding = new SimpleBinding();
	public final List<SimpleSource> sources = new ArrayList<>();
	public final List<String> targets = new ArrayList<>();
	public final List<String> eventList = new ArrayList<>();
	public final List<SimpleTemplate> templates = new ArrayList<>();

	public int srcIndex = -1;
	public int tgtIndex = -1;
	public int tplIndex = 0;
	public int srcScroll = 0;
	public int tgtScroll = 0;
	public int linkCount = 0;

	private boolean thresholdTyping = false;
	private String thresholdBuffer = "";

	public SimpleBindElement(GuiControlEdit gui) {
		super(gui);
	}

	/** 给 mixin 用的便捷构造（等价于 new SimpleBindElement(gui) + setData(ctrl, null)）。 */
	public SimpleBindElement(GuiControlEdit gui, Control ctrl) {
		super(gui);
		this.ctrl = ctrl;
		setData(ctrl, null);
	}

	// ==================================================================================
	// 静态入口（供 mixin 钩子调用）
	// ==================================================================================

	/**
	 * 打开简化绑定界面。
	 * <p>
	 * 这是给 mixin 用的唯一入口：<b>不会</b>自己 push 到其它子界面上，直接 push 自己。
	 *
	 * @param gui  编辑界面
	 * @param ctrl 当前编辑的控件（null 时退回 gui.currentEditControl）
	 * @param evt  想预设的事件（null = tick）
	 */
	public static void open(GuiControlEdit gui, Control ctrl, ControlEvent evt) {
		if (gui == null) return;
		String evtName = evt == null ? null : evt.name;

		// 已经在栈顶就直接刷新数据，避免重复创建按钮
		SimpleBindElement last = LAST.get(gui);
		if (last != null && gui.subElementStack != null && !gui.subElementStack.isEmpty()
				&& gui.subElementStack.getFirst() == last) {
			last.setData(ctrl, evtName);
			last.refreshAll();
			return;
		}

		try {
			if (last != null) last.detach();
			SimpleBindElement element = new SimpleBindElement(gui);
			element.setData(ctrl, evtName);
			element.initGui();
			LAST.put(gui, element);
			gui.pushElement(element);
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to open simple binding editor", t);
		}
	}

	public static void open(GuiControlEdit gui, Control ctrl) {
		open(gui, ctrl, (ControlEvent) null);
	}

	public static void open(GuiControlEdit gui) {
		open(gui, gui == null ? null : gui.currentEditControl, (ControlEvent) null);
	}

	/** 指定事件名（事件名在事件列表里不存在时退回 tick）。 */
	public static void openForEvent(GuiControlEdit gui, Control ctrl, String eventName) {
		if (gui == null) return;
		SimpleBindElement last = LAST.get(gui);
		if (last != null && gui.subElementStack != null && !gui.subElementStack.isEmpty()
				&& gui.subElementStack.getFirst() == last) {
			last.setData(ctrl, eventName);
			last.refreshAll();
			return;
		}
		try {
			if (last != null) last.detach();
			SimpleBindElement element = new SimpleBindElement(gui);
			element.setData(ctrl, eventName);
			element.initGui();
			LAST.put(gui, element);
			gui.pushElement(element);
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to open simple binding editor", t);
		}
	}

	// ==================================================================================
	// 数据注入
	// ==================================================================================

	public void setData(Control control, String eventName) {
		this.ctrl = control != null ? control
				: (gui != null ? gui.currentEditControl : null);
		this.thresholdTyping = false;
		this.thresholdBuffer = "";

		eventList.clear();
		try {
			eventList.addAll(SimpleTemplates.events(this.ctrl));
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to collect events", t);
		}
		if (eventList.isEmpty()) eventList.add("tick");

		String evt = (eventName == null || eventName.isEmpty())
				? SimpleTemplates.defaultEvent(this.ctrl) : eventName;
		if (!eventList.contains(evt)) evt = "tick";
		binding.eventName = evt;

		binding.lastReason = "leafia.simple.hint";
		binding.lastCount = 0;
		srcIndex = -1;
		tgtIndex = -1;
		tplIndex = 0;
		binding.template = SimpleTemplate.READONLY;
		binding.threshold = 1F;

		refreshAll();
	}

	/** 重新扫描连接方块 / 可写变量 / 可用模板。 */
	public void refreshAll() {
		sources.clear();
		targets.clear();
		templates.clear();
		linkCount = 0;

		if (ctrl != null) {
			World world = null;
			try {
				if (gui != null && gui.control != null) world = gui.control.getWorld();
			} catch (Throwable t) {
				LOGGER.warn("[LeafiaSimpleBind] failed to get world", t);
			}

			Map<BlockPos, String> extra = null;
			try {
				if (gui != null && gui.linker != null) extra = gui.linker.tags;
			} catch (Throwable ignored) {
			}

			try {
				if (ctrl.taggedLinks != null) linkCount = ctrl.taggedLinks.size();
			} catch (Throwable ignored) {
			}
			if (extra != null) linkCount = Math.max(linkCount, extra.size());

			try {
				sources.addAll(SimpleBinding.collectSources(ctrl, world, extra));
			} catch (Throwable t) {
				LOGGER.error("[LeafiaSimpleBind] failed to collect data sources", t);
			}
			try {
				templates.addAll(SimpleTemplates.templatesFor(ctrl));
			} catch (Throwable t) {
				LOGGER.error("[LeafiaSimpleBind] failed to collect templates", t);
			}
		}

		if (templates.isEmpty()) templates.add(SimpleTemplate.READONLY);
		if (tplIndex < 0 || tplIndex >= templates.size()) tplIndex = 0;
		binding.template = templates.get(tplIndex);

		if (srcIndex >= sources.size()) srcIndex = sources.size() - 1;
		if (srcIndex < 0 && !sources.isEmpty()) srcIndex = 0;

		rebuildTargets();
		if (tgtIndex < 0 && !targets.isEmpty()) tgtIndex = 0;
		if (tgtIndex >= targets.size()) tgtIndex = targets.size() - 1;
		syncBinding();

		srcScroll = clamp(srcScroll, 0, maxScroll(sources.size()));
		tgtScroll = clamp(tgtScroll, 0, maxScroll(targets.size()));
	}

	/** 模板变化会改变可写目标列表（阈值开关只留数值变量）。 */
	private void rebuildTargets() {
		targets.clear();
		try {
			targets.addAll(SimpleTemplates.targetsFor(ctrl, binding.template));
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] failed to collect targets", t);
		}
		if (tgtIndex >= targets.size()) tgtIndex = targets.size() - 1;
		tgtScroll = clamp(tgtScroll, 0, maxScroll(targets.size()));
		syncBinding();
	}

	/** 把索引映射回绑定数据。 */
	private void syncBinding() {
		binding.source = (srcIndex >= 0 && srcIndex < sources.size()) ? sources.get(srcIndex) : null;
		binding.targetVar = (tgtIndex >= 0 && tgtIndex < targets.size()) ? targets.get(tgtIndex) : "";
		binding.template = (tplIndex >= 0 && tplIndex < templates.size())
				? templates.get(tplIndex) : SimpleTemplate.READONLY;
	}

	// ==================================================================================
	// 生命周期
	// ==================================================================================

	@Override
	protected void initGui() {
		int l = gui.getGuiLeft();
		int t = gui.getGuiTop();
		owned.clear();

		btnBack = addButton(l + 7, t + 13, 30, 20, I18n.format("leafia.simple.back"));
		btnAdvanced = addButton(l + 139, t + 13, 110, 20, I18n.format("leafia.simple.advanced"));
		btnEvent = addButton(l + OFF_LEFT, t + EVENT_Y, 110, 20,
				I18n.format("leafia.simple.event", binding.eventName));

		btnSrcUp = addButton(l + OFF_LEFT + 62, t + ARROW_Y, 20, 20, "^");
		btnSrcDown = addButton(l + OFF_LEFT + 84, t + ARROW_Y, 20, 20, "v");
		btnTgtUp = addButton(l + OFF_TGT + 24, t + ARROW_Y, 20, 20, "^");
		btnTgtDown = addButton(l + OFF_TGT + 46, t + ARROW_Y, 20, 20, "v");

		for (int i = 0; i < LIST_ROWS; i++) {
			srcRows[i] = addButton(l + OFF_LEFT, t + ROW0_Y + i * ROW_H, COL_W, ROW_H, "");
			tgtRows[i] = addButton(l + OFF_TGT, t + ROW0_Y + i * ROW_H, TGT_W, ROW_H, "");
		}

		for (int i = 0; i < tplButtons.length; i++) {
			tplButtons[i] = addButton(l + OFF_LEFT + i * 44, t + TPL_Y, 43, 20, "");
		}

		btnGenerate = addButton(l + OFF_LEFT, t + GEN_Y, 110, 20, I18n.format("leafia.simple.generate"));
		btnThreshold = addButton(l + OFF_TGT, t + GEN_Y, 60, 20, formatThreshold(binding.threshold));

		super.initGui();
		updateLabels();
	}

	private GuiButton addButton(int x, int y, int w, int h, String text) {
		GuiButton button = gui.addButton(new GuiButton(gui.currentButtonId(), x, y, w, h, text));
		owned.add(button);
		return button;
	}

	/** 把本实例的按钮从 gui 的按钮表里摘掉（重新创建实例前调用，避免按钮无限堆积）。 */
	public void detach() {
		thresholdTyping = false;
		try {
			List<GuiButton> all = gui.getButtons();
			if (all != null) all.removeAll(owned);
		} catch (Throwable t) {
			LOGGER.warn("[LeafiaSimpleBind] failed to detach buttons", t);
		}
		try {
			// 别把空壳留在子界面栈里（窗口缩放后 GuiControlEdit.initGui 不会清栈）
			if (gui.subElementStack != null) gui.subElementStack.remove(this);
		} catch (Throwable ignored) {
		}
		owned.clear();
		btnBack = null;
		btnAdvanced = null;
		btnEvent = null;
		btnSrcUp = null;
		btnSrcDown = null;
		btnTgtUp = null;
		btnTgtDown = null;
		btnGenerate = null;
		btnThreshold = null;
		for (int i = 0; i < LIST_ROWS; i++) {
			srcRows[i] = null;
			tgtRows[i] = null;
		}
		for (int i = 0; i < tplButtons.length; i++) tplButtons[i] = null;
	}

	@Override
	public void onElementOpen() {
		super.onElementOpen();
		// 从高级模式退回来时重新扫一遍（节点可能被改过，连接也可能变过）
		try {
			refreshAll();
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] refresh on open failed", t);
		}
		updateLabels();
	}

	@Override
	protected void enableButtons(boolean enable) {
		for (GuiButton button : owned) {
			if (button == null) continue;
			button.visible = enable;
			button.enabled = enable;
		}
	}

	// ==================================================================================
	// 交互
	// ==================================================================================

	@Override
	protected void actionPerformed(GuiButton button) {
		if (button == null) return;
		if (thresholdTyping && button != btnThreshold) commitThreshold();

		if (button == btnBack) {
			SimpleBindHooks.pop(gui);
			return;
		}
		if (button == btnAdvanced) {
			doAdvanced();
			return;
		}
		if (button == btnEvent) {
			cycleEvent();
			return;
		}
		if (button == btnSrcUp) {
			srcScroll = clamp(srcScroll - 1, 0, maxScroll(sources.size()));
			updateLabels();
			return;
		}
		if (button == btnSrcDown) {
			srcScroll = clamp(srcScroll + 1, 0, maxScroll(sources.size()));
			updateLabels();
			return;
		}
		if (button == btnTgtUp) {
			tgtScroll = clamp(tgtScroll - 1, 0, maxScroll(targets.size()));
			updateLabels();
			return;
		}
		if (button == btnTgtDown) {
			tgtScroll = clamp(tgtScroll + 1, 0, maxScroll(targets.size()));
			updateLabels();
			return;
		}
		if (button == btnGenerate) {
			doGenerate();
			updateLabels();
			return;
		}
		if (button == btnThreshold) {
			thresholdTyping = true;
			thresholdBuffer = formatThreshold(binding.threshold);
			updateLabels();
			return;
		}

		for (int i = 0; i < LIST_ROWS; i++) {
			if (button == srcRows[i]) {
				int idx = srcScroll + i;
				if (idx >= 0 && idx < sources.size()) {
					srcIndex = idx;
					onSourceSelected();
				}
				return;
			}
			if (button == tgtRows[i]) {
				int idx = tgtScroll + i;
				if (idx >= 0 && idx < targets.size()) {
					tgtIndex = idx;
					onTargetSelected();
				}
				return;
			}
		}

		for (int i = 0; i < tplButtons.length; i++) {
			if (button == tplButtons[i]) {
				if (i >= 0 && i < templates.size()) {
					tplIndex = i;
					binding.lastReason = "leafia.simple.hint";
					rebuildTargets();
				}
				return;
			}
		}
	}

	private void onSourceSelected() {
		binding.lastReason = "leafia.simple.hint";
		syncBinding();
		if (targets.isEmpty()) return;
		if (tgtIndex < 0) tgtIndex = 0;
		syncBinding();
		applyRecommendation();
	}

	private void onTargetSelected() {
		binding.lastReason = "leafia.simple.hint";
		syncBinding();
		applyRecommendation();
	}

	/** 按选中的目标推荐模板（用户手动点模板会覆盖它）。 */
	private void applyRecommendation() {
		if (ctrl == null) return;
		SimpleTemplate recommend = SimpleTemplates.recommend(ctrl, binding.targetVar);
		int idx = templates.indexOf(recommend);
		if (idx >= 0 && idx != tplIndex) {
			tplIndex = idx;
			rebuildTargets();
		} else {
			syncBinding();
		}
	}

	private void cycleEvent() {
		if (eventList.isEmpty()) eventList.add("tick");
		int idx = eventList.indexOf(binding.eventName);
		idx = (idx + 1) % eventList.size();
		binding.eventName = eventList.get(idx);
	}

	private void doAdvanced() {
		if (ctrl == null) {
			binding.lastReason = "leafia.simple.nolink";
			return;
		}
		if (!SimpleBindHooks.openAdvanced(gui, binding.eventName)) {
			binding.lastReason = "leafia.simple.notarget";
		}
	}

	private void doGenerate() {
		commitThreshold();
		if (ctrl == null) {
			binding.lastReason = "leafia.simple.nolink";
			return;
		}
		// UnknownControl（注册表里已经没有那个控件）会整段丢弃节点图，直接不给生成
		if ("Unknown".equals(SimpleTemplates.typeName(ctrl))) {
			binding.lastReason = "leafia.simple.notarget";
			return;
		}
		if (linkCount <= 0) {
			binding.lastReason = "leafia.simple.nolink";
			return;
		}
		if (sources.isEmpty() || srcIndex < 0) {
			binding.lastReason = "leafia.simple.nodata";
			return;
		}
		syncBinding();
		if (binding.source == null) {
			binding.lastReason = "leafia.simple.nodata";
			return;
		}
		boolean needTarget = binding.template != SimpleTemplate.GRAPH
				&& !(binding.template == SimpleTemplate.EVENT
				&& (binding.targetVar == null || binding.targetVar.isEmpty()));
		if (needTarget && (binding.targetVar == null || binding.targetVar.isEmpty())) {
			binding.lastReason = "leafia.simple.notarget";
			return;
		}
		try {
			binding.generate(ctrl);
		} catch (Throwable t) {
			LOGGER.error("[LeafiaSimpleBind] generate failed", t);
			binding.lastReason = "leafia.simple.notarget";
			binding.lastCount = 0;
		}
	}

	@Override
	protected void mouseClicked(int mouseX, int mouseY, int button) {
		// 点别的地方就提交阈值编辑
		if (thresholdTyping) commitThreshold();
	}

	@Override
	protected void keyTyped(char typedChar, int code) {
		if (!thresholdTyping) return;
		if (code == Keyboard.KEY_RETURN || code == Keyboard.KEY_NUMPADENTER || code == Keyboard.KEY_ESCAPE) {
			commitThreshold();
			updateLabels();
			return;
		}
		if (code == Keyboard.KEY_BACK) {
			if (!thresholdBuffer.isEmpty()) thresholdBuffer = thresholdBuffer.substring(0, thresholdBuffer.length() - 1);
			updateLabels();
			return;
		}
		if (Character.isDigit(typedChar) || typedChar == '.' || typedChar == '-') {
			if (thresholdBuffer.length() < 12) thresholdBuffer = thresholdBuffer + typedChar;
			updateLabels();
		}
	}

	private void commitThreshold() {
		if (!thresholdTyping) return;
		thresholdTyping = false;
		String text = thresholdBuffer == null ? "" : thresholdBuffer.trim();
		thresholdBuffer = "";
		if (text.isEmpty() || "-".equals(text) || ".".equals(text)) return;
		try {
			float value = Float.parseFloat(text);
			if (Float.isNaN(value) || Float.isInfinite(value)) return;
			binding.threshold = Math.max(-1.0E9F, Math.min(1.0E9F, value));
		} catch (NumberFormatException ignored) {
		}
	}

	// ==================================================================================
	// 绘制
	// ==================================================================================

	@Override
	protected void drawScreen() {
		FontRenderer font = gui.getFontRenderer();
		if (font == null) return;
		handleScroll();
		updateLabels();

		int l = gui.getGuiLeft();
		int t = gui.getGuiTop();

		font.drawString(I18n.format("leafia.simple.title"), l + 45, t + 19, 0xFF777777, false);
		font.drawString(I18n.format("leafia.simple.control", SimpleTemplates.controlLabel(ctrl)),
				l + OFF_LEFT, t + 38, 0xFFA0A0A0, false);
		font.drawString(I18n.format("leafia.simple.links") + " " + linkCount,
				l + OFF_LEFT, t + 50, 0xFF777777, false);

		font.drawString(I18n.format("leafia.simple.sources"), l + OFF_LEFT, t + HEAD_Y, 0xFFFFFF88, false);
		font.drawString(I18n.format("leafia.simple.targets"), l + OFF_TGT, t + HEAD_Y, 0xFFFFFF88, false);
		font.drawString(I18n.format("leafia.simple.templates"), l + OFF_LEFT, t + TPL_HDR_Y, 0xFFFFFF88, false);

		font.drawString(statusText(), l + OFF_LEFT, t + STATUS_Y, 0xFFAAAAAA, false);

		// 底部预览：还没生成过就显示链路预览，生成成功后换成「关界面才生效」的提示
		String preview = binding.isSuccessful()
				? I18n.format("leafia.simple.hint")
				: binding.describeChain(ctrl);
		font.drawString(fit(preview, COL_W + TGT_W - 4), l + OFF_LEFT, t + PREVIEW_Y, 0xFF6F9F6F, false);
	}

	private void handleScroll() {
		int wheel;
		try {
			wheel = Mouse.getDWheel();
		} catch (Throwable t) {
			return;
		}
		if (wheel == 0) return;
		int dir = wheel > 0 ? -1 : 1;
		float mx = gui.mouseX;
		float my = gui.mouseY;
		if (inListRect(mx, my, OFF_LEFT, COL_W)) {
			srcScroll = clamp(srcScroll + dir, 0, maxScroll(sources.size()));
		} else if (inListRect(mx, my, OFF_TGT, TGT_W)) {
			tgtScroll = clamp(tgtScroll + dir, 0, maxScroll(targets.size()));
		}
	}

	private boolean inListRect(float mx, float my, int offsetX, int width) {
		int l = gui.getGuiLeft();
		int t = gui.getGuiTop();
		return mx >= l + offsetX && mx <= l + offsetX + width
				&& my >= t + ROW0_Y && my <= t + ROW0_Y + LIST_ROWS * ROW_H;
	}

	private void updateLabels() {
		if (btnBack != null) btnBack.displayString = I18n.format("leafia.simple.back");
		if (btnAdvanced != null) btnAdvanced.displayString = I18n.format("leafia.simple.advanced");
		if (btnEvent != null) btnEvent.displayString = I18n.format("leafia.simple.event", binding.eventName);
		if (btnGenerate != null) btnGenerate.displayString = I18n.format("leafia.simple.generate");
		if (btnThreshold != null) {
			btnThreshold.displayString = thresholdTyping
					? ("[ " + thresholdBuffer + "_ ]")
					: (">= " + formatThreshold(binding.threshold));
		}

		for (int i = 0; i < LIST_ROWS; i++) {
			GuiButton row = srcRows[i];
			if (row != null) {
				int idx = srcScroll + i;
				row.displayString = idx >= 0 && idx < sources.size()
						? (idx == srcIndex ? "\u00bb " : "") + fit(sources.get(idx).display(), COL_W - 8)
						: "";
			}
			GuiButton trow = tgtRows[i];
			if (trow != null) {
				int idx = tgtScroll + i;
				trow.displayString = idx >= 0 && idx < targets.size()
						? (idx == tgtIndex ? "\u00bb " : "") + fit(targets.get(idx), TGT_W - 8)
						: "";
			}
		}

		for (int i = 0; i < tplButtons.length; i++) {
			GuiButton button = tplButtons[i];
			if (button == null) continue;
			if (i < templates.size()) {
				String label = I18n.format(templates.get(i).langKey);
				button.displayString = (i == tplIndex ? "\u00bb " : "") + fit(label, 43);
			} else {
				button.displayString = "";
			}
		}
	}

	private String statusText() {
		String key = binding.lastReason == null ? "leafia.simple.hint" : binding.lastReason;
		if ("leafia.simple.hint".equals(key)) {
			// 初始状态：直接把「为什么不能生成」摆出来
			if (ctrl == null) return I18n.format("leafia.simple.nolink");
			if (linkCount <= 0 && sources.isEmpty()) return I18n.format("leafia.simple.nolink");
			if (sources.isEmpty()) return I18n.format("leafia.simple.nodata");
			if (targets.isEmpty()) return I18n.format("leafia.simple.notarget");
		}
		try {
			if ("leafia.simple.ok".equals(key)) return I18n.format(key, binding.lastCount);
			return I18n.format(key);
		} catch (Throwable t) {
			return key;
		}
	}

	/** 按像素宽度截断（按钮字太长会被画到外面去）。 */
	private String fit(String text, int width) {
		if (text == null) return "";
		FontRenderer font = gui.getFontRenderer();
		if (font == null) return text;
		try {
			if (font.getStringWidth(text) <= width) return text;
			StringBuilder builder = new StringBuilder();
			for (int i = 0; i < text.length(); i++) {
				char c = text.charAt(i);
				if (font.getStringWidth(builder.toString() + c + "..") > width) break;
				builder.append(c);
			}
			return builder + "..";
		} catch (Throwable t) {
			return text;
		}
	}

	private static String formatThreshold(float value) {
		if (value == Math.round(value)) return String.valueOf((long) value);
		return String.format(Locale.ROOT, "%.2f", value);
	}

	private static int clamp(int value, int min, int max) {
		if (max < min) return min;
		return value < min ? min : (value > max ? max : value);
	}

	private static int maxScroll(int size) {
		return Math.max(0, size - LIST_ROWS);
	}
}

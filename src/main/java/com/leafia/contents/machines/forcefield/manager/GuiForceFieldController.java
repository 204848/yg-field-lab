// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import com.hbm.lib.Library;
import com.hbm.tileentity.machine.TileEntityForceField;
import com.hbm.util.I18nUtil;
import com.leafia.contents.machines.forcefield.client.PreviewState;
import com.leafia.contents.machines.forcefield.core.FieldStrength;
import com.leafia.contents.machines.forcefield.core.ForceFieldCore;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.SoundEvents;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.input.Mouse;

import java.io.IOException;
import java.util.Collections;

/**
 * 「力场控制器」的界面。
 * <p>
 * <b>布局</b>：纵向游标——每块只推进自己的高度，结构上不可能出现控件互相压盖；
 * 总高先由 {@link #computeHeight()} 算出来，再在 {@link #initGui()} 里从"最舒展"到"最紧凑"
 * 试四档度量（{@link #M_ROW}/{@link #M_SMALL}/{@link #M_GAP}/{@link #M_BTN}/{@link #M_SLIDER}），
 * 取第一个塞得下的档位，然后居中。因此 GUI scale 1~4、各种窗口尺寸都不会叠字。
 * <p>
 * <b>滑条</b>：{@code mouseClicked} 命中即进入拖拽态并立刻取值 → {@code mouseClickMove} 全程跟手
 * → {@code mouseReleased} 收尾。拖动期间发包节流到每 3 tick 一次（点击/松手必发），
 * 且这期间不接受服务端回包覆盖本地值，否则滑块会被 10 tick 一次的状态同步拉回去。
 * <p>
 * <b>观感</b>：深色渐变面板 + 双线边框 + 分段能量条（不是纯色块）+ 悬停提亮 + 禁用灰化；
 * 数值统一 {@code drawStringWithShadow} 右对齐；超宽文字自动截断加省略号，永不越界。
 * 文字只用已有 lang key（{@code title/bound/unbound/hint}）与 ASCII 短标签，不新增 lang key。
 * <p>
 * <b>预览</b>：全屏只压暗一点点、面板半透明，3D 预览在面板四周照样可见；
 * {@code PREVIEW} 按钮翻 {@link PreviewState#enabled}（纯客户端静态开关，渲染方直接读）。
 * 半径/偏移对预览的实时生效不依赖 GUI：客户端 TE 的 {@code radius} 由本体每 tick 同步，
 * 偏移由 {@code MixinTileEntityForceField} 在 {@code serialize/deserialize} 尾部同步。
 */
@SideOnly(Side.CLIENT)
public class GuiForceFieldController extends GuiScreen {

	// ══════════════════════════════════════════════════════════════════════
	// 配色
	// ══════════════════════════════════════════════════════════════════════

	private static final int COL_SCRIM_TOP = 0x30000000;
	private static final int COL_SCRIM_BOT = 0x50000000;
	private static final int COL_PANEL_TOP = 0xF0101519;
	private static final int COL_PANEL_BOT = 0xF0182027;
	private static final int COL_BORDER_OUT = 0xFF0A0E11;
	private static final int COL_BORDER_IN = 0xFF2C454F;
	private static final int COL_TITLE = 0xFF63D8CC;
	private static final int COL_LABEL = 0xFF8FA0AC;
	private static final int COL_VALUE = 0xFFD9F3EF;
	private static final int COL_DIM = 0xFF5C696F;
	private static final int COL_WARN = 0xFFE0A030;
	private static final int COL_SEP = 0xFF25373F;

	private static final int COL_BTN = 0xFF222A30;
	private static final int COL_BTN_HOVER = 0xFF33434D;
	private static final int COL_BTN_ON = 0xFF1E5F5A;
	private static final int COL_BTN_ON_HOVER = 0xFF2C847C;
	private static final int COL_BTN_OFF = 0xFF171B1F;
	private static final int COL_BTN_EDGE = 0xFF3A5058;

	private static final int COL_BAR_BACK = 0xFF0B1013;
	private static final int COL_BAR_EMPTY = 0xFF16202A;
	private static final int COL_HEALTH = 0xFF56C46B;
	private static final int COL_HEALTH_LOW = 0xFFD9564A;
	private static final int COL_POWER = 0xFFD8B23C;
	private static final int COL_ENERGY = 0xFF3FA8DC;
	private static final int COL_ABSORB = 0xFF9A7BD8;

	private static final int COL_TRACK = 0xFF0A0F13;
	private static final int COL_TRACK_FILL = 0xFF2A7C74;
	private static final int COL_KNOB = 0xFFE3F7F3;
	private static final int COL_KNOB_HOVER = 0xFFFFFFFF;
	private static final int COL_TICK = 0xFF3E5760;

	// ══════════════════════════════════════════════════════════════════════
	// 度量档位（0 = 最舒展，3 = 最紧凑）
	// ══════════════════════════════════════════════════════════════════════

	private static final int LEVELS = 4;
	private static final int[] M_ROW = {12, 11, 10, 9};
	private static final int[] M_SMALL = {9, 9, 8, 7};
	private static final int[] M_GAP = {3, 3, 2, 2};
	private static final int[] M_BTN = {14, 13, 12, 11};
	private static final int[] M_SLIDER = {10, 9, 8, 7};
	private static final int[] M_BAR = {6, 5, 5, 4};

	private static final int PAD_X = 9;
	private static final int PAD_TOP = 7;
	private static final int PAD_BOTTOM = 7;
	private static final int BTN_GAP = 4;
	private static final int KNOB_W = 7;
	private static final int TITLE_H = 11;
	private static final int LABEL_W = 52;
	private static final int VALUE_W = 58;

	// ══════════════════════════════════════════════════════════════════════
	// 按钮
	// ══════════════════════════════════════════════════════════════════════

	private static final int BTN_POWER = 0;
	private static final int BTN_AUTO = 1;
	private static final int BTN_PREVIEW = 2;
	private static final int BTN_BIND = 3;
	private static final int BTN_UNBIND = 4;
	private static final int BTN_RESET = 5;
	private static final int BTN_COUNT = 6;

	// ══════════════════════════════════════════════════════════════════════
	// 状态
	// ══════════════════════════════════════════════════════════════════════

	private final EntityPlayer player;
	private final EnumHand hand;

	/** 面板几何（绝对坐标）。 */
	private int panelX, panelY, panelW, panelH;
	/** 当前档位的行度量。 */
	private int row, rowSmall, gap, btnH, sliderHgt, barH;
	/** 内容区。 */
	private int innerX, innerW, valRight;
	/** 各行相对面板顶部的 y。 */
	private int yTitle, yBind, yRadius, ySlider, yTicks, yStrength, yHealth, yPower, yEnergy,
			yAbsorbed, yOffset, ySep, yBtn1, yBtn2, yHint;

	/** 按钮矩形（绝对坐标）。 */
	private final int[] bX = new int[BTN_COUNT];
	private final int[] bY = new int[BTN_COUNT];
	private final int[] bW = new int[BTN_COUNT];

	/** 滑条（绝对坐标）。 */
	private int sliderX, sliderY, sliderW;

	/** 滑条值（格）。拖动时是本地权威值。 */
	private double uiRadius = FieldStrength.BASE_RADIUS;
	private boolean dragging = false;
	/**
	 * 时间基准用 {@code player.ticksExisted}（20 Hz，客户端一定在走），
	 * 而不是自己数 {@code updateScreen()} 的次数——这样哪怕某一帧没被回调，节流也不会卡死。
	 */
	private int lastSendTick = -1000;
	/** 松手后到这个 tick 之前不接受服务端覆盖。 */
	private int holdUntil = 0;
	private int lastPollTick = -1000;

	/** 每 tick 刷新一次的目标缓存，避免绘制时反复扫 TE。 */
	private TileEntityForceField targetBound = null;
	private TileEntityForceField targetNearest = null;
	/** 护盾能量读数（-1 = 取不到）。 */
	private double energyCur = -1D, energyMax = -1D;

	/** 当前帧鼠标位置（hover 判定）。 */
	private int mx, my;

	public GuiForceFieldController(EntityPlayer player, EnumHand hand) {
		this.player = player;
		this.hand = hand;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 生命周期 / 布局
	// ══════════════════════════════════════════════════════════════════════

	@Override
	public void initGui() {
		// 宽度：留 12px 边距，收在 176..232（GUI scale 4 的 320 宽虚拟屏也放得下）
		this.panelW = MathHelper.clamp(this.width - 12, 176, 232);

		// 先挑一个塞得下的度量档位
		int level = LEVELS - 1;
		for (int i = 0; i < LEVELS; i++) {
			applyMetrics(i);
			if (computeHeight() <= this.height - 4) {
				level = i;
				break;
			}
		}
		applyMetrics(level);

		this.panelH = computeHeight();
		this.panelX = (this.width - panelW) / 2;
		this.panelY = Math.max(2, (this.height - panelH) / 2);

		this.innerX = panelX + PAD_X;
		this.innerW = panelW - PAD_X * 2;
		this.valRight = innerX + innerW;

		layoutRows();
		layoutButtons();

		PacketForceFieldController.clearCache();
		float r = PacketForceFieldController.cachedRadius;
		this.uiRadius = r > 0F ? r : FieldStrength.BASE_RADIUS;
		this.dragging = false;
		this.lastSendTick = -1000;
		this.lastPollTick = -1000;
		this.holdUntil = 0;

		refreshTargets();
		refreshEnergy();
		requestState();
	}

	private void applyMetrics(int level) {
		int i = MathHelper.clamp(level, 0, LEVELS - 1);
		this.row = M_ROW[i];
		this.rowSmall = M_SMALL[i];
		this.gap = M_GAP[i];
		this.btnH = M_BTN[i];
		this.sliderHgt = M_SLIDER[i];
		this.barH = M_BAR[i];
	}

	/** 纵向游标：每块只推进自己的高度，因此不存在重叠的可能。 */
	private int computeHeight() {
		int y = PAD_TOP;
		y += TITLE_H;      // 标题
		y += rowSmall;     // 绑定信息
		y += gap;
		y += row;          // RADIUS 标签 + 数值
		y += sliderHgt;    // 滑条
		y += rowSmall;     // 刻度数字
		y += gap;
		y += row * 6;      // STRENGTH / HEALTH / POWER / ENERGY / ABSORBED / OFFSET
		y += gap;
		y += 1;            // 分隔线
		y += gap;
		y += btnH;         // 按钮行 1
		y += gap;
		y += btnH;         // 按钮行 2
		y += gap;
		y += rowSmall;     // 底部提示
		y += PAD_BOTTOM;
		return y;
	}

	private void layoutRows() {
		int y = PAD_TOP;
		yTitle = y;
		y += TITLE_H;
		yBind = y;
		y += rowSmall;
		y += gap;
		yRadius = y;
		y += row;
		ySlider = y;
		y += sliderHgt;
		yTicks = y;
		y += rowSmall;
		y += gap;
		yStrength = y;
		y += row;
		yHealth = y;
		y += row;
		yPower = y;
		y += row;
		yEnergy = y;
		y += row;
		yAbsorbed = y;
		y += row;
		yOffset = y;
		y += row;
		y += gap;
		ySep = y;
		y += 1;
		y += gap;
		yBtn1 = y;
		y += btnH;
		y += gap;
		yBtn2 = y;
		y += btnH;
		y += gap;
		yHint = y;

		sliderX = innerX;
		sliderY = panelY + ySlider;
		sliderW = innerW;
	}

	private void layoutButtons() {
		int bw = (innerW - BTN_GAP * 2) / 3;
		for (int col = 0; col < 3; col++) {
			int x = innerX + col * (bw + BTN_GAP);
			bX[col] = x;
			bW[col] = bw;
			bY[col] = panelY + yBtn1;
			bX[col + 3] = x;
			bW[col + 3] = bw;
			bY[col + 3] = panelY + yBtn2;
		}
	}

	@Override
	public void updateScreen() {
		int now = now();

		// 兜底：如果松开鼠标的事件没送到（在窗口外松开、切屏……），这里收尾，
		// 否则滑块会"钉"在拖拽态上再也拖不动
		if (dragging && !Mouse.isButtonDown(0)) {
			dragging = false;
			sendRadius(true);
			holdUntil = now + 6;
		}

		refreshTargets();
		refreshEnergy();

		// 拖动期间、以及松手后的几 tick 内，不要用服务端状态覆盖本地值
		if (!dragging && now >= holdUntil) {
			float r = PacketForceFieldController.cachedRadius;
			uiRadius = r > 0F ? r : FieldStrength.BASE_RADIUS;
		}

		// 每 10 tick 拉一次完整状态（拖动时完全跳过，避免滑块被拉回）
		if (!dragging && now >= holdUntil && now - lastPollTick >= 10) {
			lastPollTick = now;
			requestState();
		}
	}

	@Override
	public boolean doesGuiPauseGame() {
		return false;
	}

	@Override
	public void onGuiClosed() {
		this.dragging = false;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 绘制
	// ══════════════════════════════════════════════════════════════════════

	@Override
	public void drawScreen(int mouseX, int mouseY, float partialTicks) {
		this.mx = mouseX;
		this.my = mouseY;

		// 只压暗一点点 + 半透明面板：面板外面的 3D 预览照样看得见
		drawGradientRect(0, 0, this.width, this.height, COL_SCRIM_TOP, COL_SCRIM_BOT);
		drawGradientRect(panelX, panelY, panelX + panelW, panelY + panelH, COL_PANEL_TOP, COL_PANEL_BOT);
		drawRect(panelX - 1, panelY - 1, panelX + panelW + 1, panelY, COL_BORDER_OUT);
		drawRect(panelX - 1, panelY + panelH, panelX + panelW + 1, panelY + panelH + 1, COL_BORDER_OUT);
		drawRect(panelX - 1, panelY, panelX, panelY + panelH, COL_BORDER_OUT);
		drawRect(panelX + panelW, panelY, panelX + panelW + 1, panelY + panelH, COL_BORDER_OUT);
		drawRect(panelX, panelY, panelX + panelW, panelY + 1, COL_BORDER_IN);
		drawRect(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, COL_BORDER_IN);

		drawTitleAndStatus();
		drawRadiusBlock();
		drawStats();
		drawSeparator();
		drawButtons();
		drawHint();
		drawHoverTooltip();
	}

	private void drawTitleAndStatus() {
		drawCenteredString(fontRenderer, I18nUtil.resolveKey("leafia.ffm.gui.title"),
				panelX + panelW / 2, panelY + yTitle, COL_TITLE);

		BlockPos bound = boundPos();
		String status;
		int color;
		if (bound != null) {
			status = I18nUtil.resolveKey("leafia.ffm.gui.bound") + "  "
					+ bound.getX() + " / " + bound.getY() + " / " + bound.getZ();
			color = targetBound != null ? COL_VALUE : COL_WARN;
			if (targetBound == null)
				status = status + "  ?";
		} else {
			status = I18nUtil.resolveKey("leafia.ffm.gui.unbound");
			color = COL_WARN;
		}
		drawCenteredString(fontRenderer, trim(status, innerW), panelX + panelW / 2, panelY + yBind, color);
	}

	private void drawRadiusBlock() {
		int labelY = panelY + yRadius;
		fontRenderer.drawString("RADIUS", innerX, labelY, COL_LABEL);

		boolean auto = !dragging && PacketForceFieldController.cachedRadius <= 0F;
		String text = auto
				? String.format("AUTO / %.0f", FieldStrength.MAX_RADIUS)
				: String.format("%.1f / %.0f", uiRadius, FieldStrength.MAX_RADIUS);
		drawRight(text, labelY, auto ? COL_DIM : COL_VALUE);

		// 轨道
		int trackY = sliderY;
		int trackH = Math.max(4, sliderHgt - 2);
		drawRect(sliderX, trackY, sliderX + sliderW, trackY + trackH, COL_TRACK);

		// 已填充部分：竖条分段，不要一条纯色长带
		int usable = Math.max(1, sliderW - KNOB_W);
		int fillW = (int) Math.round(radiusToFraction(displayRadius()) * usable);
		int segX = sliderX;
		while (segX < sliderX + fillW) {
			int right = Math.min(sliderX + fillW, segX + 3);
			drawRect(segX, trackY, right, trackY + trackH, COL_TRACK_FILL);
			segX += 4;
		}

		// 刻度：轨道内侧的 5 条暗线
		for (int i = 0; i <= 4; i++) {
			int tx = sliderX + (sliderW - 1) * i / 4;
			drawRect(tx, trackY + trackH - 2, tx + 1, trackY + trackH, COL_TICK);
		}

		// 旋钮
		boolean hovered = sliderHit(mx, my);
		int knobX = sliderX + fillW;
		drawRect(knobX, trackY - 1, knobX + KNOB_W, trackY + trackH + 1,
				(dragging || hovered) ? COL_KNOB_HOVER : COL_KNOB);
		drawRect(knobX, trackY - 1, knobX + KNOB_W, trackY, COL_BORDER_IN);

		// 刻度数字：只标 min / mid / max，放在滑条下那一行
		int tickY = panelY + yTicks;
		String min = String.format("%.0f", FieldStrength.MIN_RADIUS);
		String mid = String.format("%.0f", (FieldStrength.MIN_RADIUS + FieldStrength.MAX_RADIUS) / 2F);
		String max = String.format("%.0f", FieldStrength.MAX_RADIUS);
		fontRenderer.drawString(min, sliderX, tickY, COL_DIM);
		fontRenderer.drawString(mid, sliderX + (sliderW - fontRenderer.getStringWidth(mid)) / 2, tickY, COL_DIM);
		fontRenderer.drawString(max, sliderX + sliderW - fontRenderer.getStringWidth(max), tickY, COL_DIM);
	}

	private void drawStats() {
		float strength = PacketForceFieldController.cachedStrength;
		double absorb = FieldStrength.absorptionFor(strength);
		fontRenderer.drawString("STRENGTH", innerX, panelY + yStrength, COL_LABEL);
		drawRight(String.format("x%.2f  %.0f%%", strength, absorb * 100D),
				panelY + yStrength, COL_VALUE);

		int health = PacketForceFieldController.cachedHealth;
		int maxHealth = PacketForceFieldController.cachedMaxHealth;
		double hpRatio = ratioD(health, maxHealth);
		barRow("HEALTH", panelY + yHealth, hpRatio,
				health + "/" + maxHealth,
				hpRatio < 0.3D ? COL_HEALTH_LOW : COL_HEALTH);

		barRow("POWER", panelY + yPower,
				ratioD(PacketForceFieldController.cachedPower, PacketForceFieldController.cachedMaxPower),
				Library.getShortNumber(PacketForceFieldController.cachedPower) + "/"
						+ Library.getShortNumber(PacketForceFieldController.cachedMaxPower),
				COL_POWER);

		barRow("ENERGY", panelY + yEnergy, ratioD(energyCur, energyMax),
				energyCur < 0D ? "-" : Library.getShortNumber((long) energyCur) + "/"
						+ Library.getShortNumber((long) Math.max(0D, energyMax)),
				COL_ENERGY);

		fontRenderer.drawString("ABSORBED", innerX, panelY + yAbsorbed, COL_LABEL);
		drawRight(String.format("%.1f", PacketForceFieldController.cachedAbsorbed),
				panelY + yAbsorbed, COL_ABSORB);

		fontRenderer.drawString("OFFSET", innerX, panelY + yOffset, COL_LABEL);
		drawRight(String.format("%.2f  %.2f  %.2f",
						PacketForceFieldController.cachedOffX,
						PacketForceFieldController.cachedOffY,
						PacketForceFieldController.cachedOffZ),
				panelY + yOffset, COL_VALUE);
	}

	private void drawSeparator() {
		int y = panelY + ySep;
		drawRect(innerX, y, valRight, y + 1, COL_SEP);
	}

	private void drawButtons() {
		drawButton(BTN_POWER, PacketForceFieldController.cachedManual != 2 ? "ON" : "OFF",
				isBtnEnabled(BTN_POWER), PacketForceFieldController.cachedManual == 1);
		drawButton(BTN_AUTO, "AUTO", isBtnEnabled(BTN_AUTO),
				!dragging && PacketForceFieldController.cachedRadius <= 0F);
		drawButton(BTN_PREVIEW, "PREVIEW", true, PreviewState.isEnabled());
		drawButton(BTN_BIND, "BIND", isBtnEnabled(BTN_BIND), boundPos() != null);
		drawButton(BTN_UNBIND, "UNBIND", isBtnEnabled(BTN_UNBIND), false);
		drawButton(BTN_RESET, "RESET", isBtnEnabled(BTN_RESET), false);
	}

	private void drawHint() {
		String hint;
		if (boundPos() == null)
			hint = I18nUtil.resolveKey("leafia.ffm.gui.hint");
		else
			hint = "Ctrl+Scroll = OFFSET   Shift = reverse";
		fontRenderer.drawString(trim(hint, innerW), innerX, panelY + yHint, COL_DIM);
	}

	private void drawHoverTooltip() {
		String tip = null;
		if (sliderHit(mx, my))
			tip = "Drag to set radius (2 - 64)";
		else if (isOver(mx, my, innerX + LABEL_W, panelY + yEnergy, innerW - LABEL_W - VALUE_W, row))
			tip = "Shield energy budget";
		if (tip != null)
			drawHoveringText(Collections.singletonList(tip), mx, my);
	}

	/** 滑条的命中区（比轨道四周各大 2px，手指友好）；绘制 hover 与点击判定共用同一套坐标。 */
	private boolean sliderHit(int px, int py) {
		return isOver(px, py, sliderX - 2, sliderY - 2, sliderW + 4, sliderHgt + 4);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 绘制原语
	// ══════════════════════════════════════════════════════════════════════

	private void drawRight(String text, int y, int color) {
		fontRenderer.drawStringWithShadow(text, valRight - fontRenderer.getStringWidth(text), y, color);
	}

	/** 一行：左标签 + 中部分段条 + 右数值（标签与数值垂直居中）。 */
	private void barRow(String label, int y, double ratioValue, String text, int color) {
		fontRenderer.drawString(label, innerX, y, COL_LABEL);

		int textX = valRight - fontRenderer.getStringWidth(text);
		fontRenderer.drawStringWithShadow(text, textX, y, COL_VALUE);

		int barX = innerX + LABEL_W;
		// 条的右边界同时受"数值列"和"实际文字左边界"限制，数值再长也不会压到条上
		int barRight = Math.min(valRight - VALUE_W, textX - 4);
		int w = barRight - barX;
		if (w < 8)
			return;
		int barY = y + Math.max(0, (fontRenderer.FONT_HEIGHT - barH) / 2);
		drawBar(barX, barY, w, barH, ratioValue, color);
	}

	/** 分段能量条：底槽 → 空格 → 按比例点亮前 N 格。 */
	private void drawBar(int x, int y, int w, int h, double ratioValue, int color) {
		if (w <= 0 || h <= 0)
			return;
		drawRect(x, y, x + w, y + h, COL_BAR_BACK);
		int stride = 4;
		int cells = w / stride;
		for (int i = 0; i < cells; i++) {
			int cx = x + i * stride;
			drawRect(cx, y, cx + stride - 1, y + h, COL_BAR_EMPTY);
		}
		int used = cells * stride;
		if (used < w)
			drawRect(x + used, y, x + w, y + h, COL_BAR_EMPTY);

		int filled = (int) Math.round(MathHelper.clamp((float) ratioValue, 0F, 1F) * cells);
		for (int i = 0; i < filled; i++) {
			int cx = x + i * stride;
			drawRect(cx, y, cx + stride - 1, y + h, color);
		}
	}

	private void drawButton(int id, String text, boolean enabled, boolean on) {
		int x = bX[id];
		int y = bY[id];
		int w = bW[id];
		boolean hovered = enabled && isOver(mx, my, x, y, w, btnH);

		int bg;
		int fg;
		if (!enabled) {
			bg = COL_BTN_OFF;
			fg = COL_DIM;
		} else if (on) {
			bg = hovered ? COL_BTN_ON_HOVER : COL_BTN_ON;
			fg = COL_KNOB;
		} else {
			bg = hovered ? COL_BTN_HOVER : COL_BTN;
			fg = hovered ? COL_VALUE : COL_LABEL;
		}

		drawRect(x, y, x + w, y + btnH, bg);
		drawRect(x, y, x + w, y + 1, enabled ? COL_BTN_EDGE : COL_SEP);
		drawRect(x, y + btnH - 1, x + w, y + btnH, COL_BORDER_OUT);
		drawCenteredString(fontRenderer, trim(text, w - 4), x + w / 2,
				y + (btnH - fontRenderer.FONT_HEIGHT) / 2 + 1, fg);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 输入
	// ══════════════════════════════════════════════════════════════════════

	@Override
	protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException {
		super.mouseClicked(mouseX, mouseY, mouseButton);
		if (mouseButton != 0)
			return;

		// 滑条：命中即进入拖拽态并立刻取一次值（点击即生效，拖动继续跟手）
		if (sliderHit(mouseX, mouseY)) {
			if (targetBound != null) {
				dragging = true;
				holdUntil = 0;
				applySlider(mouseX);
				sendRadius(true);
				playClick(1.5F);
			} else {
				playDenied();
			}
			return;
		}

		for (int id = 0; id < BTN_COUNT; id++) {
			if (!isOver(mouseX, mouseY, bX[id], bY[id], bW[id], btnH))
				continue;
			if (!isBtnEnabled(id)) {
				playDenied();
				return;
			}
			onButton(id);
			return;
		}
	}

	@Override
	protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {
		super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
		if (!dragging)
			return;
		this.mx = mouseX;
		this.my = mouseY;
		applySlider(mouseX);
		sendRadius(false);   // 节流到每 3 tick 一次
	}

	@Override
	protected void mouseReleased(int mouseX, int mouseY, int state) {
		super.mouseReleased(mouseX, mouseY, state);
		if (!dragging)
			return;
		dragging = false;
		applySlider(mouseX);
		sendRadius(true);     // 松手必发
		holdUntil = now() + 6; // 等回包落地，别立刻被旧状态覆盖
		this.mx = mouseX;
		this.my = mouseY;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 按钮行为
	// ══════════════════════════════════════════════════════════════════════

	private boolean isBtnEnabled(int id) {
		return switch (id) {
			case BTN_POWER, BTN_AUTO, BTN_UNBIND, BTN_RESET -> targetBound != null;
			case BTN_BIND -> targetBound != null || targetNearest != null;
			default -> true;
		};
	}

	private void onButton(int id) {
		playClick(1F);
		switch (id) {
			case BTN_POWER -> sendAction(PacketForceFieldController.ACTION_TOGGLE_ENABLED);
			case BTN_AUTO -> sendAction(PacketForceFieldController.ACTION_FOLLOW_UPGRADES);
			case BTN_PREVIEW -> PreviewState.toggle();
			case BTN_BIND -> sendAction(PacketForceFieldController.ACTION_SCAN_BIND);
			case BTN_UNBIND -> sendAction(PacketForceFieldController.ACTION_UNBIND);
			case BTN_RESET -> sendAction(PacketForceFieldController.ACTION_RESET_OFFSET);
			default -> {
			}
		}
	}

	// ══════════════════════════════════════════════════════════════════════
	// 取数 / 发包
	// ══════════════════════════════════════════════════════════════════════

	private ItemStack controller() {
		if (player == null)
			return ItemStack.EMPTY;
		ItemStack stack = player.getHeldItem(hand);
		return stack == null ? ItemStack.EMPTY : stack;
	}

	private BlockPos boundPos() {
		return ControllerActions.readPos(controller());
	}

	/** 每 tick 刷新一次：绑定的 TE + 附近最近的 TE（BIND 未绑定时用来定位目标）。 */
	private void refreshTargets() {
		targetBound = resolveBoundTile();
		targetNearest = targetBound != null ? null : resolveNearestTile();
	}

	private TileEntityForceField resolveBoundTile() {
		ItemStack stack = controller();
		if (stack.isEmpty())
			return null;
		BlockPos pos = ControllerActions.readPos(stack);
		if (pos == null)
			return null;
		Minecraft mc = Minecraft.getMinecraft();
		if (mc.world == null)
			return null;
		if (ControllerActions.readDim(stack) != mc.world.provider.getDimension())
			return null;
		TileEntity te = mc.world.getTileEntity(pos);
		return te instanceof TileEntityForceField ? (TileEntityForceField) te : null;
	}

	private TileEntityForceField resolveNearestTile() {
		if (player == null || player.world == null)
			return null;
		BlockPos pos = ControllerActions.findNearestField(player.world, player, ControllerActions.SCAN_RANGE);
		if (pos == null)
			return null;
		TileEntity te = player.world.getTileEntity(pos);
		return te instanceof TileEntityForceField ? (TileEntityForceField) te : null;
	}

	private void requestState() {
		if (targetBound != null)
			PacketForceFieldController.requestState(targetBound);
	}

	private void sendAction(int action) {
		TileEntityForceField te = targetBound != null ? targetBound : targetNearest;
		if (te == null) {
			playDenied();
			return;
		}
		PacketForceFieldController.requestAction(te, action);
		PacketForceFieldController.requestState(te);
	}

	/** @param force true = 无视节流立刻发（点击 / 松手） */
	private void sendRadius(boolean force) {
		if (targetBound == null) {
			if (force)
				playDenied();
			return;
		}
		int now = now();
		if (!force && now >= lastSendTick && now - lastSendTick < 3)
			return;
		lastSendTick = now;
		PacketForceFieldController.requestRadius(targetBound, (float) uiRadius);
	}

	/**
	 * 护盾能量预算。
	 * <p>
	 * 单人游戏里客户端与服务端共享同一份静态 {@link ShieldRegistry}，所以这里能读到真实值；
	 * 专用服务器的客户端读不到（服务端不向客户端登记护盾），此时返回 -1，界面显示 "-" 与空条。
	 */
	private void refreshEnergy() {
		energyCur = -1D;
		energyMax = -1D;
		TileEntityForceField te = targetBound;
		if (te == null)
			return;
		World world = te.getWorld();
		if (world == null)
			return;
		double cx = te.getPos().getX() + 0.5D;
		double cy = te.getPos().getY() + 0.5D;
		double cz = te.getPos().getZ() + 0.5D;
		if (te instanceof IForceFieldControl ff) {
			cx = ff.leafia$getCenterX();
			cy = ff.leafia$getCenterY();
			cz = ff.leafia$getCenterZ();
		}
		try {
			ShieldRegistry.Shield shield = ShieldRegistry.strongestAt(world, cx, cy, cz);
			energyCur = ForceFieldCore.shieldEnergyAt(world, cx, cy, cz);
			energyMax = shield == null ? -1D : shield.capacity;
		} catch (Throwable ignored) {
			energyCur = -1D;
			energyMax = -1D;
		}
	}

	// ══════════════════════════════════════════════════════════════════════
	// 工具
	// ══════════════════════════════════════════════════════════════════════

	private double displayRadius() {
		if (dragging)
			return uiRadius;
		float r = PacketForceFieldController.cachedRadius;
		return r > 0F ? r : FieldStrength.BASE_RADIUS;
	}

	private void applySlider(int mouseX) {
		int usable = sliderW - KNOB_W;
		if (usable <= 0)
			return;
		double t = (double) (mouseX - sliderX - KNOB_W / 2) / (double) usable;
		t = MathHelper.clamp((float) t, 0F, 1F);
		double raw = FieldStrength.MIN_RADIUS + t * (FieldStrength.MAX_RADIUS - FieldStrength.MIN_RADIUS);
		// 半格步进：读数好看，也避免浮点噪声
		double snapped = Math.round(raw * 2D) / 2D;
		uiRadius = MathHelper.clamp((float) snapped, FieldStrength.MIN_RADIUS, FieldStrength.MAX_RADIUS);
	}

	private double radiusToFraction(double radius) {
		double span = FieldStrength.MAX_RADIUS - FieldStrength.MIN_RADIUS;
		if (span <= 0D)
			return 0D;
		return MathHelper.clamp((float) ((radius - FieldStrength.MIN_RADIUS) / span), 0F, 1F);
	}

	private double ratioD(double cur, double max) {
		if (max <= 0D || cur <= 0D)
			return 0D;
		return MathHelper.clamp((float) (cur / max), 0F, 1F);
	}

	private boolean isOver(int px, int py, int x, int y, int w, int h) {
		return w > 0 && h > 0 && px >= x && px < x + w && py >= y && py < y + h;
	}

	/** 本地时间基准：玩家的 ticksExisted（20 Hz，客户端必在走）。 */
	private int now() {
		return player == null ? 0 : player.ticksExisted;
	}

	/** 超宽就截断并加省略号，保证永远不越界压到别的东西。 */
	private String trim(String text, int maxWidth) {
		if (text == null)
			return "";
		if (maxWidth <= 0 || fontRenderer.getStringWidth(text) <= maxWidth)
			return text;
		String dots = "...";
		int budget = Math.max(0, maxWidth - fontRenderer.getStringWidth(dots));
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (fontRenderer.getStringWidth(sb.toString() + c) > budget)
				break;
			sb.append(c);
		}
		return sb + dots;
	}

	private void playClick(float pitch) {
		Minecraft mc = Minecraft.getMinecraft();
		if (mc.getSoundHandler() != null)
			mc.getSoundHandler().playSound(PositionedSoundRecord.getMasterRecord(SoundEvents.UI_BUTTON_CLICK, pitch));
	}

	private void playDenied() {
		playClick(0.7F);
	}
}

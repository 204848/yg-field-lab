// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import com.hbm.lib.Library;
import com.hbm.tileentity.machine.TileEntityForceField;
import com.hbm.util.I18nUtil;
import com.leafia.contents.machines.forcefield.core.FieldStrength;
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
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.io.IOException;

/**
 * 「力场控制器」的界面。
 * <p>
 * 不继承 {@code GuiContainer}：控制器没有物品槽，界面也不需要 window click——所有按钮/滑条都
 * 直接发 {@link PacketForceFieldController} 的 C2S 包（收件人是绑定的那台力场 TE），
 * 服务端复核后再落盘。这样既不用贴图（纯 {@code drawRect}），也不会踩 windowId 的坑。
 * <p>
 * 显示的数据一律是 {@link PacketForceFieldController} 的 {@code cached*}（服务端 S2C 同步），
 * 强度/吸收/能耗全部来自 {@link FieldStrength}，与 OpenComputers、控制面板同源。
 * 所有文字复用已有的 {@code leafia.ffm.gui.*} 键，偏移那几行用 ASCII 短标签，不新增 lang key。
 */
@SideOnly(Side.CLIENT)
public class GuiForceFieldController extends GuiScreen {

	private static final int W = 224;
	private static final int H = 168;

	private static final int SLIDER_X = 58;
	private static final int SLIDER_W = 150;
	private static final int SLIDER_Y = 44;
	private static final int KNOB_W = 6;

	private static final int BTN_H = 16;
	private static final int ROW1_Y = 122;
	private static final int ROW2_Y = 144;

	private static final int BTN_ENABLED_X = 8;
	private static final int BTN_ENABLED_W = 50;
	private static final int BTN_AUTO_X = 62;
	private static final int BTN_AUTO_W = 32;
	private static final int BTN_BIND_X = 8;
	private static final int BTN_BIND_W = 54;
	private static final int BTN_UNBIND_X = 68;
	private static final int BTN_UNBIND_W = 54;
	private static final int BTN_RESET_X = 128;
	private static final int BTN_RESET_W = 84;

	private static final int COL_LABEL = 0xFF9AA5B1;
	private static final int COL_VALUE = 0xFF7BE0D6;
	private static final int COL_TITLE = 0xFF3AAFA9;
	private static final int COL_TEXT = 0xFFE0E0E0;
	private static final int COL_WARN = 0xFFE0A030;

	private final EntityPlayer player;
	private final EnumHand hand;
	private int left;
	private int top;
	private boolean draggingRadius = false;
	private int syncTicker = 0;

	public GuiForceFieldController(EntityPlayer player, EnumHand hand) {
		this.player = player;
		this.hand = hand;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 生命周期
	// ══════════════════════════════════════════════════════════════════════

	@Override
	public void initGui() {
		this.left = (this.width - W) / 2;
		this.top = (this.height - H) / 2;
		this.draggingRadius = false;
		this.syncTicker = 0;
		PacketForceFieldController.clearCache();
		requestState();
	}

	@Override
	public void updateScreen() {
		// 每 10 tick 拉一次状态；比服务端定时推更省，也天然只在界面开着时开销
		if (++syncTicker % 10 == 0)
			requestState();
	}

	@Override
	public boolean doesGuiPauseGame() {
		return false;
	}

	@Override
	public void onGuiClosed() {
		this.draggingRadius = false;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 绘制
	// ══════════════════════════════════════════════════════════════════════

	@Override
	public void drawScreen(int mouseX, int mouseY, float partialTicks) {
		drawGradientRect(0, 0, this.width, this.height, 0x60101010, 0x90101010);
		drawGradientRect(left, top, left + W, top + H, 0xF0141A20, 0xF01E2731);
		drawRect(left, top, left + W, top + 1, COL_TITLE);
		drawRect(left, top + H - 1, left + W, top + H, 0xFF0A1A1E);
		drawRect(left, top, left + 1, top + H, 0xFF23343C);
		drawRect(left + W - 1, top, left + W, top + H, 0xFF23343C);
		drawRect(left + 6, top + 118, left + W - 6, top + 119, 0xFF23343C);
		drawRect(left + 6, top + 140, left + W - 6, top + 141, 0xFF23343C);

		drawSlider();
		drawButtonBox(BTN_ENABLED_X, ROW1_Y, BTN_ENABLED_W, PacketForceFieldController.cachedManual != 2);
		drawButtonBox(BTN_AUTO_X, ROW1_Y, BTN_AUTO_W, PacketForceFieldController.cachedRadius <= 0F);
		drawButtonBox(BTN_BIND_X, ROW2_Y, BTN_BIND_W, isBound());
		drawButtonBox(BTN_UNBIND_X, ROW2_Y, BTN_UNBIND_W, false);
		drawButtonBox(BTN_RESET_X, ROW2_Y, BTN_RESET_W, false);

		drawTexts();

		drawButtonLabel(BTN_ENABLED_X, ROW1_Y, BTN_ENABLED_W, I18nUtil.resolveKey(
				PacketForceFieldController.cachedManual != 2 ? "leafia.ffm.gui.enabled" : "leafia.ffm.gui.disabled"));
		drawButtonLabel(BTN_AUTO_X, ROW1_Y, BTN_AUTO_W, "AUTO");
		drawButtonLabel(BTN_BIND_X, ROW2_Y, BTN_BIND_W, I18nUtil.resolveKey("leafia.ffm.gui.bind"));
		drawButtonLabel(BTN_UNBIND_X, ROW2_Y, BTN_UNBIND_W, I18nUtil.resolveKey("leafia.ffm.gui.unbind"));
		drawButtonLabel(BTN_RESET_X, ROW2_Y, BTN_RESET_W, "RESET OFFSET");
	}

	private void drawSlider() {
		int trackY = top + SLIDER_Y;
		drawRect(left + SLIDER_X, trackY, left + SLIDER_X + SLIDER_W, trackY + 8, 0xFF0A0E12);
		int fill = (int) (radiusToFraction(getSliderValue()) * (SLIDER_W - KNOB_W));
		drawRect(left + SLIDER_X, trackY + 2, left + SLIDER_X + fill + KNOB_W / 2, trackY + 6, COL_TITLE);
		drawRect(left + SLIDER_X + fill, trackY, left + SLIDER_X + fill + KNOB_W, trackY + 8, 0xFFE0F2F1);
	}

	private void drawButtonBox(int x, int y, int w, boolean active) {
		int bx = left + x;
		int by = top + y;
		drawRect(bx, by, bx + w, by + BTN_H, active ? 0xFF2E7D76 : 0xFF2A2F36);
		drawRect(bx, by, bx + w, by + 1, COL_TITLE);
		drawRect(bx, by + BTN_H - 1, bx + w, by + BTN_H, 0xFF101418);
	}

	private void drawTexts() {
		// 标题
		drawCenteredString(fontRenderer, I18nUtil.resolveKey("leafia.ffm.gui.title"), left + W / 2, top + 6, COL_TITLE);

		// 绑定状态
		BlockPos bound = boundPos();
		String status = bound != null
				? I18nUtil.resolveKey("leafia.ffm.gui.bound") + "  " + bound.getX() + " / " + bound.getY() + " / " + bound.getZ()
				: I18nUtil.resolveKey("leafia.ffm.gui.unbound");
		drawCenteredString(fontRenderer, status, left + W / 2, top + 20, bound != null ? COL_TEXT : COL_WARN);

		// 未绑定时的操作提示
		if (bound == null) {
			String hint = I18nUtil.resolveKey("leafia.ffm.gui.hint");
			if (!hint.isEmpty())
				drawCenteredString(fontRenderer, hint, left + W / 2, top + 31, COL_WARN);
		}

		// 半径滑条
		drawString(fontRenderer, I18nUtil.resolveKey("leafia.ffm.gui.radius"), left + 8, top + SLIDER_Y, COL_LABEL);
		float radius = PacketForceFieldController.cachedRadius;
		String radiusText = radius <= 0F ? "AUTO" : String.format("%.1f", radius);
		drawString(fontRenderer, radiusText, left + W - 8 - fontRenderer.getStringWidth(radiusText), top + SLIDER_Y, COL_VALUE);

		// 遥测
		float strength = PacketForceFieldController.cachedStrength;
		drawString(fontRenderer, I18nUtil.resolveKey("leafia.ffm.gui.strength"), left + 8, top + 60, COL_LABEL);
		drawString(fontRenderer, String.format("x%.2f   %.1f%%   pwr x%.2f",
				strength,
				FieldStrength.absorptionFor(strength) * 100D,
				FieldStrength.powerFactorFor(strength)), left + 110, top + 60, COL_VALUE);

		drawRow("leafia.ffm.gui.health",
				PacketForceFieldController.cachedHealth + " / " + PacketForceFieldController.cachedMaxHealth, 72);
		drawRow("leafia.ffm.gui.power",
				Library.getShortNumber(PacketForceFieldController.cachedPower) + " / "
						+ Library.getShortNumber(PacketForceFieldController.cachedMaxPower) + "HE", 84);
		drawRow("leafia.ffm.gui.absorbed",
				String.format("%.1f", PacketForceFieldController.cachedAbsorbed), 96);

		// 球心偏移（ASCII 标签，不新增 lang key）
		drawString(fontRenderer, "OFFSET", left + 8, top + 108, COL_LABEL);
		String offset = String.format("%.2f / %.2f / %.2f",
				PacketForceFieldController.cachedOffX,
				PacketForceFieldController.cachedOffY,
				PacketForceFieldController.cachedOffZ);
		drawString(fontRenderer, offset, left + W - 8 - fontRenderer.getStringWidth(offset), top + 108, COL_VALUE);

		// 绑了但力场没响应（区块没加载 / 已被拆掉 / mixin 未生效）
		if (bound != null && PacketForceFieldController.cachedMaxHealth <= 0)
			drawCenteredString(fontRenderer, I18nUtil.resolveKey("leafia.ffm.gui.nofield"), left + W / 2, top + 31, COL_WARN);
	}

	private void drawRow(String labelKey, String value, int y) {
		drawString(fontRenderer, I18nUtil.resolveKey(labelKey), left + 8, top + y, COL_LABEL);
		drawString(fontRenderer, value, left + W - 8 - fontRenderer.getStringWidth(value), top + y, COL_VALUE);
	}

	private void drawButtonLabel(int x, int y, int w, String label) {
		int tx = left + x + w / 2;
		int ty = top + y + (BTN_H - 8) / 2 + 1;
		drawCenteredString(fontRenderer, label, tx, ty, COL_TEXT);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 输入
	// ══════════════════════════════════════════════════════════════════════

	@Override
	protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException {
		super.mouseClicked(mouseX, mouseY, mouseButton);
		if (mouseButton != 0)
			return;

		if (inRect(mouseX, mouseY, SLIDER_X - 2, SLIDER_Y - 3, SLIDER_W + 4, 14)) {
			draggingRadius = true;
			applySlider(mouseX);
			sendRadius();
			playClick(1.5F);
			return;
		}
		if (inRect(mouseX, mouseY, BTN_ENABLED_X, ROW1_Y, BTN_ENABLED_W, BTN_H)) {
			playClick(1F);
			sendAction(PacketForceFieldController.ACTION_TOGGLE_ENABLED);
			return;
		}
		if (inRect(mouseX, mouseY, BTN_AUTO_X, ROW1_Y, BTN_AUTO_W, BTN_H)) {
			playClick(1F);
			sendAction(PacketForceFieldController.ACTION_FOLLOW_UPGRADES);
			return;
		}
		if (inRect(mouseX, mouseY, BTN_BIND_X, ROW2_Y, BTN_BIND_W, BTN_H)) {
			playClick(1F);
			bindNearest();
			return;
		}
		if (inRect(mouseX, mouseY, BTN_UNBIND_X, ROW2_Y, BTN_UNBIND_W, BTN_H)) {
			playClick(0.8F);
			sendAction(PacketForceFieldController.ACTION_UNBIND);
			return;
		}
		if (inRect(mouseX, mouseY, BTN_RESET_X, ROW2_Y, BTN_RESET_W, BTN_H)) {
			playClick(1F);
			sendAction(PacketForceFieldController.ACTION_RESET_OFFSET);
		}
	}

	@Override
	protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {
		super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
		if (draggingRadius)
			applySlider(mouseX);
	}

	@Override
	protected void mouseReleased(int mouseX, int mouseY, int state) {
		super.mouseReleased(mouseX, mouseY, state);
		if (draggingRadius) {
			draggingRadius = false;
			// 松手才真的下发，避免拖动过程把服务端刷爆
			sendRadius();
		}
	}

	// ══════════════════════════════════════════════════════════════════════
	// 发包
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

	private boolean isBound() {
		return boundPos() != null;
	}

	/** 当前绑定的力场 TE（客户端侧，未加载则 null）。 */
	private TileEntityForceField boundTile() {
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

	private void requestState() {
		TileEntityForceField te = boundTile();
		if (te != null)
			PacketForceFieldController.requestState(te);
	}

	private void sendAction(int action) {
		TileEntityForceField te = boundTile();
		if (te == null)
			te = nearestTile();
		if (te == null) {
			playDenied();
			return;
		}
		PacketForceFieldController.requestAction(te, action);
		PacketForceFieldController.requestState(te);
	}

	private void sendRadius() {
		TileEntityForceField te = boundTile();
		if (te == null) {
			playDenied();
			return;
		}
		PacketForceFieldController.requestRadius(te, PacketForceFieldController.cachedRadius);
	}

	/**
	 * BIND 按钮：还没绑定时按附近最近的力场找目标（纯客户端世界查询，只用来决定包发给谁），
	 * 真正的绑定由服务端 {@code ActionScanBind} 复核距离后写入。
	 */
	private void bindNearest() {
		TileEntityForceField te = boundTile();
		if (te == null)
			te = nearestTile();
		if (te == null) {
			playDenied();
			return;
		}
		PacketForceFieldController.requestAction(te, PacketForceFieldController.ACTION_SCAN_BIND);
	}

	private TileEntityForceField nearestTile() {
		if (player == null || player.world == null)
			return null;
		BlockPos pos = ControllerActions.findNearestField(player.world, player, ControllerActions.SCAN_RANGE);
		if (pos == null)
			return null;
		TileEntity te = player.world.getTileEntity(pos);
		return te instanceof TileEntityForceField ? (TileEntityForceField) te : null;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 工具
	// ══════════════════════════════════════════════════════════════════════

	private boolean inRect(int mouseX, int mouseY, int x, int y, int w, int h) {
		int ax = left + x;
		int ay = top + y;
		return mouseX >= ax && mouseX < ax + w && mouseY >= ay && mouseY < ay + h;
	}

	private float getSliderValue() {
		float r = PacketForceFieldController.cachedRadius;
		return MathHelper.clamp(r > 0F ? r : FieldStrength.BASE_RADIUS, FieldStrength.MIN_RADIUS, FieldStrength.MAX_RADIUS);
	}

	private float radiusToFraction(float radius) {
		float span = FieldStrength.MAX_RADIUS - FieldStrength.MIN_RADIUS;
		if (span <= 0F)
			return 0F;
		return MathHelper.clamp((radius - FieldStrength.MIN_RADIUS) / span, 0F, 1F);
	}

	private void applySlider(int mouseX) {
		float t = (float) (mouseX - (left + SLIDER_X)) / (float) (SLIDER_W - KNOB_W);
		t = MathHelper.clamp(t, 0F, 1F);
		float raw = FieldStrength.MIN_RADIUS + t * (FieldStrength.MAX_RADIUS - FieldStrength.MIN_RADIUS);
		// 半格步进：读数好看，也避免浮点噪声
		float snapped = Math.round(raw * 2F) / 2F;
		PacketForceFieldController.cachedRadius = FieldStrength.clampRadius(snapped);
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

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.client;

import com.hbm.tileentity.machine.TileEntityForceField;
import com.leafia.AddonBase;
import com.leafia.contents.machines.forcefield.core.IFieldControllerItem;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import com.leafia.contents.machines.forcefield.manager.ControllerActions;
import com.leafia.contents.machines.forcefield.manager.PacketForceFieldController;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * 手握「力场控制器」+ 按住 Ctrl 滚轮 → 让护盾球心沿着<b>面朝方向</b>移动（Shift 反向）。
 * <p>
 * 链路：本类（纯客户端输入）→ {@link PacketForceFieldController#requestOffset} →
 * LeafiaPacket C2S（收件人 = 绑定的力场方块）→ {@code MixinTileEntityForceField#onReceivePacketServer}
 * → {@link ControllerActions#addOffset} 复核 → {@code IForceFieldControl#leafia$setOffset}
 * → mixin clamp 到 ±64 + {@code markShieldDirty()}。
 * <p>
 * 客户端<b>不改任何服务端状态</b>，也不预演位移（宁可慢半格，也不要出现"客户端动了服务端没动"的错位）。
 * <p>
 * 1.12.2 的滚轮事件是 {@link InputEvent.MouseInputEvent}（{@code net.minecraftforge.client.event.InputEvent}
 * 是 1.13+ 才有的类），滚轮量从 {@code Mouse.getEventDWheel()} 取，一格 = ±120。
 * 该事件<b>不可取消</b>，所以"顺带切换快捷栏"用下一 tick 还原槽位的方式抵消。
 */
@Mod.EventBusSubscriber(modid = AddonBase.MODID, value = Side.CLIENT)
public final class ControllerScrollHandler {

	/** 需要还原的快捷栏槽位；-1 = 无需还原。 */
	private static int restoreSlot = -1;
	/** 还要还原几次 tick（客户端 tick 的 START/END 各还原一次，防止被同 tick 的输入循环覆盖）。 */
	private static int restoreTicks = 0;

	private ControllerScrollHandler() {
	}

	@SubscribeEvent
	public static void onMouseInput(InputEvent.MouseInputEvent event) {
		// 只认滚轮；鼠标按键也会触发本事件
		int dwheel = Mouse.getEventDWheel();
		if (dwheel != 0)
			handleScroll(dwheel > 0 ? 1D : -1D);
	}

	/**
	 * 1.12.2 的 Forge <b>不会</b>为滚轮触发 {@code MouseInputEvent}（只对按键触发），
	 * 所以真正的入口是这个每 tick 的轮询：{@code Mouse.getDWheel()} 在 {@code Mouse.next()} 之后才被清零，
	 * 客户端 tick 的 START 阶段仍然读得到本帧的滚轮量。
	 * <p>
	 * 滚轮默认会切快捷栏（{@code EntityPlayerSP} 里读的是同一个 dwheel），所以这里记下槽位并在
	 * 本 tick 的 END 与下一 tick 的 START 各还原一次，抵消掉那次切换。
	 */
	@SubscribeEvent
	public static void onClientTick(TickEvent.ClientTickEvent event) {
		if (event.phase == TickEvent.Phase.START) {
			int dwheel = Mouse.getDWheel();
			if (dwheel != 0)
				handleScroll(dwheel > 0 ? 1D : -1D);
		}
		// 还原快捷栏（两个阶段都试，避免被同 tick 的输入循环覆盖）
		if (restoreTicks > 0) {
			Minecraft mc = Minecraft.getMinecraft();
			if (mc.player != null && restoreSlot >= 0 && restoreSlot < 9
					&& mc.player.inventory.currentItem != restoreSlot)
				mc.player.inventory.currentItem = restoreSlot;
			if (event.phase == TickEvent.Phase.END)
				restoreTicks--;
		}
	}

	private static void handleScroll(double scroll) {
		Minecraft mc = Minecraft.getMinecraft();
		if (mc == null || mc.player == null || mc.world == null)
			return;
		// 界面开着时不抢滚轮
		if (mc.currentScreen != null)
			return;

		if (!Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) && !Keyboard.isKeyDown(Keyboard.KEY_RCONTROL))
			return;

		EntityPlayer player = mc.player;
		ItemStack held = ControllerActions.findHeldController(player);
		if (held.isEmpty() || !(held.getItem() instanceof IFieldControllerItem controller))
			return;

		BlockPos bound = controller.leafia$getBoundField(held);
		if (bound == null)
			return;
		if (controller.leafia$getBoundDim(held) != mc.world.provider.getDimension())
			return;

		TileEntity te = mc.world.getTileEntity(bound);
		if (!(te instanceof TileEntityForceField field) || !(te instanceof IForceFieldControl))
			return;
		if (player.getDistanceSq(bound.getX() + 0.5D, bound.getY() + 0.5D, bound.getZ() + 0.5D)
				> ControllerActions.MAX_BIND_DISTANCE * ControllerActions.MAX_BIND_DISTANCE)
			return;

		// Shift = 反向
		if (player.isSneaking())
			scroll = -scroll;

		Vec3d look = player.getLookVec();
		double step = ControllerActions.SCROLL_STEP * scroll;
		double dx = look.x * step;
		double dy = look.y * step;
		double dz = look.z * step;
		if (dx == 0D && dy == 0D && dz == 0D)
			return;

		PacketForceFieldController.requestOffset(field, dx, dy, dz);

		// 记下槽位：滚轮那一帧会切到相邻槽，tick 内还原
		restoreSlot = player.inventory.currentItem;
		restoreTicks = 2;
	}
}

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
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import org.lwjgl.input.Keyboard;

/**
 * 手握「力场控制器」+ 按住 Ctrl 滚轮 → 让护盾球心沿着<b>面朝方向</b>移动（Shift 反向）。
 * <p>
 * 链路：本类（纯客户端输入）→ {@link PacketForceFieldController#requestOffset} →
 * LeafiaPacket C2S（收件人 = 绑定的力场方块）→ {@code MixinTileEntityForceField#onReceivePacketServer}
 * → {@link ControllerActions#addOffset} 复核 → {@code IForceFieldControl#leafia$setOffset}
 * → mixin clamp 到 ±64 + {@code markShieldDirty()}。
 * <p>
 * 客户端<b>不改任何服务端状态</b>，也不预演位移（宁可慢半格也不要出现"客户端动了服务端没动"的错位）。
 * 用 {@code @Mod.EventBusSubscriber(value = Side.CLIENT)} 自动挂到 Forge 事件总线，因此不需要改动
 * 代理/初始化代码；{@code value = Side.CLIENT} 让专用服务端根本不注册这个类（类里引用了
 * {@code Minecraft}，只能用懒加载的方式待在客户端）。
 * <p>
 * 特意<b>不加</b>类级 {@code @SideOnly}：ASM 数据表与类剥离的执行顺序在这里没保证，
 * 靠 {@code EventBusSubscriber} 的 side 过滤已经足够，而且类加载本身不会触发
 * {@code Minecraft} 的链接（方法体是惰性验证的）。
 */
@Mod.EventBusSubscriber(modid = AddonBase.MODID, value = Side.CLIENT)
public final class ControllerScrollHandler {

	private ControllerScrollHandler() {
	}

	@SubscribeEvent
	public static void onMouseScroll(InputEvent.MouseScrollEvent event) {
		Minecraft mc = Minecraft.getMinecraft();
		if (mc == null || mc.player == null || mc.world == null)
			return;
		// 界面开着时不抢滚轮（界面里滚轮留给以后可能加的偏移微调）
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

		double scroll = event.getScrollDelta();
		if (scroll == 0D)
			return;

		// Shift = 反向（潜行也顺手取反，逻辑一致）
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
		// 吞掉这次滚轮，否则会顺便切换快捷栏
		event.setCanceled(true);
	}
}

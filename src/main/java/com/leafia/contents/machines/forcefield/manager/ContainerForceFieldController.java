// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;

/**
 * 「力场控制器」的容器：<b>没有物品槽</b>，纯参数界面。
 * <p>
 * 它存在的唯一理由是本体 {@code GuiHandler} 的物品分支要求
 * {@link com.hbm.tileentity.IGUIProvider#provideContainer} 返回一个非 null 的 {@link Container}
 * （{@code NetworkRegistry.openGui} 只有在服务端容器非 null 时才会发 {@code SPacketOpenWindow}），
 * 同时也是"玩家不在附近/把控制器丢掉了就自动关界面"的检查点——{@code EntityPlayerMP} 每 tick 都会调
 * {@link #canInteractWith(EntityPlayer)}，返回 false 时会 {@code closeContainer()}。
 * <p>
 * 参数同步与按钮动作走 {@link PacketForceFieldController}（目标是力场 TE），
 * 不经过容器的 window click，因此不需要任何 Slot，也不受 windowId 一致性的影响。
 */
public class ContainerForceFieldController extends Container {

	private final EntityPlayer player;
	private final EnumHand hand;

	public ContainerForceFieldController(EntityPlayer player, EnumHand hand) {
		this.player = player;
		this.hand = hand;
	}

	public EntityPlayer getPlayer() {
		return player;
	}

	public EnumHand getHand() {
		return hand;
	}

	/** 当前手持的控制器（玩家换手/换槽位后会变，所以每次现取）。 */
	public ItemStack getController() {
		if (player == null)
			return ItemStack.EMPTY;
		ItemStack stack = player.getHeldItem(hand);
		return stack == null ? ItemStack.EMPTY : stack;
	}

	public boolean holdsController() {
		return ControllerActions.isController(getController());
	}

	@Override
	public boolean canInteractWith(EntityPlayer playerIn) {
		// 同一个人、且手上还拿着控制器；否则服务端会主动关掉界面
		return playerIn == player && holdsController();
	}
}

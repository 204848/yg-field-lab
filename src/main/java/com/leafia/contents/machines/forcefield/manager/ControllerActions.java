// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import com.hbm.tileentity.machine.TileEntityForceField;
import com.leafia.contents.machines.forcefield.core.FieldStrength;
import com.leafia.contents.machines.forcefield.core.IFieldControllerItem;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.play.server.SPacketSetSlot;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 「力场控制器」物品的全部服务端权威操作，集中放在这里。
 * <p>
 * 之所以不把这些逻辑塞进 {@link ItemForceFieldController}：GUI 按钮、Ctrl+滚轮位移包、Shift+右键绑定
 * 三条入口都要走同一套校验，散在三个类里迟早会有一处漏掉距离检查。这里所有写入方法都要求
 * <b>服务端 + 玩家手持控制器 + 距离 ≤ {@link #MAX_BIND_DISTANCE}</b>，客户端调用只会拿到 false。
 * <p>
 * NBT 键名（写在控制器 {@link ItemStack} 上）：
 * <ul>
 *   <li>{@code hasField} / {@code fieldDim} / {@code fieldX} / {@code fieldY} / {@code fieldZ}</li>
 * </ul>
 */
public final class ControllerActions {

	/** 绑定/操作的最远距离（格）。 */
	public static final int MAX_BIND_DISTANCE = 64;
	/** 球心偏移的硬上限（格），与 mixin 里的 clamp 保持一致。 */
	public static final double MAX_OFFSET = 64D;
	/** Ctrl+滚轮每一格的位移量（格）。 */
	public static final double SCROLL_STEP = 0.5D;
	/** BIND 按钮扫描范围（格）。 */
	public static final int SCAN_RANGE = 32;

	public static final String NBT_HAS = "hasField";
	public static final String NBT_DIM = "fieldDim";
	public static final String NBT_X = "fieldX";
	public static final String NBT_Y = "fieldY";
	public static final String NBT_Z = "fieldZ";

	private ControllerActions() {
	}

	// ══════════════════════════════════════════════════════════════════════
	// 控制器识别 / NBT
	// ══════════════════════════════════════════════════════════════════════

	public static boolean isController(ItemStack stack) {
		return stack != null && !stack.isEmpty() && stack.getItem() instanceof IFieldControllerItem;
	}

	/** 主手优先、副手其次；没有就返回 {@link ItemStack#EMPTY}。 */
	public static ItemStack findHeldController(EntityPlayer player) {
		if (player == null)
			return ItemStack.EMPTY;
		ItemStack main = player.getHeldItemMainhand();
		if (isController(main))
			return main;
		ItemStack off = player.getHeldItemOffhand();
		if (isController(off))
			return off;
		return ItemStack.EMPTY;
	}

	public static void writeBinding(ItemStack stack, int dim, BlockPos pos) {
		if (stack == null || stack.isEmpty() || pos == null)
			return;
		NBTTagCompound tag = stack.getTagCompound();
		if (tag == null) {
			tag = new NBTTagCompound();
			stack.setTagCompound(tag);
		}
		tag.setBoolean(NBT_HAS, true);
		tag.setInteger(NBT_DIM, dim);
		tag.setInteger(NBT_X, pos.getX());
		tag.setInteger(NBT_Y, pos.getY());
		tag.setInteger(NBT_Z, pos.getZ());
	}

	public static void clearBinding(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasTagCompound())
			return;
		NBTTagCompound tag = stack.getTagCompound();
		if (tag == null)
			return;
		tag.removeTag(NBT_HAS);
		tag.removeTag(NBT_DIM);
		tag.removeTag(NBT_X);
		tag.removeTag(NBT_Y);
		tag.removeTag(NBT_Z);
	}

	@Nullable
	public static BlockPos readPos(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasTagCompound())
			return null;
		NBTTagCompound tag = stack.getTagCompound();
		if (tag == null || !tag.getBoolean(NBT_HAS))
			return null;
		return new BlockPos(tag.getInteger(NBT_X), tag.getInteger(NBT_Y), tag.getInteger(NBT_Z));
	}

	public static int readDim(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasTagCompound())
			return Integer.MIN_VALUE;
		NBTTagCompound tag = stack.getTagCompound();
		if (tag == null || !tag.getBoolean(NBT_HAS) || !tag.hasKey(NBT_DIM))
			return Integer.MIN_VALUE;
		return tag.getInteger(NBT_DIM);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 查找
	// ══════════════════════════════════════════════════════════════════════

	/** 玩家视线指向的力场方块；不是力场/没打中则 null。客户端也能安全调用（纯几何 + 世界查询）。 */
	@Nullable
	public static BlockPos raycastField(World world, EntityPlayer player) {
		if (world == null || player == null)
			return null;
		RayTraceResult ray = player.rayTrace(MAX_BIND_DISTANCE, 1.0F);
		if (ray == null || ray.typeOfHit != RayTraceResult.Type.BLOCK || ray.getBlockPos() == null)
			return null;
		BlockPos pos = ray.getBlockPos();
		TileEntity te = world.getTileEntity(pos);
		return te instanceof IForceFieldControl ? pos : null;
	}

	/**
	 * 距离玩家最近（且落在 {@code range} 内）的力场。
	 * 客户端会用到它给 BIND 按钮找出目标坐标——只读查询，不写任何状态。
	 */
	@Nullable
	public static BlockPos findNearestField(World world, EntityPlayer player, double range) {
		if (world == null || player == null)
			return null;
		double r2 = range * range;
		BlockPos origin = player.getPosition();
		List<TileEntity> snapshot = new ArrayList<>(world.loadedTileEntityList);
		BlockPos best = null;
		double bestDist = Double.MAX_VALUE;
		for (TileEntity te : snapshot) {
			if (te == null || te.isInvalid())
				continue;
			if (te.getWorld() != world)
				continue;
			if (!(te instanceof IForceFieldControl))
				continue;
			BlockPos tp = te.getPos();
			double dx = tp.getX() + 0.5D - origin.getX();
			double dy = tp.getY() + 0.5D - origin.getY();
			double dz = tp.getZ() + 0.5D - origin.getZ();
			double d = dx * dx + dy * dy + dz * dz;
			if (d > r2)
				continue;
			if (d < bestDist) {
				bestDist = d;
				best = tp;
			}
		}
		return best;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 校验
	// ══════════════════════════════════════════════════════════════════════

	/**
	 * 通用校验：服务端、玩家手持控制器、同一世界、距离 ≤ 64。
	 *
	 * @param requireBound true 时还要求控制器的 NBT 绑定就是这个力场（偏移/半径等"操控"必须满足；
	 *                     绑定动作本身不需要）
	 */
	public static boolean canControl(@Nullable TileEntityForceField te, @Nullable EntityPlayer player, boolean requireBound) {
		if (te == null || player == null)
			return false;
		World world = te.getWorld();
		if (world == null || world.isRemote)
			return false;
		if (player.world != world)
			return false;
		ItemStack held = findHeldController(player);
		if (held.isEmpty())
			return false;
		BlockPos pos = te.getPos();
		if (player.getDistanceSq(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)
				> (double) MAX_BIND_DISTANCE * MAX_BIND_DISTANCE)
			return false;
		if (!requireBound)
			return true;
		BlockPos bound = readPos(held);
		if (bound == null || !bound.equals(pos))
			return false;
		return readDim(held) == world.provider.getDimension();
	}

	// ══════════════════════════════════════════════════════════════════════
	// 绑定 / 解绑
	// ══════════════════════════════════════════════════════════════════════

	/** Shift+右键 / BIND 按钮：把这个力场写进控制器 NBT。 */
	public static boolean bind(ItemStack stack, World world, @Nullable BlockPos pos, EntityPlayer player) {
		if (world == null || world.isRemote || pos == null || player == null)
			return false;
		if (!isController(stack))
			return false;
		if (!world.isBlockLoaded(pos))
			return false;
		if (player.getDistanceSq(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)
				> (double) MAX_BIND_DISTANCE * MAX_BIND_DISTANCE) {
			message(player, "leafia.ffm.gui.nofield", null);
			return false;
		}
		TileEntity te = world.getTileEntity(pos);
		if (!(te instanceof IForceFieldControl)) {
			message(player, "leafia.ffm.gui.nofield", null);
			return false;
		}
		writeBinding(stack, world.provider.getDimension(), pos);
		syncHeld(player);
		message(player, "leafia.ffm.gui.bound", pos);
		return true;
	}

	/** UNBIND 按钮：清掉 NBT，力场本身保持当前参数不动。 */
	public static boolean unbind(ItemStack stack, EntityPlayer player) {
		if (!isController(stack))
			return false;
		if (readPos(stack) == null)
			return false;
		clearBinding(stack);
		syncHeld(player);
		if (player != null)
			message(player, "leafia.ffm.gui.unbound", null);
		return true;
	}

	/** BIND 按钮：扫描最近的力场并绑定。 */
	public static boolean scanAndBind(ItemStack stack, EntityPlayer player, int range) {
		if (player == null || player.world == null || player.world.isRemote)
			return false;
		BlockPos target = findNearestField(player.world, player, range);
		return bind(stack, player.world, target, player);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 参数写入（全部服务端权威）
	// ══════════════════════════════════════════════════════════════════════

	public static boolean setRadius(TileEntityForceField te, EntityPlayer player, float radius) {
		if (!canControl(te, player, true))
			return false;
		IForceFieldControl ff = (IForceFieldControl) te;
		if (radius <= 0F)
			ff.leafia$setCustomRadius(-1F);
		else
			ff.leafia$setCustomRadius(FieldStrength.clampRadius(radius));
		ff.leafia$markShieldDirty();
		te.markDirty();
		return true;
	}

	public static boolean toggleEnabled(TileEntityForceField te, EntityPlayer player) {
		if (!canControl(te, player, true))
			return false;
		IForceFieldControl ff = (IForceFieldControl) te;
		Boolean current = ff.leafia$getManualEnabled();
		boolean now = current != null ? !current : !te.isOn;
		ff.leafia$setManualEnabled(now);
		ff.leafia$markShieldDirty();
		te.markDirty();
		return true;
	}

	/**
	 * Ctrl+滚轮的落点：把当前偏移加上 {@code (dx,dy,dz)}，clamp 到 ±{@link #MAX_OFFSET}。
	 * 增量语义而不是绝对值，所以丢了/重发一包最多是多挪半格，不会跳变。
	 */
	public static boolean addOffset(TileEntityForceField te, EntityPlayer player, double dx, double dy, double dz) {
		if (!canControl(te, player, true))
			return false;
		if (!isFinite(dx) || !isFinite(dy) || !isFinite(dz))
			return false;
		IForceFieldControl ff = (IForceFieldControl) te;
		double nx = clampOffset(ff.leafia$getOffsetX() + dx);
		double ny = clampOffset(ff.leafia$getOffsetY() + dy);
		double nz = clampOffset(ff.leafia$getOffsetZ() + dz);
		ff.leafia$setOffset(nx, ny, nz);
		PacketForceFieldController.sendStateTo(te, player);
		return true;
	}

	public static boolean resetOffset(TileEntityForceField te, EntityPlayer player) {
		if (!canControl(te, player, true))
			return false;
		IForceFieldControl ff = (IForceFieldControl) te;
		ff.leafia$resetOffset();
		te.markDirty();
		PacketForceFieldController.sendStateTo(te, player);
		return true;
	}

	public static double clampOffset(double v) {
		return Math.max(-MAX_OFFSET, Math.min(MAX_OFFSET, v));
	}

	// ══════════════════════════════════════════════════════════════════════
	// 手持槽同步
	// ══════════════════════════════════════════════════════════════════════

	/**
	 * 改完 NBT 立刻把那一格单独发给客户端。
	 * <p>
	 * 必需：不这么做客户端手上的 {@link ItemStack} 还是旧的（绑定信息只在服务端），
	 * 于是 GUI 会一直显示"未绑定"、Ctrl+滚轮也会因为读不到绑定坐标而毫无反应。
	 * 直接发 {@code SPacketSetSlot} 而不是调 {@code EntityPlayerMP#sendSlotContents}：
	 * 后者对 {@code ContainerPlayer} 会直接跳过不发（1.12 的行为）。
	 */
	public static void syncHeld(@Nullable EntityPlayer player) {
		if (!(player instanceof EntityPlayerMP mp))
			return;
		InventoryPlayer inv = mp.inventory;
		if (inv == null)
			return;
		int hotbar = inv.currentItem;
		ItemStack main = inv.getStackInSlot(hotbar);
		int slot;
		ItemStack stack;
		if (isController(main)) {
			slot = 36 + hotbar;
			stack = main;
		} else {
			ItemStack off = inv.getStackInSlot(40);
			if (!isController(off))
				return;
			slot = 45;
			stack = off;
		}
		mp.connection.sendPacket(new SPacketSetSlot(mp.inventoryContainer.windowId, slot, stack.copy()));
	}

	private static boolean isFinite(double v) {
		return !Double.isNaN(v) && !Double.isInfinite(v);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 聊天栏提示（走 TextComponentTranslation，客户端自己本地化，服务端不需要 lang）
	// ══════════════════════════════════════════════════════════════════════

	static void message(EntityPlayer player, String key, @Nullable BlockPos pos) {
		if (player == null)
			return;
		ITextComponent msg = new TextComponentTranslation(key);
		if (pos != null)
			msg.appendSibling(new TextComponentString(
					" " + pos.getX() + " / " + pos.getY() + " / " + pos.getZ()));
		player.sendMessage(msg);
	}
}

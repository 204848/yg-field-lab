// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import com.hbm.tileentity.machine.TileEntityForceField;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import com.leafia.dev.container_utility.LeafiaPacket;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * 「力场控制器」的两端同步包。
 * <p>
 * <b>为什么不用新的 SimpleNetworkWrapper 通道</b>：注册一个通道要动 {@code AddonPacketRegister}，
 * 而这个类只在 {@code manager} 包内。这里直接复用 addon 已经注册好的
 * {@link LeafiaPacket} 通用通道（{@code AddonPacketRegister} 里那两条 SERVER/CLIENT 的
 * {@code LeafiaPacket.Handler}），把<b>目标力场 TE 自己</b>当成收件人：
 * <ul>
 *   <li>{@code MixinTileEntityForceField} 让 {@code TileEntityForceField} 实现
 *       {@code LeafiaPacketReceiver}，于是 {@code LeafiaPacket._start(te)} 就能直接落到它身上；</li>
 *   <li>C2S：客户端把包发给"绑定的那个力场方块坐标"，服务端 {@code Handler} 按坐标取 TE 再回调
 *       {@code onReceivePacketServer}，天然带上了"必须知道方块坐标 + 方块必须加载"的门槛；</li>
 *   <li>S2C：服务端 {@code __sendToClient(player)} 只发给开界面/操作的这个玩家。</li>
 * </ul>
 * 客户端 GUI 只读本类的 {@code cached*} 静态字段；服务端永远是权威。
 */
public final class PacketForceFieldController {

	/** 与 {@code MixinTileEntityForceField#getPacketIdentifier()} 必须一字不差（比对的是 hashCode）。 */
	public static final String PACKET_ID = "FF_CONTROLLER";

	// ── 服务端 → 客户端 ──
	public static final byte S2C_RADIUS = 0;
	public static final byte S2C_STRENGTH = 1;
	public static final byte S2C_HEALTH = 2;
	public static final byte S2C_MAX_HEALTH = 3;
	public static final byte S2C_POWER = 4;
	public static final byte S2C_MAX_POWER = 5;
	public static final byte S2C_FIELD_ON = 6;
	public static final byte S2C_ABSORBED = 7;
	/** double[]{x,y,z}，偏移本身。 */
	public static final byte S2C_OFFSET = 8;
	/** Byte：0 = 跟随原版，1 = 手动开，2 = 手动关。 */
	public static final byte S2C_MANUAL = 9;

	// ── 客户端 → 服务端 ──
	/** Boolean.TRUE：请求一份完整状态。 */
	public static final byte C2S_REQUEST = 19;
	/** double[]{dx,dy,dz}：Ctrl+滚轮位移增量。 */
	public static final byte C2S_OFFSET = 20;
	/** Integer：{@link #ACTION_*}。 */
	public static final byte C2S_ACTION = 21;
	/** Float：&lt;= 0 表示跟随升级件。 */
	public static final byte C2S_RADIUS = 22;

	public static final int ACTION_TOGGLE_ENABLED = 1;
	public static final int ACTION_SCAN_BIND = 2;
	public static final int ACTION_UNBIND = 3;
	public static final int ACTION_RESET_OFFSET = 4;
	public static final int ACTION_FOLLOW_UPGRADES = 5;

	// ══════════════════════════════════════════════════════════════════════
	// 客户端缓存（GUI 只读）
	// ══════════════════════════════════════════════════════════════════════

	public static float cachedRadius = -1F;
	public static float cachedStrength = 1F;
	public static int cachedHealth = 0;
	public static int cachedMaxHealth = 0;
	public static long cachedPower = 0L;
	public static long cachedMaxPower = 0L;
	public static boolean cachedFieldOn = false;
	public static double cachedAbsorbed = 0D;
	public static double cachedOffX = 0D;
	public static double cachedOffY = 0D;
	public static double cachedOffZ = 0D;
	public static byte cachedManual = 0;

	private PacketForceFieldController() {
	}

	/** 打开界面时清一次，避免看到上一次绑定的力场读数。 */
	@SideOnly(Side.CLIENT)
	public static void clearCache() {
		cachedRadius = -1F;
		cachedStrength = 1F;
		cachedHealth = 0;
		cachedMaxHealth = 0;
		cachedPower = 0L;
		cachedMaxPower = 0L;
		cachedFieldOn = false;
		cachedAbsorbed = 0D;
		cachedOffX = 0D;
		cachedOffY = 0D;
		cachedOffZ = 0D;
		cachedManual = 0;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 服务端 → 客户端
	// ══════════════════════════════════════════════════════════════════════

	/** 把整份状态发给一个玩家；只应在服务端调用。 */
	public static void sendStateTo(TileEntityForceField te, EntityPlayer player) {
		if (te == null || player == null)
			return;
		World world = te.getWorld();
		if (world == null || world.isRemote)
			return;
		try {
			// TileEntityForceField 只有在 mixin 生效后才 implements IForceFieldControl，编译期只能强转
			IForceFieldControl ff = (IForceFieldControl) te;
			LeafiaPacket packet = LeafiaPacket._start(te);
			packet.__write(S2C_RADIUS, ff.leafia$getCustomRadius())
					.__write(S2C_STRENGTH, ff.leafia$getShieldStrength())
					.__write(S2C_HEALTH, te.health)
					.__write(S2C_MAX_HEALTH, te.maxHealth)
					.__write(S2C_POWER, te.power)
					.__write(S2C_MAX_POWER, te.getMaxPower())
					.__write(S2C_FIELD_ON, te.isOn)
					.__write(S2C_ABSORBED, ff.leafia$getAbsorbedDamage())
					.__write(S2C_OFFSET, new double[]{ff.leafia$getOffsetX(), ff.leafia$getOffsetY(), ff.leafia$getOffsetZ()})
					.__write(S2C_MANUAL, manualCode(ff.leafia$getManualEnabled()));
			packet.__sendToClient(player);
		} catch (Throwable ignored) {
			// 收件人还没加载区块 / 通道没注册：GUI 顶多显示 0，不该把游戏崩掉
		}
	}

	private static byte manualCode(Boolean manual) {
		if (manual == null)
			return 0;
		return manual ? (byte) 1 : (byte) 2;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 客户端 → 服务端
	// ══════════════════════════════════════════════════════════════════════

	/** 客户端请求一份完整状态（开界面时 + 每 10 tick）。 */
	@SideOnly(Side.CLIENT)
	public static void requestState(TileEntityForceField te) {
		sendClient(te, packet -> packet.__write(C2S_REQUEST, Boolean.TRUE));
	}

	/** Ctrl+滚轮：把 (dx,dy,dz) 增量发出去。 */
	@SideOnly(Side.CLIENT)
	public static void requestOffset(TileEntityForceField te, double dx, double dy, double dz) {
		sendClient(te, packet -> packet.__write(C2S_OFFSET, new double[]{dx, dy, dz}));
	}

	@SideOnly(Side.CLIENT)
	public static void requestAction(TileEntityForceField te, int action) {
		sendClient(te, packet -> packet.__write(C2S_ACTION, Integer.valueOf(action)));
	}

	@SideOnly(Side.CLIENT)
	public static void requestRadius(TileEntityForceField te, float radius) {
		sendClient(te, packet -> packet.__write(C2S_RADIUS, Float.valueOf(radius)));
	}

	@SideOnly(Side.CLIENT)
	private static void sendClient(TileEntityForceField te, java.util.function.Consumer<LeafiaPacket> filler) {
		if (te == null || !(te instanceof IForceFieldControl))
			return;
		try {
			LeafiaPacket packet = LeafiaPacket._start(te);
			filler.accept(packet);
			packet.__sendToServer();
		} catch (Throwable ignored) {
		}
	}

	// ══════════════════════════════════════════════════════════════════════
	// 接收
	// ══════════════════════════════════════════════════════════════════════

	/** 客户端：把 S2C 值写进缓存字段。 */
	public static void handleLocal(TileEntityForceField te, byte key, Object value) {
		switch (key) {
			case S2C_RADIUS -> cachedRadius = toFloat(value, cachedRadius);
			case S2C_STRENGTH -> cachedStrength = toFloat(value, cachedStrength);
			case S2C_HEALTH -> cachedHealth = toInt(value, cachedHealth);
			case S2C_MAX_HEALTH -> cachedMaxHealth = toInt(value, cachedMaxHealth);
			case S2C_POWER -> cachedPower = toLong(value, cachedPower);
			case S2C_MAX_POWER -> cachedMaxPower = toLong(value, cachedMaxPower);
			case S2C_FIELD_ON -> cachedFieldOn = toBool(value, cachedFieldOn);
			case S2C_ABSORBED -> cachedAbsorbed = toDouble(value, cachedAbsorbed);
			case S2C_OFFSET -> {
				if (value instanceof double[] arr && arr.length >= 3) {
					cachedOffX = arr[0];
					cachedOffY = arr[1];
					cachedOffZ = arr[2];
				}
			}
			case S2C_MANUAL -> cachedManual = (byte) toInt(value, cachedManual);
			default -> {
			}
		}
	}

	/** 服务端：校验 + 落盘。所有动作都从这里进来，没有第二条写路径。 */
	public static void handleServer(TileEntityForceField te, byte key, Object value, EntityPlayer player) {
		if (te == null || player == null)
			return;
		World world = te.getWorld();
		if (world == null || world.isRemote)
			return;
		switch (key) {
			case C2S_REQUEST -> {
				if (ControllerActions.canControl(te, player, true))
					sendStateTo(te, player);
			}
			case C2S_OFFSET -> {
				if (value instanceof double[] arr && arr.length >= 3)
					ControllerActions.addOffset(te, player, arr[0], arr[1], arr[2]);
			}
			case C2S_RADIUS -> ControllerActions.setRadius(te, player, toFloat(value, -1F));
			case C2S_ACTION -> handleAction(te, player, toInt(value, 0));
			default -> {
			}
		}
	}

	private static void handleAction(TileEntityForceField te, EntityPlayer player, int action) {
		ItemStack held = ControllerActions.findHeldController(player);
		switch (action) {
			case ACTION_TOGGLE_ENABLED -> {
				if (ControllerActions.toggleEnabled(te, player))
					sendStateTo(te, player);
			}
			case ACTION_RESET_OFFSET -> ControllerActions.resetOffset(te, player);
			case ACTION_SCAN_BIND -> {
				// 这条是从"还没绑定"的控制器发来的：目标就是当前这个力场，直接绑它
				if (ControllerActions.bind(held, te.getWorld(), te.getPos(), player))
					sendStateTo(te, player);
			}
			case ACTION_UNBIND -> {
				ControllerActions.unbind(held, player);
				sendStateTo(te, player);
			}
			case ACTION_FOLLOW_UPGRADES -> {
				if (ControllerActions.setRadius(te, player, -1F))
					sendStateTo(te, player);
			}
			default -> {
			}
		}
	}

	// ══════════════════════════════════════════════════════════════════════
	// 取值工具（LeafiaPacket 解出来的永远是具体包装类型）
	// ══════════════════════════════════════════════════════════════════════

	private static float toFloat(Object value, float fallback) {
		return value instanceof Number num ? num.floatValue() : fallback;
	}

	private static int toInt(Object value, int fallback) {
		return value instanceof Number num ? num.intValue() : fallback;
	}

	private static long toLong(Object value, long fallback) {
		return value instanceof Number num ? num.longValue() : fallback;
	}

	private static double toDouble(Object value, double fallback) {
		return value instanceof Number num ? num.doubleValue() : fallback;
	}

	private static boolean toBool(Object value, boolean fallback) {
		if (value instanceof Boolean bool)
			return bool;
		if (value instanceof Number num)
			return num.intValue() != 0;
		return fallback;
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.DamageSource;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.event.world.ExplosionEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.Iterator;
import java.util.List;

/**
 * 护盾防护层（纯 Forge 事件，不含 mixin）。
 * <p>
 * 负责七件事：
 * <ol>
 *   <li>爆炸（{@link ExplosionEvent.Detonate}）：把护盾覆盖的方块与实体从受影响列表里剔除；</li>
 *   <li>受伤（{@link LivingAttackEvent}）：护盾足够强时整击取消（黑洞的 1000 点、DFC、能量武器这类一击致死靠这里）；</li>
 *   <li>受伤（{@link LivingHurtEvent}）：按覆盖该点的最强护盾强度缩放伤害；</li>
 *   <li>实体列表过滤（{@link #stripProtectedEntities}/{@link #filteredEntities}）：给"先取 AABB 实体列表再逐个体作用"
 *       的实现（黑洞等）提供统一入口；</li>
 *   <li>投射物（{@link #interceptProjectile} + {@link #onWorldTick}）：从外面飞进护盾的子弹/光束/炮弹/破片
 *       直接消散——这是"激光枪穿透护盾"的正面解法（伤害事件只能"少受伤"，挡不住视觉上的穿进来）；</li>
 *   <li>世界卸载（{@link WorldEvent.Unload}）：清空该维度的护盾登记，避免换维度残留；</li>
 *   <li>力场方块被拆（{@link BlockEvent.BreakEvent}）：注销登记，避免幽灵护盾。</li>
 * </ol>
 * 全部回调都在第一行做 {@link ShieldRegistry#hasAnyShield(World)} 早退，没有护盾时开销只是一次
 * {@code ConcurrentHashMap} 查询。
 */
@Mod.EventBusSubscriber(modid = "leafia")
public final class ForceFieldProtection {

	private ForceFieldProtection() {
	}

	/* ==================== 爆炸 ==================== */

	@SubscribeEvent
	public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
		World world = event.getWorld();
		if (world == null || world.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;

		int blockedBlocks = 0;
		BlockPos creditAt = null;

		// 方块：直接作用在 Explosion.affectedBlockPositions 这个活列表上，剔除即等于"这一发炸不到"
		List<BlockPos> blocks = event.getAffectedBlocks();
		if (blocks != null && !blocks.isEmpty()) {
			try {
				for (Iterator<BlockPos> it = blocks.iterator(); it.hasNext(); ) {
					BlockPos pos = it.next();
					if (ForceFieldCore.tryProtect(world, pos, 1.0D)) {
						it.remove();
						blockedBlocks++;
						if (creditAt == null)
							creditAt = pos.toImmutable();
					}
				}
			} catch (UnsupportedOperationException e) {
				ForceFieldCore.LOG.debug("[LeafiaShield] affected block list is immutable, skipped block filtering");
			}
		}

		// 实体：从受影响列表移除 = 不吃爆炸伤害、也不被推飞
		int blockedEntities = 0;
		List<Entity> entities = event.getAffectedEntities();
		if (entities != null && !entities.isEmpty()) {
			try {
				for (Iterator<Entity> it = entities.iterator(); it.hasNext(); ) {
					Entity entity = it.next();
					if (entity == null)
						continue;
					if (ShieldRegistry.isProtected(world, entity.posX, entity.posY, entity.posZ)) {
						it.remove();
						blockedEntities++;
					}
				}
			} catch (UnsupportedOperationException e) {
				ForceFieldCore.LOG.debug("[LeafiaShield] affected entity list is immutable, skipped entity filtering");
			}
		}

		if (creditAt != null) {
			// 能量折算：被挡下的方块数 × 单方块基准能量（仅用于显示"吸收了多大一发"）
			ShieldRegistry.Shield strongest = ShieldRegistry.strongestAt(world, creditAt.getX() + 0.5D, creditAt.getY() + 0.5D, creditAt.getZ() + 0.5D);
			if (strongest != null)
				ForceFieldCore.creditShield(world, strongest, blockedBlocks * 100D + blockedEntities * 50D);
		}

		if (blockedBlocks > 0 || blockedEntities > 0)
			ForceFieldCore.LOG.debug("[LeafiaShield] explosion blocked: {} blocks, {} entities", blockedBlocks, blockedEntities);
	}

	/* ==================== 伤害 ==================== */

	@SubscribeEvent
	public static void onLivingHurt(LivingHurtEvent event) {
		EntityLivingBase entity = event.getEntityLiving();
		if (entity == null)
			return;
		World world = entity.getEntityWorld();
		if (world == null || world.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;
		// 玩家自己（护盾所有者站里面）同样受保护，这里不特殊排除
		if (entity instanceof EntityPlayer && entity.isDead)
			return;

		float amount = event.getAmount();
		if (amount <= 0F)
			return;

		double px = entity.posX;
		double py = entity.posY + entity.height * 0.5D;
		double pz = entity.posZ;
		float mul = ShieldRegistry.damageMultiplier(world, px, py, pz);
		if (mul >= 1F)
			return;

		if (mul <= HARD_ABSORB) {
			event.setCanceled(true);
			if (isBlastLike(event.getSource()))
				ForceFieldCore.creditShield(world, px, py, pz, amount);
			ForceFieldCore.LOG.debug("[LeafiaShield] fully absorbed {} damage ({})", amount, event.getSource().getDamageType());
			return;
		}

		event.setAmount(amount * mul);
		if (isBlastLike(event.getSource()))
			ForceFieldCore.creditShield(world, px, py, pz, amount * (1F - mul));
	}

	/**
	 * 完全吸收阈值：{@link ShieldRegistry#damageMultiplier} 返回小于等于该值时视为"这一发整个被吃掉"。
	 */
	public static final float HARD_ABSORB = 0.05F;

	/**
	 * 伤害前置拦截（{@link LivingAttackEvent}）。
	 * <p>
	 * 为什么不能只靠 {@link LivingHurtEvent}：{@code LivingHurtEvent} 在
	 * {@code EntityLivingBase.attackEntityFrom} <b>已经判定完</b>"这一击是否命中/是否无敌帧"之后才发，
	 * 而我们只能缩放 {@code amount}。对于本体里那些"一发 1000 点"的伤害
	 * （{@code EntityBlackHole} 用 {@code ModDamageSource.blackhole} 打 {@code 1000F}、
	 * DFC 的 {@code LeafiaDamageSource.dfc}、能量武器/清除类伤害），按 60% 吸收之后剩下 400 点照样秒杀，
	 * 于是"护盾内免疫"根本做不到。
	 * <p>
	 * 所以这里在伤害<b>还没进入</b> {@code damageEntity} 之前就整体取消：只要护盾够强
	 * （倍率 ≤ {@link #HARD_ABSORB}），这一击完全不发生（连受伤动画/击退都没有）。
	 * 部分吸收的场合仍然交给 {@link #onLivingHurt} 处理，两处阈值是同一个常量，语义一致。
	 * <p>
	 * 虚空伤害（{@code DamageSource.OUT_OF_WORLD}）不参与：那是世界的兜底清除，不该被护盾"接住"。
	 */
	@SubscribeEvent
	public static void onLivingAttack(LivingAttackEvent event) {
		EntityLivingBase entity = event.getEntityLiving();
		if (entity == null)
			return;
		World world = entity.getEntityWorld();
		if (world == null || world.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;
		DamageSource source = event.getSource();
		if (source == null || source == DamageSource.OUT_OF_WORLD)
			return;
		if (event.getAmount() <= 0F)
			return;
		// 已经无敌（/god、无敌帧、同源免疫）时不用我们插手，交回原版逻辑
		if (entity.isEntityInvulnerable(source))
			return;

		double px = entity.posX;
		double py = entity.posY + entity.height * 0.5D;
		double pz = entity.posZ;
		float mul = ShieldRegistry.damageMultiplier(world, px, py, pz);
		if (mul > HARD_ABSORB)
			return;

		event.setCanceled(true);
		if (isBlastLike(source))
			ForceFieldCore.creditShield(world, px, py, pz, event.getAmount());
		ForceFieldCore.LOG.debug("[LeafiaShield] attack fully absorbed: {} x{} ({})",
				event.getAmount(), mul, source.getDamageType());
	}

	/** 爆炸类 / 光束类伤害：这些才计入"护盾吸收量"。 */
	private static boolean isBlastLike(DamageSource source) {
		if (source == null)
			return false;
		if (source.isExplosion())
			return true;
		String type = source.getDamageType();
		if (type == null)
			return false;
		return type.contains("laser") || type.contains("beam") || type.contains("plasma")
				|| type.contains("solinium") || type.contains("death") || type.contains("amat")
				|| type.contains("blackhole") || type.contains("dfc") || type.contains("digamma");
	}

	/* ==================== 混合注入用的实体过滤工具 ==================== */

	/**
	 * 把被护盾覆盖的实体从列表里<b>原地</b>剔除，返回剔除数量。
	 * <p>
	 * 给 {@code EntityBlackHole.onUpdate} 之类"先取 AABB 实体列表再逐个体作用"的实现用：
	 * 黑洞的吸引（直接写 {@code motionX/Y/Z} 字段）没法用 {@code @Redirect} 拦（字段写入不是方法调用），
	 * 但它<b>唯一</b>的实体来源就是 {@code World.getEntitiesWithinAABBExcludingEntity}，
	 * 把护盾内的实体从这个列表里摘掉，吸引、1000 点伤害、非生物 {@code setDead()} 就一起没了。
	 * <p>
	 * 列表不可变（{@code Arrays.asList}/{@code ImmutableList}）时静默跳过，不影响原逻辑。
	 */
	public static int stripProtectedEntities(World world, List<Entity> list) {
		if (world == null || world.isRemote || list == null || list.isEmpty())
			return 0;
		if (!ShieldRegistry.hasAnyShield(world))
			return 0;
		int removed = 0;
		try {
			for (Iterator<Entity> it = list.iterator(); it.hasNext(); ) {
				Entity entity = it.next();
				if (entity == null)
					continue;
				if (ShieldRegistry.isProtected(world, entity.posX, entity.posY + entity.height * 0.5D, entity.posZ)) {
					it.remove();
					removed++;
				}
			}
		} catch (UnsupportedOperationException e) {
			ForceFieldCore.LOG.debug("[LeafiaShield] entity list is immutable, skipped entity filtering");
		}
		return removed;
	}

	/**
	 * {@link #stripProtectedEntities} 的"返回新列表"版本：给必须拿到返回值的 {@code @Redirect} 用。
	 * <p>
	 * 没有任何实体被剔除时<b>原样返回同一个列表对象</b>，不额外分配——热路径上（每 tick 每个黑洞一次）
	 * 这个分支才是常态。
	 */
	public static List<Entity> filteredEntities(World world, List<Entity> list) {
		if (world == null || world.isRemote || list == null || list.isEmpty())
			return list;
		if (!ShieldRegistry.hasAnyShield(world))
			return list;
		int protectedCount = 0;
		for (Entity entity : list) {
			if (entity != null && ShieldRegistry.isProtected(world, entity.posX, entity.posY + entity.height * 0.5D, entity.posZ))
				protectedCount++;
		}
		if (protectedCount <= 0)
			return list;
		List<Entity> out = new java.util.ArrayList<>(Math.max(1, list.size() - protectedCount));
		for (Entity entity : list) {
			if (entity != null && ShieldRegistry.isProtected(world, entity.posX, entity.posY + entity.height * 0.5D, entity.posZ))
				continue;
			out.add(entity);
		}
		return out;
	}

	/* ==================== 投射物拦截 ==================== */

	/**
	 * 打掉一颗进入护盾的投射物要花的护盾能量。
	 * <p>
	 * 口径与地形不同（地形 1.0/格）：子弹单发消耗更大是因为它换来的是"整颗弹消失"，
	 * 而且这个值同时决定 GUI 上"累计吸收"的观感。基准护盾容量 3000（strength 1.0），
	 * 也就是能硬吃 300 发；想更耐打/更脆就调这里。
	 */
	public static final double PROJECTILE_COST = 10D;

	/**
	 * 投射物进入护盾的统一判定 + 销毁 + 记账。给 mixin 与 {@link #onWorldTick} 兜底扫描共用。
	 * <p>
	 * <b>只拦"从外面进来"的</b>：判据是"上一 tick 还在球外、这一 tick 在球内或整段扫过球体"。
	 * 上一 tick 就已经在球内的直接放行——否则玩家站在自己护盾里开枪，子弹出生第一帧就被自己人
	 * 的护盾打掉，枪械全废。这条规则同时也是"护盾里打出去的穿甲弹能正常出膛"的唯一保证。
	 * <p>
	 * 高速弹（railgun / 高斯）一 tick 能跨 8~16 格，可能"起点在球外、终点已经飞到球另一侧的球外"，
	 * 所以不光判当前点，还把 {@code (prevPos → pos)} 这一整段做过球心的线段距离判定。
	 *
	 * @return true = 已经打掉（调用方应跳过本 tick 剩余逻辑）
	 */
	public static boolean interceptProjectile(Entity entity) {
		if (entity == null || entity.isDead)
			return false;
		World world = entity.getEntityWorld();
		if (world == null || world.isRemote)
			return false;
		if (!ShieldRegistry.hasAnyShield(world))
			return false;

		ShieldRegistry.Shield shield = shieldBlockingEntry(world, entity);
		if (shield == null)
			return false;
		// 能量耗尽时放行：与地形防护（tryProtect）同一套"能量预算"语义，不做成无限盾
		if (!shield.trySpend(PROJECTILE_COST))
			return false;

		entity.setDead();
		ForceFieldCore.creditShield(world, shield, PROJECTILE_COST);
		ForceFieldCore.LOG.debug("[LeafiaShield] projectile {} intercepted at ({}, {}, {})",
				entity.getClass().getSimpleName(), entity.posX, entity.posY, entity.posZ);
		return true;
	}

	/**
	 * 找出"这一 tick 被这颗投射物穿过边界"的那个护盾。
	 * <p>
	 * {@code prevPos} 全零且当前位置离原点很远 = 本体直接写 {@code posX/posY/posZ} 而没走
	 * {@code setPosition} 的实体（NTM 里不少），这时候 prevPos 不可信，退化成"只看当前点"。
	 */
	private static ShieldRegistry.Shield shieldBlockingEntry(World world, Entity entity) {
		List<ShieldRegistry.Shield> shields = ShieldRegistry.getShields(world.provider.getDimension());
		if (shields.isEmpty())
			return null;
		double half = entity.height * 0.5D;
		double x1 = entity.posX, y1 = entity.posY + half, z1 = entity.posZ;
		double x0 = entity.prevPosX, y0 = entity.prevPosY + half, z0 = entity.prevPosZ;
		boolean prevUnset = entity.prevPosX == 0D && entity.prevPosY == 0D && entity.prevPosZ == 0D
				&& (Math.abs(x1) > 1D || Math.abs(z1) > 1D);

		for (ShieldRegistry.Shield shield : shields) {
			if (!prevUnset && shield.contains(x0, y0, z0))
				continue; // 上一 tick 已经在里面 → 不是"进入"，放行
			if (shield.contains(x1, y1, z1))
				return shield;
			if (!prevUnset && segmentHits(shield, x0, y0, z0, x1, y1, z1))
				return shield;
		}
		return null;
	}

	/** 线段 (p0→p1) 到球心的最近距离是否落在半径内。 */
	private static boolean segmentHits(ShieldRegistry.Shield shield, double x0, double y0, double z0,
			double x1, double y1, double z1) {
		double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
		double len2 = dx * dx + dy * dy + dz * dz;
		double t = 0D;
		if (len2 > 1.0E-9D) {
			t = ((shield.cx - x0) * dx + (shield.cy - y0) * dy + (shield.cz - z0) * dz) / len2;
			if (t < 0D)
				t = 0D;
			else if (t > 1D)
				t = 1D;
		}
		double px = x0 + dx * t - shield.cx;
		double py = y0 + dy * t - shield.cy;
		double pz = z0 + dz * t - shield.cz;
		return px * px + py * py + pz * pz <= shield.radiusSq;
	}

	/**
	 * 兜底扫描：每 2 tick 把护盾球内"刚进来"的 HBM 投射物全部打掉。
	 * <p>
	 * 为什么还要这一层（mixin 已经在各大基类 tick HEAD 拦了）：本体里投射物的基类不止一条链
	 * （{@code EntityThrowableNT} / 原版 {@code EntityThrowable} / {@code extends Entity} 的裸类），
	 * 还有 DFC/SA 一类的子母弹、碎片、外来的实体。按包名判定
	 * （{@code com.hbm.entity.projectile.*} / {@code com.hbm.entity.missile.*}）可以一次兜住
	 * 所有 HBM 投射物，而不会误伤原版珍珠/雪球，也不会误杀 {@code entity.effect}（核爆云）与
	 * {@code entity.logic}（爆炸控制器）。
	 * <p>
	 * 代价：每 2 tick、每个护盾一次 AABB 查询；没有护盾的世界第一行就早退，开销是一次 map 查询。
	 */
	@SubscribeEvent
	public static void onWorldTick(TickEvent.WorldTickEvent event) {
		if (event.phase != TickEvent.Phase.END)
			return;
		World world = event.world;
		if (world == null || world.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;
		if ((world.getTotalWorldTime() & 1L) != 0L)
			return;
		List<ShieldRegistry.Shield> shields = ShieldRegistry.getShields(world.provider.getDimension());
		for (ShieldRegistry.Shield shield : shields) {
			AxisAlignedBB box = new AxisAlignedBB(
					shield.cx - shield.radius, shield.cy - shield.radius, shield.cz - shield.radius,
					shield.cx + shield.radius, shield.cy + shield.radius, shield.cz + shield.radius);
			for (Entity entity : world.getEntitiesWithinAABB(Entity.class, box)) {
				if (!isHbmProjectile(entity))
					continue;
				interceptProjectile(entity); // 内部还会再判一次"是不是刚进来"
			}
		}
	}

	/** 兜底扫描的白名单判据：只看本体的投射物/导弹包（不含 effect/logic 里的爆炸云与控制实体）。 */
	private static boolean isHbmProjectile(Entity entity) {
		if (entity == null || entity.isDead)
			return false;
		String name = entity.getClass().getName();
		return name.startsWith("com.hbm.entity.projectile.") || name.startsWith("com.hbm.entity.missile.");
	}

	/* ==================== 世界卸载 ==================== */

	/**
	 * 换维度 / 退出世界时清空该维度登记表。必须只在服务端做：单人游戏里客户端世界与服务端世界
	 * 共享同一份静态表，客户端卸载会把服务端刚登记的护盾一起清掉。
	 */
	@SubscribeEvent
	public static void onWorldUnload(WorldEvent.Unload event) {
		World world = event.getWorld();
		if (world == null || world.isRemote)
			return;
		ShieldRegistry.clearDimension(world.provider.getDimension());
		ForceFieldCore.LOG.debug("[LeafiaShield] cleared shields for dimension {}", world.provider.getDimension());
	}

	/* ==================== 力场方块被拆 ==================== */

	/**
	 * 力场方块被玩家拆掉时立刻注销登记。
	 * <p>
	 * 为什么需要：{@code TileEntityForceField} 本身没有覆盖 {@code invalidate()}（javap 确认），
	 * 没法用 mixin 注入；而方块一旦被拆，TE 就不再 tick，靠 {@code update()} TAIL 的兜底检查
	 * 永远不会执行，静态表里会留下一条"永久免伤"的幽灵护盾。用 BreakEvent 补上这个洞最省事。
	 * （爆炸拆不掉力场方块：TE 坐标天然在自己护盾球的圆心处，会被自己的护盾保护。）
	 */
	@SubscribeEvent
	public static void onBlockBreak(BlockEvent.BreakEvent event) {
		World world = event.getWorld();
		if (world == null || world.isRemote)
			return;
		if (!ShieldRegistry.hasAnyShield(world))
			return;
		TileEntity te = world.getTileEntity(event.getPos());
		if (te instanceof IForceFieldControl) {
			ShieldRegistry.unregister(world.provider.getDimension(), event.getPos());
			ForceFieldCore.LOG.debug("[LeafiaShield] shield unregistered because its block was broken at {}", event.getPos());
		}
	}
}

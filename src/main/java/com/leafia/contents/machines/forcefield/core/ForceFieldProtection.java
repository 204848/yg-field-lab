// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.core;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.DamageSource;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.event.world.ExplosionEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.Iterator;
import java.util.List;

/**
 * 护盾防护层（纯 Forge 事件，不含 mixin）。
 * <p>
 * 负责六件事：
 * <ol>
 *   <li>爆炸（{@link ExplosionEvent.Detonate}）：把护盾覆盖的方块与实体从受影响列表里剔除；</li>
 *   <li>受伤（{@link LivingAttackEvent}）：护盾足够强时整击取消（黑洞的 1000 点、DFC、能量武器这类一击致死靠这里）；</li>
 *   <li>受伤（{@link LivingHurtEvent}）：按覆盖该点的最强护盾强度缩放伤害；</li>
 *   <li>实体列表过滤（{@link #stripProtectedEntities}/{@link #filteredEntities}）：给"先取 AABB 实体列表再逐个体作用"
 *       的实现（黑洞等）提供统一入口；</li>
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

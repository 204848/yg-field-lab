// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.lib.HBMSoundHandler;
import com.hbm.tileentity.TileEntityLoadedBase;
import com.hbm.tileentity.machine.TileEntityForceField;
import com.leafia.contents.machines.forcefield.core.FieldStrength;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import com.leafia.contents.machines.forcefield.core.ShieldRegistry;
import com.leafia.contents.machines.forcefield.manager.ControllerActions;
import com.leafia.contents.machines.forcefield.manager.PacketForceFieldController;
import com.leafia.dev.container_utility.LeafiaPacketReceiver;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 力场（{@link TileEntityForceField}）行为改造。
 * <p>
 * 目标本体：NTM-CE 2.6.1.0（{@code libs/NTM-CE-1.12.2-2.6.1.0.jar}，签名全部按 javap 核对过）。
 * <p>
 * <b>命名策略（重要）</b>：类上写了 {@code remap = false}（本体自有成员确实不需要 SRG 重映射），
 * 但凡是 <b>Minecraft 侧的方法/字段</b>（{@code update} = {@code ITickable.func_73660_a}、
 * {@code isInvalid}、{@code World.setBlockToAir} …）都<b>用 MCP 名 + 显式 {@code remap = true}</b>。
 * 原因是 Mixin 的 refmap 在"开发环境（MCP 名）"下会被跳过、在"生产环境（SRG 名）"下才生效，
 * 所以只有"MCP 名 + remap=true"这一种写法两边都能跑；写死 {@code func_73660_a} + remap=false
 * 在生产环境能过，但在 RFG 的开发运行时（类名是 MCP 名）会直接 InjectionError。
 * 本仓库已有的 40 多个 mixin（例如 {@code MixinTileEntityMachineLargeTurbine}）用的就是这套写法。
 * <p>
 * 改动清单：
 * <ol>
 *   <li>{@code update()} HEAD：{@code manualEnabled != null} 时强制覆写 {@code isOn}；</li>
 *   <li>{@code update()} 里 {@code Library.chargeTEFromItems(...)} 调用之前
 *       （= radius / maxHealth / powerCons 全部算完、{@code doField} 与扣电都还没跑的位置）：
 *       覆写 {@code radius} 为有效半径，并按强度缩放 {@code powerCons}；</li>
 *   <li>{@code update()} TAIL：护盾登记/注销（<b>带球心</b>）+ 强度带来的额外回血与额外冷却恢复
 *       + {@code powerCons} 还原；</li>
 *   <li>{@code doField(float)} HEAD：整段替换为带滞回带 + 节流的实现（不再有边界抖动），
 *       距离与推回方向全部基于<b>球心</b>而不是方块中心；</li>
 *   <li>球心偏移：{@link #leafia$offX}/{@code offY}/{@code offZ} 三个 {@code @Unique} 字段 +
 *       {@link IForceFieldControl} 的六个 offset/center 方法，NBT 在
 *       {@code readFromNBT}/{@code writeToNBT}（jar 里是 {@code func_145839_a}/{@code func_189515_b}）
 *       里读写，网络同步追加在 {@code serialize}/{@code deserialize} 尾部；</li>
 *   <li>{@link LeafiaPacketReceiver}：让控制器物品能把 C2S 请求直接发给这台力场
 *       （见 {@link PacketForceFieldController}），S2C 状态也从这里回给开界面的玩家。</li>
 * </ol>
 */
@Mixin(value = TileEntityForceField.class, remap = false)
public abstract class MixinTileEntityForceField implements IForceFieldControl, LeafiaPacketReceiver {

	/* ==================== 原版成员（逐字对照 2.6.1.0 jar 的 javap 结果） ==================== */

	@Shadow public float radius;
	@Shadow public boolean isOn;
	@Shadow public int health;
	@Shadow public int maxHealth;
	@Shadow public long power;
	@Shadow public int powerCons;
	@Shadow public int cooldown;
	@Shadow public int blink;
	/** 包级私有字段，上一 tick 判定在护盾外的实体。 */
	@Shadow List<Entity> outside;
	/** 包级私有字段，上一 tick 判定在护盾内的实体。 */
	@Shadow List<Entity> inside;

	/* ==================== 新增状态 ==================== */

	/** 自定义半径，&lt;= 0 表示跟随升级件。 */
	@Unique private float leafia$customRadius = 0F;
	/** 手动开关，null 表示跟随原版 isOn。 */
	@Unique private Boolean leafia$manualEnabled = null;
	/** 接管前的 isOn 原值，解除手动开关时回滚。 */
	@Unique private boolean leafia$isOnBeforeManual = false;
	/** 绑定它的管理器坐标。 */
	@Unique private BlockPos leafia$managerPos = null;
	/** 累计吸收量。 */
	@Unique private double leafia$absorbedDamage = 0D;
	/** 本 tick 未缩放前的 powerCons，&lt; 0 表示本 tick 没改过。 */
	@Unique private int leafia$basePowerCons = -1;
	/** 上一次登记进 ShieldRegistry 的维度/半径/强度/球心缓存，避免每 tick 重建对象。 */
	@Unique private int leafia$lastDim = Integer.MIN_VALUE;
	@Unique private double leafia$lastRegisterRadius = -1D;
	@Unique private float leafia$lastRegisterStrength = -1F;
	@Unique private double leafia$lastCx = Double.NaN;
	@Unique private double leafia$lastCy = Double.NaN;
	@Unique private double leafia$lastCz = Double.NaN;
	@Unique private boolean leafia$registered = false;
	/** 管理器改了参数后强制下一次重登记。 */
	@Unique private boolean leafia$shieldDirty = false;
	/** 每个实体上一次触发边界事件的世界 tick（WeakHashMap，实体卸载后自动回收）。 */
	@Unique private Map<Entity, Long> leafia$triggerTicks = null;

	/** 球心相对方块中心的偏移（格）。Ctrl+滚轮 / GUI 改的就是这三个值。 */
	@Unique private double leafia$offX = 0D;
	@Unique private double leafia$offY = 0D;
	@Unique private double leafia$offZ = 0D;

	/** 边界滞回带半宽：落在这条死区里就保持上一 tick 的归属，不产生任何事件。 */
	@Unique private static final double LEAFIA_BAND = 0.4D;
	/** 推回距离：比半径多出一点，避免推回去下一 tick 又被判反。 */
	@Unique private static final double LEAFIA_PUSH = 0.55D;
	/** 同一实体两次边界事件的最小间隔（tick）。 */
	@Unique private static final long LEAFIA_TRIGGER_COOLDOWN = 10L;

	@Unique
	private Map<Entity, Long> leafia$triggers() {
		if (leafia$triggerTicks == null)
			leafia$triggerTicks = new WeakHashMap<>();
		return leafia$triggerTicks;
	}

	@Unique
	private TileEntityForceField leafia$self() {
		return (TileEntityForceField) (Object) this;
	}

	/* ==================== IForceFieldControl ==================== */

	@Override
	@Unique
	public boolean leafia$hasCustomRadius() {
		return leafia$customRadius > 0F;
	}

	@Override
	@Unique
	public float leafia$getCustomRadius() {
		return leafia$customRadius > 0F ? leafia$customRadius : -1F;
	}

	/**
	 * 设置自定义半径。NaN / 无穷 / 负数一律当作"跟随升级件"；合法值走
	 * {@link FieldStrength#clampRadius(float)} 收到 2..64。
	 */
	@Override
	@Unique
	public void leafia$setCustomRadius(float r) {
		if (Float.isNaN(r) || Float.isInfinite(r) || r <= 0F)
			leafia$customRadius = 0F;
		else
			leafia$customRadius = FieldStrength.clampRadius(r);
		leafia$markShieldDirty();
	}

	@Override
	@Unique
	public float leafia$getEffectiveRadius() {
		if (leafia$customRadius > 0F)
			return leafia$customRadius;
		// radius 在服务端由 update() 按升级件重算，客户端则是网络同步下来的值
		return radius > 0F ? radius : FieldStrength.BASE_RADIUS;
	}

	@Override
	@Unique
	public float leafia$getShieldStrength() {
		return FieldStrength.strengthFor(leafia$getEffectiveRadius());
	}

	@Override
	@Unique
	public Boolean leafia$getManualEnabled() {
		return leafia$manualEnabled;
	}

	@Override
	@Unique
	public void leafia$setManualEnabled(Boolean enabled) {
		TileEntityForceField self = leafia$self();
		if (enabled != null) {
			if (leafia$manualEnabled == null)
				leafia$isOnBeforeManual = self.isOn;
			self.isOn = enabled;
		} else if (leafia$manualEnabled != null) {
			self.isOn = leafia$isOnBeforeManual;
		}
		leafia$manualEnabled = enabled;
		leafia$markShieldDirty();
	}

	@Override
	@Unique
	public BlockPos leafia$getManagerPos() {
		return leafia$managerPos;
	}

	@Override
	@Unique
	public void leafia$setManagerPos(BlockPos pos) {
		leafia$managerPos = pos == null ? null : pos.toImmutable();
	}

	@Override
	@Unique
	public double leafia$getAbsorbedDamage() {
		return leafia$absorbedDamage;
	}

	@Override
	@Unique
	public boolean leafia$absorbDamage(double amount) {
		if (amount <= 0D)
			return false;
		if (!leafia$isShieldActive())
			return false;
		leafia$absorbedDamage += amount;
		if (amount >= 1D)
			leafia$self().blink = Math.max(leafia$self().blink, 2);
		return true;
	}

	@Override
	@Unique
	public void leafia$onIntercept(double energy) {
		if (energy > 0D)
			leafia$absorbedDamage += energy;
		leafia$self().blink = 3;
	}

	@Override
	@Unique
	public void leafia$markShieldDirty() {
		leafia$shieldDirty = true;
	}

	/** 护盾此刻是否真的在挡东西（与 update() 里放行 doField 的条件一致）。 */
	@Unique
	private boolean leafia$isShieldActive() {
		TileEntityForceField self = leafia$self();
		World world = self.getWorld();
		if (world == null || world.isRemote)
			return false;
		return self.isOn && self.cooldown == 0 && self.health > 0;
	}

	/* ==================== 球心偏移 ==================== */

	@Override
	@Unique
	public double leafia$getOffsetX() {
		return leafia$offX;
	}

	@Override
	@Unique
	public double leafia$getOffsetY() {
		return leafia$offY;
	}

	@Override
	@Unique
	public double leafia$getOffsetZ() {
		return leafia$offZ;
	}

	/**
	 * 设置球心偏移。NaN/无穷直接忽略（保留旧值），合法值 clamp 到偶 ±64 格，
	 * 然后强制下一次重新登记护盾——否则 {@link #leafia$syncShield} 的缓存判断会认为"没变"。
	 */
	@Override
	@Unique
	public void leafia$setOffset(double x, double y, double z) {
		if (Double.isNaN(x) || Double.isNaN(y) || Double.isNaN(z)
				|| Double.isInfinite(x) || Double.isInfinite(y) || Double.isInfinite(z))
			return;
		leafia$offX = ControllerActions.clampOffset(x);
		leafia$offY = ControllerActions.clampOffset(y);
		leafia$offZ = ControllerActions.clampOffset(z);
		leafia$markShieldDirty();
		leafia$self().markDirty();
	}

	@Override
	@Unique
	public double leafia$getCenterX() {
		return leafia$self().getPos().getX() + 0.5D + leafia$offX;
	}

	@Override
	@Unique
	public double leafia$getCenterY() {
		return leafia$self().getPos().getY() + 0.5D + leafia$offY;
	}

	@Override
	@Unique
	public double leafia$getCenterZ() {
		return leafia$self().getPos().getZ() + 0.5D + leafia$offZ;
	}

	/* ==================== 1. 手动开关 ==================== */

	/**
	 * 注入点：{@code update()}（{@code func_73660_a}）HEAD。
	 * 理由：{@code isOn} 在下游被读 4 次（放行判定 / 清空列表 / 扣电高亮 / 登记），
	 * 在 HEAD 覆写一次字段就能让整条判定链跟着走，比逐个改判定表达式干净得多。
	 */
	@Inject(method = "update", at = @At("HEAD"), remap = true, require = 1)
	private void leafia$applyManualToggle(CallbackInfo ci) {
		if (leafia$manualEnabled != null)
			this.isOn = leafia$manualEnabled;
	}

	/* ==================== 2. 自定义半径 + 强度能耗 ==================== */

	/**
	 * 注入点：{@code update()} 里 {@code Library.chargeTEFromItems(...)} 的调用之前。
	 * <p>
	 * 为什么选这里：jar 的 {@code func_73660_a} 字节码顺序是
	 * {@code radius = 16} → 按槽位 1 累加半径 → {@code maxHealth} → {@code powerCons = base + r*radCon + h*shCon}
	 * → {@code power = Library.chargeTEFromItems(inventory, 0, power, maxPower)}
	 * → blink/color → cooldown/regen → {@code if(isOn && ...) doField(radius); power -= powerCons}
	 * → 钳制 → {@code networkPackNT}。
	 * 也就是说这一行正好卡在"三个参数全部算完"与"doField / 扣电 / 同步"之间：
	 * 在这里改 radius，doField、扣电、{@code serialize()} 出去的半径、渲染包围盒全部跟着变。
	 * 描述符 {@code (Lnet/minecraftforge/items/IItemHandlerModifiable;IJJ)J} 已用 javap 核对。
	 * 注意该行位于 {@code if(!world.isRemote)} 内：客户端不会执行，客户端半径直接吃网络同步值。
	 */
	@Inject(method = "update",
			at = @At(value = "INVOKE", target = "Lcom/hbm/lib/Library;chargeTEFromItems(Lnet/minecraftforge/items/IItemHandlerModifiable;IJJ)J", remap = false),
			remap = true, require = 1)
	private void leafia$applyRadiusAndCost(CallbackInfo ci) {
		this.radius = leafia$getEffectiveRadius();
		leafia$basePowerCons = this.powerCons;
		float factor = FieldStrength.powerFactorFor(leafia$getShieldStrength());
		this.powerCons = Math.max(1, Math.round(this.powerCons * factor));
	}

	/* ==================== 3. TAIL：强度回血/冷却补偿 + 护盾登记 ==================== */

	/**
	 * 注入点：{@code update()} TAIL。
	 * 理由：本 tick 的 isOn / cooldown / health / power / powerCons 到这里全部定稿。
	 * 三件事按顺序做：
	 * <ol>
	 *   <li>强度补偿：本体回血 {@code +=(maxHealth/100)*healthRegenModif}、冷却每 tick 减 1，
	 *       这里补上"多出来的部分"，总量正好等于 {@code ×strength}（强度 1.0 时完全不介入）；</li>
	 *   <li>护盾登记：用的是<b>缩放后</b>的 powerCons，与真实放行条件一致，所以必须在还原之前；</li>
	 *   <li>还原 powerCons，避免影响外部读取（GUI/容器/后续逻辑）的语义。</li>
	 * </ol>
	 */
	@Inject(method = "update", at = @At("TAIL"), remap = true, require = 1)
	private void leafia$tail(CallbackInfo ci) {
		TileEntityForceField self = leafia$self();
		World world = self.getWorld();

		// TE 已经失效 / 世界没了：立刻注销，避免拆掉力场后那片区域永久免伤
		if (world == null || self.isInvalid()) {
			if (world != null && leafia$registered) {
				ShieldRegistry.unregister(world.provider.getDimension(), self.getPos());
				leafia$registered = false;
			}
		} else {
			if (!world.isRemote) {
				float strength = leafia$getShieldStrength();
				if (strength > 1F) {
					float extra = (self.maxHealth / 100F) * (strength - 1F);
					if (extra > 0F && self.health < self.maxHealth)
						self.health = Math.min(self.maxHealth, self.health + Math.round(extra));
					if (self.cooldown > 0)
						self.cooldown = Math.max(0, self.cooldown - (int) (strength - 1F));
				}
			}
			leafia$syncShield(world);
		}

		if (leafia$basePowerCons >= 0) {
			this.powerCons = leafia$basePowerCons;
			leafia$basePowerCons = -1;
		}
	}

	@Unique
	private void leafia$syncShield(World world) {
		// 客户端不碰登记表：单人游戏里客户端与服务端共享同一份静态表，客户端写入会污染服务端数据
		if (world.isRemote)
			return;

		TileEntityForceField self = leafia$self();
		int dim = world.provider.getDimension();
		BlockPos pos = self.getPos();
		boolean active = self.isOn && self.cooldown == 0 && self.health > 0 && self.power >= self.powerCons;

		if (!active) {
			if (leafia$registered) {
				ShieldRegistry.unregister(dim, pos);
				leafia$registered = false;
			}
			leafia$shieldDirty = false;
			return;
		}

		float effRadius = leafia$getEffectiveRadius();
		float strength = FieldStrength.strengthFor(effRadius);
		// 球心：方块中心 + 偏移（偏移改了必须重登记，否则只是渲染动了、判定还留在原地）
		double cx = leafia$getCenterX();
		double cy = leafia$getCenterY();
		double cz = leafia$getCenterZ();
		if (!leafia$shieldDirty && leafia$registered && leafia$lastDim == dim
				&& leafia$lastRegisterRadius == effRadius && leafia$lastRegisterStrength == strength
				&& Math.abs(leafia$lastCx - cx) < 1.0E-4D
				&& Math.abs(leafia$lastCy - cy) < 1.0E-4D
				&& Math.abs(leafia$lastCz - cz) < 1.0E-4D)
			return;

		ShieldRegistry.register(dim, pos, cx, cy, cz, effRadius, strength);
		leafia$lastDim = dim;
		leafia$lastRegisterRadius = effRadius;
		leafia$lastRegisterStrength = strength;
		leafia$lastCx = cx;
		leafia$lastCy = cy;
		leafia$lastCz = cz;
		leafia$registered = true;
		leafia$shieldDirty = false;
	}

	/* ==================== 4. doField 边界抖动修复 ==================== */

	/**
	 * 注入点：{@code doField(float)} HEAD，cancellable，整段替换为 {@link #leafia$doField}。
	 * <p>
	 * 本体逻辑是"上一 tick 在 outside、这一 tick 算 inside → 弹回去 + 扣血 + 音效"，判定没有死区，
	 * 实体卡在边界上就会每 tick 反复 in/out。换掉之后：
	 * <ul>
	 *   <li>所有距离与推回方向都以<b>球心</b>（{@code leafia$getCenterX/Y/Z()}）为准，偏移之后
	 *       实体不会还从方块那一侧被弹飞；</li>
	 *   <li>{@code dist >= rad + 0.4} 才算外、{@code dist <= rad - 0.4} 才算内，中间带保持上一 tick 归属；</li>
	 *   <li>只有真正跨越才播 {@code HBMSoundHandler.sparkShoot} 与扣血；</li>
	 *   <li>同一实体 10 tick 内最多触发一次；</li>
	 *   <li>推回位置用 {@code rad ± 0.55}，推回去之后下一 tick 不会再被判反；</li>
	 *   <li>目标位置是实心方块时把 Y 抬高 0.5，避免把实体塞进墙里。</li>
	 * </ul>
	 * {@code impact(Entity)} / {@code damage(int)} 都是 private，"private + abstract" 在 Java 里不合法，
	 * 无法做成 @Shadow 声明，因此在 {@link #leafia$applyImpact} 里按本体算法等价复刻
	 * （并直接接上 {@link FieldStrength#mitigateDamage(int, float)} 的强度减免）。
	 */
	@Inject(method = "doField", at = @At("HEAD"), cancellable = true, remap = false, require = 1)
	private void leafia$doFieldWithHysteresis(float rad, CallbackInfo ci) {
		ci.cancel();
		leafia$doField(rad);
	}

	@Unique
	private void leafia$doField(float rad) {
		TileEntityForceField self = leafia$self();
		World world = self.getWorld();
		if (world == null)
			return;

		List<Entity> oLegacy = new ArrayList<>(outside);
		List<Entity> iLegacy = new ArrayList<>(inside);
		outside.clear();
		inside.clear();

		// 球心而非方块中心：偏移之后护盾判定、扫描盒、推回方向都跟着搬
		double cx = leafia$getCenterX();
		double cy = leafia$getCenterY();
		double cz = leafia$getCenterZ();
		// 扫描范围与本体一致（rad + 25）
		double scan = rad + 25D;
		List<Entity> candidates = world.getEntitiesWithinAABBExcludingEntity(null,
				new AxisAlignedBB(cx - scan, cy - scan, cz - scan, cx + scan, cy + scan, cz + scan));

		long now = world.getTotalWorldTime();
		float strength = leafia$getShieldStrength();
		Map<Entity, Long> triggers = leafia$triggers();

		for (Iterator<Entity> it = candidates.iterator(); it.hasNext(); ) {
			Entity entity = it.next();
			// 本体行为：玩家与掉落物不受力场影响
			if (entity instanceof EntityPlayer || entity instanceof EntityItem)
				continue;

			double dx = cx - entity.posX;
			double dy = cy - entity.posY;
			double dz = cz - entity.posZ;
			double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

			boolean wasOut = oLegacy.contains(entity);
			boolean wasIn = iLegacy.contains(entity);

			boolean out;
			if (dist >= rad + LEAFIA_BAND) {
				out = true;
			} else if (dist <= rad - LEAFIA_BAND) {
				out = false;
			} else {
				// 滞回带：保持上一 tick 的归属；首次出现的实体按几何位置归属
				out = wasOut || (!wasIn && dist > rad);
			}

			if (out)
				outside.add(entity);
			else
				inside.add(entity);

			// 本 tick 才第一次进入扫描范围：只登记类别，不产生事件
			if (!wasOut && !wasIn)
				continue;

			boolean crossedIn = wasOut && !out;
			boolean crossedOut = wasIn && out;
			if (!crossedIn && !crossedOut)
				continue;

			Long last = triggers.get(entity);
			if (last != null && now >= last && now - last < LEAFIA_TRIGGER_COOLDOWN)
				continue;
			triggers.put(entity, now);

			// 从球心指向实体的单位向量（= 朝外方向）
			double ux = entity.posX - cx;
			double uy = entity.posY - cy;
			double uz = entity.posZ - cz;
			double len = Math.sqrt(ux * ux + uy * uy + uz * uz);
			if (len < 1.0E-4D) {
				ux = 0D;
				uy = 1D;
				uz = 0D;
			} else {
				ux /= len;
				uy /= len;
				uz /= len;
			}

			double target = crossedIn ? rad + LEAFIA_PUSH : rad - LEAFIA_PUSH;
			double nx = cx + ux * target;
			double ny = cy + uy * target;
			double nz = cz + uz * target;
			// 别把实体推进实心方块里
			if (world.getBlockState(new BlockPos(nx, ny, nz)).getMaterial().isSolid())
				ny += 0.5D;

			entity.setLocationAndAngles(nx, ny, nz, entity.rotationYaw, entity.rotationPitch);

			double motion = Math.sqrt(entity.motionX * entity.motionX + entity.motionY * entity.motionY + entity.motionZ * entity.motionZ);
			double push = Math.min(motion, 0.6D) * (crossedIn ? 1D : -1D);
			entity.motionX = ux * push;
			entity.motionY = uy * push;
			entity.motionZ = uz * push;

			if (!((TileEntityLoadedBase) (Object) self).muffled)
				world.playSound(null, entity.posX, entity.posY, entity.posZ,
						HBMSoundHandler.sparkShoot, SoundCategory.BLOCKS, 2.5F, 1.0F);

			if (!world.isRemote)
				leafia$applyImpact(entity, strength);
		}
	}

	/**
	 * 等价复刻本体的 {@code impact(Entity)} + {@code damage(int)}：
	 * 冲量 → 强度减免 → 扣血 / 闪红 / 破盾冷却。
	 */
	@Unique
	private void leafia$applyImpact(Entity entity, float strength) {
		TileEntityForceField self = leafia$self();

		double mass = entity.height * entity.width * entity.width;
		double speed = Math.sqrt(entity.motionX * entity.motionX + entity.motionY * entity.motionY + entity.motionZ * entity.motionZ);
		double moved = Math.sqrt(Math.pow(entity.posX - entity.prevPosX, 2)
				+ Math.pow(entity.posY - entity.prevPosY, 2)
				+ Math.pow(entity.posZ - entity.prevPosZ, 2));
		if (speed <= 0D)
			speed = moved;
		else if (moved > 0D)
			speed = Math.min(speed, moved);

		int raw = (int) (mass * speed * 50D);
		if (raw <= 0)
			return;

		int ouch = FieldStrength.mitigateDamage(raw, strength);
		self.health -= ouch;

		if (ouch >= self.maxHealth / 250)
			self.blink = 5;

		if (self.health <= 0) {
			self.health = 0;
			self.cooldown = (int) (100 + self.radius);
		}
	}

	/* ==================== 5. 偏移持久化（NBT） ==================== */

	/**
	 * 注入点：{@code readFromNBT}（jar 里是 {@code func_145839_a(NBTTagCompound)V}）TAIL。
	 * 放 TAIL 是为了让本体先读完自己的字段，再覆盖我们这三个键；老存档里没有这些键时
	 * {@code getDouble} 返回 0，等价于"球心 = 方块中心"。
	 */
	@Inject(method = "readFromNBT", at = @At("TAIL"), remap = true, require = 1)
	private void leafia$readOffsetNBT(NBTTagCompound nbt, CallbackInfo ci) {
		if (nbt == null)
			return;
		leafia$offX = ControllerActions.clampOffset(nbt.getDouble("leafiaOffX"));
		leafia$offY = ControllerActions.clampOffset(nbt.getDouble("leafiaOffY"));
		leafia$offZ = ControllerActions.clampOffset(nbt.getDouble("leafiaOffZ"));
		leafia$shieldDirty = true;
	}

	/**
	 * 注入点：{@code writeToNBT}（jar 里是 {@code func_189515_b(NBTTagCompound)NBTTagCompound}）HEAD。
	 * HEAD 拿得到同一个 tag 实例，直接写进去即可，不需要改返回值。
	 */
	@Inject(method = "writeToNBT", at = @At("HEAD"), remap = true, require = 1)
	private void leafia$writeOffsetNBT(NBTTagCompound nbt, CallbackInfoReturnable<NBTTagCompound> cir) {
		if (nbt == null)
			return;
		nbt.setDouble("leafiaOffX", leafia$offX);
		nbt.setDouble("leafiaOffY", leafia$offY);
		nbt.setDouble("leafiaOffZ", leafia$offZ);
	}

	/* ==================== 6. 偏移网络同步（客户端预览要用） ==================== */

	/**
	 * 注入点：{@code serialize(ByteBuf)} TAIL（本体自有方法，jar 里就叫 {@code serialize}，remap = false）。
	 * <p>
	 * 只在<b>末尾追加</b>三个 double，不动本体字段顺序：base 的
	 * {@code serializeInitial} 内部就是调 {@code serialize}，而 {@code deserializeInitial} 内部就是调
	 * {@code deserialize}（javap -c 核对过 {@code TileEntityLoadedBase}），所以
	 * 初始包（chunk load 的 {@code getUpdateTag}）与每 tick 的 {@code networkPackNT}
	 * 都能对称地带上偏移，客户端 3D 预览才不会一直画在方块中心。
	 */
	@Inject(method = "serialize", at = @At("TAIL"), remap = false, require = 1)
	private void leafia$serializeOffset(ByteBuf buf, CallbackInfo ci) {
		buf.writeDouble(leafia$offX);
		buf.writeDouble(leafia$offY);
		buf.writeDouble(leafia$offZ);
	}

	@Inject(method = "deserialize", at = @At("TAIL"), remap = false, require = 1)
	private void leafia$deserializeOffset(ByteBuf buf, CallbackInfo ci) {
		leafia$offX = buf.readDouble();
		leafia$offY = buf.readDouble();
		leafia$offZ = buf.readDouble();
		leafia$shieldDirty = true;
	}

	/* ==================== 7. LeafiaPacketReceiver（控制器的 C2S/S2C 落点） ==================== */

	@Override
	@Unique
	public String getPacketIdentifier() {
		return PacketForceFieldController.PACKET_ID;
	}

	@Override
	@Unique
	public double affectionRange() {
		return 64D;
	}

	@Override
	@Unique
	public void onReceivePacketLocal(byte key, Object value) {
		PacketForceFieldController.handleLocal(leafia$self(), key, value);
	}

	@Override
	@Unique
	public void onReceivePacketServer(byte key, Object value, EntityPlayer plr) {
		PacketForceFieldController.handleServer(leafia$self(), key, value, plr);
	}

	@Override
	@Unique
	public void onPlayerValidate(EntityPlayer plr) {
		PacketForceFieldController.sendStateTo(leafia$self(), plr);
	}

	/* ==================== 8. 升级件堆叠后补血（HP 上限涨了但血条还是空的） ==================== */

	/** 上一 tick 的 maxHealth；-1 = 还没记录过。 */
	@Unique
	private int leafia$lastMaxHealth = -1;

	/**
	 * 注入点：{@code update()}（{@code func_73660_a}）TAIL。
	 * <p>
	 * 本体的算法（jar 字节码 405~500 行区间）是：
	 * <pre>
	 *   maxHealth = 100;
	 *   if (slot1 == upgrade_radius) radius += count * 16;
	 *   if (slot2 == upgrade_health) maxHealth += count * 50;
	 * </pre>
	 * 也就是说<b>一个槽里的堆叠数量已经参与计算</b>——我们把这俩升级件的堆叠上限提到 64 之后，
	 * 满槽 = 半径 +1024 格 / 血量 +3200。但本体<b>不会因为上限变大就补当前血量</b>，
	 * 所以玩家的直观感受是"HP 没变高"（血条从满变成 3%）。
	 * <p>
	 * 这里做两件事：
	 * <ol>
	 *   <li>发现 maxHealth 变大（装了升级件）→ 直接把 health 补满，观感正确；</li>
	 *   <li>顺手把 health clamp 在 [0, maxHealth]，防止上限调小后血条越界。</li>
	 * </ol>
	 * 只在服务端做（客户端 health 吃网络同步，本地改会被下一个包覆盖，还可能闪一下）。
	 */
	@Inject(method = "update", at = @At("TAIL"), remap = true, require = 1)
	private void leafia$topUpHealthOnUpgradeChange(CallbackInfo ci) {
		if (leafia$self().getWorld() == null || leafia$self().getWorld().isRemote)
			return;
		if (maxHealth > leafia$lastMaxHealth && leafia$lastMaxHealth > 0)
			health = maxHealth;
		else if (health > maxHealth)
			health = maxHealth;
		leafia$lastMaxHealth = maxHealth;
	}
}

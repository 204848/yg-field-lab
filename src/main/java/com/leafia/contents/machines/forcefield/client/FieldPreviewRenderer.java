// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.client;

import java.util.Locale;

import com.hbm.tileentity.machine.TileEntityForceField;
import com.leafia.contents.machines.forcefield.core.FieldStrength;
import com.leafia.contents.machines.forcefield.core.IFieldControllerItem;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL11;

/**
 * 「力场控制器」的 3D 预览：手持控制器时，把绑定力场的覆盖范围画成线框。
 * <p>
 * 触发条件（全部满足才画）：
 * <ol>
 *   <li>主手或副手拿着实现了 {@link IFieldControllerItem} 的物品，且已绑定坐标；</li>
 *   <li>绑定维度 == 玩家维度；</li>
 *   <li>玩家没在潜行（方便截图/避免挡视线）；</li>
 *   <li>与球心距离 &lt; {@link #MAX_DIST}（96 格）；</li>
 *   <li>靠得够近（壳面距离 &lt; {@link #NEAR_DIST}），或者在朝它看。</li>
 * </ol>
 * 数据来源是<b>客户端直接读 TE</b>（{@link IForceFieldControl}），不碰 {@code ShieldRegistry}：
 * 那张静态表主要在服务端维护，客户端读不到可靠数据。TE 不可用时退化成一个红色小球提示。
 * <p>
 * 渲染实现要点（与 {@link LeafiaFieldSphere} 同一套风格）：
 * <ul>
 *   <li>所有线段合到<b>一次</b> {@code begin/draw}（{@code GL_LINES} + {@code POSITION_COLOR}）；</li>
 *   <li>几何全部由 {@link FieldPreviewGeometry} 生成，这里是 MC/GL 适配层；</li>
 *   <li>顶点用"相机相对坐标"（世界坐标 − 插值后的相机坐标），不做 GL 平移矩阵；</li>
 *   <li>顶点总数受 {@link FieldPreviewGeometry#MAX_VERTICES} 约束，密度按视距分档。</li>
 * </ul>
 * 只在客户端加载：{@code @SideOnly(Side.CLIENT)} + {@code @Mod.EventBusSubscriber(value = Side.CLIENT)}
 * 双保险——前者保证专用服务器上这个类被剥离（不会 {@code NoClassDefFound}），
 * 后者保证只注册到客户端事件总线。
 */
@SideOnly(Side.CLIENT)
@Mod.EventBusSubscriber(modid = "leafia", value = Side.CLIENT)
public final class FieldPreviewRenderer {

	/** 超过这个距离（到球心）就不画。 */
	private static final double MAX_DIST = 96D;
	/** 壳面距离小于这个值时无条件画（用壳面而不是球心，半径 64 的大球站在里面也能看到）。 */
	private static final double NEAR_DIST = 24D;
	/** 看得多准才算"看向它"：视线与"眼→球心"的夹角余弦阈值（约 44°）。 */
	private static final double LOOK_COS = 0.72D;

	/** 状态色：正常 / 血量偏低 / 濒危 / 离线。 */
	private static final int COL_NORMAL = 0x3AE0C8;
	private static final int COL_WARN = 0xE0A030;
	private static final int COL_LOW = 0xE0403A;
	private static final int COL_OFFLINE = 0x8A929B;
	/** 退化提示（TE 不是 IForceFieldControl / 方块没了）的颜色。 */
	private static final int COL_MISSING = 0xFF3A3A;

	/** 退化提示球半径。 */
	private static final double MISSING_RADIUS = 1D;
	/** 十字轴线半长：随半径缩放，但有上下限，避免大球时准星细成一根线。 */
	private static final double AXIS_MIN = 1.4D;
	private static final double AXIS_MAX = 6D;

	/** 复用同一个 sink，避免每帧分配（只在渲染线程用）。 */
	private static final RelSink SINK = new RelSink();

	private FieldPreviewRenderer() {
	}

	@SubscribeEvent
	public static void onRenderWorldLast(RenderWorldLastEvent evt) {
		Minecraft mc = Minecraft.getMinecraft();
		if (mc == null || mc.world == null || mc.player == null)
			return;

		EntityPlayer player = mc.player;
		// 潜行 = 静音模式：截图、搭机器的时候不想被线框糊住眼睛
		if (player.isSneaking())
			return;

		Bound bound = findBound(player);
		if (bound == null)
			return;
		// 未绑定维度（Integer.MIN_VALUE）时不做维度过滤，只按坐标找 TE
		if (bound.dim != Integer.MIN_VALUE && bound.dim != player.dimension)
			return;

		Entity cam = mc.getRenderViewEntity() != null ? mc.getRenderViewEntity() : player;
		float partial = evt.getPartialTicks();
		double camX = interpolate(cam.lastTickPosX, cam.posX, partial);
		double camY = interpolate(cam.lastTickPosY, cam.posY, partial);
		double camZ = interpolate(cam.lastTickPosZ, cam.posZ, partial);

		Preview pv = resolve(mc.world, bound.pos);
		if (pv == null)
			return;

		double relX = pv.x - camX;
		double relY = pv.y - camY;
		double relZ = pv.z - camZ;
		double dist = Math.sqrt(relX * relX + relY * relY + relZ * relZ);
		if (!(dist < MAX_DIST))
			return;
		if (dist - pv.radius > NEAR_DIST && !looksAt(player, partial, relX, relY, relZ, dist))
			return;

		draw(mc, player, partial, pv, relX, relY, relZ, dist, bound.pos, camX, camY, camZ);
	}

	/* ==================== 数据解析 ==================== */

	/** 找到手持的控制器（先主手后副手）。 */
	private static Bound findBound(EntityPlayer player) {
		Bound b = boundOf(player.getHeldItemMainhand());
		if (b != null)
			return b;
		return boundOf(player.getHeldItemOffhand());
	}

	private static Bound boundOf(ItemStack stack) {
		if (stack == null || stack.isEmpty())
			return null;
		if (!(stack.getItem() instanceof IFieldControllerItem))
			return null;
		try {
			IFieldControllerItem ctl = (IFieldControllerItem) stack.getItem();
			BlockPos pos = ctl.leafia$getBoundField(stack);
			if (pos == null)
				return null;
			return new Bound(pos, ctl.leafia$getBoundDim(stack));
		} catch (Throwable t) {
			// 物品实现有问题不该把客户端渲染拖崩
			return null;
		}
	}

	/**
	 * 从客户端 TE 读出球心/半径/状态。
	 * <p>
	 * 球心解析顺序：
	 * <ol>
	 *   <li>优先用 {@code leafia$getCenterX/Y/Z()}（未来由 Mixin 实现成"方块中心 + 偏移"）；</li>
	 *   <li>接口里这几个是 {@code default} 桩（当前返回 0），检测到全 0 时退回
	 *       {@code 方块中心 + leafia$getOffsetX/Y/Z()}；偏移本身也是 default 桩时就等于方块中心；</li>
	 *   <li>方块中心取 {@code pos + 0.5}，与 {@code TileEntityForceField.doField} 的判定中心一致。</li>
	 * </ol>
	 */
	private static Preview resolve(World world, BlockPos pos) {
		double bx = pos.getX() + 0.5D;
		double by = pos.getY() + 0.5D;
		double bz = pos.getZ() + 0.5D;

		TileEntity te = world.getTileEntity(pos);
		if (!(te instanceof IForceFieldControl))
			return Preview.missing(bx, by, bz);

		try {
			IForceFieldControl ff = (IForceFieldControl) te;

			double ox = ff.leafia$getOffsetX();
			double oy = ff.leafia$getOffsetY();
			double oz = ff.leafia$getOffsetZ();
			if (!finite(ox))
				ox = 0D;
			if (!finite(oy))
				oy = 0D;
			if (!finite(oz))
				oz = 0D;

			double cx = bx + ox;
			double cy = by + oy;
			double cz = bz + oz;

			double gx = ff.leafia$getCenterX();
			double gy = ff.leafia$getCenterY();
			double gz = ff.leafia$getCenterZ();
			// 全 0 = 接口 default 桩还没被实现，此时上面的"方块中心 + 偏移"才可信
			if (finite(gx) && finite(gy) && finite(gz) && !(gx == 0D && gy == 0D && gz == 0D)) {
				cx = gx;
				cy = gy;
				cz = gz;
			}

			float radius = ff.leafia$getEffectiveRadius();
			if (!finite(radius) || radius <= 0F)
				radius = FieldStrength.BASE_RADIUS;
			radius = Math.max(0.5F, Math.min(256F, radius));

			float strength = ff.leafia$getShieldStrength();
			if (!finite(strength) || strength <= 0F)
				strength = FieldStrength.strengthFor(radius);

			boolean online = true;
			boolean lowHealth = false;
			boolean blinking = false;
			float healthRatio = 1F;

			// javap 核对过：这些字段在 2.6.1.0 里全是 public
			if (te instanceof TileEntityForceField) {
				TileEntityForceField tf = (TileEntityForceField) te;
				int hp = tf.health;
				int max = tf.maxHealth;
				healthRatio = max > 0 ? clamp01(hp / (float) max) : (hp > 0 ? 1F : 0F);
				// 与 MixinTileEntityForceField#leafia$isShieldActive 的放行条件一致
				online = tf.isOn && tf.cooldown == 0 && tf.health > 0;
				lowHealth = healthRatio < 0.35F;
				blinking = tf.blink > 0;
			}

			int rgb;
			if (!online) {
				rgb = COL_OFFLINE;
			} else if (lowHealth) {
				rgb = COL_LOW;
			} else if (healthRatio < 0.7F) {
				rgb = COL_WARN;
			} else {
				rgb = COL_NORMAL;
			}

			String label;
			if (!online) {
				label = "OFFLINE";
			} else {
				label = String.format(Locale.ROOT, "R=%.1f  S=%.2f  %d%%",
						radius, strength, Math.round(healthRatio * 100F));
			}

			Preview pv = new Preview(cx, cy, cz, radius, rgb, label);
			pv.online = online;
			pv.blinking = blinking;
			return pv;
		} catch (Throwable t) {
			// 接口实现抛异常（例如 Mixin 没注入成功）：退回红色提示球
			return Preview.missing(bx, by, bz);
		}
	}

	/* ==================== 绘制 ==================== */

	private static void draw(Minecraft mc, EntityPlayer player, float partial, Preview pv,
							 double relX, double relY, double relZ, double dist,
							 BlockPos pos, double camX, double camY, double camZ) {
		Tessellator tes = Tessellator.getInstance();
		BufferBuilder buf = tes.getBuffer();

		float red = channel(pv.rgb, 16);
		float green = channel(pv.rgb, 8);
		float blue = channel(pv.rgb, 0);

		int axisBudget = FieldPreviewGeometry.MAX_VERTICES;

		GlStateManager.pushMatrix();
		GlStateManager.disableTexture2D();
		GlStateManager.disableLighting();
		GlStateManager.enableBlend();
		GlStateManager.tryBlendFuncSeparate(
				GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
		GlStateManager.depthMask(false);
		GlStateManager.glLineWidth(1.0F);

		boolean begun = false;
		try {
			buf.begin(GL11.GL_LINES, DefaultVertexFormats.POSITION_COLOR);
			begun = true;

			SINK.bind(buf, relX, relY, relZ, FieldPreviewGeometry.MAX_VERTICES);

			int used;
			double axisLen;
			if (pv.missing) {
				// 没响应：一个小红球 + 准星，位置就是绑定坐标
				float a = 0.42F;
				used = FieldPreviewGeometry.sphere(SINK, axisBudget, MISSING_RADIUS, 8, 16,
						red, green, blue, a);
				axisLen = MISSING_RADIUS * 1.6D;
				used += FieldPreviewGeometry.crossAxes(SINK, axisBudget - used, axisLen,
						red, green, blue, Math.min(1F, a + 0.25F));
			} else {
				FieldPreviewGeometry.Lod lod = FieldPreviewGeometry.lodFor(dist);
				float alpha = lod.alpha;
				if (pv.blinking)
					alpha = Math.min(1F, alpha + 0.18F);

				used = FieldPreviewGeometry.sphere(SINK, axisBudget, pv.radius, lod.lat, lod.lon,
						red, green, blue, alpha);

				axisLen = Math.max(AXIS_MIN, Math.min(AXIS_MAX, pv.radius * 0.3D));
				used += FieldPreviewGeometry.crossAxes(SINK, axisBudget - used, axisLen,
						red, green, blue, Math.min(1F, alpha + 0.2F));

				used += FieldPreviewGeometry.groundRing(SINK, axisBudget - used, pv.radius,
						lod.ringSteps, red, green, blue, alpha * 0.7F);
			}

			// 方块中心 → 偏移后球心 的虚线连线：把"球心被搬走了多少"直接画出来
			double offX = pv.x - (pos.getX() + 0.5D);
			double offY = pv.y - (pos.getY() + 0.5D);
			double offZ = pv.z - (pos.getZ() + 0.5D);
			double offLen = Math.sqrt(offX * offX + offY * offY + offZ * offZ);
			if (!pv.missing && offLen > 0.05D) {
				// sink 换成"纯相机相对"坐标（偏移置 0），点自己带世界坐标
				SINK.bind(buf, 0D, 0D, 0D, FieldPreviewGeometry.MAX_VERTICES);
				int budget = FieldPreviewGeometry.MAX_VERTICES - used;
				int segs = Math.min(24, Math.max(2, (int) Math.ceil(offLen)));
				double ox0 = pos.getX() + 0.5D - camX;
				double oy0 = pos.getY() + 0.5D - camY;
				double oz0 = pos.getZ() + 0.5D - camZ;
				for (int i = 0; i < segs && budget >= 2; i += 2) {
					double t0 = i / (double) segs;
					double t1 = (i + 1) / (double) segs;
					budget -= FieldPreviewGeometry.segment(SINK, budget,
							ox0 + offX * t0, oy0 + offY * t0, oz0 + offZ * t0,
							ox0 + offX * t1, oy0 + offY * t1, oz0 + offZ * t1,
							red, green, blue, 0.75F);
				}
			}
		} finally {
			if (begun)
				tes.draw();
		}

		GlStateManager.glLineWidth(1.0F);
		GlStateManager.depthMask(true);
		GlStateManager.tryBlendFuncSeparate(
				GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
		GlStateManager.disableBlend();
		GlStateManager.enableLighting();
		GlStateManager.enableTexture2D();
		GlStateManager.popMatrix();
		GlStateManager.color(1F, 1F, 1F, 1F);

		drawLabel(mc, player, partial, pv, relX, relY, relZ, dist);
	}

	/**
	 * 球心上方的文字提示（{@code R=xx.x S=x.xx 87%} / {@code OFFLINE} / {@code NO SIGNAL}）。
	 * <p>
	 * 世界坐标里画字必须做 billboard：先转到球心，再按玩家朝向反转 yaw/pitch，然后
	 * {@code scale(-s, -s, s)} 把字翻正（MC 的字体坐标系是左上原点、Y 朝下）。
	 */
	private static void drawLabel(Minecraft mc, EntityPlayer player, float partial, Preview pv,
								  double relX, double relY, double relZ, double dist) {
		FontRenderer fr = mc.fontRenderer;
		if (fr == null || pv.label == null || pv.label.isEmpty())
			return;

		double lift = Math.min(2.5D, pv.radius * 0.35D) + 0.6D;
		float yaw = player.prevRotationYaw + (player.rotationYaw - player.prevRotationYaw) * partial;
		float pitch = player.prevRotationPitch + (player.rotationPitch - player.prevRotationPitch) * partial;
		// 距离越远字越大，保证 96 格外也能看清
		float scale = 0.021F * (float) Math.max(1D, dist / 12D);
		int color = 0xFF000000 | (pv.rgb & 0xFFFFFF);

		GlStateManager.pushMatrix();
		GlStateManager.disableLighting();
		GlStateManager.disableDepth();
		GlStateManager.enableBlend();
		GlStateManager.translate(relX, relY + lift, relZ);
		GlStateManager.rotate(-yaw, 0F, 1F, 0F);
		GlStateManager.rotate(pitch, 1F, 0F, 0F);
		GlStateManager.scale(-scale, -scale, scale);
		try {
			fr.drawString(pv.label, -fr.getStringWidth(pv.label) / 2F, 0F, color, true);
		} finally {
			GlStateManager.enableDepth();
			GlStateManager.disableBlend();
			GlStateManager.enableLighting();
			GlStateManager.popMatrix();
			GlStateManager.color(1F, 1F, 1F, 1F);
		}
	}

	/* ==================== 小工具 ==================== */

	/** 视线是否大致朝向目标。 */
	private static boolean looksAt(EntityPlayer player, float partial,
								   double relX, double relY, double relZ, double dist) {
		if (dist < 1.0E-4D)
			return true;
		Vec3d look = player.getLook(partial);
		double dot = (look.x * relX + look.y * relY + look.z * relZ) / dist;
		return dot >= LOOK_COS;
	}

	private static double interpolate(double prev, double now, float partial) {
		return prev + (now - prev) * (double) partial;
	}

	private static boolean finite(double v) {
		return !Double.isNaN(v) && !Double.isInfinite(v);
	}

	private static float clamp01(float v) {
		return v < 0F ? 0F : (v > 1F ? 1F : v);
	}

	private static float channel(int rgb, int shift) {
		return (rgb >> shift & 255) / 255F;
	}

	/** 绑定信息（坐标 + 维度）。 */
	private static final class Bound {
		final BlockPos pos;
		final int dim;

		Bound(BlockPos pos, int dim) {
			this.pos = pos;
			this.dim = dim;
		}
	}

	/** 解析后的渲染参数。 */
	private static final class Preview {
		final double x;
		final double y;
		final double z;
		final double radius;
		final int rgb;
		final String label;
		final boolean missing;
		boolean online;
		boolean blinking;

		Preview(double x, double y, double z, double radius, int rgb, String label) {
			this(x, y, z, radius, rgb, label, false);
		}

		private Preview(double x, double y, double z, double radius, int rgb, String label, boolean missing) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.radius = radius;
			this.rgb = rgb;
			this.label = label;
			this.missing = missing;
			this.online = true;
		}

		static Preview missing(double x, double y, double z) {
			return new Preview(x, y, z, MISSING_RADIUS, COL_MISSING, "NO SIGNAL", true);
		}
	}

	/**
	 * 把局部坐标平移到"相机相对坐标"再写进 {@code BufferBuilder}。
	 * {@code cap} 是保险丝：几何生成器已经按预算削减过，这里再挡一层，绝不让顶点数失控。
	 */
	private static final class RelSink implements FieldPreviewGeometry.Sink {
		private BufferBuilder buf;
		private double ox;
		private double oy;
		private double oz;
		private int cap;
		private int used;

		void bind(BufferBuilder buf, double ox, double oy, double oz, int cap) {
			this.buf = buf;
			this.ox = ox;
			this.oy = oy;
			this.oz = oz;
			this.cap = cap;
			this.used = 0;
		}

		@Override
		public void vertex(double x, double y, double z, float r, float g, float b, float a) {
			if (buf == null || used >= cap)
				return;
			used++;
			buf.pos(x + ox, y + oy, z + oz).color(r, g, b, a).endVertex();
		}
	}
}

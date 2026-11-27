// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.opengl.GL11;

/**
 * 力场护盾的球体渲染（性能优化 + 观感升级）。
 * <p>
 * 相对原版 {@code RenderMachineForceField#generateSphere}：
 * <ul>
 *   <li><b>性能</b>：原版每条经线一次 {@code begin/draw}（半径 64 时 48 次、1040 时近 300 次），
 *       这里全部合成 <b>一次</b> batch，三角函数直接算点，不做逐经线的 GL 旋转；顶点硬上限 20000；</li>
 *   <li><b>LOD</b>：按视距（到球面的距离，不是到球心）决定经纬线数，远处自动降 alpha；
 *       &gt;96 格只留外层大网格，内层与薄雾直接跳过；</li>
 *   <li><b>层次</b>：外层稀疏大网格（亮）+ 内层密集小网格（0.35× alpha）+ 球心同心圆薄雾；</li>
 *   <li><b>动感</b>：整体亮度按世界时间做 ±15% 呼吸，另有一条沿纬度缓慢滚动的扫描亮环；</li>
 *   <li><b>受击</b>：整球白热化 + 两圈错相位扩散冲击波 + 12 条从球心射出的径向闪光线。</li>
 * </ul>
 * 全部是 immediate 顶点 + 加法混合，不依赖 shader / 贴图，Optifine 或光影下也不会崩。
 * <p>
 * 签名保持 {@link #render(float, int, double, double, double, int, float, float)} 不变：
 * {@code MixinRenderMachineForceField} 的重定向直接调它，顶点仍然在"已平移到球心"的渲染坐标系里生成，
 * 所以 {@code cx/cy/cz} 只用来算视距、菲涅尔方向和呼吸相位（同一场地的相位固定，不会自己闪）。
 */
public final class LeafiaFieldSphere {

	/** 顶点上限：20000 → 最多 10000 条线段。 */
	private static final int MAX_VERTICES = 20_000;
	/** 线段上限（每个线段 2 个顶点）。 */
	private static final int MAX_SEGMENTS = MAX_VERTICES / 2;
	/** 给扫描环 / 薄雾 / 冲击波 / 径向线预留的线段数（它们数量固定，不随 LOD 变）。 */
	private static final int EFFECT_RESERVE = 1_400;

	private static final double TWO_PI = Math.PI * 2D;
	/** 黄金角：让径向线在球面上分布得均匀又不规整。 */
	private static final double GOLDEN_ANGLE = 2.399963229728653D;

	/** 内层网格相对外层的半径比例。 */
	private static final double INNER_SCALE = 0.93D;
	/** 内层网格 alpha 相对外层。 */
	private static final float INNER_ALPHA = 0.35F;

	private LeafiaFieldSphere() {
	}

	/**
	 * @param rad         半径（格）
	 * @param hex         基础颜色
	 * @param cx/cy/cz    方块世界坐标（只用于算视距、菲涅尔方向、呼吸相位；顶点仍在"已平移到球心"的坐标系里画）
	 * @param blink       受击闪烁计时（&gt;0 表示刚被打）
	 * @param healthRatio 护盾血量比例 0..1
	 * @param powerRatio  电量比例 0..1
	 */
	public static void render(float rad, int hex, double cx, double cy, double cz,
							  int blink, float healthRatio, float powerRatio) {
		if (rad <= 0F)
			return;

		Minecraft mc = Minecraft.getMinecraft();
		double worldTime = mc.world != null ? (double) mc.world.getTotalWorldTime()
				: (double) (System.currentTimeMillis() / 50L);

		// ---- 状态着色（血量越低越红，电量不足偏黄，离线/受击白热） ----
		float baseR = (hex >> 16 & 255) / 255F;
		float baseG = (hex >> 8 & 255) / 255F;
		float baseB = (hex & 255) / 255F;
		float hp = clamp01(healthRatio);
		float pw = clamp01(powerRatio);
		float lowHp = 1F - hp;
		float r = lerp(baseR, 1.00F, lowHp * 0.85F);
		float g = lerp(baseG, 0.16F, lowHp * 0.85F);
		float b = lerp(baseB, 0.10F, lowHp * 0.85F);
		if (pw < 0.25F) {
			float k = (0.25F - pw) / 0.25F;
			r = lerp(r, 0.95F, k * 0.5F);
			g = lerp(g, 0.78F, k * 0.5F);
			b = lerp(b, 0.12F, k * 0.5F);
		}

		boolean flashing = blink > 0;
		float flashK = flashing ? Math.min(1F, blink / 5F) : 0F;
		if (flashing) {
			// 整球白热化
			r = lerp(r, 1F, flashK * 0.85F);
			g = lerp(g, 1F, flashK * 0.85F);
			b = lerp(b, 1F, flashK * 0.85F);
		}

		// ---- 呼吸脉动：±15%，相位由世界坐标决定（同一场地恒定，不抖动） ----
		double hash = ((cx * 0.37D + cy * 0.73D + cz * 1.11D) * 13D) % TWO_PI;
		float pulse = (float) (1D + 0.15D * Math.sin(worldTime * 0.15D + hash));
		r = clamp01(r * pulse);
		g = clamp01(g * pulse);
		b = clamp01(b * pulse);

		// ---- 视距与 LOD ----
		double dist = 0D;
		if (mc.getRenderViewEntity() != null)
			dist = mc.getRenderViewEntity().getDistance(cx, cy, cz);
		double near = Math.max(1D, dist - rad);

		int lat;
		int lon;
		if (near < 8D) {
			lat = 18;
			lon = 36;
		} else if (near < 24D) {
			lat = 14;
			lon = 28;
		} else if (near < 64D) {
			lat = 9;
			lon = 18;
		} else {
			lat = 6;
			lon = 12;
		}
		// 半径越大，网格线间距越夸张 → 按半径补一点密度
		int extra = (int) Math.min(24, Math.max(0, rad * 0.125F));
		lat = Math.min(48, lat + extra / 2);
		lon = Math.min(96, lon + extra);
		// 预算收敛：外层 + 内层超过上限就整体缩，宁可稀一点也不爆顶点
		while (estimateSegments(lat, lon) > MAX_SEGMENTS - EFFECT_RESERVE && lat > 3) {
			lat = Math.max(3, lat * 7 / 8);
			lon = Math.max(6, lon * 7 / 8);
		}

		boolean drawInner = near < 96D;
		boolean drawEffects = near < 96D;

		// ---- 基础 alpha：比旧版明显很多；远距离才降 ----
		float alpha = 0.92F;
		if (near >= 8D && near < 24D)
			alpha = 0.86F;
		else if (near >= 24D && near < 64D)
			alpha = 0.74F;
		else if (near >= 64D)
			alpha = 0.58F;
		// 用"到球面的距离"做衰减而不是"到球心的距离"：半径 1040 的大球站在壳边上也该是亮的
		if (near > 96D)
			alpha *= (float) Math.max(0.45D, 1D - (near - 96D) / 220D);
		if (flashing)
			alpha = Math.min(1F, alpha + 0.15F);

		// ---- GL 状态 ----
		GlStateManager.pushMatrix();
		GlStateManager.disableTexture2D();
		GlStateManager.disableLighting();
		GlStateManager.enableBlend();
		// 加法混合：叠得越多越亮，静止的球也有"能量壳"的实感
		GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO);
		GlStateManager.depthMask(false);
		GlStateManager.glLineWidth(near < 8D ? 2.4F : near < 24D ? 2.1F : near < 64D ? 1.8F : 1.5F);

		Tessellator tes = Tessellator.getInstance();
		BufferBuilder buf = tes.getBuffer();
		buf.begin(GL11.GL_LINES, DefaultVertexFormats.POSITION_COLOR);

		// 摄像机方向（球心在原点），用于菲涅尔近似
		double viewX = 0D;
		double viewY = 0D;
		double viewZ = 0D;
		boolean haveView = false;
		if (mc.getRenderViewEntity() != null) {
			viewX = cx - mc.getRenderViewEntity().posX;
			viewY = cy - mc.getRenderViewEntity().posY;
			viewZ = cz - mc.getRenderViewEntity().posZ;
			double len = Math.sqrt(viewX * viewX + viewY * viewY + viewZ * viewZ);
			if (len > 1.0E-4D) {
				viewX /= len;
				viewY /= len;
				viewZ /= len;
				haveView = true;
			}
		}

		// ==================== 外层：稀疏大网格（少而亮） ====================
		for (int j = 0; j < lon; j++) {
			double phi = TWO_PI * j / lon;
			// 隔一条经线做半格错位，视觉上像编织网而不是纯经线
			double latOffset = (j % 2 == 0) ? 0D : 0.5D;
			double sinPhi = Math.sin(phi);
			double cosPhi = Math.cos(phi);
			double prevX = 0D;
			double prevY = 0D;
			double prevZ = 0D;
			for (int i = 0; i <= lat; i++) {
				double t = (i + latOffset) / (double) lat;
				if (t > 1D)
					break;
				double theta = Math.PI * t;
				double sinTheta = Math.sin(theta);
				double nx = sinTheta * cosPhi;
				double ny = Math.cos(theta);
				double nz = sinTheta * sinPhi;
				double x = rad * nx;
				double y = rad * ny;
				double z = rad * nz;
				if (i > 0) {
					float a = alpha * fresnel(nx, ny, nz, viewX, viewY, viewZ, haveView);
					buf.pos(prevX, prevY, prevZ).color(r, g, b, a).endVertex();
					buf.pos(x, y, z).color(r, g, b, a).endVertex();
				}
				prevX = x;
				prevY = y;
				prevZ = z;
			}
		}
		// 外层纬线环（近处才画）
		if (near < 72D) {
			int rings = Math.max(3, lat / 3);
			int steps = Math.max(10, lon);
			for (int ring = 1; ring < rings; ring++) {
				double theta = Math.PI * ring / rings;
				double sinTheta = Math.sin(theta);
				double yy = rad * Math.cos(theta);
				float a = alpha * 0.6F;
				double prevX = rad * sinTheta;
				double prevZ = 0D;
				for (int i = 1; i <= steps; i++) {
					double phi = TWO_PI * i / steps;
					double x = rad * sinTheta * Math.cos(phi);
					double z = rad * sinTheta * Math.sin(phi);
					buf.pos(prevX, yy, prevZ).color(r, g, b, a).endVertex();
					buf.pos(x, yy, z).color(r, g, b, a).endVertex();
					prevX = x;
					prevZ = z;
				}
			}
		}

		// ==================== 内层：密集小网格（多而暗） ====================
		if (drawInner) {
			double inner = rad * INNER_SCALE;
			int iLat = lat;
			int iLon = Math.max(8, lon * 2);
			float a = alpha * INNER_ALPHA;
			for (int j = 0; j < iLon; j++) {
				double phi = TWO_PI * j / iLon;
				double sinPhi = Math.sin(phi);
				double cosPhi = Math.cos(phi);
				double prevX = 0D;
				double prevY = 0D;
				double prevZ = 0D;
				for (int i = 0; i <= iLat; i++) {
					double theta = Math.PI * i / iLat;
					double sinTheta = Math.sin(theta);
					double x = inner * sinTheta * cosPhi;
					double y = inner * Math.cos(theta);
					double z = inner * sinTheta * sinPhi;
					if (i > 0) {
						buf.pos(prevX, prevY, prevZ).color(r, g, b, a).endVertex();
						buf.pos(x, y, z).color(r, g, b, a).endVertex();
					}
					prevX = x;
					prevY = y;
					prevZ = z;
				}
			}
			// 内层纬线：比外层密一倍，alpha 更低，形成"壳里有东西"的层次
			int rings = Math.max(3, iLat / 2);
			int steps = Math.max(12, iLon);
			float aRing = alpha * 0.22F;
			for (int ring = 1; ring < rings; ring++) {
				double theta = Math.PI * ring / rings;
				double sinTheta = Math.sin(theta);
				double yy = inner * Math.cos(theta);
				double prevX = inner * sinTheta;
				double prevZ = 0D;
				for (int i = 1; i <= steps; i++) {
					double phi = TWO_PI * i / steps;
					double x = inner * sinTheta * Math.cos(phi);
					double z = inner * sinTheta * Math.sin(phi);
					buf.pos(prevX, yy, prevZ).color(r, g, b, aRing).endVertex();
					buf.pos(x, yy, z).color(r, g, b, aRing).endVertex();
					prevX = x;
					prevZ = z;
				}
			}
		}

		// ==================== 体积薄雾：球心附近 4 个同轴圆 ====================
		if (drawEffects) {
			int steps = Math.max(18, lon + 6);
			double[] heights = {-0.60D, -0.25D, 0.25D, 0.60D};
			float[] alphas = {0.10F, 0.15F, 0.15F, 0.10F};
			for (int k = 0; k < heights.length; k++) {
				double h = heights[k];
				double rr = rad * Math.sqrt(Math.max(0D, 1D - h * h)) * 0.98D;
				double yy = rad * h;
				float a = alphas[k] * pulse;
				double prevX = rr;
				double prevZ = 0D;
				for (int i = 1; i <= steps; i++) {
					double phi = TWO_PI * i / steps;
					double x = rr * Math.cos(phi);
					double z = rr * Math.sin(phi);
					buf.pos(prevX, yy, prevZ).color(r, g, b, a).endVertex();
					buf.pos(x, yy, z).color(r, g, b, a).endVertex();
					prevX = x;
					prevZ = z;
				}
			}
		}

		// ==================== 扫描线：沿纬度缓慢滚动的亮环 ====================
		if (drawEffects) {
			double scanTheta = (worldTime * 0.06D) % Math.PI;
			int steps = Math.max(24, lon);
			double rr = rad * 1.004D;
			double[] offsets = {-0.06D, 0D, 0.06D};
			float[] weights = {0.30F, 0.95F, 0.30F};
			for (int k = 0; k < offsets.length; k++) {
				double theta = scanTheta + offsets[k];
				if (theta < 0D || theta > Math.PI)
					continue;
				double sinTheta = Math.sin(theta);
				double yy = rr * Math.cos(theta);
				double ringR = rr * sinTheta;
				float a = Math.min(1F, alpha * weights[k] * pulse);
				double prevX = ringR;
				double prevZ = 0D;
				for (int i = 1; i <= steps; i++) {
					double phi = TWO_PI * i / steps;
					double x = ringR * Math.cos(phi);
					double z = ringR * Math.sin(phi);
					buf.pos(prevX, yy, prevZ).color(1F, 1F, 1F, a).endVertex();
					buf.pos(x, yy, z).color(1F, 1F, 1F, a).endVertex();
					prevX = x;
					prevZ = z;
				}
			}
		}

		// ==================== 受击：两圈错相位冲击波 ====================
		if (flashing) {
			int steps = Math.max(24, lon * 2);
			for (int w = 0; w < 2; w++) {
				double span = 6D + w * 3D;
				double t = 1D - Math.min(1D, blink / span);
				double ringLat = Math.PI * (0.12D + 0.78D * t);
				double rr = Math.sin(ringLat) * rad * 1.012D;
				double yy = Math.cos(ringLat) * rad * 1.012D;
				float a = (float) ((1D - t) * 0.85D) * (w == 0 ? 1F : 0.65F);
				double prevX = rr;
				double prevZ = 0D;
				for (int i = 1; i <= steps; i++) {
					double phi = TWO_PI * i / steps;
					double x = rr * Math.cos(phi);
					double z = rr * Math.sin(phi);
					buf.pos(prevX, yy, prevZ).color(1F, 0.96F, 0.9F, a).endVertex();
					buf.pos(x, yy, z).color(1F, 0.96F, 0.9F, a).endVertex();
					prevX = x;
					prevZ = z;
				}
			}
		}

		// ==================== 受击：12 条径向闪光线 ====================
		if (flashing) {
			int rays = 12;
			double len = rad * (0.45D + 0.5D * flashK);
			for (int i = 0; i < rays; i++) {
				// 球面均匀分布（按 Z 轴等分 + 黄金角旋转），拿不到受击点方向时观感最好
				double ct = 1D - 2D * (i + 0.5D) / rays;
				double st = Math.sqrt(Math.max(0D, 1D - ct * ct));
				double phi = i * GOLDEN_ANGLE;
				double dx = st * Math.cos(phi);
				double dy = ct;
				double dz = st * Math.sin(phi);
				double x0 = dx * rad * 0.10D;
				double y0 = dy * rad * 0.10D;
				double z0 = dz * rad * 0.10D;
				double x1 = dx * len;
				double y1 = dy * len;
				double z1 = dz * len;
				buf.pos(x0, y0, z0).color(1F, 1F, 1F, 0.9F * flashK).endVertex();
				buf.pos(x1, y1, z1).color(r, g, b, 0F).endVertex();
			}
		}

		tes.draw();

		GlStateManager.glLineWidth(1.0F);
		GlStateManager.depthMask(true);
		// 复位混合函数，避免加法混合泄漏给同一帧后面的其他 TESR
		GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
		GlStateManager.disableBlend();
		GlStateManager.enableLighting();
		GlStateManager.enableTexture2D();
		GlStateManager.popMatrix();
	}

	/** 外层网格 + 内层网格的线段数估算（内层密度是外层的 2 倍纬线 × 1 倍经线）。 */
	private static int estimateSegments(int lat, int lon) {
		int outerMeridian = lon * lat;
		int outerParallel = Math.max(3, lat / 3) * lon;
		int innerMeridian = lat * Math.max(8, lon * 2);
		int innerParallel = Math.max(3, lat / 2) * Math.max(12, lon * 2);
		return outerMeridian + outerParallel + innerMeridian + innerParallel;
	}

	/** 菲涅尔近似：法线与视线越垂直（=球体边缘）越亮。上限 1.0，保证 alpha 不越界。 */
	private static float fresnel(double nx, double ny, double nz,
								 double viewX, double viewY, double viewZ, boolean haveView) {
		if (!haveView)
			return 0.62F;
		double d = Math.abs(nx * viewX + ny * viewY + nz * viewZ);
		return (float) Math.min(1.0D, 0.55D + 0.65D * (1D - d));
	}

	private static float clamp01(float v) {
		return v < 0F ? 0F : (v > 1F ? 1F : v);
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * clamp01(t);
	}
}

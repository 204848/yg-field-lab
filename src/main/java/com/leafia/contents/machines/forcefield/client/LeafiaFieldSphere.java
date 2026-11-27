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
 *       这里全部合成 <b>一次</b> batch，并用三角函数直接算点，不再逐经线做 GL 旋转；</li>
 *   <li><b>LOD</b>：按视距与半径决定经纬线数，顶点有硬上限；远处自动降低 alpha；</li>
 *   <li><b>观感</b>：菲涅尔式边缘增强（正面更透、边缘更亮）、双层壳（外层网格 + 内层辉光）、
 *       能量低时整体偏红、受击闪烁时白热化并扩散一圈冲击波纹。</li>
 * </ul>
 * 所有效果都是纯 immediate 顶点，不依赖 shader，Optifine/光影下也不会崩。
 */
public final class LeafiaFieldSphere {

	/** 顶点预算：一次 draw call 里最多多少条线。 */
	private static final int MAX_LINES = 14_000;

	private LeafiaFieldSphere() {
	}

	/**
	 * @param rad        半径（格）
	 * @param hex        基础颜色
	 * @param cx/cy/cz   方块世界坐标（只用于算视距，顶点仍在"已平移到球心"的坐标系里画）
	 * @param blink      受击闪烁计时（>0 表示刚被打）
	 * @param healthRatio 护盾血量比例 0..1
	 * @param powerRatio  电量比例 0..1
	 */
	public static void render(float rad, int hex, double cx, double cy, double cz,
							  int blink, float healthRatio, float powerRatio) {
		if (rad <= 0F)
			return;

		float baseR = (hex >> 16 & 255) / 255F;
		float baseG = (hex >> 8 & 255) / 255F;
		float baseB = (hex & 255) / 255F;

		// ---- 状态相关的着色 ----
		// 血量越低越偏红；电量不足时偏暗黄，给玩家"快撑不住了"的直觉
		float hp = clamp01(healthRatio);
		float pw = clamp01(powerRatio);
		float lowHp = 1F - hp;
		float r = lerp(baseR, 1.00F, lowHp * 0.85F);
		float g = lerp(baseG, 0.18F, lowHp * 0.85F);
		float b = lerp(baseB, 0.12F, lowHp * 0.85F);
		if (pw < 0.25F) {
			float k = (0.25F - pw) / 0.25F;
			r = lerp(r, 0.95F, k * 0.5F);
			g = lerp(g, 0.75F, k * 0.5F);
			b = lerp(b, 0.15F, k * 0.5F);
		}
		// 受击闪烁：白热化
		boolean flashing = blink > 0;
		if (flashing) {
			float k = Math.min(1F, blink / 5F);
			r = lerp(r, 1F, k * 0.8F);
			g = lerp(g, 1F, k * 0.8F);
			b = lerp(b, 1F, k * 0.8F);
		}

		// ---- LOD ----
		double dist = 0D;
		Minecraft mc = Minecraft.getMinecraft();
		if (mc.getRenderViewEntity() != null)
			dist = mc.getRenderViewEntity().getDistance(cx, cy, cz);
		double near = Math.max(1D, dist - rad);

		int lat, lon;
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
		int extra = (int) Math.min(24, Math.max(0, rad * 0.125F));
		lat = Math.min(48, lat + extra / 2);
		lon = Math.min(96, lon + extra);
		while ((long) lon * lat > MAX_LINES && lat > 4) {
			lat >>= 1;
			lon >>= 1;
		}

		float alpha = 0.80F;
		if (flashing)
			alpha = Math.min(1F, alpha + 0.2F);
		if (dist > 96D)
			alpha = (float) Math.max(0.12D, 0.80D * (1D - (dist - 96D) / 160D));

		GlStateManager.pushMatrix();
		GlStateManager.disableTexture2D();
		GlStateManager.disableLighting();
		GlStateManager.enableBlend();
		GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO);
		GlStateManager.depthMask(false);
		GlStateManager.glLineWidth(near < 24D ? 1.7F : 1.0F);

		Tessellator tes = Tessellator.getInstance();
		BufferBuilder buf = tes.getBuffer();
		buf.begin(GL11.GL_LINES, DefaultVertexFormats.POSITION_COLOR);

		double twoPi = Math.PI * 2D;
		// 摄像机在渲染坐标系里的方向（球心在原点），用于菲涅尔近似
		double viewX = 0D, viewY = 0D, viewZ = 0D;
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

		// ---------- 外层：编织网格 ----------
		for (int j = 0; j < lon; j++) {
			double phi = twoPi * j / lon;
			// 隔一条经线做半格错位，视觉上像六边形编织而不是纯经线
			double latOffset = (j % 2 == 0) ? 0D : 0.5D;
			double sinPhi = Math.sin(phi), cosPhi = Math.cos(phi);
			double prevX = 0, prevY = 0, prevZ = 0;
			for (int i = 0; i <= lat; i++) {
				double t = (i + latOffset) / (double) lat;
				if (t > 1D)
					break;
				double theta = Math.PI * t;
				double sinTheta = Math.sin(theta);
				double nx = sinTheta * cosPhi, ny = Math.cos(theta), nz = sinTheta * sinPhi;
				double x = rad * nx, y = rad * ny, z = rad * nz;
				if (i > 0) {
					// 菲涅尔：法线与视线越垂直越亮（边缘发光）
					float fres = 0.45F;
					if (haveView) {
						double d = Math.abs(nx * viewX + ny * viewY + nz * viewZ);
						fres = (float) Math.min(1D, 0.28D + 0.9D * (1D - d));
					}
					float a = alpha * fres;
					buf.pos(prevX, prevY, prevZ).color(r, g, b, a).endVertex();
					buf.pos(x, y, z).color(r, g, b, a).endVertex();
				}
				prevX = x;
				prevY = y;
				prevZ = z;
			}
		}

		// ---------- 纬线环（近处才画） ----------
		if (near < 72D) {
			int rings = Math.max(3, lat / 3);
			int steps = Math.max(10, lon);
			for (int ring = 1; ring < rings; ring++) {
				double theta = Math.PI * ring / rings;
				double sinTheta = Math.sin(theta);
				double yy = rad * Math.cos(theta);
				double prevX = rad * sinTheta, prevZ = 0D;
				for (int i = 1; i <= steps; i++) {
					double phi = twoPi * i / steps;
					double nx = sinTheta * Math.cos(phi), nz = sinTheta * Math.sin(phi);
					double x = rad * nx, z = rad * nz;
					float fres = 0.5F;
					if (haveView) {
						double d = Math.abs(nx * viewX + Math.sin(theta) * viewY + nz * viewZ);
						fres = (float) Math.min(1D, 0.30D + 0.8D * (1D - d));
					}
					float a = alpha * 0.55F * fres;
					buf.pos(prevX, yy, prevZ).color(r, g, b, a).endVertex();
					buf.pos(x, yy, z).color(r, g, b, a).endVertex();
					prevX = x;
					prevZ = z;
				}
			}
		}

		// ---------- 内层辉光壳（略小球面，低 alpha，制造体积感） ----------
		if (near < 40D) {
			double inner = rad * 0.965D;
			int iLat = Math.max(4, lat / 3), iLon = Math.max(8, lon / 3);
			for (int j = 0; j < iLon; j++) {
				double phi = twoPi * j / iLon;
				double sinPhi = Math.sin(phi), cosPhi = Math.cos(phi);
				double prevX = 0, prevY = 0, prevZ = 0;
				for (int i = 0; i <= iLat; i++) {
					double theta = Math.PI * i / iLat;
					double sinTheta = Math.sin(theta);
					double x = inner * sinTheta * cosPhi;
					double y = inner * Math.cos(theta);
					double z = inner * sinTheta * sinPhi;
					if (i > 0) {
						buf.pos(prevX, prevY, prevZ).color(r, g, b, alpha * 0.22F).endVertex();
						buf.pos(x, y, z).color(r, g, b, alpha * 0.22F).endVertex();
					}
					prevX = x;
					prevY = y;
					prevZ = z;
				}
			}
		}

		// ---------- 受击冲击波：沿球面扩散一圈环 ----------
		if (flashing) {
			float t = 1F - Math.min(1F, blink / 6F);          // 0 → 1 扩散
			double ringLat = Math.PI * (0.15D + 0.7D * t);     // 环从一极扫向另一极
			double rr = Math.sin(ringLat) * rad * 1.01D;
			double yy = Math.cos(ringLat) * rad * 1.01D;
			int steps = Math.max(24, lon * 2);
			float ra = (1F - t) * 0.9F * alpha;
			double prevX = rr, prevZ = 0D;
			for (int i = 1; i <= steps; i++) {
				double phi = twoPi * i / steps;
				double x = rr * Math.cos(phi), z = rr * Math.sin(phi);
				buf.pos(prevX, yy, prevZ).color(1F, 0.95F, 0.9F, ra).endVertex();
				buf.pos(x, yy, z).color(1F, 0.95F, 0.9F, ra).endVertex();
				prevX = x;
				prevZ = z;
			}
		}

		tes.draw();

		GlStateManager.depthMask(true);
		GlStateManager.disableBlend();
		GlStateManager.enableLighting();
		GlStateManager.enableTexture2D();
		GlStateManager.popMatrix();
	}

	private static float clamp01(float v) {
		return v < 0F ? 0F : (v > 1F ? 1F : v);
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * clamp01(t);
	}
}

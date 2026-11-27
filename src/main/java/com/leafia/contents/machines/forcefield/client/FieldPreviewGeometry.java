// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.client;

/**
 * 「力场控制器 3D 预览」的纯几何生成器。
 * <p>
 * 本类<b>不引用任何 Minecraft / GL 类</b>：所有顶点都通过 {@link Sink} 交给调用方，
 * 坐标系是"以球心为原点、Y 轴朝上"的局部坐标系。调用方（{@code FieldPreviewRenderer}）
 * 负责把局部坐标平移到"相机相对坐标"，并在<b>一次</b> {@code begin/draw} 里写完所有线段。
 * <p>
 * 几何成分（与 {@code LeafiaFieldSphere} 的实心球无关，这里是线框预览）：
 * <ul>
 *   <li>{@link #sphere}：经纬线线框球，密度由 {@link #lodFor(double)} 按视距分档；</li>
 *   <li>{@link #crossAxes}：球心处的十字准星 + 三条轴线（带端点刻度），用来确认球心位置；</li>
 *   <li>{@link #groundRing}：穿过球心高度的水平虚线圆环，一眼看出覆盖半径；</li>
 *   <li>{@link #ringBand}：双线圆环（同样的虚线，两条半径略微错开 → 看起来是"加粗"）；</li>
 *   <li>{@link #segment}：通用单段直线（渲染器用它画"方块中心 → 偏移后球心"的连线）。</li>
 * </ul>
 * 顶点预算 {@link #MAX_VERTICES} = 6000：所有方法都接受 {@code budget}（剩余顶点数），
 * 超出预算就停在安全位置，不会把 batch 撑爆。
 */
public final class FieldPreviewGeometry {

	/** 单次 batch 的顶点硬上限。 */
	public static final int MAX_VERTICES = 6000;

	/** 十字准星 + 三条轴线的顶点数（18 段 × 2）。 */
	public static final int CROSS_VERTICES = 18 * 2;

	/** 顶点接收器。由渲染器实现成 {@code BufferBuilder.pos().color().endVertex()}。 */
	public interface Sink {
		void vertex(double x, double y, double z, float r, float g, float b, float a);
	}

	/** 视距分档结果：经纬密度、圆环段数、整体 alpha。 */
	public static final class Lod {

		/** 纬度分段（经线被切成多少段）。 */
		public final int lat;
		/** 经度分段（绕 Y 轴多少条经线 / 纬线多少段）。 */
		public final int lon;
		/** 地面圆环的段数（实际只画偶数段 = 虚线）。 */
		public final int ringSteps;
		/** 基础 alpha。 */
		public final float alpha;
		/** 档位标签，仅用于报告与调试。 */
		public final String tier;

		private Lod(int lat, int lon, int ringSteps, float alpha, String tier) {
			this.lat = lat;
			this.lon = lon;
			this.ringSteps = ringSteps;
			this.alpha = alpha;
			this.tier = tier;
		}

		/** 线框球本身的线段数。 */
		public int sphereSegments() {
			return lon * lat + (lat - 1) * lon;
		}

		/** 地面圆环的线段数（虚线 = 隔一段画一段）。 */
		public int ringSegments() {
			return ringSteps / 2;
		}

		/** 整套预览（球 + 圆环 + 十字）的顶点总数。 */
		public int totalVertices() {
			return 2 * (sphereSegments() + ringSegments()) + CROSS_VERTICES;
		}
	}

	private static final Lod LOD_NEAR = new Lod(16, 32, 96, 0.62F, "near");
	private static final Lod LOD_MID = new Lod(10, 20, 64, 0.50F, "mid");
	private static final Lod LOD_FAR = new Lod(6, 12, 48, 0.38F, "far");

	private FieldPreviewGeometry() {
	}

	/**
	 * 按视距分档：近 16×32 / 中 10×20 / 远 6×12。
	 * <p>
	 * 顶点数：近 2116、中 860、远 348，都远在 {@link #MAX_VERTICES} 以内。
	 */
	public static Lod lodFor(double distance) {
		if (distance < 16D)
			return LOD_NEAR;
		if (distance < 40D)
			return LOD_MID;
		return LOD_FAR;
	}

	/**
	 * 单段直线。返回实际写入的顶点数（2 或 0）。
	 * <p>
	 * {@code budget} 是这条线可用的顶点数上限，注意它是"剩余预算"而不是总量。
	 */
	public static int segment(Sink sink, int budget,
							  double x0, double y0, double z0,
							  double x1, double y1, double z1,
							  float r, float g, float b, float a) {
		if (sink == null || budget < 2)
			return 0;
		sink.vertex(x0, y0, z0, r, g, b, a);
		sink.vertex(x1, y1, z1, r, g, b, a);
		return 2;
	}

	/**
	 * 经纬线线框球。
	 *
	 * @param radius 半径（格）
	 * @param lat    纬度分段，&lt;2 会被抬到 2
	 * @param lon    经度分段，&lt;3 会被抬到 3
	 * @param budget 顶点预算（含已经被占用的部分扣掉之后的值）
	 * @return 实际写入的顶点数
	 */
	public static int sphere(Sink sink, int budget, double radius, int lat, int lon,
							 float r, float g, float b, float a) {
		if (sink == null || budget < 2 || !(radius > 0D))
			return 0;

		lat = Math.max(2, lat);
		lon = Math.max(3, lon);

		int used = 0;
		final double twoPi = Math.PI * 2D;

		// ---- 经线：从北极(θ=0)沿 θ 到南极(θ=π) ----
		for (int j = 0; j < lon && used + 2 <= budget; j++) {
			double phi = twoPi * j / (double) lon;
			double cosPhi = Math.cos(phi);
			double sinPhi = Math.sin(phi);
			double px = 0D;
			double py = radius;
			double pz = 0D;
			for (int i = 1; i <= lat; i++) {
				if (used + 2 > budget)
					break;
				double theta = Math.PI * i / (double) lat;
				double sinTheta = Math.sin(theta);
				double x = radius * sinTheta * cosPhi;
				double y = radius * Math.cos(theta);
				double z = radius * sinTheta * sinPhi;
				used = line(sink, budget, used, px, py, pz, x, y, z, r, g, b, a);
				px = x;
				py = y;
				pz = z;
			}
		}

		// ---- 纬线：水平小环 ----
		for (int i = 1; i < lat && used + 2 <= budget; i++) {
			double theta = Math.PI * i / (double) lat;
			double sinTheta = Math.sin(theta);
			double yy = radius * Math.cos(theta);
			double rr = radius * sinTheta;
			double px = rr;
			double pz = 0D;
			for (int k = 1; k <= lon; k++) {
				if (used + 2 > budget)
					break;
				double phi = twoPi * k / (double) lon;
				double x = rr * Math.cos(phi);
				double z = rr * Math.sin(phi);
				used = line(sink, budget, used, px, yy, pz, x, yy, z, r, g, b, a);
				px = x;
				pz = z;
			}
		}

		return used;
	}

	/**
	 * 球心十字准星 + 三条轴线。
	 * <p>
	 * 每条轴线中间留一小段空隙（形成"准星"而不是"一根杆"），六个轴端各加两条垂直刻度，
	 * 这样即使球心被偏移到别处、球本身跑到视野外，也能立刻定位到那个点。
	 *
	 * @param len 轴线半长（格）
	 */
	public static int crossAxes(Sink sink, int budget, double len,
								float r, float g, float b, float a) {
		if (sink == null || budget < 2)
			return 0;

		double l = Math.max(0.5D, len);
		double gap = l * 0.12D;
		double tick = Math.max(0.18D, l * 0.22D);
		int used = 0;

		// 三条轴线，中间断开
		used = line(sink, budget, used, -l, 0D, 0D, -gap, 0D, 0D, r, g, b, a);
		used = line(sink, budget, used, gap, 0D, 0D, l, 0D, 0D, r, g, b, a);
		used = line(sink, budget, used, 0D, -l, 0D, 0D, -gap, 0D, r, g, b, a);
		used = line(sink, budget, used, 0D, gap, 0D, 0D, l, 0D, r, g, b, a);
		used = line(sink, budget, used, 0D, 0D, -l, 0D, 0D, -gap, r, g, b, a);
		used = line(sink, budget, used, 0D, 0D, gap, 0D, 0D, l, r, g, b, a);

		// 轴端十字刻度（略亮一点，方便在杂乱背景里辨认）
		float ta = Math.min(1F, a * 1.15F);
		used = line(sink, budget, used, -l, -tick, 0D, -l, tick, 0D, r, g, b, ta);
		used = line(sink, budget, used, -l, 0D, -tick, -l, 0D, tick, r, g, b, ta);
		used = line(sink, budget, used, l, -tick, 0D, l, tick, 0D, r, g, b, ta);
		used = line(sink, budget, used, l, 0D, -tick, l, 0D, tick, r, g, b, ta);

		used = line(sink, budget, used, -tick, -l, 0D, tick, -l, 0D, r, g, b, ta);
		used = line(sink, budget, used, 0D, -l, -tick, 0D, -l, tick, r, g, b, ta);
		used = line(sink, budget, used, -tick, l, 0D, tick, l, 0D, r, g, b, ta);
		used = line(sink, budget, used, 0D, l, -tick, 0D, l, tick, r, g, b, ta);

		used = line(sink, budget, used, -tick, 0D, -l, tick, 0D, -l, r, g, b, ta);
		used = line(sink, budget, used, 0D, -tick, -l, 0D, tick, -l, r, g, b, ta);
		used = line(sink, budget, used, -tick, 0D, l, tick, 0D, l, r, g, b, ta);
		used = line(sink, budget, used, 0D, -tick, l, 0D, tick, l, r, g, b, ta);

		return used;
	}

	/**
	 * 穿过球心高度的水平圆环（虚线：隔一段画一段，顶点数砍半）。
	 *
	 * @param steps 圆周切分段数，实际画 {@code steps / 2} 段
	 */
	public static int groundRing(Sink sink, int budget, double radius, int steps,
								 float r, float g, float b, float a) {
		if (sink == null || budget < 2 || !(radius > 0D))
			return 0;

		int n = Math.max(8, steps);
		int used = 0;
		final double twoPi = Math.PI * 2D;
		for (int k = 0; k + 1 < n && used + 2 <= budget; k += 2) {
			double a0 = twoPi * k / (double) n;
			double a1 = twoPi * (k + 1) / (double) n;
			used = line(sink, budget, used,
					radius * Math.cos(a0), 0D, radius * Math.sin(a0),
					radius * Math.cos(a1), 0D, radius * Math.sin(a1),
					r, g, b, a);
		}
		return used;
	}

	/** 带预算检查的单段直线。 */
	private static int line(Sink sink, int budget, int used,
							double x0, double y0, double z0,
							double x1, double y1, double z1,
							float r, float g, float b, float a) {
		if (used + 2 > budget)
			return used;
		sink.vertex(x0, y0, z0, r, g, b, a);
		sink.vertex(x1, y1, z1, r, g, b, a);
		return used + 2;
	}

	/**
	 * 「加粗」圆环：同一条虚线圈画两遍，半径上下各错开 {@code thickness / 2}。
	 * <p>
	 * 为什么不用 {@code glLineWidth}：单次 batch 只能有一个线宽，而球体、十字、圆环
	 * 要共用同一次 {@code begin/draw}（性能要求），所以环的粗细只能靠双线来伪造。
	 * 视觉上两条线相距 0.1 格左右就已经明显是一条粗线，顶点成本只翻一倍。
	 *
	 * @param radius    环半径（格）
	 * @param thickness 伪粗细（格），建议 0.10~0.16
	 * @param steps     圆周切分段数，实际画 {@code steps / 2} × 2 段
	 */
	public static int ringBand(Sink sink, int budget, double radius, double thickness, int steps,
							   float r, float g, float b, float a) {
		if (sink == null || budget < 4 || !(radius > 0D))
			return 0;
		double half = Math.max(0.01D, thickness * 0.5D);
		int used = groundRing(sink, budget / 2, Math.max(0.1D, radius - half), steps, r, g, b, a);
		used += groundRing(sink, budget - used, radius + half, steps, r, g, b, a * 0.85F);
		return used;
	}
}

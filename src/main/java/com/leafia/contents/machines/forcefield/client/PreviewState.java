// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.client;

/**
 * 3D 预览的总开关（纯客户端）。
 * <p>
 * 控制器 GUI 里那个 {@code PREVIEW} 按钮直接翻这个值，世界渲染侧（{@code FieldPreviewRenderer}）
 * 每帧读 {@link #enabled} 决定要不要画球体/环，两边都不需要任何网络往返。
 * <p>
 * 刻意<b>不</b>加 {@code @SideOnly}：类里没有任何客户端类型，保持在两侧都能加载，
 * 渲染方与 GUI 谁先初始化都不会踩到类剥离的顺序问题。
 */
public final class PreviewState {

	/** 是否绘制手持控制器的 3D 预览。默认开。 */
	public static boolean enabled = true;

	private PreviewState() {
	}

	public static boolean isEnabled() {
		return enabled;
	}

	public static void setEnabled(boolean value) {
		enabled = value;
	}

	/** 返回切换后的新值，方便 GUI 里一行写完。 */
	public static boolean toggle() {
		enabled = !enabled;
		return enabled;
	}
}

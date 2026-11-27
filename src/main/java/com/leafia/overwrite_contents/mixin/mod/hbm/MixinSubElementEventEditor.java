// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.inventory.control_panel.ControlEvent;
import com.hbm.inventory.control_panel.SubElementEventEditor;
import com.leafia.contents.machines.controlpanel.simple.SimpleBindElement;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.resources.I18n;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在事件列表界面左下角加一个「简化绑定」入口（40~58 宽，20 高）。
 * <p>
 * 位置：guiLeft+4 / cY+92 —— 让开 Done(cX-62 起，170 宽) 和玩家背包格子(x≥guiLeft+73)，
 * 也不压接收/发送事件按钮(cX-62 起)。缩放后 initGui 会重跑，GuiScreen 已清表，不会堆积。
 * <p>
 * 这个入口是<b>可选</b>的：如果不注册这个 mixin，简化界面仍然能从连接界面 Continue 进入。
 */
@Mixin(value = SubElementEventEditor.class, remap = false)
public abstract class MixinSubElementEventEditor {

	@Unique
	private GuiButton leafia$simpleBindingButton;

	@Inject(method = "initGui", at = @At("TAIL"), require = 1, remap = false)
	void leafia$addSimpleBindingButton(CallbackInfo ci) {
		SubElementEventEditor self = (SubElementEventEditor) (Object) this;
		if (self.gui == null) return;
		int cY = self.gui.height / 2;
		leafia$simpleBindingButton = self.gui.addButton(new GuiButton(
				self.gui.currentButtonId(),
				self.gui.getGuiLeft() + 4, cY + 92, 58, 20,
				I18n.format("leafia.simple.title")));
		// 刚 initGui 时事件列表还没启用，先藏起来，交给 enableButtons 决定
		leafia$simpleBindingButton.visible = false;
		leafia$simpleBindingButton.enabled = false;
	}

	@Inject(method = "enableButtons", at = @At("TAIL"), require = 1, remap = false)
	void leafia$toggleSimpleBindingButton(boolean enable, CallbackInfo ci) {
		if (leafia$simpleBindingButton != null) {
			leafia$simpleBindingButton.visible = enable;
			leafia$simpleBindingButton.enabled = enable;
		}
	}

	@Inject(method = "actionPerformed", at = @At("HEAD"), require = 1, remap = false)
	void leafia$onSimpleBindingButton(GuiButton button, CallbackInfo ci) {
		SubElementEventEditor self = (SubElementEventEditor) (Object) this;
		if (button == null || button != leafia$simpleBindingButton || self.gui == null) return;
		SimpleBindElement.open(self.gui, self.gui.currentEditControl, (ControlEvent) null);
	}
}

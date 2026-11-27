// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.overwrite_contents.mixin.mod.hbm;

import com.hbm.inventory.control_panel.ControlEvent;
import com.hbm.inventory.control_panel.SubElementLinker;
import com.leafia.contents.machines.controlpanel.simple.SimpleBindElement;
import net.minecraft.client.gui.GuiButton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 连接界面点「Continue」之后（原版已经把 eventEditor 压栈了），再叠一层「简化绑定」界面。
 * <p>
 * 用 TAIL 而不是改 continue 分支：
 * · 原版流程一行不动，Back 就从简化界面回到事件列表；
 * · 注入点只是一个方法末尾的 RETURN，比 INVOKE 定位稳。
 * <p>
 * 「简化绑定」生成的是控件自己 receiveNodeMap 里的节点，不依赖 eventEditor 的按钮，
 * 所以即使事件列表是空的也能正常用。
 */
@Mixin(value = SubElementLinker.class, remap = false)
public abstract class MixinSubElementLinker {

	@Inject(method = "actionPerformed", at = @At("TAIL"), require = 1, remap = false)
	void leafia$openSimpleBinding(GuiButton button, CallbackInfo ci) {
		SubElementLinker self = (SubElementLinker) (Object) this;
		// cont / invalid 都是 public 字段（已用 javap 核对 2.6.1.0）
		if (button != null && button == self.cont && !self.invalid && self.gui != null) {
			SimpleBindElement.open(self.gui, self.gui.currentEditControl, (ControlEvent) null);
		}
	}
}

// SPDX-FileCopyrightText: 2026 Leafia
// SPDX-License-Identifier: LicenseRef-PolyForm-Shield-1.0.0

package com.leafia.contents.machines.forcefield.manager;

import com.hbm.main.MainRegistry;
import com.hbm.tileentity.IGUIProvider;
import com.hbm.util.EnumUtil;
import com.hbm.util.I18nUtil;
import com.leafia.contents.machines.forcefield.core.IFieldControllerItem;
import com.leafia.contents.machines.forcefield.core.IForceFieldControl;
import com.leafia.dev.items.itembase.AddonItemBase;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ActionResult;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.internal.FMLNetworkHandler;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 物品版力场管理器：「力场控制器」（{@code leafia:ff_controller}）。
 * <p>
 * 取代原来那个 {@code ff_manager} 方块：不再需要一台只能放在地上的终端，手持即可
 * Shift+右键绑定一台力场发生器、右键开界面调参、按住 Ctrl 滚轮搬动护盾球心。
 * <p>
 * 本身<b>没有 TileEntity</b>：绑定信息只是 {@link ItemStack} 上的 NBT
 * （键名见 {@link ControllerActions#NBT_DIM} 那一组），所有写操作都在服务端直接打到目标
 * {@code TileEntityForceField} 上（通过 {@link IForceFieldControl}，绝不触碰 mixin 私有字段）。
 * <p>
 * 打开 GUI 走的是本体 {@code com.hbm.handler.GuiHandler} 的<b>物品分支</b>：
 * <pre>
 * ItemStack item = getItemGuiStack(player, x, y, z);
 * if(!item.isEmpty() &amp;&amp; item.getItem() instanceof IGUIProvider) ...
 * </pre>
 * 而这需要 {@code y < 0} 才不会走进"方块/方块物品"分支，{@code x} 则是
 * {@code EnumUtil.HANDS} 的下标（0 = 主手，1 = 副手）。两者都用 javap 核对过
 * （{@code EnumUtil.HANDS = EnumHand.values()}）。
 */
public class ItemForceFieldController extends AddonItemBase implements IGUIProvider, IFieldControllerItem {

	/** 本体 GuiHandler 不看 id，随便给一个不冲突的值即可。 */
	public static final int GUI_ID = 0;

	public ItemForceFieldController(String s) {
		super(s);
		setMaxStackSize(1);
	}

	// ══════════════════════════════════════════════════════════════════════
	// IFieldControllerItem（3D 预览渲染 / 输入处理都靠这三个方法）
	// ══════════════════════════════════════════════════════════════════════

	@Override
	@Nullable
	public BlockPos leafia$getBoundField(ItemStack stack) {
		return ControllerActions.readPos(stack);
	}

	@Override
	public int leafia$getBoundDim(ItemStack stack) {
		return ControllerActions.readDim(stack);
	}

	// ══════════════════════════════════════════════════════════════════════
	// 右键：Shift = 绑定，其余 = 开界面
	// ══════════════════════════════════════════════════════════════════════

	@Override
	public ActionResult<ItemStack> onItemRightClick(World world, EntityPlayer player, EnumHand hand) {
		ItemStack stack = player.getHeldItem(hand);
		if (!ControllerActions.isController(stack))
			return new ActionResult<>(EnumActionResult.PASS, stack);

		if (player.isSneaking()) {
			BlockPos target = ControllerActions.raycastField(world, player);
			if (target != null) {
				if (!world.isRemote)
					ControllerActions.bind(stack, world, target, player);
				return new ActionResult<>(EnumActionResult.SUCCESS, stack);
			}
			// 潜行右键空气/非力场：给一句提示再照常开界面（不吞掉右键）
			if (!world.isRemote)
				player.sendMessage(new TextComponentTranslation("leafia.ffm.gui.hint"));
		}

		if (!world.isRemote)
			openControllerGui(player, hand);
		return new ActionResult<>(EnumActionResult.SUCCESS, stack);
	}

	/**
	 * 用玩家手持槽定位 GUI：{@code x} = 手序号，{@code y} = -1（跳过方块分支）。
	 * 客户端不要调这个（{@code openGui} 只处理服务端），所以外面都套了 {@code !world.isRemote}。
	 */
	public static void openControllerGui(EntityPlayer player, EnumHand hand) {
		if (player == null || player.world == null || player.world.isRemote)
			return;
		int index = 0;
		EnumHand[] hands = EnumUtil.HANDS;
		for (int i = 0; i < hands.length; i++) {
			if (hands[i] == hand) {
				index = i;
				break;
			}
		}
		FMLNetworkHandler.openGui(player, MainRegistry.instance, GUI_ID, player.world, index, -1, 0);
	}

	// ══════════════════════════════════════════════════════════════════════
	// IGUIProvider
	// ══════════════════════════════════════════════════════════════════════

	@Override
	public Container provideContainer(int ID, EntityPlayer player, World world, int x, int y, int z) {
		return new ContainerForceFieldController(player, handFromIndex(x));
	}

	@Override
	@SideOnly(Side.CLIENT)
	public GuiScreen provideGUI(int ID, EntityPlayer player, World world, int x, int y, int z) {
		return new GuiForceFieldController(player, handFromIndex(x));
	}

	private static EnumHand handFromIndex(int index) {
		EnumHand[] hands = EnumUtil.HANDS;
		if (index >= 0 && index < hands.length)
			return hands[index];
		return EnumHand.MAIN_HAND;
	}

	// ══════════════════════════════════════════════════════════════════════
	// 名字 / tooltip
	// ══════════════════════════════════════════════════════════════════════

	/**
	 * 复用方块时期已经存在的那条 lang key（{@code tile.ff_manager.name}），
	 * 这样不用往 {@code *.lang} 里加新键。
	 */
	@Override
	public String getItemStackDisplayName(ItemStack stack) {
		return I18nUtil.resolveKey("tile.ff_manager.name");
	}

	@Override
	public void addInformation(ItemStack stack, @Nullable World worldIn, List<String> tooltip, ITooltipFlag flagIn) {
		BlockPos bound = ControllerActions.readPos(stack);
		if (bound != null) {
			tooltip.add(TextFormatting.AQUA + I18nUtil.resolveKey("leafia.ffm.gui.bound")
					+ " " + bound.getX() + " / " + bound.getY() + " / " + bound.getZ()
					+ "  (DIM " + ControllerActions.readDim(stack) + ")");
		} else {
			tooltip.add(TextFormatting.GRAY + I18nUtil.resolveKey("leafia.ffm.gui.unbound"));
			tooltip.add(TextFormatting.YELLOW + I18nUtil.resolveKey("leafia.ffm.gui.hint"));
		}
		tooltip.add(TextFormatting.DARK_GRAY + "OFFSET: Ctrl + Scroll (Shift = reverse)");
		super.addInformation(stack, worldIn, tooltip, flagIn);
	}
}

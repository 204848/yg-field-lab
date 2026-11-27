# NTM Cursed Addon · 简体中文汉化 + 使用文档

本目录是给 **NTM Cursed Addon（NTM 社区版附属）** 做的一套中文资料，包含两部分：

1. **能直接用的汉化**：`assets/leafia/lang/zh_cn.lang`（727 条，100% 覆盖本附属语言文件）+ 打包好的资源包；
2. **能看懂这套系统的文档**：尤其是最难懂的部分——**自定义控制面板的节点编辑器**（添加节点菜单、创建出来的"代码块"、IC10 代码块）。

---

## 目录

| 文档 | 讲什么 | 什么时候看 |
|---|---|---|
| [`01-自定义控制面板-使用指南.md`](01-自定义控制面板-使用指南.md) | 面板整体怎么用：7 个按钮、放控件、连机器、事件、变量、6 个成品配方、排错 | **先看这个** |
| [`02-节点编辑器-菜单与代码块全表.md`](02-节点编辑器-菜单与代码块全表.md) | 节点编辑器：键鼠操作、**Shift+A 添加菜单全表**、每个**节点块**的端口/参数/用途 | 做逻辑时查 |
| [`03-IC10-指令参考.md`](03-IC10-指令参考.md) | IC10 代码块：执行模型、寄存器、全部指令参数表、错误码、编辑器操作、内置示例逐行讲解 | 写脚本时查 |
| [`04-英文界面中文对照表.md`](04-英文界面中文对照表.md) | 所有改不动的硬编码英文 → 中文，附建议译名 | 看不懂界面时翻 |
| [`05-力场管理器与护盾.md`](05-力场管理器与护盾.md) | 力场管理器方块与 GUI、强度/承伤公式、能耗、护盾能挡什么、OC 接口、简化绑定模式 | 玩力场/写 OC 脚本时查 |
| [`09-Cleanroom兼容与nested-mod.md`](09-Cleanroom兼容与nested-mod.md) | Cleanroom 下 nested（jar-in-jar）依赖怎么注册、hook 挂了会怎样自愈、启动自检日志怎么读 | 装 Cleanroom / 报「缺少 leafia_lgpl_code」时看 |

---

## 一、汉化怎么用

### 方式 A：资源包（推荐，不用改 jar）

已经打好了：`dist/NTM-Cursed-Addon-zh_cn-ResourcePack.zip`

安装：
1. 打开 `.minecraft/resourcepacks/`（在游戏里 `选项 → 资源包 → 打开资源包文件夹`）。
2. 把 zip **整个丢进去**（不要解压）。
3. 游戏里 `选项 → 资源包`，把它移到**右侧已启用**列表，并且在**附属模组之上**（其实 1.12.2 里资源包优先级只看上下顺序，放最上面最保险）。
4. 语言设为 **简体中文（中国）**。
5. `F3+T` 重载资源包（不用重启游戏）。

> 原理：资源包可以覆盖模组 jar 内的 `assets/<命名空间>/lang/zh_cn.lang`。
> **数据包（data pack）不行**——数据包只管 `data/` 下的配方/进度/函数，不参与 `assets/` 的语言加载。

### 方式 B：直接进模组 jar

如果你要把汉化"焊死"在模组里：
1. 用压缩软件打开 `NTM_Cursed_Edition-*.jar`；
2. 把 `zh_cn.lang` 放进 `assets/leafia/lang/`；
3. 保存（**存储方式必须是 deflate/正常压缩，不要用"仅存储"之外的花样**，且不要重新签名相关文件——1.12.2 的 mod jar 不需要签名）。

### 方式 C：源码（本仓库）

`zh_cn.lang` 已经放在正确位置：

```
src/main/resources/assets/leafia/lang/zh_cn.lang
```

`./gradlew build` 出来的 jar 自带中文。

### 汉化的覆盖范围（重要）

| 内容 | 汉化情况 |
|---|---|
| 本附属的方块名、物品名、tooltip、成就、死亡信息、聊天提示、字幕 | ✅ 已全部翻译（727 条） |
| 本体 NTM 的内容 | ✅ 本体自带官方 `zh_cn.lang`，不需要我们管 |
| **控制面板 GUI 的按钮/标题/控件名** | ❌ 硬编码在 Java 里，语言文件改不动 → 看 `04` 号文档 |
| **节点编辑器的分类名/节点名/端口名/下拉项** | ❌ 同上 |
| **IC10 编辑器的按钮与错误信息** | ❌ 同上 |

> 想真正把这些也变中文，只有改源码（本仓库有）或写 Mixin 替换字符串常量两条路。

---

## 二、翻译约定（方便你后续维护）

- 术语与本体官方汉化保持一致：压水堆 / 沸水堆 / 液态氟化钍反应堆 / 熔盐堆 / RBMK / 控制棒 / 通量 / 堆芯熔融物 / 汽轮机 / 坩埚 / 粉碎机 / 野火（balefire）/ 坯料·锭·粒（billet / ingot / nugget）。
- 保留占位符：`§颜色码`、`$`（换行）、`%s` `%d` `%1$s` `%%` 全部原样保留并校验过数量一致。
- 保留型号缩写不译：NTM、DFC、APR、RBMK、PWR、BWR、LFTR、MSR、ICF、AMS、ZIRNOX、Watz、PA、MEU/HEU/LEU、BFB 等。
- 原文的梗、脏话、玩笑按同强度保留，不做净化。

---

## 三、版本前提

| 项目 | 值 |
|---|---|
| 附属模组 | NTM Cursed Addon（本仓库 `main` 分支） |
| 目标本体 | **NTM Community Edition 1.12.2**（`dependencies.gradle` 指向 2.6.1.0；仓库 `libs/` 里的 1.5.1.x jar 是历史遗留） |
| 语言文件 key 来源 | `src/main/resources/assets/leafia/lang/en_us.lang`（727 条） |
| 文档里 GUI 行为的依据 | 反编译/反汇编本体控制面板类（`SubElementNodeEditor`、`SubElementPlacement`、`SubElementLinker`、`ControlEvent` 等）+ 本附属源码 |

> 关于"添加节点菜单到底是右键还是 Shift + A"：
> 在能核对到的本体实现里，节点编辑器的 `mouseClicked` 对右键没有任何处理，添加菜单由
> `keyTyped` 里 **Shift + A** 触发（`KEY_A` + `KEY_LSHIFT`）。
> 如果你玩的版本右键就能弹出列表，说明那个版本把入口也挂到了右键——**菜单内容与本目录 `02` 号文档一致**，
> 这篇文档的分类/节点表依然适用。

---

## 四、已知限制

1. 只翻译了本附属的 `leafia` 命名空间；`assets/hbm/lang/en_us.lang`（本附属里那 17 条空值覆盖）保持原样。
2. 官方汉化（本体 `zh_cn.lang`）里没有的词，按上面"翻译约定"自行拟定，可能与将来官方更新不一致。
3. 文档中个别本体节点的内部语义（`Function`、`Buffer` 的行为细节）依据字节码推断，已在对应位置标注；
   实际表现以你游戏内为准。
4. 面板 GUI 的 `Security` / `Connections` 两个按钮在某些版本里是未接线的占位，点了没反应属正常。

---

## 五、文件清单

```
NTM-Cursed-Addon/
├─ src/main/resources/assets/leafia/lang/
│  ├─ en_us.lang          （原文件，未动）
│  ├─ ja_jp.lang          （原文件，未动）
│  └─ zh_cn.lang          ← 【新增】简体中文，727 条
├─ dist/
│  ├─ NTM-Cursed-Addon-zh_cn-ResourcePack.zip   ← 【新增】可直接安装的资源包
│  └─ resourcepack_zh_cn/                       ← 资源包源目录（pack.mcmeta + assets）
└─ docs/zh_cn/
   ├─ 00-README.md        （本文件）
   ├─ 01-自定义控制面板-使用指南.md
   ├─ 02-节点编辑器-菜单与代码块全表.md
   ├─ 03-IC10-指令参考.md
   └─ 04-英文界面中文对照表.md
```

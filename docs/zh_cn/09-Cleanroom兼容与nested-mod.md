# 09 · Cleanroom 兼容与 nested-mod 机制

> 对应 `gaijin.txt` 第三节（1/2/3/5/6）与第四节。第一节、第二节是本体 HBM / Celeritas 的问题，不在这里。

## 0. 一句话

Cleanroom 不调用 Forge 的 `ModDiscoverer`，所以原来的 jar-in-jar 注入在 Cleanroom 上等于不存在。现在补了一条 Cleanroom 专用注入点，再加一层「释放到 mods/」的自愈兜底，并在 preInit 打一段 7 行以内的自检日志，把加载器、渲染后端、依赖状态一次性说清楚。

## 1. 原来的三个坑

| 现象 | 根因 |
| --- | --- |
| FML 红屏「缺少 leafia_lgpl_code / leafia_lgpl_assets」 | `NestedModTransformer` 只挂 `net.minecraftforge.fml.common.discovery.ModDiscoverer#identifyMods()`；Cleanroom 走 `com.cleanroommc.discovery.CleanroomModDiscoverer`，这条 path 永不执行 |
| 红屏发生在我们的注册逻辑之前 | `mcmod.info` / `@Mod` 里的 `required-after:leafia_lgpl_*` 是硬依赖，FML 的依赖检查先于一切 |
| 日志被刷爆、版本号 `Unknown` | `shouldApplyMixin` 每个 mixin 一行 INFO；`@Mod(version = "Unknown")` 写死 |

## 2. 先用 javap 把事实钉住

报告里对 Cleanroom 的描述有一处和实际不符，实现按实测来（`cleanroom-0.6.13-alpha.jar`）：

| 报告说法 | 实测（javap） |
| --- | --- |
| 改写 `CleanroomModDiscoverer#discover()`，在返回前塞 ModContainer | `private void discover()` —— **没有返回值**，它只负责扫描 mods 目录并填内部表（`discoveredFiles` / `modIdToFiles`）。没有可塞的 List |
| —— | 真正的「返回 mod 列表」点是 `identifyMods(ModClassLoader, List<String>, List<ModContainer>)`，返回 `com.cleanroommc.discovery.IdentifiedMods`（record，访问器 `mods()` / `nonModLibs()`） |
| —— | `net.minecraftforge.fml.common.Loader#loadMods` 里：`discoverer.identifyMods(modClassLoader, injected, mods)` → `mods = identified.mods()` → 之后 **逐个 `modClassLoader.addFile(mod.getSource())`**。也就是说：只要进了返回的 List，类就会被加载 |
| —— | Cleanroom 的类文件是 **major 69（Java 25）**，转换用 ASM 必须 ≥ 9.8；解析失败必须降级而不是崩 |
| —— | `com.cleanroommc.discovery.CleanroomModDiscoverer` 在 **0.5.1-alpha 里根本不存在** → 只能按类名探测，不能硬引用 |
| —— | Cleanroom **没有**把自己注册成 mod（`builtInMods` 只有 MixinBooter、ConfigAnytime），`Loader.isModLoaded("cleanroom")` 恒为 false |

另一个顺带确认的事实：`ModCandidate.explore(ASMDataTable)` 在 Cleanroom 里仍然走 Forge 的 `JarDiscoverer` → `ASMModParser.sendToTable(...)` + `ModContainerFactory.build(...)`，产出的是**真正的 `FMLModContainer`**。所以复用 Forge 的发现机制是安全的，不需要另造容器。

## 3. 改了什么

### A. Cleanroom 下的 nested mod 注册

| 文件 | 作用 |
| --- | --- |
| `overwrite_contents/asm/NestedModLoader.java` | 目录表解析、解包、`ModCandidate.explore`、Cleanroom 侧 `wrapIdentifiedMods` / `injectCandidates`、hook 状态上报 |
| `overwrite_contents/asm/NestedModTransformer.java` | 两条 hook（Forge / Cleanroom），失败一律降级 |

**Forge 路径**：原样保留（`identifyMods()Ljava/util/List;` 的 ARETURN 前注入 `NestedModLoader.discover(list, getASMTable())`）。唯一变化：找不到 ARETURN 时从 `IllegalStateException` 改成 warn —— 报告原话「静默失败比崩溃更难查」，但崩掉更糟。

**Cleanroom 路径**（按可用性择一）：

1. **主注入点** ‑ `CleanroomModDiscoverer#identifyMods(ModClassLoader, List, List)` 的每条 `ARETURN`：

   ```
   [value]  --ALOAD 0-->  [value, this]  --SWAP-->  [this, value]
            --INVOKESTATIC NestedModLoader.wrapIdentifiedMods(Object,Object)Object-->
            [Object]  --CHECKCAST <该方法的真实返回类型>-->  [IdentifiedMods]
   ```

   - 拆包 + 追加 nested ModContainer + `new IdentifiedMods(mods, nonModLibs)` 全部在 `wrapIdentifiedMods` 里；
   - `IdentifiedMods` 是 Cleanroom 的类，编译期不存在，所以全程反射（`getDeclaredMethod("mods")`、`getDeclaredConstructor(List, List)`），字节码里的 `CHECKCAST` 目标类型从**方法描述符**现取，不写死类名；
   - 去重按 mod id 精确匹配：把现有 `mods()` 里的 id 集合喂给 `discover()`，外部已装独立 jar 时自动让路（不会和 `Loader.identifyDuplicates` 打架）。

2. **备注入点**（仅当主注入点找不到时安装）‑ `exploreModCandidates(List, List)` 入口追加 `ModCandidate`。去重只能靠「扫每个候选 jar 的 `mcmod.info`」这种近似手段，日志里会说明。

**失败降级**：注入点没找到 → `HookState.MISSING` + warn；运行期异常 → `HookState.FAILED` + warn；两种情况都原样返回字节码/原对象，启动继续，自愈兜底接管。

**额外种子**：Cleanroom 路径会把本 jar 自己也塞进扫描种子（正常情况下它已经在 mod 列表里，但列表万一不含它，也不能让 nested 静默消失）。

### B. 自愈兜底

`dev/asm/LeafiaSelfHeal.runEarly()`，在 `AddonBase` 构造函数里调用（FML CONSTRUCTING 阶段，早于 preInit，也早于任何 `com.custom_hbm.*` 引用）：

- 触发条件：`Loader.instance()` 已可用（否则状态是 UNKNOWN，**宁可不动**，避免下次重启出现两份同名 mod）且 `leafia_lgpl_code` / `leafia_lgpl_assets` 至少一个没加载，且本 jar 里确实带这两个分包；
- 释放位置（按可靠性排序）：
  1. 本 jar 自己所在的目录如果叫 `mods` —— 直接就是当前实例的 mods；
  2. `-Djava.class.path` 里某个条目的父目录叫 `mods`；
  3. `FMLInjectionData.data()[6]`（minecraftHome，javap 核对过索引）或反射 `FMLLoader.getLaunchHandler().getLaunchDirectory()` 推出的游戏目录 + `mods/`；
  4. 兜底：相对工作目录的 `mods/`。
- 文件名固定 `leafia_lgpl_code.jar` / `leafia_lgpl_assets.jar`；目标已存在则不覆盖；
- 玩家提示（原话）：

  ```
  [Leafia] 检测到依赖未注册，已自动释放 leafia_lgpl_code.jar / leafia_lgpl_assets.jar 到 mods/，请重启游戏
  ```

- 任何 IO 失败只 warn，绝不上抛。

### C. 依赖放宽

- `@Mod(dependencies = ...)`：删掉 `required-after:leafia_lgpl_assets;required-after:leafia_lgpl_code`，改成软排序 `after:`（保留 `required-after:hbm@[2.6.1.0,)` 与 `required:mixinbooter`）；
- `mcmod.info`：`dependencies` 只留 `["hbm"]`，两个 LGPL 包的说明写进 `description`；
- 运行时可读检查：`LeafiaSelfHeal` / 自检日志的 `nested mods:` 一行。

### D. Mixin 降噪

`MixinConfigPlugin`：

- 每条的 `APPLYING MIXIN` → `LOG.debug`；
- `applied` / `skipped` 计数 + 跳过原因分类（`config-disabled`、`cleanroom-transformer-exclusion`）；
- `logSummary()` 输出一行且只输出一次：`[Leafia] mixins: 141/150 applied, 9 skipped (config-disabled=9)`；
- Cleanroom 下命中 `PACKAGE_TRANSFORMER_EXCLUSION` 的目标包（`net.minecraftforge.fml.`、`net.minecraft.launchwrapper.`、`net.minecraft.client.renderer.chunk.`、`com.cleanroommc.`、`top.outlands.foundation.`）**提前返回 false**，每个包只 warn 一次并说明原因，不再让 Cleanroom 逐条刷 ERROR。

> `@Unique` 只在 mixin 类里有合并语义，加在插件类的计数器上纯属标注「私有状态」。

### E. 版本号与 compatibilityLevel

- `@Mod(version = Tags.VERSION)`（`Tags` 是 buildscript 按 `modVersion` 生成的，值就是 `1.5.1.8-cursed-ff2`）；
- `build.gradle` manifest 增加 `Implementation-Version` / `Implementation-Title`（`getManifestAttributes()`，即 manifest 段）；
- 运行时解析顺序：`Loader` 登记的版本 → manifest `Implementation-Version` → `Tags.VERSION`；
- `compatibilityLevel`：**保持 `JAVA_8`**。依据是对 `dist/NTM_Cursed_Edition-1.5.1.8-cursed-ff2.jar` 的逐类扫描：1476 个 class 中 1475 个是 major 52，只有 JvmDowngrader 的 `MissingStubError` 是 51；`com/leafia/overwrite_contents/mixin/**` 的 198 个类**全部是 52**。也就是说降级覆盖是完整的，配置和产物一致。

### F. 启动自检

`dev/asm/LeafiaStartupReport.log()`（preInit 第一句），实际输出形态（按代码推演，用户当前环境）：

```
[Leafia] HBM 2.6.1.0 / Cleanroom 0.6.13-alpha
[Leafia] 渲染后端: celeritas 2.6.0-dev (RenderSectionManager.updateCameraPosition: 找到)
[Leafia] 其余后端: nothirium 未安装 | neonium 未安装 | optifine 未安装
[Leafia] nested mods: leafia_lgpl_code ✔(独立 jar) / leafia_lgpl_assets ✔(独立 jar)
[Leafia] Cleanroom 检测: 已启用（依据：com.cleanroommc.discovery.CleanroomModDiscoverer 类存在），Forge ModDiscoverer hook 不可用 → 已改用 CleanroomModDiscoverer#identifyMods(ModClassLoader, List, List) -> IdentifiedMods 包装
[Leafia] 版本 1.5.1.8-cursed-ff2（来源：@Mod/Tags.VERSION）
[Leafia] 自愈兜底: 无需自愈：两个 LGPL 分包均已加载
[Leafia] mixins: N/M applied, K skipped (config-disabled=…)
```

渲染后端探测全部是**方法存在性**（`Class.forName` + `getDeclaredMethod`），不看版本字符串：

| 后端 | 锚点 |
| --- | --- |
| celeritas | `org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager#updateCameraPosition`（1 参，private） |
| nothirium | `meldexun.nothirium.api.renderer.chunk.IRenderChunkProvider#repositionCamera`（3 参） |
| neonium | 只按 modid + 锚点类尽力探测（没有可确认的公开锚点方法） |
| optifine | `net.optifine.Config#isShaders`（按方法名匹配） |

## 4. 我做过的验证

1. **编译**：`NestedModLoader` / `NestedModTransformer` / `MixinConfigPlugin` / `dev/asm/**` 用 `javac --release 17` 对着真实 `forge-1.12.2-14.23.5.2860.jar` + `launchwrapper-1.12` + `asm 9.10.1` + `gson` + `log4j-api` + `sponge-mixin` 编译通过（`AddonConfig`、`Tags` 用桩）。
2. **字节码校验**：把真实的 `CleanroomModDiscoverer.class`（major 69）与 `ModDiscoverer.class` 丢给 `NestedModTransformer`，再把补丁后的字节码 `defineClass` 进全新 classloader，`-Xverify:all` 下 `loadClass` 通过（34049 → 34143 / 7071 → 7255 字节）。这验证了 `ALOAD0/SWAP/INVOKESTATIC/CHECKCAST` 的栈序与校验器类型都对。
3. **反射**：`IdentifiedMods` 的 `mods()` / `nonModLibs()` / `new IdentifiedMods(List, List)` 实测可用。
4. **端到端**：构造真实 `IdentifiedMods` + 真实 `ASMDataTable` + 真实目录表（用 `dist` 里那两个 nested jar），`wrapIdentifiedMods` 返回的新 `IdentifiedMods.mods()` 里有两个真正的 `FMLModContainer`：

   ```
   wrapped mods count = 2
     - leafia_lgpl_assets v1.0.0 class=FMLModContainer source=0d6eb9f0…jar
     - leafia_lgpl_code   v1.0.0 class=FMLModContainer source=0d39f02a…jar
   registeredIds = [leafia_lgpl_assets, leafia_lgpl_code]
   ```

   同时确认解包路径 `libraries/leafia/nested-mods/<sha256>.jar` 正常生成。

## 5. 已知限制

- **Cleanroom 的模组列表 UI 不会显示这两个 nested 分包**：它们不在 `CleanroomModDiscoverer.discoveredFiles` 里（我们只往返回列表里加容器）。功能不受影响，只是界面上看不到。
- **自愈需要重启**：Cleanroom 的 mod 扫描发生在 `CleanroomModDiscoverer.instance()`（在 `Loader.loadMods` 内部），那时我们已经没机会再塞目录了。
- **0.5.1-alpha**：那个版本没有 `CleanroomModDiscoverer`，Forge 路径继续有效（Cleanroom 沿用 Forge 的 `ModDiscoverer#identifyMods()`）。
- **方案 A（拆成三个 jar 发布）依然是最可靠的**：103 KB + 5 MB 而已，用户装三个文件，不需要任何 hook、不需要重启。这里保留单文件分发只是为了让老用户不用重新下载依赖；`docs/zh_cn/08-构建与CI.md` 的产物里本来就有独立的 `leafia_lgpl_code.jar` / `leafia_lgpl_assets.jar`。

## 6. 手工验收

1. 装新版附属 + HBM 2.6.1.0，**把 `mods/leafia_lgpl_*.jar` 移走**，用 Cleanroom 启动；
2. 日志里应出现 `[Leafia] Cleanroom 检测: 已启用 … 已改用 CleanroomModDiscoverer#identifyMods …`；
3. 不应出现「缺少 leafia_lgpl_code」的红屏；
4. 若不巧 hook 失效（例如 Cleanroom 又改了结构）：日志会出现 `无可用注入点（state=MISSING）→ 已降级为自愈兜底`，`mods/` 里多出两个 jar，并且有中文提示要求重启 —— 重启后正常。

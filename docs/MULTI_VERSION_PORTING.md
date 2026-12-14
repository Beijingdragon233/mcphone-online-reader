# MCphone 附属模组多版本移植指南（1.20.1 ~ 26.4 / Fabric · NeoForge · Forge）

本文档结合 `mcphone-online-reader`、`mcphone-modern-ui`、`mcphone-media` 与 `lib325` 的实际代码结构，总结将 MCphone 现代化 UI 附属模组移植到多个 Minecraft 版本和加载器时的核心注意事项、版本差异矩阵与实操清单。

> **状态更新（2026-12-14）**：本文第 4、6 节所列的阅读器差异点已经全部落地到代码；`mcphone-online-reader` 现有 14 个平台目标（1.20.1 ~ 26.4 的 Fabric / NeoForge / Forge），全部通过 `.\build-all.ps1` 的 `check build`（含 `onlineRuleSelfTest` 481 条断言）。游戏内冒烟测试尚未执行，清单见第 6 节；实际落地结构、额外发现的版本差异与构建记录见第 4.7 节与第 7 节。

---

## 1. 架构原则：一套 `common` + 极薄 `compat`

不要为每个 MC 版本复制业务代码。推荐直接沿用 `mcphone-modern-ui` 已验证的三层目录结构：

```text
<repo>/
├── common/                 # 95%+ 业务逻辑（纯 Java 数据层 + 基于 AeroGraphics 的 UI 层）
├── compat/                 # 按 MC 大版本划分的极薄适配层（每个目录仅 1~3 个类）
│   ├── mc1201/             # 1.20.1
│   ├── mc1211/             # 1.21.1
│   ├── mc12111/            # 1.21.11
│   ├── mc261/              # 26.1.x
│   ├── mc262/              # 26.2
│   ├── mc263/              # 26.3
│   └── mc264/              # 26.4
└── platforms/              # 按「MC 版本 + 加载器」划分的构建壳（Gradle + 入口类 + 元数据模板）
    ├── 1.20.1-fabric/
    ├── 1.20.1-forge/
    ├── 1.21.1-fabric/
    ├── 1.21.1-neoforge/
    ├── 26.4-fabric/
    └── 26.4-neoforge/
```

**分层红线：**
1. **`lib325` / `mcphone-media` 等底层通用库**：严禁引入任何 `net.minecraft.*` 类，编译目标锁定 **Java 17**，做到单 JAR 全版本全加载器通用，无需移植。
2. **`common` 业务层**：尽量只依赖 `mcphone-modern-ui` 的 `AeroGraphics` / `ModernUiPlatform` / `ModernKeyCodes` 与标准 JDK API，**不要**在业务类里直接调用 `g.raw().text(...)`、`new ResourceLocation(...)`、`Identifier.fromNamespaceAndPath(...)` 或 `net.minecraft.util.Util`。
3. **跨模组可选协作**：统一走软反射（`Class.forName` + `Method` 缓存）或 Java `ServiceLoader`（SPI），避免强编译耦合。

---

## 2. Minecraft 跨版本破坏性变更矩阵

以下是 `1.20.1 → 26.4` 之间在 MCphone 生态中**真实踩过坑**的关键差异：

| 维度 | 1.20.1 | 1.21.1 | 1.21.11 | 26.1.2 | 26.2 | 26.3 | 26.4 |
|---|---|---|---|---|---|---|---|
| **JDK 要求** | Java 17 | Java 21 | Java 21 | Java 21/25 | Java 25 | Java 25 | Java 25 |
| **加载器** | Fabric / Forge | Fabric / NeoForge | Fabric / NeoForge | Fabric / NeoForge | Fabric / NeoForge | Fabric / NeoForge | Fabric / NeoForge |
| **渲染画布类型** | `GuiGraphics` | `GuiGraphics` | `PhoneGraphics`（包 `GuiGraphics`） | `PhoneGraphics`（包 `GuiGraphicsExtractor`） | `PhoneGraphics`（包 `GuiGraphicsExtractor`） | `GuiGraphicsExtractor` | `GuiGraphicsExtractor` |
| **文字绘制方法** | `g.drawString(...)` | `g.drawString(...)` | `g.drawString(...)` | `g.drawString(...)` | `g.drawString(...)` | `g.text(...)` | `g.text(...)` |
| **贴图管线** | `g.blit(tex, ...)` + `setColor` | `g.blit(tex, ...)` + `setColor` | `RenderPipelines.GUI_TEXTURED` | `RenderPipelines.GUI_TEXTURED` | `RenderPipelines.GUI_TEXTURED` | `RenderPipelines.GUI_TEXTURED` | `GuiPipeline.TEXTURED` |
| **矩阵栈 (`pose()`)** | `PoseStack` (`pushPose` / `popPose`, 3D) | `PoseStack` | `PoseStack` | `PoseStack` | `PoseStack` | `Matrix3x2fStack` (`pushMatrix` / `popMatrix`, 2D) | `Matrix3x2fStack` |
| **资源 ID 类** | `new ResourceLocation(ns, p)` | `ResourceLocation.fromNamespaceAndPath` | `net.minecraft.resources.Identifier` | `Identifier` | `Identifier` | `Identifier` | `Identifier` |
| **动态纹理注册** | `new DynamicTexture(img)` + `setFilter` | `new DynamicTexture(img)` + `setFilter` | `DynamicTexture(() -> label, img)` + `SamplerCache` | 同 1.21.11 | 同 1.21.11 | `com.mojang.renderpearl.api.textures.FilterMode` | `TextureResources` + `ExternalTextureProvider` |
| **`NativeImage` 像素写入** | `setPixelRGBA`（**ABGR 字节序**！） | `setPixelRGBA`（**ABGR**） | `setPixel`（ARGB） | `setPixel`（ARGB） | `setPixel`（ARGB） | `setPixel`（ARGB） | `setPixel`（ARGB） |
| **`Util` 工具类包名** | `net.minecraft.Util` | `net.minecraft.Util` | `net.minecraft.util.Util` | `net.minecraft.util.Util` | `net.minecraft.util.Util` | `net.minecraft.util.Util` | `net.minecraft.util.Util` |
| **当前打开的界面** | `mc.screen` | `mc.screen` | `mc.screen` | `mc.screen` | `mc.gui.screen()` | `mc.gui.screen()` | `mc.gui.screen()` |
| **GPU 背景模糊** | 不支持（返回 `false`） | 不支持 | 不支持 | `nextStratum()` + `blurBeforeThisStratum()` | 支持 | 支持 | 支持 |
| **输入系统 / IME** | GLFW keyCode | GLFW keyCode | GLFW keyCode | GLFW keyCode | GLFW keyCode | **SDL3 scancode** + `mc.textInputManager()` + `PhoneScreenBase.pageButton` | SDL3 |
| **系统朗读 `Narrator`** | `say(String, boolean)` | `say(String, boolean)` | `say(String, boolean)` | `say(String, boolean, float)` | `say(String, boolean, float)` | `say(String, boolean, float)` | `say(String, boolean, float)` |

---

## 3. Java 语言特性与标准库红线（移植到 1.20.1 / 1.21.x 时极易踩坑）

如果目标包含 **1.20.1（Java 17）**，整个 `common/` 必须遵守 Java 17 语法与标准库约束：

1. **禁止使用的 Java 21+ 集合 API**：
   - `list.getFirst()` / `list.getLast()` / `list.reversed()` → 改用 `list.get(0)` / `list.get(list.size() - 1)` / 手动倒序。
   - `SequencedCollection` / `SequencedMap` 接口。
2. **禁止使用的 Java 21+ 并发与网络 API**：
   - `HttpClient.close()`（`HttpClient` 在 Java 21 才实现 `AutoCloseable`，不要放进 `try (...)`）。
   - `Executors.newVirtualThreadPerTaskExecutor()`。
   - `Math.clamp(...)`（Java 21 才有；本轮在 `EmbeddedWebViewWidget` 实际踩到，改用 `Math.max/min` 包装）。
   - `Thread.threadId()`（Java 19 才有；本轮在 `AtomicWrite` 实际踩到，Java 17 需继续用 `Thread.currentThread().getId()`）。
3. **禁止使用的 Java 21+ 语法**：
   - `switch` 类型模式匹配（`case String s ->`）与无名变量 `_`。
   - Record 解构模式（`if (obj instanceof Foo(var a, var b))`）。
4. **允许安全使用的 Java 17 特性**：
   - `record`、文本块 `"""..."""`、`switch` 表达式、`instanceof Foo f`、`List.of()` / `List.copyOf()`、`java.net.http.HttpClient`。

---

## 4. `mcphone-online-reader` 版本差异点与适配落点（已落地）

重构前审计 `common/src/main/java` 后，直接触碰版本相关 Minecraft API 的点非常集中，最初识别出以下 5 类差异点；重构过程中又补齐了屏幕切换、修饰键、Java 17 标准库与 Forge 依赖解析等差异（见 4.7）。目前这些差异全部收口在 `com.mcphone.addon.onlinereader.compat.ReaderPlatform` 接缝与 `mcphone-modern-ui` 的 `ModernUiPlatform` 中。

### 4.1 `g.raw().text(...)` 直接调用（已收口）
- `client/ReaderTextView.java`（绘制状态文字、正文 `FormattedCharSequence`，2 处）
- `client/RssArticleView.java`（绘制正文 `FormattedCharSequence`，1 处）
- **原因**：`26.3/26.4` 的 `GuiGraphicsExtractor` 方法名为 `.text(font, seq, x, y, color, shadow)`；`1.20.1 ~ 26.2` 的 `GuiGraphics` / `PhoneGraphics` 为 `.drawString(font, seq, x, y, color, shadow)`。
- **落点**：`com.mcphone.addon.onlinereader.compat.ReaderPlatform#drawFormatted(Font, Object rawGraphics, FormattedCharSequence, int, int, int)`。common 三处改为 `ReaderPlatform.get().drawFormatted(font, g.raw(), ...)`；`compat/mc263`、`mc264` 实现调用 `((GuiGraphicsExtractor) rawGraphics).text(...)`，其余版本调用 `drawString(...)`。

### 4.2 画布类型硬编码（已收口）
- `client/OnlineReaderApp.java`：`renderIcon(GuiGraphicsExtractor g, ...)`
  - 在 `1.20.1 / 1.21.1` 中 `IPhoneApp.renderIcon` 参数是 `GuiGraphics`；在 `1.21.11 ~ 26.2` 中是 `PhoneGraphics`；在 `26.3 / 26.4` 中是 `GuiGraphicsExtractor`。
  - **落点**：common 中的 `OnlineReaderApp.java` 已删除，改为 7 份 `compat/mcXXXX/src/main/java/.../client/OnlineReaderApp.java` 薄壳（每份约 65 行），业务逻辑仍在 common；`ReaderPlatform.blitTinted(rawGraphics, textureId, ...)` 承担跨画布类型的贴图绘制。
- `client/EmbeddedWebViewWidget.java`：反射查找浏览器渲染方法时曾写死 `GuiGraphicsExtractor.class`。
  - **落点**：`Bridge#findRenderMethod(Class<?>)` 按 `render` 方法名 + 5 个参数且后 4 个为 `int.class` 动态匹配，实际代码如下：

  ```java
  private static Method findRenderMethod(Class<?> view) throws NoSuchMethodException {
      for (Method candidate : view.getMethods()) {
          if (!"render".equals(candidate.getName())) continue;
          Class<?>[] params = candidate.getParameterTypes();
          if (params.length == 5 && params[1] == int.class && params[2] == int.class
                  && params[3] == int.class && params[4] == int.class) {
              return candidate;
          }
      }
      throw new NoSuchMethodException("IEmbeddedWebView.render(<canvas>, int, int, int, int)");
  }
  ```

  这样 `GuiGraphics` / `PhoneGraphics` / `GuiGraphicsExtractor` 三种浏览器 `IEmbeddedWebView` 签名一套代码通吃；浏览器或 Rinku 未安装时 `Bridge.get()` 仍返回 `null`，不影响阅读器启动。

### 4.3 `net.minecraft.resources.Identifier` 硬编码（已收口）
- 原 3 处：`client/OnlineReaderApp.java`、`client/CoverTextureCache.java`、`client/UiTextures.java`。
- **原因**：`1.20.1` 和 `1.21.1` 使用 `net.minecraft.resources.ResourceLocation`（且 `1.20.1` 没有 `fromNamespaceAndPath`，必须用 `new ResourceLocation(ns, path)` 或 `tryBuild`）。
- **落点**：`ReaderPlatform` 提供 `id(ns, path)`、`loadResourceImage(mc, ns, path)`、`registerLinearTexture(mc, id, image)`、`releaseTexture(mc, id)`、`blitTinted(raw, id, ...)`。common 的 `UiTextures.Tex` / `CoverTextureCache.Entry` 把资源 ID 与纹理句柄统一存为 `Object`；各 compat 内部才强转为 `Identifier` / `ResourceLocation` 并委托 `ModernUiPlatform`。Java 侧资源路径字符串（`textures/app/reader.png`、`textures/ui/...`、`cover/<hash>`）完全未变。

### 4.4 `net.minecraft.util.Util` 包路径变更（已收口）
- 原 3 处：`client/BrowserLauncher.java`（`Util.getPlatform()`）、`client/CoverTextureCache.java`（后台线程）、`client/SourceSwitcherSheet.java`（后台线程）。
- **原因**：`1.20.1 / 1.21.1` 中为 `net.minecraft.Util`，`1.21.11+` 迁至 `net.minecraft.util.Util`。
- **落点**：
  - `CoverTextureCache` 与 `SourceSwitcherSheet` 的后台任务改走 `OnlineHttpClient.ioExecutor()`，common 不再引用 `Minecraft Util`；
  - `BrowserLauncher.openSystemUri` 改为 `ReaderPlatform.get().openUri(uri)`：`1.20.1 ~ 26.2` 直接调用 `Util.getPlatform().openUri(uri)`（由 Loom/ForgeGradle 自动重映射，避免混淆环境下反射失效），`26.3 ~ 26.4` 直接调用 `Blaze3D.openUri(uri)`（26.3 起 `Util.OS.openUri` 已移除并迁至 `Blaze3D`），各版本均保留 AWT Desktop 兜底。

### 4.5 动态纹理释放（已在上游补齐）
- `client/CoverTextureCache.java` 在 LRU 淘汰时应释放 GPU 纹理，现走 `ReaderPlatform.releaseTexture(mc, evicted)` → `ModernUiPlatform.releaseTexture(mc, id)`。
- **26.4 的真实坑点（已核对 26.4 反编译源码）**：`ModernUiPlatform.registerLinearTexture` 使用 `TextureResources` + `ExternalTextureProvider`；而 26.4 的 `TextureManager.release(id)` 只会 `entry.close()` → `ExternalTextureProvider.releaseTexture(...)` 是空实现，`ExternalTexture.close()` 也是空实现，底层 `GpuTexture` / `GpuTextureView` 不会释放。因此 `mcphone-modern-ui` 0.3.0 的全版本 `ModernUiPlatform` 已新增 `public static void releaseTexture(Minecraft, id)`；其中 `mc264` 实现会先从 `TextureRegistrar.REGISTERED` 移除并显式 `TextureResources.close()`，再解除 `TextureManager` 注册。旧版本（`DynamicTexture`）仍由 `TextureManager.release(id)` 关闭。
- 内置 UI 贴图（App 图标、字形图集、默认封面、空状态插画）属于常驻缓存，不参与淘汰，生命周期为整个客户端会话。

### 4.6 已经具备跨版本能力的模块（移植时可直接复用）
- `client/HostReaderKeys.java`：已用反射优先走 `Screens.current(mc)` 并回退 `mc.screen`，且同时匹配 GLFW `keyCode` 与 SDL3 `scanCode`。
- `data/audio/SystemNarratorBackend.java`：已用反射自动兼容 3 参 `say(text, interrupt, volume)` 与旧版 2 参 `say(text, interrupt)`。
- `data/CoverStore.java` & `data/audio/AudioDecoder.java`：均通过软反射桥接 `mcphone-media` 与 `lib325`，无版本绑定。

### 4.7 重构中额外发现并修复的版本差异（原审计清单之外）

1. **`mc.gui.screen()` / `mc.setScreenAndShow(...)` 不是全版本 API**：`BrowserLauncher` 原先直接调用二者。现改为 `ModernUiPlatform.currentScreen(mc)` 读取当前界面，切换界面走 `ReaderPlatform.setScreen(mc, screen)`：`1.20.1 ~ 1.21.11` 的 compat 调 `mc.setScreen(screen)`，`26.1.2 ~ 26.4` 的 compat 调 `mc.setScreenAndShow(screen)`。
2. **修饰键 API 不同**：`EmbeddedWebViewWidget.currentWheelModifiers()` 原先直接调用 `Minecraft.hasShiftDown()/hasControlDown()/hasAltDown()`，但 `1.20.1 / 1.21.1` 的 `Minecraft` 没有这些实例方法。现改为 `ReaderPlatform.wheelModifiers()`：`mc1201 / mc1211` 使用 `Screen.hasShiftDown()` 等静态方法（同样返回 Shift=1、Ctrl=2、Alt=4 的位掩码），`1.21.11+` 继续使用 `Minecraft` 实例方法。
3. **不容易被 grep 到的 Java 19/21 标准库 API**：
   - `data/AtomicWrite.java` 的 `Thread.currentThread().threadId()` 是 Java 19+，Java 17（1.20.1）编译失败 → 改为长期存在的 `Thread.currentThread().getId()`；
   - `EmbeddedWebViewWidget` 中 6 处 `Math.clamp(...)` 是 Java 21 API → 改为模块内 `clampInt` / `clampDouble`（内部仍是 `Math.max/min`）。
   - 因此如果目标包含 Java 17，不能只 grep `getFirst/getLast/virtualThread`，建议直接用真实 JDK 17 工具链跑 `javac`（本轮 1.20.1-fabric / 1.20.1-forge 首次编译正是靠它暴露了上述问题）。
4. **ForgeGradle 的 `fg.deobf(files(...))` 不生效**：会打印 `files(...) dependencies are not deobfuscated ... using obfuscated version!`。`gradle/reader-forge.gradle` 现改为 `flatDir` 仓库 `libs/` + 由真实 JAR 文件名推导的 `local.mcphone:<artifactName>:<lastSegment>` 坐标再 `fg.deobf(...)`，与 `mcphone-modern-ui` / `mcphone-browser` 的 Forge 平台一致；改后重编无该警告，`reobfJar` 正常产出。
5. **Fabric 两代 Loom 的依赖声明不同**：`1.20.1 ~ 1.21.11` 的旧 `fabric-loom 1.17.20` 需要 `modImplementation` + `modCompileOnly files(mcphoneJar / modernUiJar)` 并配合 `mappings loom.officialMojangMappings()` 把 Intermediary JAR 重映射到官方名；`26.1.2+` 的新 `net.fabricmc.fabric-loom 1.19.x` 没有重映射配置，使用 `implementation` + `compileOnly files(...)`。`gradle/reader-fabric.gradle` 通过 `configurations.findByName('modImplementation')` 自动分支。
6. **NeoForge metadata 的 `minecraft_version_range`**：新平台壳从 `mcphone-modern-ui` 复制的 `gradle.properties` 不一定带该字段；`reader-neoforge.gradle` 中缺省按 `"[${minecraft_version}]"` 生成，以免 `generateModMetadata` 报 unknown property。
7. **Dedicated Server 防崩**：新增的 `OnlineReaderForge` / `OnlineReaderNeoForge` 入口类只含 `@Mod(OnlineReaderAddon.MODID)`，不引用 `Minecraft` / `Screen` / `Font` / `OnlineReaderApp`；Fabric 没有入口类，`fabric.mod.json` 标记 `"environment": "client"`，App 仍由 `META-INF/services/...IPhoneApp` 在客户端发现。

---

## 5. 前置依赖与加载器注意事项

### 5.1 前置版本必须先对齐
移植 `mcphone-online-reader` 到某个旧 MC 版本前，需确认该版本的上游前置都已就位：
1. **MCphone 主模组**：提供 `IPhoneApp`、`IPhonePage`、`PhoneKeys.READER_PREV/NEXT`、`Screens.current(mc)`。
2. **`mcphone-modern-ui >= 0.3.0`**：本阅读器依赖其统一图标、窗口动效与新组件 API，以及 4.5 节的 `ModernUiPlatform.releaseTexture(mc, id)`（26.4 显存回收必需）。根 `gradle.properties` 的 `modernui_version=0.3.0` 与各平台元数据里的 `mcphonemodernui >= 0.3.0` 已对齐。本轮已用 `mcphone-modern-ui` 源码为全部 14 个目标构建出 `0.3.0` JAR（位于其 `dist/`，并复制到阅读器 `platforms/<target>/libs/`）。
3. **`mcphone-media` & `lib325`**：通用单 JAR，直接复用到任意版本即可，无需重新编译。

### 5.2 加载器差异（Fabric vs NeoForge vs Forge）
| 项目 | Fabric | NeoForge (`1.21.1+`) | Forge (`1.20.1`) |
|---|---|---|---|
| 元数据文件 | `fabric.mod.json`（共享模板 `gradle/templates/fabric/`） | `META-INF/neoforge.mods.toml`（共享模板 `gradle/templates/neoforge/`） | `META-INF/mods.toml`（共享模板 `gradle/templates/forge/`） |
| 依赖声明字段 | `depends` + `suggests` | `type="required"` / `type="optional"` | `mandatory=true` / `mandatory=false` |
| 模组入口 | 无入口类，`environment=client` + `IPhoneApp` SPI | 空 `@Mod(OnlineReaderAddon.MODID)` 类 `OnlineReaderNeoForge` | 空 `@Mod(OnlineReaderAddon.MODID)` 类 `OnlineReaderForge` |
| 混淆映射 | 1.20.1~1.21.11 用 MojMap（Loom `remapJar`），本地前置需 `modCompileOnly` 重映射；**26.x 已去混淆** | MojMap（ModDevGradle） | MojMap（ForgeGradle `fg.deobf` + `reobfJar`） |
| 客户端隔离 | `"environment": "client"` | `side="CLIENT"` + 入口类不引用任何客户端类型 | 入口类不引用任何客户端类型，App 通过 SPI 在客户端发现 |

> **关键提醒（Dedicated Server 防崩）**：虽然阅读器是纯客户端附属，但玩家仍可能误把 JAR 放进服务端 `mods/`。Forge / NeoForge 的 `@Mod` 入口里**绝对不要**直接静态引用 `Minecraft`、`Screen`、`Font` 或 `OnlineReaderApp`。本仓库的 `OnlineReaderForge` / `OnlineReaderNeoForge` 只保留 `@Mod(OnlineReaderAddon.MODID)` 注解本身（`OnlineReaderAddon` 的静态初始化也只做日志桥接）；`OnlineReaderApp` 仅在客户端通过 `META-INF/services/com.november.mcphone.api.client.app.IPhoneApp` 被主模组加载。

### 5.3 构建脚本常见细节
- **源码编码**：所有 `JavaCompile` 与 `ProcessResources` 显式配置 `UTF-8`，避免 Windows GBK 导致中文乱码。
- **不要把前置打包进产物 JAR**：`mcphone`、`mcphone-modern-ui` 必须用 `compileOnly`，不要用 `include` / `jarJar`。
- **空目录防护**：Gradle 扫描 `libs/*.jar` 时避免对空列表直接调用 `.last()`（先判空再抛可读错误提示，方便排错）。
- **离线单元测试**：保留 `onlineRuleSelfTest`（脱离 Minecraft 客户端运行的纯 Java 自检），每个平台构建的 `check` 任务自动挂载，确保跨版本改动不破坏书源/分段/持久化逻辑。
- **共享构建脚本（本次新增）**：
  - `gradle/reader-common.gradle`：读取根 `gradle.properties`、解析 `libs/` 中最新 host 与 modern-ui JAR、挂载 `common` + `compat/<compat_layer>` 源目录、注册 `onlineRuleSelfTest`。
  - `gradle/reader-fabric.gradle` / `reader-neoforge.gradle` / `reader-forge.gradle`：只保留加载器差异，平台 `build.gradle` 缩到“声明插件版本 + `apply from`”两段。
  - `targets.json`：14 个目标的 `minecraft / loader / java / compat_layer` 清单；`build-all.ps1` 自动寻找 JDK 17/21/25（按目标选择 Gradle JVM），逐目标执行 `check build --no-daemon` 并把发布 JAR 收进 `dist/`。
  - `libs/*.jar` 仍被 `.gitignore` 忽略：本地必须先准备对应版本 host 与 modern-ui 0.3.0 JAR（见 README 构建说明）。

---

## 6. 移植执行步骤（本轮已按此完成至第 5 步）

1. **先升级上游**：在目标 MC 版本构建并产出 `mcphone-modern-ui` `0.3.0` 与对应 `mcphone` JAR。本轮 14 个目标全部产出并 `modernUiSelfTest PASSED`。
2. **收敛 `common` 差异点**（一次性工作，后续每增一个版本省 90% 工时）：
   - 把第 4 节列出的所有版本相关调用收进 `ReaderPlatform`（纹理线性上传/释放补进 `ModernUiPlatform`）。
   - 支持 `1.20.1` 时，必须用真实 JDK 17 工具链编译 `common`：本轮靠它发现了 `Math.clamp` 与 `Thread.threadId()` 两处 Java 21 API。
3. **新增 `compat/mcXXXX/`**：实现 `ReaderPlatformImpl` 与该版本的 `OnlineReaderApp`。7 个目录：`mc1201`、`mc1211`、`mc12111`、`mc261`、`mc262`、`mc263`、`mc264`，每个约 170~200 行（含注释与系统浏览器兜底逻辑），业务逻辑零复制。
4. **新增 `platforms/<ver>-<loader>/`**：每个新平台壳包含 `build.gradle`（插件版本 + `apply from`）、`gradle.properties`、`settings.gradle`、Gradle Wrapper、`libs/`（host + modern-ui 0.3.0）以及 Forge/NeoForge 的空入口类；模板/源码目录由共享脚本挂载，并同步更新 `targets.json`。
5. **编译与自检**：执行 `.\build-all.ps1`（或指定 `-Targets @('26.4-fabric')`），每个目标 `check build --no-daemon`，`onlineRuleSelfTest` 输出 `全部通过：481 条断言`，`jar`/`reobfJar`/`remapJar` 均成功。
6. **游戏内必测冒烟清单（每个新版本至少过一遍；目前 14 个目标都尚未在真实客户端执行）**：
   - [ ] 桌面图标正常显示且清晰（验证线性纹理上传与 `NativeImage` 像素字节序没反色）；
   - [ ] 中文输入法（IME）在搜索框、书源导入框、章内查找框能正常选词与 `Ctrl+V` 粘贴；
   - [ ] 书架封面加载（含普通 JPG/PNG 与可选 `mcphone-media` 的 WebP/HEIC）且快速翻页无显存泄漏或闪退；
   - [ ] 书籍详情、分卷折叠目录、超长卷名跑马灯与正文排版无裁切错位；
   - [ ] 听书播放（系统 Narrator + HTTP/原生音频）、暂停、跨页长段自动翻页与重启续听；
   - [ ] 副手 HUD 挂机阅读下，主模组自定义翻页按键（含键盘键/鼠标侧键）可正常翻页；
   - [ ] 打开/关闭浮动底部 HUD、窗口缩放与切换平板双页模式不崩溃；
   - [ ] （可选）与 `mcphone-browser` 同装时，内嵌网页登录与 RSS 网页视图可正常渲染。

---

## 7. 本次落地记录与验证结果（2026-12-14）

### 7.1 代码落点总览

```text
mcphone-online-reader/
├── common/                                   # 唯一业务代码，无 Identifier/GuiGraphics*/Util 版本硬编码
│   └── .../compat/ReaderPlatform.java        # 版本差异唯一接缝（反射加载 ReaderPlatformImpl）
├── compat/
│   ├── mc1201/  → ResourceLocation + GuiGraphics + net.minecraft.Util + setScreen + Screen 静态修饰键
│   ├── mc1211/  → ResourceLocation.fromNamespaceAndPath + GuiGraphics + 同上
│   ├── mc12111/ → Identifier + PhoneGraphics + net.minecraft.util.Util + setScreen
│   ├── mc261/   → Identifier + PhoneGraphics + setScreenAndShow
│   ├── mc262/   → 同 mc261
│   ├── mc263/   → Identifier + GuiGraphicsExtractor.text + setScreenAndShow
│   └── mc264/   → 同 mc263，纹理释放走 ModernUiPlatform.releaseTexture（显式关闭 TextureResources）
├── gradle/
│   ├── reader-common.gradle / reader-fabric.gradle / reader-neoforge.gradle / reader-forge.gradle
│   └── templates/{fabric,neoforge,forge}/    # 三加载器元数据模板
├── platforms/<mc>-<loader>/                  # 14 个平台壳：Wrapper + 插件声明 + libs/（gitignored）
├── targets.json                              # 14 个目标的版本/加载器/Java/compat 映射
├── build-all.ps1                             # 自动选择 JDK 并逐目标 check build + 汇总 dist/ 与 SHA256SUMS
└── dist/                                     # 14 个发布 JAR + SHA256SUMS.txt（gitignored）
```

- `mcphone-modern-ui` 同步改动：`compat/mc1201 ~ mc264` 的 7 份 `ModernUiPlatform` 全部新增 `public static void releaseTexture(Minecraft, id)`；`mc264` 内部维护的 `TextureRegistrar.REGISTERED` 现在会在释放时移除并关闭 `TextureResources`。其余逻辑未改，14 个目标的 `modernUiSelfTest` 均 `PASSED` 后重新产出 `0.3.0` JAR 并同步到阅读器各平台 `libs/`。

### 7.2 最终全量构建结果

执行 `.\build-all.ps1`（内部逐目标 `check build --no-daemon --console=plain`，写入 `dist/` 并生成校验清单）：

| 目标 | Gradle JVM | 目标字节码 | 自测 | 结果 |
|---|---|---|---|---|
| `1.20.1-fabric` | JDK 21 | Java 17（major 61） | 481 条断言通过 | BUILD SUCCESSFUL |
| `1.20.1-forge` | JDK 17 | Java 17（major 61） | 481 条断言通过 | BUILD SUCCESSFUL（`reobfJar`） |
| `1.21.1-fabric` | JDK 21 | Java 21（major 65） | 481 条断言通过 | BUILD SUCCESSFUL |
| `1.21.1-neoforge` | JDK 21 | Java 21（major 65） | 481 条断言通过 | BUILD SUCCESSFUL |
| `1.21.11-fabric` | JDK 21 | Java 21（major 65） | 481 条断言通过 | BUILD SUCCESSFUL |
| `1.21.11-neoforge` | JDK 21 | Java 21（major 65） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.1.2-fabric` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.1.2-neoforge` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.2-fabric` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.2-neoforge` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.3-fabric` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.3-neoforge` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.4-fabric` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |
| `26.4-neoforge` | JDK 25 | Java 25（major 69） | 481 条断言通过 | BUILD SUCCESSFUL |

- 自测日志中的 CSS/XPath 警告与 `LegadoJsRuntime` 的 `Runtime`/`File` 沙箱拒绝用例是 `OnlineRuleTest` 故意注入的负例，最终均为 `全部通过：481 条断言`。
- 1.20.1 的 `new ResourceLocation(ns, path)` 在编译时只产生 deprecation/removal 警告，不影响构建；这是该版本下兼容构造方式。

### 7.3 发布产物静态校验

- `dist/` 下 14 个 `mcphoneonlinereader-<target>-1.0.0.jar` 齐全，`SHA256SUMS.txt` 逐项复算通过。
- 每个 JAR 都包含对应版本的 `client/OnlineReaderApp.class` 与 `compat/ReaderPlatformImpl.class`（common 中已无 `OnlineReaderApp`）；Forge/NeoForge JAR 各含自己的空入口类。
- 每个 JAR 的元数据：模组 ID `mcphoneonlinereader`、版本 `1.0.0`、Minecraft 锁定对应版本、要求 `mcphone >= 1.12.0` 与 `mcphonemodernui >= 0.3.0`；Fabric 额外带 `environment=client` 与对应 `java >= 17/21/25`；Forge/NeoForge 带 `mandatory`/`type` 声明。
- 未发现把 `com/mcphone/modernui/**`、`com/november/mcphone/**` 或 `com/mcphone/addon/browser/**` 打进阅读器 JAR；前置仍是 `compileOnly`，不随产物分发。
- 校验 14 个 `platforms/*/libs/mcphone-modern-ui-*-0.3.0.jar` 均导出 `ModernUiPlatform.releaseTexture`。

### 7.4 尚未验证（需要在真实客户端完成）

- 本轮完成的是**源码/字节码级多版本适配 + 离线自检 + 发布 JAR 静态校验**；没有启动任何 Minecraft 客户端，也没有进行多加载器联调启动。
- 第 6 节第 6 步的冒烟清单 14 个目标均未执行；尤其是：26.4 线性纹理注册/淘汰释放的真实 GPU 行为、1.20.1 / 1.21.1 的封面与图标渲染、各版本 IME/剪贴板、听书音频、与 `mcphone-browser` 的反射渲染签名在真实运行期的衔接。
- 这些项目前置信度来自编译期对真实 host/modern-ui JAR 的校验与 26.4 反编译源码核对，不等同于游戏内验收。

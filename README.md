# MCphone 在线阅读器 (`mcphone-online-reader`)

从 MCphone 主模组拆出的独立附属 App，全面接入 **MCphone 现代化UI (`mcphone-modern-ui`)** SDK，提供游戏内小说书架、Legado 书源聚合搜索、RSS 订阅与正文阅读体验。

## 功能特性

- 通过 MCphone 的 `IPhoneApp` 与 `ModernPhonePage` 注册独立现代化 App，自动跟随全局莫奈动态配色 / Win7 Aero 毛玻璃主题，并支持现代化统一图标样式（`ModernUiIcon`）
- 底部多 Tab 导航（书架 / 搜索 / 书源 / 订阅）+ 悬浮操作按钮（FAB）+ 阅读页路由转场
- 完整支持 Minecraft 26.x SDL3 输入法与剪贴板快捷键（`AeroTextField`）
- 导入兼容 Legado 规则格式的 JSON 书源与 RSS 订阅源，支持 URL 导入、开关切换、一键扫描导入与弹窗确认删除
- 多书源增量搜索、书源聚合与换源、详情目录抓取、章节本地缓存、虚拟化目录底部抽屉（`AeroBottomSheet`）与阅读进度持久化
- 书源、缓存与进度均保存在 `config/mcphone-online-reader/`

## 支持平台

| Minecraft | Loader | 目录 | Java |
|---|---|---|---|
| `26.4` | Fabric | `platforms/26.4-fabric` | 25 |
| `26.4` | NeoForge | `platforms/26.4-neoforge` | 25 |
| `26.3` | NeoForge | `platforms/26.3-neoforge` | 25 |

## 运行时依赖

- [MCphone](https://github.com/Beijingdragon233/mcphone_fabric) `>= 1.12.0`
- [MCphone 现代化UI (`mcphone-modern-ui`)](https://github.com/Beijingdragon233/mcphone-modern-ui) `>= 0.2.0`
- 可选：[MCphone 浏览器 (`mcphone-browser`)](https://github.com/Beijingdragon233/mcphone-browser)（用于 RSS / 内嵌网页打开）

## 书源与缓存目录

首次打开 App 或点击「扫描导入」时会扫描以下目录中的 `.json` 文件：

- 书源导入目录：`config/mcphone-online-reader/sources/`（兼容直接读取 `config/mcphone-online-reader/sources.json`）
- 缓存书籍目录：`config/mcphone-online-reader/books/`

## 第三方模组书源扩展 API（`ModBookSource`）

附属或第三方 Minecraft 模组（Fabric / NeoForge 通用）可以直接通过 Java 接口向在线阅读器注册自定义书源，无需编写 Legado JSON/JS 规则，即可自动接入**聚合搜索、发现书城、书架缓存、离线批量下载、检查更新、换源、书签与登录表单**。

### 方式一：代码显式注册

```java
import com.mcphone.addon.onlinereader.api.ModBookSource;
import com.mcphone.addon.onlinereader.api.ModBookSourceRegistry;

ModBookSourceRegistry.register(new ModBookSource() {
    @Override public String id() { return "myaddon:my_library"; }
    @Override public String name() { return "我的扩展书库"; }

    @Override
    public List<BookEntry> search(String keyword, int pageIndex) throws IOException {
        // 后台线程调用，返回搜索结果列表
        return List.of();
    }

    @Override
    public BookDetail fetchDetail(String bookUrl) throws IOException {
        // 返回书籍元数据与章节目录
        return new BookDetail(bookUrl, "书名", "作者", "简介", "", List.of());
    }

    @Override
    public String fetchChapter(String chapterUrl) throws IOException {
        // 返回纯文本正文（段落间用 \n 分隔）
        return "";
    }
});
```

### 方式二：Java SPI 自动发现

在附属模组的资源目录中新增文件：
`src/main/resources/META-INF/services/com.mcphone.addon.onlinereader.api.ModBookSource`

内容写入实现类的全限定名（需提供无参构造函数），在线阅读器首次加载书源库时会自动发现并注册。

- 可选覆写 `supportsExplore()` / `exploreCategories()` / `explore(...)` 接入 **「发现」书城**；
- 可选覆写 `supportsLogin()` / `loginUrl()` / `loginUiJson()` / `onLoginUpdated(...)` 接入内置登录页与配置表单；
- 可选覆写 `isAudioSource()` / `fetchChapterAudio(chapterUrl)` 接入 **原生有声书源或章节原生听书流**（支持 WAV / OGG / MP3 / 16-bit LE PCM 与可选同步文本）。

## 听书与语音合成扩展 API（`ModTtsEngine`）

阅读器内置后台听书播放器（关闭手机屏幕后仍可持续播放、支持自动翻页高亮、自动切章、倍速、音量与定时关闭），支持：

1. **系统内置朗读（离线零配置）**：复用 Minecraft 原生 `Narrator`；
2. **HTTP TTS (OpenAI 兼容 `/v1/audio/speech` & 自定义 HTTP 模板)**：可对接本地 Kokoro / CosyVoice / GPT-SoVITS / Fish-Speech / TTS-Server 或云端接口；
3. **原生有声书源**：兼容 Legado `bookSourceType == 1` 与 `ModBookSource.fetchChapterAudio`；
4. **第三方模组语音引擎（`ModTtsEngine`）**：通过 `ModTtsRegistry.register(...)` 或 `META-INF/services/com.mcphone.addon.onlinereader.api.ModTtsEngine` 注册自定义 TTS 引擎。

## 本地构建与自测

构建需要 JDK 25，并将对应目标版本的 `mcphone-*.jar` 与 `mcphone-modern-ui-*.jar` 放到 `platforms/<target>/libs/`（或在本地发布 `mcphone-modern-ui` 至 `mavenLocal`）：

```powershell
# 示例：构建 26.4 Fabric 并运行解析器自测
cd platforms/26.4-fabric
.\gradlew.bat check build
```

产物输出在 `platforms/<target>/build/libs/`。编译用前置 JAR 不会打包进本模组，游戏内需同时安装对应版本的 MCphone 与 MCphone 现代化UI。

单独运行 Legado 规则解析器自测（无需启动游戏）：

```powershell
.\gradlew.bat onlineRuleSelfTest
```

## License

MIT

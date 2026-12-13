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

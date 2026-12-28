# Rab

[![GitHub Actions 构建与模拟器验收](https://github.com/Ruobai-GIT/Rab/actions/workflows/m0.yml/badge.svg?branch=feat%2Fsafari-ui)](https://github.com/Ruobai-GIT/Rab/actions/workflows/m0.yml?query=branch%3Afeat%2Fsafari-ui)

Rab 是一款面向 Android 10 及以上系统的浏览器。滑动底部地址栏或双指捏拢网页就能查看标签，松手前可以改变主意。界面使用 Jetpack Compose，网页由系统 WebView 渲染，Rust 负责标签状态、地址解析和本地存储。

<p align="center">
  <img src="docs/screenshots/welcome.png" width="30%" alt="欢迎使用 Rab，可跳过引导">
  <img src="docs/screenshots/menu.png" width="30%" alt="地址栏左侧展开的玻璃菜单，包含扫一扫、下载项目和电脑模式">
  <img src="docs/screenshots/tabs.png" width="30%" alt="深色模式的标签总览，底部可以切换普通与无痕分组">
</p>

[下载安装](#下载安装) · [浏览与手势](#浏览与手势) · [内置下载器](#内置下载器) · [隐私和权限](#隐私和权限) · [构建与验收](#构建与验收)

## 下载安装

从 [GitHub Releases](https://github.com/Ruobai-GIT/Rab/releases) 打开所需版本，在 **Assets** 里下载以 `-release.apk` 结尾的 Rab 安装包，无需解压。发布页提供文件的 SHA-256 和对应源码。支持 Android 10 及以上系统，处理器架构为 `arm64-v8a` 或 `x86_64`。

**保留已有数据**　包名沿用 `dev.m0browser`。同签名旧版可直接覆盖更新。若系统提示签名冲突或版本过低，请保留原应用及数据，先核对版本与签名。

开发版本来自 [`feat/safari-ui`](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)。每次新构建使用 GitHub Actions 运行编号 `N` 生成版本 `0.2.N` 和版本代码 `20000 + N`。复用 APK 或重跑同一次工作流会保留原编号。通过验收的版本会单独发布到 Releases。

<details>
<summary>从 GitHub Actions 获取尚未发布的测试包</summary>

登录 GitHub，进入 [Rab 构建记录](https://github.com/Ruobai-GIT/Rab/actions/workflows/m0.yml?query=branch%3Afeat%2Fsafari-ui+is%3Asuccess)，选择已通过验收且产物尚未过期的运行。在 **Artifacts** 中下载 `m0-apks` 并解压，仅安装 `android-app-release.apk`。名称含 `androidTest` 的包供自动化测试使用。

</details>

## 浏览与手势

首次从桌面打开会看到“欢迎使用 Rab”。可以跳过，也可以选主题色，再决定是否设为默认浏览器。取消系统请求后点“暂不设置，开始浏览”即可继续。从其他应用打开网页或点下载通知时会直接进入相应内容。

| 想做什么 | 操作 |
| --- | --- |
| 切换起始页栏目 | 点按顶部图标，或按住滑到九宫格、书签、阅读列表、历史记录，再松手。拖出分段条可取消。每个栏目会保留滚动位置。 |
| 换背景和主题色 | 在“编辑起始页”中选纯白、纯黑、跟随系统或照片。底栏独立跟随系统明暗。在“页面菜单 → 更多”中选择预设色，或用色相、饱和度、亮度和六位十六进制色值自调。取消预览保留原色。 |
| 查看或返回标签 | 在网页上双指捏拢、上滑地址栏或点右下角标签按钮进入总览。点卡片或在卡片上双指张开回到网页。已放大的页面先缩回最小比例，再捏一次。短距离手势会回弹。 |
| 新建、排序或关闭标签 | 长按标签按钮新建同组标签。长按卡片可拖动排序，拖到上下边缘可滚动，按返回撤销拖动。左右滑动卡片可关闭。普通标签顺序会保存，无痕顺序仅在当前会话有效。 |
| 点到网页底部按钮 | 向下浏览时底栏收成域名胶囊。到页尾后继续上滑，或在页面菜单点“显示网页底部”。下滑或按返回恢复。 |
| 扫码或切换电脑模式 | 点地址栏左侧按钮，在原位展开的菜单中选“扫一扫”或“电脑模式”。扫一扫支持相机和相册，打开链接前需要确认。电脑模式会调整网页视口和浏览器标识。 |
| 修改浏览器标识 | 在“更多”中选默认、Android 手机或平板、iPhone、iPad、Windows、macOS 或塞班等标识。更改标识后仍使用系统 WebView。 |
| 语音输入 | 点普通起始页的麦克风。识别结果可编辑，点“前往”才会提交。系统识别不可用时会打开键盘，可使用输入法的听写功能。 |
| 打开其他应用 | 检查网页请求打开的应用名称和包名，确认后再交给对方。普通模式下可在“更多 → 打开 App 前询问”中禁止当前网站跳转，再点一次恢复询问。 |

“更多”中还可以重看欢迎引导、设置默认浏览器。菜单展开、分段控件、栏目过渡和按压反馈参考了 [Mochi Compose](https://github.com/feice11/mochi-compose/tree/7f70c868ae0a85062b622bec7ca147b8de1c23d2) 的交互设计，使用项目现有的 Compose 组件实现。

## 内置下载器

在网页中点按文件链接，查看来源、文件名和预期大小后点“下载”。浏览器不会自动安装或打开文件。普通起始页保留麦克风，有下载记录且没有上一页时，左侧按钮显示下载进度。需要返回时，仍可从“页面菜单 → 下载项目”查看任务。在下载设置中点数字可直接输入 1 到 16 的整数，也可以用加减按钮调整。确认面板中的调整仅对当前任务生效。

- 每次处理一个文件，默认最多 4 路并发，可选 1–16 路。小文件会减少连接。只有实际返回合法字节范围且能校验文件版本的服务器才使用分段。其他服务器使用单个完整请求。
- 在面板内可暂停、继续、重试或取消，正在传输时显示进度、速度和预计剩余时间。Android 13 及以上可自行开启进度通知。拒绝通知权限仍可在应用内查看。
- 成品保存在系统下载目录。重名由系统区分。点文件可打开，左滑或点删除只移除记录。保存时需要额外的临时空间，下载完成后清理分段。
- 普通任务在应用私有、无备份目录中保存未完成的来源地址和分段。重新打开应用后可手动继续，不会主动联网。服务器不支持续传或文件版本已改变时从头获取。
- 无痕下载只在对应会话可见。关闭最后一个同会话标签会取消未完成任务，已保存至系统下载目录的文件仍会保留。下载服务不转交 WebView 登录信息、Cookie 或授权头。
- 支持可独立获取的 HTTP 和 HTTPS GET 文件链接。HTTP 会显示风险提示，禁止从 HTTPS 降级重定向。依赖登录态、POST 或 blob 的下载和另存到文档提供方暂未支持。

## 隐私和权限

- **普通与无痕。** 普通标签和历史记录保存在本机。无痕标签使用独立的 WebView 配置，关闭同一会话的最后一个标签后提交清理。WebView 不支持 `MULTI_PROFILE` 时，Rab 会拒绝新建无痕标签，普通浏览仍可用。无痕不会隐藏网络请求，也不会清除外部应用中的数据或已保存的文件。
- **摄像头和麦克风。** 扫码可改选照片。语音输入优先打开系统识别界面，直接调用识别服务时才请求麦克风权限。若权限被拒且系统无法再次询问，设置入口会指向 Rab 的应用权限。以上权限仅用于浏览器功能，网页不会因此自动获得授权。
- **下载通知。** 允许通知后可从通知栏看进度。拒绝通知权限仍可在“下载项目”中管理任务。
- **页面恢复。** 仅符合条件的普通 HTTPS 页面可自动恢复一次。需要用户确认的地址保留手动重试入口。无痕清理按所属会话核对记录，提交删除并不代表数据已从磁盘即时擦除。

## 构建与验收

先审查代码、文档和测试，再从 [M0 Build and Acceptance](.github/workflows/m0.yml) 手动选择分支启动 GitHub Actions。工作流名、产物名和应用包名保留早期的 M0 标识，以兼容现有构建和升级流程。

- **Rust** 运行工作区测试和 Clippy。**Android** 使用 JDK 21、Gradle 8.13 和 NDK 28.2，构建混淆 Release、Debug 和测试 APK。CI 核对应用名、版本、签名、双 ABI 原生库与 16 KB 对齐。
- 三组 GitHub 模拟器都验证起始引导、主题色、底栏、捏合、标签排序、浏览器标识、语音回退、二维码、外部跳转和分段下载。结果在 `m0-test-results-*` 中，先看 `suite-summary.json`，再按测试类查日志。

| 系统 | 页大小 | 额外验收 |
| --- | --- | --- |
| Android 10 · API 29 | 4 KB | 缺少多配置支持时拒绝无痕，保留普通浏览 |
| Android 15 · API 35 | 4 KB | 深浅色及横竖屏截图、逐帧手势、虚拟相机、测试语音服务、升级保留数据 |
| Android 16 · API 36 | 16 KB | 实际加载原生库、确认 `pageSizeCompat=0`、验证存储隔离与进程恢复 |

[复测工作流](.github/workflows/emulator-rerun.yml) 使用 `source_run_id` 指定已构建的 APK，关闭系统动画后再跑三组验收。提供 `upgrade_from_run_id` 时，API 35 会在空模拟器安装旧版、写入测试数据并覆盖更新，检查 UID、普通 Cookie 和无痕隔离。**测试脚本会清除测试数据和终止进程，只用于可重置的模拟器。**

Android 16 的 `emu64xa16k` 镜像搭配 WebView `133.0.6943.137` 时，ART 指标线程曾在渲染进程中崩溃。验收脚本只在匹配的 GitHub 模拟器中临时暂停配置同步和应用侧 ART 指标采样，逐组核对配置源和生效值，结束时恢复原设置并记录到 `art-metrics.txt`。即使界面断言通过，只要检测到采样值变化、恢复失败或渲染进程崩溃信号，验收仍会失败。应用本身不修改系统属性。模拟器使用 `x86_64`，不能替代 ARM64 真机、厂商语音服务和相机实测。

## 项目结构

| 目录 | 职责 |
| --- | --- |
| [android-app](android-app/src/main/java/dev/m0browser) | Kotlin、Compose 界面、WebView 宿主、下载、语音和相机 |
| [browser-core](rust/browser-core) · [storage](rust/storage) | Rust 导航、标签状态机、SQLite 事务与迁移 |
| [android-bridge](rust/android-bridge) · [uniffi-bindgen](rust/uniffi-bindgen) | UniFFI 接口及 Kotlin 绑定生成 |
| [androidTest](android-app/src/androidTest/java/dev/m0browser/test) · [fixtures](fixtures) · [scripts](scripts) | 仪器测试、测试样本、模拟器验收和 APK 对齐检查 |

参阅[当前进度与 M0 历史记录](PROGRESS.md)、[无痕配置所有权设计](M0_PROFILE_OWNERSHIP_DESIGN.md)和[下载器测试](android-app/src/androidTest/java/dev/m0browser/test/DownloadTest.kt)。

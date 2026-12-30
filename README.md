# Rab

Rab 是一款面向 Android 10 及以上系统的浏览器。上滑底部地址栏或双指捏拢网页即可查看标签，在卡片上双指张开可回到网页。界面使用 Jetpack Compose，网页由系统 WebView 渲染，Rust 负责标签状态、地址解析和本地存储。

**[下载 Rab 0.2.95](https://github.com/Ruobai-GIT/Rab/releases/tag/v0.2.95)**　·　[完整使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.95/README.md)　·　[开发分支](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)　·　[全部版本](https://github.com/Ruobai-GIT/Rab/releases)

<p align="center">
  <img src="docs/screenshots/v0.2.95/home.png" width="30%" alt="起始页与底栏">
  <img src="docs/screenshots/v0.2.95/menu.png" width="30%" alt="从按钮位置展开的玻璃菜单">
  <img src="docs/screenshots/v0.2.95/more.png" width="30%" alt="更多功能与主题入口">
</p>
<p align="center">
  <img src="docs/screenshots/v0.2.95/downloads.png" width="30%" alt="多线程下载进度">
  <img src="docs/screenshots/v0.2.95/plugins.png" width="30%" alt="规则插件与用户脚本">
  <img src="docs/screenshots/v0.2.95/tabs.png" width="30%" alt="深色模式标签总览">
</p>

截图取自本版 GitHub Actions 的 Android 15 模拟器，依次为起始页、页面菜单、更多功能、下载、插件和深色标签总览。静态截图不表示真机动画帧率。

## 安装与更新

| 安装包 | 下载体积 | 校验文件 |
| --- | --- | --- |
| [ARM64 手机包](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.95/Rab-0.2.95-arm64-release.apk) | 10.34 MiB · 10,843,768 字节 | [SHA-256](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.95/Rab-0.2.95-arm64-release.apk.sha256) |
| [通用包 · ARM64 / x86_64](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.95/Rab-0.2.95-release.apk) | 12.59 MiB · 13,196,916 字节 | [SHA-256](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.95/Rab-0.2.95-release.apk.sha256) |

ARM64 手机可选择手机包。x86_64 设备和模拟器请使用通用包。两个安装包使用相同代码、资源、包名、版本和签名。包名沿用 <code>dev.m0browser</code>，同签名旧版可以直接覆盖更新。若系统提示签名冲突或版本过低，请保留原应用与数据，先核对安装包。

<details>
<summary>查看安装包 SHA-256</summary>

```text
8f7b720c12d730f28dd85e68e4e0ada4aba2a0214aed35876cbf77d210d6c77c  Rab-0.2.95-arm64-release.apk
6a95fa0c2f22ac5897bbba06f2f097e41af51732ef8e75a2996f4e2622ea7169  Rab-0.2.95-release.apk
```

</details>

## 本版更新

- 增加内置本机密码库。网站来源、账号和密码一同以 Android Keystore 管理的 AES-256-GCM 加密，保存、查看和填入均需系统身份验证。
- 增加用户脚本导入和粘贴安装。安装后默认停用，逐一授权 HTTPS 网站后运行。
- 收敛起始页、下载和插件界面的装饰，保留玻璃菜单。地址编辑期间保持网页高度，处理取消、返回及键盘尚未收起时切回网页输入的交接。本轮欢迎引导的流程和动画保持原状。
- 压缩 APK 内的 DEX，并优化 Rust 发布体积。相较 0.2.85 的 26,795,608 字节，通用包下载体积减少 50.75%，ARM64 包减少 59.53%。安装时会解压 DEX，下载缩减比例不等于安装后占用的减少比例。

## 常用功能

| 功能 | 在 Rab 中操作 |
| --- | --- |
| 标签与手势 | 上滑底栏、双指捏拢或点标签按钮进入总览。长按卡片拖动排序，双指张开或点卡片返回网页。 |
| 页面菜单 | 点地址栏左侧按钮，在原位展开的玻璃菜单中扫码、下载或切换电脑模式。“更多”中可调整浏览器标识、主题、默认浏览器及其他功能。 |
| 主题与背景 | 支持纯白、纯黑等八种主题预设和自定色。起始页背景可选纯白、纯黑、跟随系统或照片，底栏独立跟随系统明暗。 |
| 多线程下载 | 在下载设置中点数字输入 1–16，支持暂停、继续与重试。服务器不支持分段时使用单连接。 |
| 语音与扫码 | 识别结果可编辑，识别服务不可用时返回键盘。扫码支持相机与相册，打开链接前需要确认。 |
| 账号与密码 | “更多 → 账号与密码”中管理本机密码库。普通 HTTPS 登录表单可询问保存，也可手动保存并在准确匹配的来源填入。系统自动填充仍有独立开关。 |
| 规则插件 | 安装舒适阅读、无图浏览或减少广告请求，也可[导入 JSON 规则](docs/extensions/README.md)。安装后默认停用，按网站授权。 |
| 用户脚本 | 在插件面板导入 .user.js 或粘贴源码。支持 @match、@exclude-match、加载后的 document-end / document-idle、@grant none 与 GM_addStyle。参阅[兼容范围与示例](docs/user-scripts.md)。 |

### 密码与脚本的边界

密码库仅保存在本机，30 秒后、切到后台或切换标签时锁定。敏感界面禁止系统截图。密码库没有云同步、导出和恢复口令，卸载应用或系统重置密钥会失去访问能力。准确来源匹配、身份认证及失败保留策略见[使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.95/README.md#账号与密码)。

用户脚本是油猴兼容子集，未集成官方 Tampermonkey，不支持完整 GM API、外部依赖、自动更新或 Chrome 扩展。脚本在网页环境执行，可以读取网页和你输入、填入的账号密码。请只授权已审查的可信脚本。脚本没有 Android 接口，也无法直接读取 Rab 加密密码库。

普通标签与历史保存在本机。无痕标签停用插件、用户脚本及网页密码填入，需要系统 WebView 支持独立配置。关闭同一会话最后一个无痕标签后提交清理，已保存到系统下载目录的文件仍会保留。[了解隐私与权限](https://github.com/Ruobai-GIT/Rab/blob/v0.2.95/README.md#隐私和权限)

## 源码与验收

本版源码见 [v0.2.95](https://github.com/Ruobai-GIT/Rab/tree/v0.2.95)，日常开发在 [feat/safari-ui](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)。main 的应用代码继续保留[早期技术验证基线](https://github.com/Ruobai-GIT/Rab/blob/61969b8b71216eb6c8f43d07cea7f224fb713150/README.md)，本次主页同步仅更新文档和截图。需要构建当前应用时请使用发布标签或开发分支。

[常规验收](https://github.com/Ruobai-GIT/Rab/actions/runs/52707952852)与[覆盖升级复测](https://github.com/Ruobai-GIT/Rab/actions/runs/52709699206)均来自修订 <code>c44b44f145f4b857d8a6ebf0f58ca59b6ffa08c9</code>。GitHub Actions 完成 Rust 测试、Clippy、Android 构建，以及 API 29、35、36 模拟器回归。API 35 另验证真实系统身份确认、本机密码保存与填入、来源约束、更新、锁定、损坏文件及缺失密钥保留，并检查系统自动填充。覆盖升级从 0.2.85 安装测试数据，核对 UID 与普通 Cookie 保留。

有动画验收在键盘仍有正高度且正在收起时实际请求网页输入，检查系统接受请求及最终网页布局，并保留平台回调的完整高度采样。平台在取消或重新启动 IME 动画时可能报告零高度。本项不承诺平台的无缝反转动画。常规验收与无动画复测各检查生产共用键盘归属函数的 16 种输入组合，并保留普通输入、取消和返回布局检查。云端使用 x86_64 模拟器，ARM64 包已进行内容、签名和 16 KB 对齐核对，尚未进行 ARM64 真机测试。模拟器结果不能代表厂商语音、相机或真机帧率。

参阅[本轮审计](docs/audits/vault-userscripts-size.md)、[完整使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.95/README.md)与[GitHub Actions](https://github.com/Ruobai-GIT/Rab/actions?query=branch%3Afeat%2Fsafari-ui)。页面菜单等交互参考 [Mochi Compose](https://github.com/feice11/mochi-compose/tree/7f70c868ae0a85062b622bec7ca147b8de1c23d2)，使用项目现有 Compose 组件实现。

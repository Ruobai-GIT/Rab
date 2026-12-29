# Rab

<img align="right" src="docs/screenshots/rab.png" width="76" alt="Rab 应用图标">

Rab 是一款面向 Android 10 及以上系统的浏览器。上滑底部地址栏或双指捏拢网页，就能查看打开的标签。在卡片上双指张开，即可回到网页。

**[下载 Rab 0.2.85 APK](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.85/Rab-0.2.85-release.apk)**　·　[最新发布说明](https://github.com/Ruobai-GIT/Rab/releases/latest)　·　[使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.85/README.md)　·　[开发分支](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)

<p align="center">
  <img src="docs/screenshots/welcome.png" width="30%" alt="欢迎使用 Rab，可跳过引导">
  <img src="docs/screenshots/menu.png" width="30%" alt="从地址栏展开的玻璃菜单，包含扫一扫、下载项目和电脑模式">
  <img src="docs/screenshots/tabs.png" width="30%" alt="深色模式下的标签总览，可切换普通和无痕分组">
</p>

## 安装与更新

点击上方链接可直接下载安装包。也可以在 [全部版本](https://github.com/Ruobai-GIT/Rab/releases) 的 **Assets** 中选择以 `-release.apk` 结尾的文件。一个安装包同时支持 `arm64-v8a` 和 `x86_64`。可下载 [SHA-256 校验文件](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.85/Rab-0.2.85-release.apk.sha256) 核对安装包。

已安装同签名旧版时，直接覆盖更新即可。Rab 沿用包名 `dev.m0browser`。如系统提示签名冲突或版本过低，请保留原应用和数据，先核对版本与签名。

## 这一版有什么变化

- **欢迎动画**　紫色指针划出一道光带，点亮玻璃罗盘的刻度，转向后落进 Rab 的 R。切页时，标题和按钮文字跟随罗盘移动，中途可返回。完成引导时，当前页面从罗盘中心展开。升级后可从“页面菜单 → 更多 → 查看欢迎引导”重播。
- **自定颜色**　修复了 Android 10 上调色时旋转屏幕、返回选色页后看不到自定色值的问题。按住“继续”时按钮轻轻收缩，松手后恢复原色。
- **语音输入**　系统缺少所需的识别语言时，回到当前标签页的地址栏，可继续打字。
- **网页底部**　修复了上拉时新闻缩略图被拉成竖条的问题。浏览短页时，从底栏上方往上滑即可露出被遮挡的内容。
- **密码与插件**　在“页面菜单 → 更多”中，可启用系统密码管理器的自动填充和保存询问，也可以按网站授权浏览器插件。无痕标签停用这两项功能。

<details>
<summary>播放欢迎动画，查看主题色和“更多”菜单</summary>

<p align="center">
  <img src="docs/screenshots/welcome-motion.webp" width="30%" alt="紫色指针绕过玻璃罗盘，进入主题色选择页的动画">
  <img src="docs/screenshots/accents.png" width="30%" alt="主题色选择器，含纯白、纯黑和自定颜色">
  <img src="docs/screenshots/more.png" width="30%" alt="更多菜单中的账号与密码、浏览器插件和查看欢迎引导入口">
</p>

左侧动图取自 Android 15 模拟器，按测试时钟每 32 毫秒采样，在欢迎页和选色页稍作停留。动图展示动画路径，实际流畅度取决于设备。

</details>

## 常用操作

| 功能 | 在 Rab 中操作 |
| --- | --- |
| 起始页和主题 | 开场时可随时跳过引导。主题色支持纯白、纯黑等八种预设，也能自调。在“编辑起始页”中选择纯白、纯黑、跟随系统或照片。底栏独立跟随系统明暗。 |
| 切换与整理标签 | 按住起始页顶栏滑到书签、阅读列表或历史记录，松手切换。在标签总览中长按卡片拖动排序，左右滑动关闭。 |
| 页面菜单 | 点地址栏左侧按钮，玻璃菜单从按钮位置展开。可扫码、切换电脑模式，在“更多”中调整浏览器标识、主题色或设置默认浏览器。 |
| 访问网页底部 | 要点按被底栏挡住的链接，可在菜单里点“显示网页底部”，或在页尾再次上拉。下滑或按返回恢复网页位置。 |
| 账号与密码 | 在“更多 → 账号与密码”中开启“询问保存与自动填充”。在普通标签页登录 HTTPS 网站时，系统密码管理器可询问是否保存。能否弹出提示取决于网站、WebView 和密码管理器。Rab 不另存密码。 |
| 浏览器插件 | 在“更多 → 浏览器插件”中安装舒适阅读、无图浏览、减少广告请求，或[导入 JSON 规则](https://github.com/Ruobai-GIT/Rab/blob/v0.2.85/docs/extensions/README.md)。安装后默认停用，可按网站授权或在所有网站启用。暂不支持 Chrome 扩展和脚本。 |
| 多线程下载 | 在“下载项目”中点并发数，输入 1–16。支持暂停和继续。服务器不支持分段时使用单连接。 |
| 语音和扫码 | 语音识别结果可编辑，识别服务不可用时回到键盘。扫码可使用相机或相册，打开链接前会请你确认。 |

普通标签和历史记录保存在本机。无痕标签停用插件和网页自动填充。无痕浏览需要系统 WebView 支持独立配置，关闭同一会话的最后一个无痕标签会触发清理。已保存到系统下载目录的文件仍会保留。[了解隐私与权限](https://github.com/Ruobai-GIT/Rab/blob/v0.2.85/README.md#隐私和权限)

## 源码与测试

Rab 使用 Jetpack Compose 绘制界面，系统 WebView 渲染网页，Rust 负责标签状态、地址解析和本地存储。日常开发在 [`feat/safari-ui`](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui) 进行。当前发布版的源码见 [v0.2.85](https://github.com/Ruobai-GIT/Rab/tree/v0.2.85)。`main` 的应用代码保留[早期技术验证基线](https://github.com/Ruobai-GIT/Rab/blob/61969b8b71216eb6c8f43d07cea7f224fb713150/README.md)。

[GitHub Actions](https://github.com/Ruobai-GIT/Rab/actions?query=branch%3Afeat%2Fsafari-ui) 负责构建签名 APK，在 Android 10、15 和 16 模拟器上验证手势、页尾渲染、下载、插件授权和存储隔离。Android 15 还使用模拟登录表单检查自动填充建议和保存提示。覆盖升级测试另行检查应用 UID 和普通网页 Cookie 是否保留。[查看开发进度](https://github.com/Ruobai-GIT/Rab/blob/feat/safari-ui/PROGRESS.md)

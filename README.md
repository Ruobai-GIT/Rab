# Rab

<img align="right" src="docs/screenshots/rab.png" width="76" alt="Rab 应用图标">

Rab 是一款面向 Android 10 及以上系统的浏览器。上滑底部地址栏或双指捏拢网页，就能查看打开的标签。在卡片上双指张开，即可回到网页。

**[下载 Rab 0.2.73 APK](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.73/Rab-0.2.73-release.apk)**　·　[最新发布说明](https://github.com/Ruobai-GIT/Rab/releases/latest)　·　[使用指南](https://github.com/Ruobai-GIT/Rab/blob/feat/safari-ui/README.md)　·　[开发分支](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)

<p align="center">
  <img src="docs/screenshots/welcome.png" width="30%" alt="欢迎使用 Rab，可跳过引导">
  <img src="docs/screenshots/menu.png" width="30%" alt="从地址栏展开的玻璃菜单，包含扫一扫、下载项目和电脑模式">
  <img src="docs/screenshots/tabs.png" width="30%" alt="深色模式下的标签总览，可切换普通和无痕分组">
</p>

## 安装与更新

点击上方链接可直接下载安装包。也可以在 [全部版本](https://github.com/Ruobai-GIT/Rab/releases) 的 **Assets** 中选择以 `-release.apk` 结尾的文件。一个安装包同时支持 `arm64-v8a` 和 `x86_64`。文件的 SHA-256 见对应版本的发布说明。

已安装同签名旧版时，直接覆盖更新即可。Rab 沿用包名 `dev.m0browser`。如系统提示签名冲突或版本过低，请保留原应用和数据，先核对版本与签名。

## 常用操作

| 功能 | 在 Rab 中操作 |
| --- | --- |
| 起始页和主题 | 首次打开时可选主题色，也可跳过引导。在“编辑起始页”中选择纯白、纯黑、跟随系统或照片。底栏独立跟随系统明暗。 |
| 切换与整理标签 | 按住起始页顶栏滑到书签、阅读列表或历史记录，松手切换。在标签总览中长按卡片拖动排序，左右滑动关闭。 |
| 页面菜单 | 点地址栏左侧按钮，玻璃菜单从按钮位置展开。可扫码、切换电脑模式，在“更多”中调整浏览器标识、主题色或设置默认浏览器。 |
| 多线程下载 | 在“下载项目”中点并发数，输入 1–16。支持暂停和继续。服务器不支持分段时使用单连接。 |
| 语音和扫码 | 语音识别结果可编辑，识别服务不可用时回到键盘。扫码可使用相机或相册，打开链接前会请你确认。 |

普通标签和历史记录保存在本机。无痕浏览需要系统 WebView 支持独立配置，关闭同一会话的最后一个无痕标签会触发清理。已保存到系统下载目录的文件仍会保留。[了解隐私与权限](https://github.com/Ruobai-GIT/Rab/blob/feat/safari-ui/README.md#隐私和权限)

## 源码与测试

Rab 使用 Jetpack Compose 绘制界面，系统 WebView 渲染网页，Rust 负责标签状态、地址解析和本地存储。当前开发在 [`feat/safari-ui`](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui) 进行。查看已发布版本的源码，请选择对应的版本标签。`main` 的应用代码保留[早期技术验证基线](https://github.com/Ruobai-GIT/Rab/blob/61969b8b71216eb6c8f43d07cea7f224fb713150/README.md)。

[GitHub Actions](https://github.com/Ruobai-GIT/Rab/actions?query=branch%3Afeat%2Fsafari-ui) 负责构建签名 APK，在 Android 10、15 和 16 模拟器上验证手势、下载和存储隔离。覆盖升级测试另行检查应用 UID 和普通网页 Cookie 是否保留。[查看开发进度](https://github.com/Ruobai-GIT/Rab/blob/feat/safari-ui/PROGRESS.md)

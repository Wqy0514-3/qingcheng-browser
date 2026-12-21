# 青橙浏览器 · QingCheng Browser

一个基于 Android WebView 的**轻量浏览器**，核心特色是「在手机上真正用电脑版网页」：
电脑模式下网页按桌面宽度排版并整页铺满屏幕，还带一套触控板式鼠标（光标、单击、复制模式拖动选字、
长按右键菜单、双指滚动/缩放），外接鼠标键盘也能用。

单 Activity 风格、无广告 SDK、无统计上报，依赖只有 AndroidX 和 ZXing，**可以完全离线构建**。

当前版本：**v1.0.43（versionCode 71）** · 最低支持 Android 7.0 (API 24) · 目标 API 34

[下载安装包](https://github.com/Wqy0514-3/qingcheng-browser/releases/latest) · [安装说明](#安装) · [更新日志](CHANGELOG.md) · [联系作者](#联系作者) · [开发商官网](https://www.myqykj.com/) · [许可证 GPL-3.0](LICENSE)

---

## 截图

| 首页 | 设置 |
|---|---|
| ![首页](docs/screenshots/home.png) | ![设置](docs/screenshots/settings.png) |

| 快捷入口 | 历史记录 |
|---|---|
| ![快捷入口](docs/screenshots/quick-entry.png) | ![历史记录](docs/screenshots/history.png) |

| 电脑版网页（横屏 + 触控板光标） | 应用图标 |
|---|---|
| ![电脑版网页](docs/screenshots/browser-desktop.png) | ![图标](docs/screenshots/app-icon.png) |

> 以上截图取自 v1.0.36（Android 12 模拟器）。

---

## 功能

### 浏览
- 首页：常用网站快捷入口（长按可编辑）、最近访问、地址/搜索二合一输入框
- 书签、历史记录、下载管理、无痕浏览
- 多搜索引擎切换（`EnginesActivity`）+ 站内搜索（`SiteSearch`）
- 可设为系统默认浏览器（`DefaultBrowserHelper`）
- 网页自动深链与 Intent 兜底（`intent://` 处理）

### 网页调用麦克风 / 摄像头
- 网页里的 `navigator.mediaDevices.getUserMedia()` 可用：录音、语音输入、拍照、拍视频、视频通话
- 网页要权限时先弹青橙自己的确认框（写明是哪个网站、要麦克风还是摄像头），点「允许」后再向系统申请
  麦克风（`RECORD_AUDIO`）/ 摄像头（`CAMERA`）运行时权限；同一网站本次浏览里记住选择，不重复弹窗；
  系统权限被彻底关掉时弹窗引导去系统设置（`WebCapturePermission`）
- 只在 https 网站（或 localhost）可用，这是 Chromium 内核的安全规矩

### 电脑模式（本项目的核心）
- **定宽布局 + 铺满屏幕**：网页按 `1600px` 桌面宽度排版，用 `WebView.setInitialScale()`
  在加载前定好比例，首帧就是铺满的，不会「先放大再缩回去」（`DesktopFit.java`）
- **解析前改 viewport**：纯前端判断的站点（服务器不按 UA 区分、只靠 CSS `@media` 断点）
  靠 `shouldInterceptRequest` 在 HTML 送进内核解析**之前**就把 viewport 改成 1600，
  根治「加载后再改 meta 不生效、仍按手机宽度排版」的问题（`DesktopHtml.java`）
- **桌面指纹伪装**：电脑模式把 User-Agent 换成 Windows 桌面版 Chrome，并在页面里伪装
  `navigator.platform`（Win32）与 `navigator.userAgentData`（Windows / mobile=false），
  覆盖「只看请求头」和「看页面 JS 属性」两类手机/电脑版判断
- **触控板式鼠标**（`DeskMouse.java`，仅电脑模式启用）：
  - 单指滑动移动光标（相对位移，像笔记本触控板）
  - 单击 = 原生点击（能聚焦输入框、弹输入法、下拉 `<select>`）
  - 长按 = 右键菜单（打开链接 / 复制链接 / 保存图片 / 复制图片地址 / 复制选中文字 / 刷新）
  - **复制模式**（功能菜单里手动开启/关闭，默认关）：开启后光标变橙色；单击松开在光标处
    放下橙色起点（此时不点网页，点到链接也不会跳走）→ 再按住拖动选字 → 松手自动复制；
    关闭时拖动只移光标，不会选字、不会误复制
  - 双指滑动 = 滚动**光标所在的最内层容器**（弹窗里滚弹窗）
  - 双指捏合 = 缩放页面；双指点击 = 右键菜单
  - 点击有涟漪反馈，外接鼠标时自动隐藏自绘光标
- 外接键盘时自动收起软键盘，无键盘时弹输入法
- 网页里超长弹窗（`position:fixed` 被屏幕裁掉）自动「救援」为可滚动（`scrollRescueJs`）

### 扫一扫
- 相机实时扫码（ZXing，自绘扫码页，不依赖谷歌服务）
- 从相册识别二维码：多二值化器 × 四方向旋转重试（`QrImageDecoder`）
- 补光灯开关（无闪光灯的设备自动置灰）
- 扫到 WiFi 二维码可直接写进系统 WLAN（Android 10+ 走 `WifiNetworkSuggestion`，7~9 走 `WifiConfiguration`）
- 扫到普通文字可一键复制或搜索

### 文件与下载
- 网页文件上传：点 `<input type="file">` 时可选「系统文件」或「从青橙下载管理选」
- 网页里的文档链接**预览而不是直接下载**：pdf / docx（mammoth 渲染）/ xls / xlsx / ppt / pptx /
  图片 / 文本，预览页点「下载」才真正落盘
- 下载管理：进度、暂停、打开、删除
- 内置音视频播放（`MediaActivity`，TextureView + MediaPlayer，规避部分 ROM 的叠加层黑屏）
- **微信的 `.apk.1` 安装包可直接安装**：微信会把收到的 APK 改名成 `xxx.apk.1` 防自动安装，
  系统认不出这个后缀。青橙能识别「`.apk.` + 数字」的文件，内部还原成 `.apk` 后交给系统安装器
  （详见[安装说明](#微信下载的安装包变成-apk1-怎么装)）

### 其它
- 表单记忆：按域名记住账号/密码/手机号，加载和聚焦时自动填（密码 XOR + Base64 存本地；
  无痕模式跳过；菜单可清除本站记录）
- 通知权限引导（Android 13+ 权限申请，被拒后限频引导）
- WebView 预热：首页首帧后预建一个隐藏 WebView，网页打开快约 1 秒（`WebViewWarmer`）；
  进入浏览页后立刻释放这个预热实例，不会同时占着两份内核页面
- 加载保护：网站证书有问题时提示原因并让用户决定是否继续；超过 25 秒没有进展会给出
  超时说明和「重新加载」，不会永远卡在某个进度
- 启动时检查更新（`UpdateChecker`）
- 网页分享（`ShareUtils`，系统 `ACTION_SEND`，无需微信 SDK）

---

## 安装

支持 **Android 7.0（API 24）及以上**，安装包约 3.0 MB。

1. 在手机上打开 [Releases](https://github.com/Wqy0514-3/qingcheng-browser/releases/latest) 页面，下载 `qingcheng-browser-v1.0.43.apk`
2. 点击下载好的文件 → 系统提示「禁止安装未知来源应用」时，点「设置」把**允许安装未知应用**打开，再返回继续
3. 安装完成，桌面出现「青橙浏览器」图标

> 从 Releases 下载的包 SHA-256 为 `1dfe047db7541e1df506386e66895d1fad30e0278a3c83cf8e16dfd34faf8bbb`。
> 校验方法：`certutil -hashfile 文件名 SHA256`（Windows）或 `sha256sum 文件名`（macOS/Linux）。

### 微信下载的安装包变成 `.apk.1` 怎么装

用微信接收 APK 后，文件名会变成 `qingcheng-browser-v1.0.43.apk.1` —— 微信给后缀偷偷加了个 `.1`，
目的是防止「点一下就直接安装」。系统按后缀认不出这是安装包，所以点了没反应、或者提示打不开。
**文件内容完全没坏，青橙浏览器可以直接装它，不需要改名。**

#### 方法

青橙内置了对微信改名安装包的识别：`.apk.1`、`.apk.2`、`.apk.12` 这类「`.apk.` + 数字」的文件，
它会自己在内部还原成 `.apk` 再交给系统安装器。操作：

1. 微信里打开这个文件 → 右上角「···」→ **「用其他应用打开」**
   （有的微信版本是点文件后底部直接出现「其他应用打开」）
2. 在列表里选 **青橙浏览器**
3. 青橙会把文件还原成 `qingcheng-browser-v1.0.43.apk` 并复制到自己的缓存，
   然后直接拉起系统安装界面
4. 第一次会弹「需要授权」——点「去开启」，允许「青橙浏览器」安装未知来源的应用，返回后即开始安装

**原理**（给好奇的人）：`FileOpener.isApk()` 认出改名的安装包 → `toApkFileName()` 把名字还原成 `.apk`
→ 复制一份到自己缓存（**原文件不用动，微信里那份也不受影响**）→ 校验文件头是不是 `PK`
→ Android 8.0+ 先检查「安装未知应用」权限 → 用 FileProvider 生成 `content://` 地址交给系统安装器。
之所以要复制一份而不是直接装，是因为安卓 7 以后不能把 `file://` 路径交给别的应用，
而 `.apk.1` 那个名字系统安装器也不认。

> ⚠️ 前提是手机上**已经装了青橙浏览器**。第一次装机时还没有它，需先在电脑上从
> [Releases](https://github.com/Wqy0514-3/qingcheng-browser/releases/latest) 下载、传到手机装好一次；
> 之后再遇到微信的 `.apk.1`，就都能用青橙直接点开了。

**装不上时按这个顺序排查**

| 现象 | 原因与处理 |
|---|---|
| 微信里「用其他应用打开」列表没有青橙 | 手机还没装青橙，先从 Releases 下载装一次 |
| 青橙提示「无法安装：不是有效的安装包」 | 文件本身没下完整或已损坏，重新下载并核对 SHA-256 |
| 提示「解析包错误」 | 文件不完整（`.apk.1` 已由青橙还原，出现此提示多是下载中断） |
| 提示「应用未安装」 | 手机上已有同包名但签名不同的旧版，先卸载旧版再装 |
| 提示「禁止安装」且找不到开关 | 小米关闭「纯净模式」、华为关闭「纯净模式/外部来源应用检查」、OPPO/vivo 在「安装未知应用」里单独授权青橙 |

---

## 构建

### 环境
| 项 | 要求 |
|---|---|
| JDK | 17（项目用 Java 17 编译选项） |
| Android SDK | Platform 34 + Build-Tools 34 |
| Gradle | 8.10.2（仓库内已带 wrapper，无需自装） |

### 步骤

```bash
# 1. 克隆
git clone https://github.com/<your-name>/qingcheng-browser.git
cd qingcheng-browser

# 2. 指定本机 SDK 路径（此文件已被 .gitignore 忽略，不会提交）
echo 'sdk.dir=/path/to/Android/Sdk' > local.properties
#   Windows 示例： sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk

# 3. 构建
./gradlew assembleDebug        # 调试包
./gradlew assembleRelease      # 发布包

# 产物：app/build/outputs/apk/release/app-release.apk
```

> **签名说明**：`app/build.gradle` 里 release 使用 `signingConfigs.debug`（调试证书），
> 这样任何人都能直接装、直接测。**要上应用商店或长期分发，请换成你自己的正式签名**，
> 并把 keystore 放进 `keystore.properties`（已在 .gitignore 中，不会误提交）。

命令行构建时若 `JAVA_HOME` 指向不存在的目录会直接失败，先确认：
```bash
export JAVA_HOME="/path/to/jdk-17"    # Windows: 设置 JAVA_HOME 环境变量
```

---

## 项目结构

```
qingcheng-browser/
├── app/
│   ├── build.gradle                    # 模块配置：包名、版本号、依赖
│   └── src/main/
│       ├── AndroidManifest.xml         # 权限、FileProvider、Activity 声明
│       ├── assets/                     # docx_view.html + mammoth（docx 渲染）
│       ├── java/com/qingcheng/browser/ # 32 个类，约 1.51 万行
│       └── res/                        # 布局、图标、字符串
├── gradle/wrapper/                     # Gradle 8.10.2 wrapper
├── release/                            # 编译好的安装包
├── server/                             # 自建「上传即发布」服务（可选，已脱敏）
├── docs/screenshots/                   # README 用的界面图
├── CHANGELOG.md
├── THIRD_PARTY_NOTICES.md
└── LICENSE                             # GPL-3.0
```

### 关键类

| 类 | 职责 |
|---|---|
| `MainActivity` | 首页：快捷入口、最近访问、地址栏、底部导航 |
| `BrowserActivity` | 网页容器（最大，3100+ 行）：多引擎、下载、上传、分享、全屏菜单 |
| `WebCapturePermission` | 网页调用麦克风 / 摄像头的授权：确认框、系统权限申请、按网站记住本次选择 |
| `DesktopFit` | 电脑模式核心：定宽布局、初始缩放、viewport 注入、弹窗滚动救援 |
| `DeskMouse` | 触控板光标层：手势状态机、合成点击/右键菜单、双指滚动与缩放 |
| `FileActivity` / `FileOpener` | 本地文件与网页文档预览、源码编辑模式 |
| `Previewer` | 网页文档抓取（带 Cookie/UA/Referer，处理 30x）供预览用 |
| `QrScanActivity` / `QrImageDecoder` / `WifiQr` | 扫码、相册识别、WiFi 入网 |
| `FormBook` / `FormFill` | 表单记忆（存储 + 页面脚本注入） |
| `DownloadStore` / `DownloadsActivity` | 下载记录与下载管理页 |
| `Prefs` | 全部本地设置与历史记录（异步写） |

---

## 二次开发注意

1. **更新检查地址**：`UpdateChecker.CHECK_URL` 默认指向作者的服务器，二次开发请改成你自己的
   `version.json` 地址，或直接移除该功能（`MainActivity` 里的调用）。
2. **官网地址**：`AboutActivity.WEBSITE` 和 `res/layout/activity_about.xml` 里的 `qy69.cn` 是作者站点。
3. **应用名/图标**：`res/values/strings.xml` 的 `app_name`、`res/mipmap-*` 图标。
4. **包名**：`com.qingcheng.browser`，改包名需同步 `namespace`、`applicationId`、FileProvider authority。
5. **自建更新服务**：见 [server/README.md](server/README.md)，一条命令上传 APK 即自动更新
   `version.json`、下载页和官网首页。

---

## 已知限制

- **不支持多标签**：一次只打开一个页面（这是刻意的设计取舍，换来内存占用低和逻辑简单）
- **不支持扩展 / 广告拦截**
- **不支持 .doc（老版 Word）**：会提示用其它应用打开；`.docx` 用 mammoth 渲染，复杂排版可能失真
- 电脑模式的触控板是「合成输入」，个别网站的 `<select>` 下拉、富文本编辑器可能需要切到手机模式
- 表单记忆只在设备本地，不同步、不加密强度很高（XOR 混淆，**不要当密码管理器用**）
- 没有自动化测试套件，验证靠模拟器/真机手工冒烟

---

## 贡献

欢迎提 Issue / PR。提交前请确认：
- 代码能通过 `./gradlew assembleRelease`
- 没有硬编码的密钥、密码、私有服务器地址
- 涉及 WebView 行为的改动，说明在 Android 9 / 12 / 14 上的实际表现（WebView 版本差异很大）

---

## 联系作者

| 方式 | 地址 | 适合 |
|---|---|---|
| 📮 邮箱 | **qy@qycn.cc** | 商务合作、授权咨询、无法公开讨论的问题 |
| 🐛 Issues | [提交 Issue](https://github.com/Wqy0514-3/qingcheng-browser/issues) | 功能建议、Bug 反馈（优先走这里，便于别人检索） |
| 🌐 官网 | [www.myqykj.com](https://www.myqykj.com/) | 软件定制开发、网站建设、微信小程序、商标注册代理服务介绍 |
| 📦 备用入口 | [qy69.cn](https://qy69.cn) | 与官网内容一致，主站访问不畅时使用 |

开发者：[蒙阴乾羽网络科技有限公司](https://www.myqykj.com/) · 官网 [www.myqykj.com](https://www.myqykj.com/)

> 反馈问题时请附上：手机型号 + Android 版本 + 复现步骤；涉及网页显示错乱，再补一句该网页地址。

---

## 许可证

[GPL-3.0](LICENSE) © 青橙浏览器作者

简单说：你可以自由使用、修改、分发，但**分发修改后的版本必须同样以 GPL-3.0 开源**。
如果你需要在闭源产品里使用其中部分代码，请先联系作者。

第三方组件的许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

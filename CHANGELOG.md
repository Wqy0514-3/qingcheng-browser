# 更新日志

版本号规则：`versionName`（1.0.x）+ `versionCode`（一次性递增的整数，更新检查用后者判断）。

更早的 1.0.1~1.0.3 未做记录。

## v1.4.0 (77)
AI 翻译版：**不内置任何密钥和服务商**，由用户自己填写 OpenAI 兼容接口的「接口地址 + API 密钥 + 模型名称」来翻译网页；
提供整页实时翻译、段落点译、划词翻译三种用法，设置页与网页功能菜单都能开关；未新增第三方依赖，仍沿用调试证书。

- 新增：**AI 翻译设置页**（设置 → AI 翻译 → AI 翻译设置，`TranslateSettingsActivity`）——接口地址（Base URL 或完整 `/chat/completions`，
  只填域名自动补 `/v1/chat/completions`，局域网 / 本机地址没写协议按 `http://`）、API 密钥、模型名称、7 个常用接口一键填入
  （DeepSeek / 通义千问 / 智谱 GLM / Kimi / OpenAI / 硅基流动 / Ollama 本地，仅填地址与示例模型名）、源语言 / 目标语言选择、
  「测试连接」、保存；API 密钥用 Android Keystore + AES-256-GCM 加密保存，`qc_translate.xml` 排除出系统备份与换机迁移
- 新增：**设置页「AI 翻译」分区**——实时翻译总开关（未配置 AI 时不允许打开并引导去配置）、源语言（18 种，默认自动检测）、
  翻译成（17 种，默认简体中文）、AI 翻译设置入口（右侧显示「未配置 / 译成 xx」）
- 新增：**网页功能菜单（悬浮按钮弹出菜单 + 全屏菜单）**——「开启 / 关闭实时翻译」「开启 / 关闭段落点译」「翻译选中文字」「翻译设置」；
  网页里开关与设置页是同一个开关，关闭实时翻译会把当前页面恢复成原文
- 新增：**整页实时翻译**——网页加载完成后自动收集正文可译文字（跳过 `script/style/noscript/pre/code/textarea/input/select/svg/canvas/iframe`、
  `translate="no"`、`.notranslate`、`contenteditable`、纯数字/符号、超长节点），分批（每批 ≤12 段且 ≤1000 字符）发给 AI 并就地替换，
  保留原文字首尾空白；`MutationObserver` 继续翻译动态加载的新内容；已是目标语言的文字自动跳过（中/日/韩/俄/阿/泰/印地按文字种类判断）；
  无痕浏览时不自动整页翻译（会提示一次），手动点译 / 划词仍可用；实时请求失败时停止本轮并提示原因，不连续刷屏
- 新增：**选择性翻译（段落点译）**——开启后点网页任意段落（`p/h1-h6/li/td/th/dt/dd/blockquote/figcaption` 或纯文字 `div` 等）
  只翻译这一段并原地替换、淡青高亮；再点一下切回原文 / 译文且不重复请求；链接、按钮、输入框、下拉框、可编辑区域不拦截；
  翻译中段落有 pending 标记，失败清理标记不改原文
- 新增：**选择性翻译（划词）**——网页选中文字后选区旁出现「译」小悬浮按钮（`data-qc-tr-ui`，不参与翻译），点击把选中文字发给 AI，
  `dialog_translate_result.xml` 弹窗显示原文、译文（可选可滚动）、源→目标语言与模型名，可「复制译文」；菜单「翻译选中文字」为备用入口；
  单次最多 3000 字
- 实现：`core.TranslateConfig`（纯 Java：语言表、`resolveEndpoint` 地址归一化与非法协议拦截、`buildRequestBody` 请求拼装与转义、
  `parseTranslations` 严格 JSON 字符串数组解析并兼容代码块 / 前后解释 / 单条纯文本 / 编号行兜底）；`TranslateStore`（配置与密钥加密存储）；
  `AiTranslator`（OpenAI 兼容 `/chat/completions`，连接 15s / 读取 60s 超时，响应 2MB 上限，401/403/404/429/5xx/超时/证书/连接拒绝等中文错误提示）；
  `PageTranslator` + `assets/qc_translate.js`（`WebViewCompat.addWebMessageListener("QCTranslate")` 仅主框架、来源 origin 与当前页面一致、
  仅 http/https；每次顶层页面开始加载作废旧请求；密钥与网页正文不写日志）
- 测试：`./gradlew qcSelfTest` 76/76 通过（新增 7 项 `TranslateConfig` 用例）；`./gradlew assembleRelease` 构建通过（versionCode 77 / versionName 1.4.0）；
  翻译脚本用 Node + jsdom 模拟 DOM 测试覆盖整页收集/跳过、动态内容、还原重开、段落点译、划词「译」按钮、失败即停等场景全部通过；
  本环境无 Android 模拟器 / 真机，WebView 真实注入与真实 AI 接口端到端冒烟未执行，真机自检清单见文档
- 文档：新增 `docs/v1.4.0-ai-translate.md`；README 增补「AI 翻译」功能说明与关键类

## v1.3.2 (76)
电脑模式手势改造版：**删除右键**，把「双击」从右键入口改成「双击按住并拖动光标下的可拖动元素（滑块、滚动条、拖拽手柄等）」。
手机模式、单击、双指滚动/缩放、复制模式选字均保持不变，未新增第三方依赖。本版仍不包含正式 Release 签名（沿用调试证书）。

- 新增：电脑模式「双击按住拖动元素」。先轻点一下，紧接着（350ms 内）再按下：
  按住不动约 220ms，或第二下按下后直接拖动（越出点击容差）→ 状态机进入新状态 `DRAG_ELEMENT`，
  光标立即跟手移动，同时向 WebView 派发鼠标左键按下（`ACTION_BUTTON_PRESS` + `BUTTON_PRIMARY`）/ 按住移动（`ACTION_MOVE` + `BUTTON_PRIMARY`）/ 松开（`ACTION_BUTTON_RELEASE`），
  网页里的原生 `<input type=range>`、`overflow` 滚动条、监听 `mousedown/mousemove/mouseup` 的自定义拖拽组件都能拖动；第二次按下很快松手且没动，仍算普通双击
- 细节：Chromium 对 TOOL_TYPE_MOUSE 的 `ACTION_DOWN/UP` 不转发给渲染进程，必须用 `ACTION_BUTTON_PRESS/RELEASE` 且 `actionButton=BUTTON_PRIMARY`（`@hide`，通过反射 `MotionEvent.setActionButton` 设置）；
  对未做移动适配的页面，第一下轻点后内核约 300ms 会补发兼容鼠标点击，合成的左键按下统一等到 380ms（`TAP_SETTLE_MS`）后再派发，避免拖动刚开始就被补发的 `mouseup/click` 打断
- 移除：右键功能整体删除——`DeskMouse` 的右键菜单（`showRightClickMenu` / 命中元素记录 / `rightFired`）、`Host.deskOpenUrl` / `Host.deskSaveImage`、
  `BrowserActivity.deskSaveImageByUrl`、`trackerJs` 里的 `mousemove` 元素记录钩子；长按（非复制模式）与双指点击不再弹任何菜单
- 状态机：`core.DeskStateMachine` 增加 `State.DRAG_ELEMENT`、`Event.MOVE_DRAG`、`isDraggingElement()`；
  拖元素途中落第二指先松开左键再按双指手势处理，被打断 / 切页面 / 切模式时也会补发左键松开
- 测试：`./gradlew --offline qcSelfTest` 70/70 通过（新增「DeskStateMachine.双击按住拖动元素循环（v1.3.2）」用例）；`assembleRelease` 构建通过；
  模拟器（Android 模拟器 1080×2340，横屏电脑模式）实测：原生 `input[type=range]` 双击按住拖动 value 连续变化（48→82→73→64）、
  自定义 JS 滑块（mousedown/mousemove/mouseup 拖拽）拖动生效、双击后立即拖动生效、长按 1.3s 不再弹菜单
- 文档：新增 `docs/v1.3.2-drag-element.md`；README 触控板说明同步更新

## v1.3.1 (75)
问题修复版：针对 v1.3.0 反馈的四类问题——电脑模式显示异常、电脑模式无法双指缩放、设置里的诊断信息、历史记录条数过少。
电脑模式行为、单 WebView、轻量化设计保持不变，未新增第三方依赖。本版仍不包含正式 Release 签名（沿用调试证书）。

- 修复：电脑模式显示异常（页面缩成左边一小块 / 右侧被裁 / 忽大忽小）。三处根因一起改：
  `DesktopFit` 删掉「WebView 还没布局时用屏幕长边估算初始缩放」的兜底（屏幕长边没扣横屏导航栏与挖孔，估算偏大 5%~10%；竖屏窗口还会算出 25%），
  `initialScalePercent` 恢复为只按 WebView 实测宽度计算，宽度为 0 或还是竖屏窗口时返回 0、等窗口就绪再设；
  `BrowserActivity` 电脑模式加载前先等横幅窗口（宽 ≥ 高）就绪（布局回调 + 800ms 兜底），转屏 / 切模式后不再用竖屏宽度算缩放；
  `DesktopFit.fitJs` 改为先清空 `documentElement.style.zoom` 再按 `visualViewport.width / clientWidth` 量一次（0.25~4 倍有效），
  不再在已有 zoom 上累乘——Chromium 128 起 CSS zoom 标准化后累乘会在两个值之间来回震荡
- 修复：电脑模式无法双指缩放。`DeskMouse.handleTwoFingerMove` 判定捏合后先把状态机切到 `TWO_PINCH` 再调 `startWebStream`，
  而 `startWebStream` 开头 `isWebStreaming()` 见到 `TWO_PINCH` 直接 return，结果一段合成触摸都没发给 WebView；
  现在只由 `startWebStream` 自己转移状态并派发 DOWN / POINTER_DOWN；合成触摸流的 downTime 统一为 `webStreamDownTime`（手势结束后清零），
  `forwardUp` 后重置，避免第二段手势被内核当作上一个手势的延续
- 移除：设置 → 关于 → 「诊断信息」入口及相关实现（`DiagActivity`、`core.DiagnosticReport`、`activity_diag.xml`、Manifest 声明、
  `DesktopSpec.summary()` / `DesktopProfile.summary()`、诊断状态字段与临时日志）
- 调整：历史记录上限从 20 条提升到 500 条（`Prefs.MAX_HISTORY`，同一网址仍只保留最新一条）；
  `HistoryActivity` 改为分页渲染（每页 60 条，底部「加载更多（剩余 N 条）」按钮），500 条记录不再一次性全部 inflate
- 测试：`./gradlew qcSelfTest` 69/69 通过（去掉诊断相关用例，新增「`TWO_PENDING` 不算已转交 WebView」断言）；`assembleRelease` 构建通过
- 文档：新增 `docs/v1.3.1-desktop-fix.md`（四项修复的根因、改法与模拟器回归记录）

## v1.3.0 (74)
架构整理与自动化测试版：完成《1.1.0 源码整改方案》剩余全部阶段——阶段 3（`DesktopProfile` 统一电脑模式配置、首屏适配、鼠标状态机、诊断页）、
阶段 4（拆分 `BrowserActivity` / `FileActivity` / `FileOpener`）、阶段 5（零依赖自动化测试 70 项），
另加 `QCBlob` 接收的 dataURL 大小上限和图片查看页双击「适应屏幕 / 原始大小」切换。电脑模式行为、单 WebView、轻量化设计保持不变，未新增第三方依赖。
本版仍不包含正式 Release 签名（沿用调试证书）。

- 架构：电脑模式身份参数收口到 `core/DesktopSpec` + `DesktopProfile` 一处（视口 1600px · Chrome 120.0.0.0 · Windows 15.0.0 · 平台 x86/64 · UA · `Sec-CH-UA-*` · viewport 声明 · 模拟屏幕 1600×900），
  `DesktopFit` / `DesktopFingerprint` / `DesktopHtml` / `BrowserActivity` / `FileActivity` 全部改为从这里取值，不再各自硬编码
- 架构：`DeskMouse` 的布尔标记组合改为 `core/DeskStateMachine` 显式状态机（IDLE / PRESSED / DRAG_CURSOR / SELECTING / TWO_PENDING / TWO_SCROLL / TWO_PINCH），行为与旧版一致
- 新增：诊断信息页（设置 → 关于 → 诊断信息，`DiagActivity` + `core/DiagnosticReport`），展示版本 / 设备屏幕 / WebView 内核 / 电脑模式统一配置 / 首屏适配 / 鼠标状态机最近状态 / 更新与安全策略，全部只读本机、不上传
- 架构：拆出 `core/` 纯 Java 包 14 个类（`BlobCodec`、`ZipGuard`、`DocumentTextExtractor`、`PdfBudget`、`ImageBudget`、`ImageHtml`、`DownloadNaming`、`PreviewRedirectPolicy`、`FormBookCodec`、`UpdatePolicy`、`DeskStateMachine`、`DesktopSpec`、`B64`、`DiagnosticReport`）以及 `BlobChannel`、`DocxBridge`；
  `FileOpener` 由 1114 行降到 663 行，`BrowserActivity` 由 3484 行降到 3170 行，`FileActivity` 由 1311 行降到 1265 行
- 安全：`QCBlob.receive(payload)` 加两道 Native 端大小闸（解析前 payload ≤ 28MB+64KB；取出 data 后 dataURL ≤ 28MB，且必须 `data:` 开头；解码字节 ≤ 20MB），超限提示「内容超过 20 MB，暂不支持这种方式保存」，不再只依赖网页 JS 侧检查
- 体验：图片查看页支持双击切换「适应屏幕 / 原始大小（1:1）」，兼容不派发 `dblclick` 的老内核（自行识别 350ms 内两次轻点），右上角提示当前模式
- 测试：新增零依赖自测 `app/src/test/java/com/qingcheng/browser/QCSelfTest.java` 与 Gradle 任务 `qcSelfTest`（JDK 自带编译器 + 反射调用，不引 JUnit），覆盖 15 个模块共 **70 项**（ZipGuard / 文档文本提取 / PDF 像素预算 / 图片预算 / 更新策略 / FormBook 迁移 / Previewer 重定向 / BlobCodec / 下载命名 / 鼠标状态机 / DesktopSpec / DesktopFingerprint / DiagnosticReport 等）
- 修复：`ZipGuard` 压缩率守卫对带数据描述符的 zip 条目（`getCompressedSize()` 返回 -1）失效 —— 内部改用计数流统计实际读取的压缩字节兜底
- 修复：RTF 文本提取吞掉控制字后的分隔空格，导致 `\deff0 Hello` 变成 `ello`
- 文档：新增 `docs/v1.3.0-architecture-split-tests.md`（统一参数表、状态表、拆分清单、70 项自测说明、模拟器回归记录与风险）

## v1.2.0 (73)
稳定性与性能第二版：完成《1.1.0 源码整改方案》的阶段 2（任务 6 文件解析保护、任务 7 更新检查加固、任务 8 WebView 性能与生命周期），
并修复验收中发现的「大尺寸图片预览全黑」。电脑模式、单 WebView、轻量化设计均保持不变，未新增第三方依赖。
本版仍不包含正式 Release 签名（沿用调试证书）。

- 稳定：`FileOpener` 解析全面加阈值保护，超限不再硬扛，统一提示后转交其它应用打开：
  ZIP 类文档（xlsx / pptx / epub / odt）最多 2000 条目、单条 50MB、累计 200MB、压缩率上限 100（新增 `ZipGuard`，超限立即停止并关流）；
  PDF 最多渲染 200 页、单页 800 万像素、总像素预算 4800 万（超出降采样，页数截断在底部提示「仅显示前 N 页（共 M 页）」）；
  DOCX 上限 50MB；纯文本上限 20MB；老版 Office 扫描上限 50MB；各条读文件路径补齐 `finally` 关流
- 稳定：超大图片先缩到安全尺寸再显示。新增 `prepareImageForView`：超过 4000 万像素或单边超过 12000 时，
  在后台线程按 2 的幂采样解码并精确缩放，写出 `view_<原名>.jpg` 后回收 Bitmap，避免 WebView 解码大图撑爆渲染进程
- 修复：转交其它应用时弹出选择器又选回青橙自己造成循环 —— `openExternally` 的选择器排除自身 `FileActivity`
- 修复：宽度较大的图片（如 1500×1000、4000×3000）预览全黑 —— 不再把图片地址直接当文档交给 WebView，
  改加载极简查看页（黑底居中、按屏幕宽高自适应缩小，双指缩放仍可用，新增 `FileOpener.imageToHtml`）
- 安全：更新检查加固。版本接口与 APK 下载地址强制 HTTPS 且域名限定 `myqykj.com` / `qy69.cn` 白名单；
  关闭自动重定向，手动最多跟 3 跳且每跳重新校验；响应体上限 64KB；严格校验 `versionCode` / `versionName` /
  `apkUrl` / `sha256`（必须为 64 位十六进制，否则视为无更新），清洗文件名与超长字段；
  下载前再次校验来源与摘要；下载完成后安装前在后台线程流式计算已下载 APK 的 SHA-256 并与发布方摘要比对，
  不一致或摘要缺失立即取消安装并提示，不再自动拉起安装器
- 服务端：发布脚本 `publish-qingcheng` 发布时自动计算 APK 的 SHA-256 并写入 `version.json`
- 性能：`DesktopFit` 增加页面令牌机制，切页或销毁后上一页的延迟适配任务与轮询立即作废；
  `BrowserActivity` / `FileActivity` 清理延迟任务、`postDelayed` 校验页面引用，避免销毁后回调空指针；
  `WebViewWarmer` 预热实例 120 秒未使用自动释放，低内存设备跳过预热；`DeskMouse.detach` 移除 `QCDesk` 注入桥
- 文档：新增 `docs/v1.2.0-stability-perf.md`（阈值表、实测记录与风险说明）

## v1.1.0 (72)
安全整改第一版：完成《1.1.0 源码整改方案》的阶段 0（全项目审计与基线）+ 阶段 1（安全整改），
只修密码、文件和 Cookie 等安全问题；电脑模式、单 WebView、轻量化设计均保持不变。
本版不包含正式 Release 签名（仍为调试证书）。

- 安全：表单自动填充不再把密码交给网页脚本。移除任意网页都能调用的 `QCForm.get(host)` 接口，
  改用带来源校验的 WebMessage 通道（`WebViewCompat.addWebMessageListener`）：域名由 Native 端按当前
  主页面自己校验（不信任网页传入的 host），只处理顶层页面、https / localhost、非无痕；第三方 iframe 读不到密码。
  加载登录页时先弹「自动填写登录信息？」确认框，用户点「填入」后由 Native 端执行填充，密码不返回给页面 JS；
  页面跳到其它域名后旧授权立即作废。保存登录信息同样先弹青橙确认框（密码打码显示）
- 安全：表单密码存储升级为 Android Keystore + AES-256-GCM（每条记录独立随机 IV，新模块 `SecureStorage`）。
  旧版 XOR + Base64 数据首次读取时自动迁移（迁移失败保留原数据，不清空），老用户无需重新录入；
  解密失败 / 密钥失效会在表单列表里提示。密码文件 `qc_forms.xml` 已从 Android 自动备份中排除
  （`res/xml/backup_rules.xml`、`res/xml/data_extraction_rules.xml`）
- 安全：本地 HTML / 文档预览隔离。`FileActivity` 不再开启 `setAllowUniversalAccessFromFileURLs`、
  `setAllowFileAccessFromFileURLs` 和文件访问，改用 `WebViewAssetLoader`（新模块 `LocalAssetServer`）
  放在虚拟 HTTPS 来源 `https://appassets.androidplatform.net` 下加载；导入的 HTML 读不到其它本地文件。
  浏览页与预览页各自使用独立的安全配置
- 安全：外部打开只接受 `http://` / `https://`。`file://`、`content://`、`javascript:`、`data:` 不再能通过
  外部 Intent 直接塞进主浏览器；应用内的 `file://` 走受控的文件预览入口，只允许 `content://` 或缓存目录里的文件
- 安全：`Previewer` 抓取网页文档时，每一次 30x 重定向都重新解析目标地址：跨域（协议 / 主机 / 端口任一不同）
  或 https 降级到 http 时剥离 Cookie / Authorization / Referer；最多 5 次跳转，检测循环和非法协议并安全终止
- 安全：WebView 基础加固。HTTPS 页面不再允许加载 HTTP 混合内容（`MIXED_CONTENT_NEVER_ALLOW`），
  重新启用 Safe Browsing；SSL 证书错误一律停止加载并在页面里说明原因（去掉「继续访问」）；
  网页定位权限统一校验来源（只允许 https / localhost）并先弹青橙确认框；下载、文件选择、外部 Intent
  增加 scheme 校验；`WebViewWarmer` 预热实例同样启用 Safe Browsing
- 新增 `UrlSafety`（scheme / 来源 / 同源 / 安全来源判断）、`SecureStorage`（Keystore + AES-GCM）、
  `LocalAssetServer`（虚拟 HTTPS 本地资源）三个小模块
- 说明：旧版 Android System WebView（< 88，不支持 `addWebMessageListener`）会自动跳过表单功能，浏览不受影响

## v1.0.43 (71)
- 修复：网页调用麦克风没反应 —— 以前没有处理网页的「采集授权请求」（WebView 的 onPermissionRequest），
  内核一律按拒绝处理，所以网页里的录音、语音输入、语音/视频通话全部用不了。
  现在网页要麦克风时会先弹青橙自己的确认框（写明是哪个网站在要），点「允许」后再向系统申请麦克风权限，
  系统也同意后网页就能正常拿到麦克风
- 修复：网页调用摄像头（拍照、拍视频、视频通话）补上同一套授权流程。
  相机权限本来就有（扫一扫在用），缺的也是同一个授权回调，这次一起可用
- 新增 `WebCapturePermission` 小模块，只管网页采集授权这一件事：确认框、系统运行时权限申请
  （麦克风 RECORD_AUDIO / 摄像头 CAMERA）、本次浏览内按网站记住允许/拒绝、系统权限被彻底关掉时引导去设置；
  `BrowserActivity` 里只在 `onPermissionRequest` 转发一行，`AndroidManifest` 补了 `RECORD_AUDIO`、`MODIFY_AUDIO_SETTINGS`
- 说明：`getUserMedia` 只在 https 网站（或 localhost）上可用，这是 Chromium 内核的安全规矩，http 明文网站拿不到麦克风/摄像头

## v1.0.42 (70)
- 修改：电脑模式的复制功能改成「复制模式」开关，在功能菜单（右上角 ⋮）里手动开启/关闭，默认关闭：
  关闭时触控板就是普通鼠标（单击、单指拖光标、长按右键菜单），拖动不会选字、不会误复制；
  开启后光标变成橙色，菜单里那一项也会跟着变成「关闭复制模式」；
  切回手机版时顺手关闭复制模式，不会有「切回电脑版一上来是橙色箭头」的懵感
- 修改：复制模式里的选字手势 —— 不再用「双击」，改成可拖动的起点组件：
  **单击松开**在光标处放下一枚橙色起点圆点（此时不往网页派发点击，点到链接/按钮也不会把页面点走）→
  **再次点击并按住拖动**，选区从起点跟着光标拉出去（起点到光标有虚线提示）→
  **松手**自动把选中的文字复制进剪贴板并提示「已复制选中文字」，起点收起；
  取消原来「单击后 450ms 内必须再按住」的限时，起点一直有效到拉完一次选区 / 双指操作 / 再单击换起点；
  长按后拖动同样是选字复制，长按不拖仍是「网页右键」菜单
- 修复：复制模式下单击落点没有文字时，不会再把上一次的选区留下来误复制

## v1.0.41 (69)
- 修复：电脑模式双指滑动在部分网站仍然偏慢 —— 滚动彻底改成「页面内每帧自行滚动」：
  手势开始只建一条「光标下元素 → 祖先 → 页面」的滚动候选链并缓存，之后每一帧由页面自己的
  `requestAnimationFrame` 直接改 `scrollTop/scrollLeft`，不再让 Java 每 16ms 跨进程调脚本；
  遇到 `scroll-behavior:smooth` 的站点临时改成 `auto`（否则每帧都在重新起平滑动画，越滑越粘），
  结束手势后恢复原样；碰到 `scroll-snap` 临时关掉吸附；支持嵌套滚动容器、Shadow DOM
- 修复：电脑模式仍显示手机样式 —— 新增 CSS 媒体查询改写：把样式表里的
  `@media (hover: none/on-demand)`、`(pointer: coarse/none)` 等触摸设备条件改成恒假，
  `(hover: hover)`、`(pointer: fine)` 改成恒真，纯靠 CSS 判断设备的站点也走电脑排版；
  viewport 守护改成大小写不敏感、识别所有 `name=viewport` 的 meta 并在最前面插入重建；
  文档开始脚本兜底提前接管视口（POST 页面、Service Worker 页面也能按电脑宽度排版）；
  Client Hints 补齐 `Sec-CH-UA-Full-Version(-List)`、`Sec-CH-UA-WoW64`
- 修改：电脑模式复制文字的手势 —— 去掉「双击选词复制」，改为：
  先单击一下立刻松手（定下起点）→ 450ms 内立刻再按住并拖动选字 → 松手后自动复制选中的文字；
  长按不拖动松手仍然是原来的「网页右键」菜单，长按后拖动则选字、松手复制
- 其他：滚动手势状态与选区状态在切换页面时自动清空；复制内容支持 `\r`、`\t` 和 `\uXXXX` 转义

## v1.0.40 (68)
- 修复：电脑模式仍显示手机样式（进一步根治）——上一版只在页面加载后改 viewport，
  但很多站点（搜狐等）在 `<head>` 的第一段脚本里读取 `innerWidth/clientWidth`，
  一读到手机宽度就把“手机版”判断缓存起来，事后怎么改 meta 都换不回桌面布局。
  现在电脑模式的主文档在**解析前**就由 `DesktopHtml` 置入桌面视口和桌面身份，
  页面的第一段脚本读到的就是电脑环境；文档头改完即交回内核，剩余字节继续流式返回，
  不再等整份 HTML 下载完
- 修复：站点动态插入 `device-width` 的 viewport（如搜狐会晚些再插一条）会盖掉桌面视口，
  且内核一旦按手机宽度布局、只改 content 不会重新选视口——现在守护脚本会**移除重复 meta 并重建**，
  彻底锁住桌面布局
- 修复：部分内核没有 `navigator.userAgentData`，页面会把“缺失”当成旧版移动浏览器；
  现在无论内核是否原生提供，都补齐 `mobile:false / platform:'Windows'` 的桌面 Client Hints
- 修复：`name=viewport` 不带引号的写法（搜狐用 `name=viewport`）此前无法被识别替换

## v1.0.39 (67)
- 修复：电脑模式下双指滑动在部分网页很卡 —— 滚动容器现在会缓存起来，不再每一帧都重新
  `elementFromPoint` + 逐层算样式（重页面上一帧要读几千个元素）；弹窗救援扫描改成
  「页面加载时全扫一次、之后按选择器扫」，并且用户正在滑动时先歇一歇；
  视口监听只盯 head，不再盯整篇文档（信息流页面里到处是 `content` 属性，以前每次改动都触发回调）
- 修复：电脑模式仍显示手机样式 —— 新增「桌面身份伪装」：`navigator.platform`、
  `navigator.maxTouchPoints`、`screen.width/height`、`window.outerWidth`、
  `matchMedia('(pointer:coarse)')`、`'ontouchstart' in window` 等一律改成电脑的值，
  并且在**页面自己的脚本之前**注入（文档开始脚本，不受页面 CSP 限制），
  同时把客户端提示头 `Sec-CH-UA-Mobile` 伪装成桌面（很多网站只看这一个头就发手机版）
- 修复：打开网页慢 —— 电脑模式不再默认改写整份 HTML（那会让内核没法边下边显示，
  首屏要等整个文档下完），改成内核自己下载 + 注入脚本改视口；
  实测慢速页面首屏从 3.3 秒降到 0.2 秒；确实改不动视口的少数页面，才用改写 HTML 的办法重载一次
- 修复：注入脚本少了一个分号，导致整段脚本不执行（电脑模式布局偶尔不生效）

## v1.0.38 (66)
- 修复：电脑模式下「纯前端判断」的网站仍显示手机版（中国商标网、网易等）——这些站点服务器
  不按 UA 区分、全靠 CSS `@media (max-width:1080px)` 切手机/电脑版。以前的方案是页面加载后
  用 JS 改 meta viewport，但很多内核在「解析到 viewport 那一刻」就定下布局宽度，改晚了根本不
  重新排版（实测 clientWidth 仍停在 393）。现在用 shouldInterceptRequest 在 HTML 送进内核解析
  **之前**就把 viewport 改成 1600，第一帧就是电脑排版
- 新增 `DesktopHtml`：只拦截主文档 GET / text-html，原样带上 Cookie 等请求头并同步回 Set-Cookie，
  任何异常都退回默认行为，不影响登录、下载、视频

## v1.0.37 (65)
- 修复：电脑模式下部分网站仍显示手机版 —— 除了改 User-Agent，现在还会在页面里伪装
  `navigator.platform`（Win32）与 `navigator.userAgentData`（Windows / mobile=false），
  覆盖那些用 JS 属性判断手机版/电脑版的站点（UA 只能骗服务器，骗不了页面里的脚本）

## v1.0.36 (64)
- 修复：网页一直卡在 30%~40%、白屏打不开 —— 网站证书有问题（过期 / 自签名 / 域名不匹配）
  时，内核会直接取消加载且不回调错误，以前就停在一片白屏上。现在会明确提示原因，
  可自己选择「继续访问」或「返回」（默认不信任）
- 修复：加载超过 25 秒仍无进展时给出超时说明和「重新加载」，进度条不再永远停在半路
- 修复：网络错误提示改成中文（域名解析失败 / 连接不上 / 超时 / 证书握手失败等），
  不再直接抛 `net::ERR_...` 给用户看
- 优化：网页打开与滚动更跟手 —— 电脑模式下减少视口脚本注入次数，DOM 监听合并为
  180ms 一次，页面稳定后不再保留常驻定时器（以前每 1.2 秒一直跑）
- 优化：历史记录页改为后台读取，点进去即时显示；首页「最近访问」和历史条数共用一次解析
- 优化：下载管理页的列表查询移到后台，进入页面不再先卡一下；旧记录迁移也放到后台
- 优化：进度条按 2% 节流更新，页面首屏渲染时少一点无谓重绘
- 修复：文件查看页关闭后 WebView 未销毁造成的内存泄漏；浏览页关闭时先摘离窗口再销毁
- 优化：进入浏览页后立即释放首页的 WebView 预热实例，避免同时存在两个内核页面

## v1.0.35 (63)
- 新增：网页文件上传。点网页里的「上传/选择文件」会弹选择菜单，可挑手机文件或直接从青橙下载管理里选
- 优化：复制文字改为「双击选词 + 弹复制确认」，单击和拖动不再误选、误复制

## v1.0.34 (62)
- 修复：电脑模式下长弹窗（如中国商标网「申请人承诺」）滑不动 —— 识别 `overflow:hidden` 的滚动容器
  并支持链式滚动到页面
- 整体 lint 检查，修复 28 处错误（含安卓 12+ 定位权限声明缺失导致扫码连 WiFi 失败）
- 模块化评估：按功能拆分为 29 个类，清理构建产物

## v1.0.33 (61)
- 修复：双指滚动始终只滚外层页面 —— 双击/拖动判定收紧，误判为捏合的问题
- 新增：双击选词后拖动可按词扩选（选区方向不塌陷）
- 新增：表单记忆（按域名记住账号 / 密码 / 手机号，自动填充；无痕模式跳过）

## v1.0.32 (60)
- 修复：双指滚动改为脚本直接滚光标所在容器（滚轮到不了弹窗内部）

## v1.0.31 (59)
- 修复：双指滑动只滚外层大页面 → 改为滚动光标所在区域（含弹窗内部）

## v1.0.30 (58)
- 修复：电脑模式点不进输入框（合成 MouseEvent 不可信 → 改用原生触摸点击，可聚焦、弹输入法、下拉 select）
- 修复：慢速移动光标被误判成划选文字 → 改为双击才选词
- 新增：双指点击 = 右键单击菜单

## v1.0.29 (57)
- 新增：电脑模式「触控板鼠标」—— 光标、单指移动、单击/双击/长按右键、双指滚动与缩放、外接鼠标键盘支持

## v1.0.28 (56)
- 修复：电脑模式首帧只显示左边一块，过一会才全（等布局出宽度再加载 + 首屏淡入）
- 修复：网页长弹窗中间部分滑不动（自动限高并允许滚动）
- 优化：网页文档链接改为预览而不是直接下载，预览页点「下载」才落盘

## v1.0.27 (55)
- 优化：电脑模式整体再缩小约 20%（桌面布局宽度 1280 → 1600，仍铺满屏幕不留白）
- 新增：全屏菜单内嵌网址栏（可直接输入跳转）

## v1.0.26 (54)
- 修复：电脑模式仍是手机版排版 —— 布局宽度 1080 正好命中网站的 `max-width:1080` 移动断点，
  改为 1280；同时用守护脚本 + MutationObserver 保证 viewport 一定生效

## v1.0.25 (53)
- 修复：电脑模式右侧被裁（中国商标网）—— 改为加载前 `setInitialScale` 定比例 + JS 精调

## v1.0.24 (52)
- 修复：电脑模式「先放大再缩回」—— 改回 WebView 原生 overview 整页自适应

## v1.0.23 (51)
- 修复：电脑模式网址页与本地 HTML 页显示比例不一致
- 统一 `DesktopFit` 一套实现，删除重复逻辑

## v1.0.22 (50)
- 修复：扫到普通文字后「复制内容」点不到（多选项弹窗列表被消息区吞掉）
- 修复：刚同意通知权限又被引导去系统设置（按真实授权状态判断 + 24h 限频）

## v1.0.21 (49)
- 新增：扫码支持相册识别、补光灯；扫到 WiFi 二维码可直接写进系统 WLAN
- 新增：启动时检查并申请通知权限（Android 13+）

## v1.0.20 (48)
- 优化：网页打开速度 —— WebView 预热（实测打开耗时 1357ms → 393ms）
- 优化：关闭 SafeBrowsing 检测（国内连不上，每次导航等超时）
- 修复：网站自己的 403/404 页面被自定义错误页吞掉
- 修复：`intent://` 链接点了没反应

## v1.0.19 (47)
- 修复：电脑模式只显示左半边（改用 View 级 `setInitialScale`，真机验证有效的机制）
- 优化：更新检查去掉节流，每次启动都真实拉取

## v1.0.18 (46)
- 修复：电脑模式页面显示不全（viewport 注入）
- 优化：移除 POI 库，不再内置 .doc 解析，安装包 4.96MB → 3.14MB
- 修复：打开 mp4 黑屏（`Intent.setType` 会清空 data 里的 uri）
- 优化：音视频播放器重写为 TextureView + MediaPlayer，控制条常显

## v1.0.17 (45)
- 修复：网址电脑模式显示不全；Word 图文渲染；mp3/mp4 内置播放

## v1.0.16 (44)
- 修复：电脑版比例（1080 视口 + 去掉强制 100%）

## v1.0.15 (43)
- 新增：电脑版整页缩放适配，对齐真实电脑的显示比例

## v1.0.14 (42)
- 优化：文件页 WebView 与网址模式完全对齐

## v1.0.13 (41)
- 新增：电脑版横屏；HTML 改代码后刷新
- 修复：更新提示

## v1.0.12 (40)
- 新增：HTML 页手机 / 电脑模式切换
- 修复：编辑模式退不回渲染视图

## v1.0.6
- 早期版本：基础浏览、文件预览、下载管理、更新提示

## v1.0.4 / v1.0.5
- 首个可用版本与首次发版

# 第三方组件声明

本项目在代码里直接使用或打包了以下第三方组件，它们各自的许可证如下。
本项目整体以 GPL-3.0 发布（见 [LICENSE](LICENSE)），以下组件的许可证与本项目兼容。

## 构建依赖（Gradle 依赖，打包进 APK）

| 组件 | 版本 | 许可证 | 用途 |
|---|---|---|---|
| `androidx.appcompat:appcompat` | 1.7.0 | Apache-2.0 | AppCompatActivity、主题、兼容性支持 |
| `androidx.core:core` | 1.13.1 | Apache-2.0 | 状态栏 / Insets / FileProvider 等兼容工具 |
| `org.jetbrains.kotlin:kotlin-bom` / `kotlin-stdlib` | 1.8.22 | Apache-2.0 | 统一 Kotlin 标准库版本（依赖传递所需） |
| `com.journeyapps:zxing-android-embedded` | 4.3.0 | Apache-2.0 | 扫码界面与相机预览 |
| `com.google.zxing:core` | 3.4.x | Apache-2.0 | 二维码 / 条码解码 |

Apache-2.0 全文：https://www.apache.org/licenses/LICENSE-2.0

## 打包进 assets 的组件

| 组件 | 许可证 | 用途 |
|---|---|---|
| [mammoth.js](https://github.com/mwilliamson/mammoth.js)（`assets/mammoth.browser.min.js`） | BSD-2-Clause | 在 WebView 里把 .docx 转成 HTML 显示 |

BSD-2-Clause 要点：允许再分发与修改，需保留版权声明与免责声明。

## 说明

- 图标、界面图（`docs/screenshots/`）由本项目作者制作，随项目一同以 GPL-3.0 授权。
- 若你二次开发时新增了依赖，请在此文件补充对应条目。

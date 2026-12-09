# 自建更新服务（可选）

App 启动时会请求 `UpdateChecker.CHECK_URL` 拿一个 `version.json`，按其中的 `versionCode`
和自己的比较，有新版本就弹提示并让用户下载 `apkUrl`。

这个目录放的就是作者用的**整套发布后端**：往服务器 POST 一个 APK，就自动完成

1. 把 APK 放到网站目录
2. 改写 `version.json`（版本号、下载地址、更新说明）
3. 更新下载页和官网首页上的版本文案
4. 把旧包移出网站目录（防止用户下到旧版）
5. 返回结果给你

全部是单文件 Python + bash，没有数据库、没有框架，最少只需要一个 nginx。

> ⚠️ 本目录的文件都是**脱敏后的模板**：密码来自配置文件/环境变量，路径换成了占位符。
> 直接拿去用之前，请把 `example.com` 之类改成你自己的。

## 文件

| 文件 | 说明 |
|---|---|
| `upload_service.py` | 上传服务本体（Python 3 标准库，监听 127.0.0.1:8899） |
| `publish-qingcheng.sh` | 真正的发布脚本：落盘 + 写 version.json + 改页面 |
| `qingcheng-upload.service` | systemd 单元，开机自启、崩溃重启 |
| `qingcheng-upload.conf.example` | 密码配置模板（`/etc/qingcheng-upload.conf`） |
| `nginx.conf.example` | nginx 反向代理示例 |
| `publish-apk.py` | 开发机上的命令行发布脚本（密码走环境变量） |

## 部署步骤

```bash
# 1. 装文件
sudo install -m 755 publish-qingcheng.sh      /usr/local/bin/publish-qingcheng
sudo install -m 755 upload_service.py         /usr/local/bin/qingcheng-upload-service.py
sudo install -m 644 qingcheng-upload.service  /etc/systemd/system/qingcheng-upload.service

# 2. 配密码（换成你自己的，别用示例里的）
sudo install -m 600 qingcheng-upload.conf.example /etc/qingcheng-upload.conf
sudo nano /etc/qingcheng-upload.conf

# 3. 建目录（路径要和 publish-qingcheng.sh 里的 QC_SITE 对得上）
sudo mkdir -p /var/lib/qingcheng-upload/incoming /var/backups/qingcheng-apk
sudo mkdir -p /var/www/example.com/qingcheng/xinbanben /var/www/example.com/downloads
sudo chown www-data:www-data /var/www/example.com/qingcheng /var/www/example.com/downloads

# 4. 起服务
sudo systemctl daemon-reload
sudo systemctl enable --now qingcheng-upload
curl -s http://127.0.0.1:8899/health     # {"ok": true} 就通了

# 5. 配 nginx（参考 nginx.conf.example），reload
sudo nginx -t && sudo systemctl reload nginx
```

## 发布一个版本

```bash
# 开发机上
export QC_UPLOAD_URL='https://example.com/qingcheng/xinbanben/upload'
export QC_UPLOAD_PASSWORD='你的密码'
python publish-apk.py app-release.apk 1.0.36 64 "修复若干问题"
# → {"ok": true, "message": "发布成功", "version": "1.0.36", ...}
```

服务端会校验：`versionName` 必须是 `1.0.x` 格式、`versionCode` 必须是正整数且不小于当前版本、
更新说明 ≤ 200 字、文件必须是合法 APK（`PK\x03\x04` 开头）、大小 ≤ 32MB。
密码用 `hmac.compare_digest` 比较，防时序攻击，且不进日志。

## 让 App 指向你的服务

改 `app/src/main/java/com/qingcheng/browser/UpdateChecker.java`：

```java
public static final String CHECK_URL = "https://你的域名/qingcheng/version.json";
```

`version.json` 的格式（`publish-qingcheng.sh` 自动生成）：

```json
{
  "versionCode": 64,
  "versionName": "1.0.36",
  "apkUrl": "https://example.com/qingcheng/xinbanben/qingcheng-browser-v1.0.36.apk",
  "fileName": "青橙浏览器-v1.0.36.apk",
  "notes": "修复若干问题",
  "publishedAt": "2026-12-09"
}
```

## 安全提醒

- 上传接口**只监听 127.0.0.1**，由 nginx 反代，不要直接 `0.0.0.0` 暴露
- 密码文件权限 `600`、属主 root
- 建议在 nginx 上再加限速（`limit_req`）或 IP 白名单
- 这套服务是「一个密码换一次发布」，适合个人/小团队；多人协作请改用 CI（GitHub Actions + 服务器部署密钥）

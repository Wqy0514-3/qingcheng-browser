#!/bin/bash
# 发布青橙浏览器新版本：一次上传，同时覆盖 App 更新接口、新版下载页和官网首页。
#
# 用法：publish-qingcheng <apk文件> <版本名 如 1.0.36> <版本号 如 64> ["更新说明"]
#
# 可通过环境变量覆盖默认路径（默认值是作者服务器的路径，换机器请改）：
#   QC_SITE      网站根目录         默认 /var/www/example.com
#   QC_BACKUP    旧包备份目录       默认 /var/backups/qingcheng-apk
#   QC_WEB_USER  网站文件的属主     默认 www-data
#   QC_BASE_URL  对外访问的站点地址 默认 https://example.com
set -e

APK="$1"
VER="$2"
CODE="$3"
NOTES="${4:-体验优化与问题修复}"

SITE="${QC_SITE:-/var/www/example.com}"
BACKUP="${QC_BACKUP:-/var/backups/qingcheng-apk}"
WEB_USER="${QC_WEB_USER:-www-data}"
BASE_URL="${QC_BASE_URL:-https://example.com}"

if [ -z "$APK" ] || [ -z "$VER" ] || [ -z "$CODE" ]; then
  echo "用法: publish-qingcheng <apk文件> <版本名> <版本号> [更新说明]"
  exit 1
fi
if [ ! -f "$APK" ]; then
  echo "找不到 APK: $APK"
  exit 1
fi

NAME="qingcheng-browser-v${VER}.apk"
DATE=$(date +%Y-%m-%d)
mkdir -p "$SITE/qingcheng/xinbanben" "$SITE/downloads" "$BACKUP"

# 1. 新包同时放进「新版上传目录」和官网下载目录
install -o "$WEB_USER" -g "$WEB_USER" -m 644 "$APK" "$SITE/qingcheng/xinbanben/$NAME"
install -o "$WEB_USER" -g "$WEB_USER" -m 644 "$APK" "$SITE/downloads/$NAME"

# 2. App 启动时读取的版本信息
cat > "$SITE/qingcheng/version.json" <<EOF
{
  "versionCode": $CODE,
  "versionName": "$VER",
  "apkUrl": "$BASE_URL/qingcheng/xinbanben/$NAME",
  "fileName": "青橙浏览器-v${VER}.apk",
  "notes": "$NOTES",
  "publishedAt": "$DATE"
}
EOF
chown "$WEB_USER:$WEB_USER" "$SITE/qingcheng/version.json"
chmod 644 "$SITE/qingcheng/version.json"

# 3. 新版下载页和版本页（把版本号和包名替换掉）
if [ -f "$SITE/qingcheng/xinbanben/index.html" ]; then
  sed -i \
    -e "s/v[0-9][0-9.]*/v${VER}/g" \
    -e "s/qingcheng-browser-v[0-9][0-9.]*\.apk/$NAME/g" \
    -e "s#<p>文件查看与下载管理界面优化，新增版本更新提示</p>#<p>${NOTES}</p>#" \
    "$SITE/qingcheng/xinbanben/index.html" \
    "$SITE/qingcheng/index.html"
fi

# 4. 覆盖官网首页的下载链接与版本文案（先留备份）
if [ -f "$SITE/index.html" ]; then
  cp -p "$SITE/index.html" "$SITE/index.html.bak-v${VER}-$(date +%Y%m%d-%H%M%S)"
  sed -i \
    -e "s#/downloads/qingcheng-browser-v[0-9][0-9.]*\.apk#/downloads/$NAME#g" \
    -e "s/v[0-9]\+\.[0-9]\+\.[0-9]\+/v${VER}/g" \
    "$SITE/index.html"
fi

# 5. 旧包移出网站目录，避免用户下到旧版
find "$SITE/downloads" -maxdepth 1 -type f -name 'qingcheng-browser-v*.apk' ! -name "$NAME" \
  -exec mv -t "$BACKUP" {} + 2>/dev/null || true

echo "已发布 v${VER} (code ${CODE})"
echo "  更新接口: ${BASE_URL}/qingcheng/version.json"
echo "  新版下载: ${BASE_URL}/qingcheng/xinbanben/$NAME"
echo "  官网下载: ${BASE_URL}/downloads/$NAME"

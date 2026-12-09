#!/usr/bin/env python3
"""命令行上传并发布一个新版本（客户端脚本，在开发机上跑）。

密码从环境变量 QC_UPLOAD_PASSWORD 读取，不写进代码、也不提交到仓库。

用法：
    QC_UPLOAD_PASSWORD='你的密码' python publish-apk.py <apk> <版本名> <版本号> ["更新说明"]

可选环境变量：
    QC_UPLOAD_URL   上传接口地址，默认 https://example.com/qingcheng/xinbanben/upload
"""
import os
import sys
import urllib.error
import urllib.request
import uuid

URL = os.environ.get('QC_UPLOAD_URL',
                     'https://example.com/qingcheng/xinbanben/upload')
PASSWORD = os.environ.get('QC_UPLOAD_PASSWORD', '')

if len(sys.argv) < 4:
    print(__doc__)
    sys.exit(1)
if not PASSWORD:
    print('错误：请先设置环境变量 QC_UPLOAD_PASSWORD')
    sys.exit(1)

APK, VERSION, CODE = sys.argv[1], sys.argv[2], sys.argv[3]
NOTES = sys.argv[4] if len(sys.argv) > 4 else '体验优化与问题修复'
if len(NOTES) > 200:
    print('错误：更新说明不能超过 200 字（服务端会拒绝）')
    sys.exit(1)

boundary = '----qc' + uuid.uuid4().hex
parts = []


def field(name, value):
    parts.append(('--' + boundary + '\r\n'
                  'Content-Disposition: form-data; name="%s"\r\n\r\n' % name).encode('utf-8')
                 + value.encode('utf-8') + b'\r\n')


field('password', PASSWORD)
field('version', VERSION)
field('code', CODE)
field('notes', NOTES)

filename = 'qingcheng-browser-v%s.apk' % VERSION
parts.append(('--' + boundary + '\r\n'
              'Content-Disposition: form-data; name="apk"; filename="%s"\r\n'
              'Content-Type: application/vnd.android.package-archive\r\n\r\n' % filename).encode('utf-8'))
with open(APK, 'rb') as f:
    parts.append(f.read())
parts.append(b'\r\n--' + boundary.encode('utf-8') + b'--\r\n')

body = b''.join(parts)
req = urllib.request.Request(URL, data=body, method='POST')
req.add_header('Content-Type', 'multipart/form-data; boundary=%s' % boundary)
req.add_header('Content-Length', str(len(body)))
print('upload bytes:', len(body))
try:
    with urllib.request.urlopen(req, timeout=300) as r:
        print('HTTP', r.status)
        print(r.read().decode('utf-8'))
except urllib.error.HTTPError as e:
    print('HTTP', e.code)
    print(e.read().decode('utf-8', 'replace'))
    sys.exit(1)

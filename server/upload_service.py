#!/usr/bin/env python3
"""青橙浏览器新版本上传服务（只监听 127.0.0.1，由 nginx 反向代理）。

接收密码、版本名、版本号、更新说明和 APK，校验后调用 publish-qingcheng 完成发布。
密码从配置文件读取，不写在代码里，也不写日志。

可用环境变量覆盖默认路径：
  QC_UPLOAD_CONFIG    密码配置文件      默认 /etc/qingcheng-upload.conf
  QC_UPLOAD_INCOMING  临时存放目录      默认 /var/lib/qingcheng-upload/incoming
  QC_VERSION_JSON     线上 version.json 默认 /var/www/example.com/qingcheng/version.json
  QC_PUBLISH_CMD      发布命令          默认 /usr/local/bin/publish-qingcheng
"""
import hmac
import json
import os
import pathlib
import re
import subprocess
import threading
import uuid
from email.parser import BytesParser
from email.policy import default as email_policy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CONFIG = pathlib.Path(os.environ.get('QC_UPLOAD_CONFIG', '/etc/qingcheng-upload.conf'))
INCOMING = pathlib.Path(os.environ.get('QC_UPLOAD_INCOMING', '/var/lib/qingcheng-upload/incoming'))
VERSION_JSON = pathlib.Path(
    os.environ.get('QC_VERSION_JSON', '/var/www/example.com/qingcheng/version.json'))
PUBLISH = os.environ.get('QC_PUBLISH_CMD', '/usr/local/bin/publish-qingcheng')
MAX_UPLOAD = 32 * 1024 * 1024
LOCK = threading.Lock()

PASSWORD = json.loads(CONFIG.read_text(encoding='utf-8'))['password'].encode('utf-8')


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        # 不把上传请求内容写进日志，避免密码出现在日志里
        pass

    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Connection', 'close')
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path.split('?')[0] == '/health':
            self._send(200, {'ok': True})
        else:
            self._send(404, {'ok': False, 'message': 'not found'})

    def do_POST(self):
        if self.path.split('?')[0] != '/upload':
            self._send(404, {'ok': False, 'message': 'not found'})
            return

        try:
            length = int(self.headers.get('Content-Length', '0'))
        except ValueError:
            self._send(400, {'ok': False, 'message': '请求长度错误'})
            return
        if length <= 0 or length > MAX_UPLOAD + 1024 * 1024:
            self._send(413, {'ok': False, 'message': '文件太大，最大 32 MB'})
            return

        ctype = self.headers.get('Content-Type', '')
        if not ctype.lower().startswith('multipart/form-data'):
            self._send(400, {'ok': False, 'message': '请用表单上传'})
            return

        try:
            raw = self.rfile.read(length)
            msg = BytesParser(policy=email_policy).parsebytes(
                b'Content-Type: ' + ctype.encode('utf-8') + b'\r\n'
                b'MIME-Version: 1.0\r\n\r\n' + raw)
            fields = {}
            apk = None
            if msg.is_multipart():
                for part in msg.iter_parts():
                    name = part.get_param('name', header='content-disposition')
                    filename = part.get_filename()
                    data = part.get_payload(decode=True) or b''
                    if not name:
                        continue
                    if filename:
                        if name == 'apk':
                            apk = data
                    else:
                        fields[name] = data.decode('utf-8', 'replace').strip()

            supplied = fields.get('password', '').encode('utf-8')
            if not hmac.compare_digest(supplied, PASSWORD):
                self._send(401, {'ok': False, 'message': '上传密码错误'})
                return

            version = fields.get('version', '')
            code_text = fields.get('code', '')
            notes = fields.get('notes', '') or '体验优化与问题修复'
            if not re.fullmatch(r'\d+\.\d+\.\d+', version):
                self._send(400, {'ok': False, 'message': '版本名格式应为 1.0.6'})
                return
            try:
                code = int(code_text)
            except ValueError:
                self._send(400, {'ok': False, 'message': '版本号必须是数字'})
                return
            if code <= 0:
                self._send(400, {'ok': False, 'message': '版本号必须大于 0'})
                return
            if len(notes) > 200:
                self._send(400, {'ok': False, 'message': '更新说明请控制在 200 字以内'})
                return
            if not apk:
                self._send(400, {'ok': False, 'message': '请选择 APK 文件'})
                return
            if len(apk) > MAX_UPLOAD:
                self._send(413, {'ok': False, 'message': 'APK 超过 32 MB'})
                return
            if not apk.startswith(b'PK\x03\x04'):
                self._send(400, {'ok': False, 'message': '这不是有效的 APK 文件'})
                return

            info = json.loads(VERSION_JSON.read_text(encoding='utf-8'))
            if code < int(info.get('versionCode', 0)):
                self._send(400, {'ok': False, 'message': '版本号不能比当前版本小'})
                return

            INCOMING.mkdir(parents=True, exist_ok=True)
            tmp = INCOMING / ('upload-' + uuid.uuid4().hex + '.apk')
            try:
                tmp.write_bytes(apk)
                with LOCK:
                    proc = subprocess.run(
                        [PUBLISH, str(tmp), version, str(code), notes],
                        capture_output=True, text=True, timeout=180)
                if proc.returncode != 0:
                    detail = (proc.stderr or proc.stdout or '').strip()[-400:]
                    self._send(500, {'ok': False, 'message': '发布失败：' + detail})
                    return

                fresh = json.loads(VERSION_JSON.read_text(encoding='utf-8'))
                self._send(200, {
                    'ok': True,
                    'message': '发布成功',
                    'version': fresh.get('versionName'),
                    'apkUrl': fresh.get('apkUrl'),
                })
            finally:
                try:
                    tmp.unlink()
                except OSError:
                    pass
        except Exception as exc:
            self._send(500, {'ok': False, 'message': '服务器处理失败：%s' % exc})


def main():
    server = ThreadingHTTPServer(('127.0.0.1', 8899), Handler)
    server.daemon_threads = True
    server.serve_forever()


if __name__ == '__main__':
    main()

#!/usr/bin/env python3
"""遥控网页的接口桩：在 Mac 浏览器里审查副机遥控页的布局与触控尺寸（JSON 形状与 RemoteControlServer 一致）。

用法：python3 tools/testing/remote-mock.py [端口=18081]
页面默认直接从 RemoteControlServer.kt 的 PAGE 常量里抽出来（改了页面不用拷贝），也可用 YS_REMOTE_PAGE=xxx.html 指定文件。
配对码固定 123456；SET_* 命令返回 undoToken（用来验证「撤销上一步」）。
配合 remote-shot.sh 使用：/frame/{pair|main}-{宽}x{高} 是取景页（iframe = 手机视口），/main 预置令牌并注入量测脚本，
量测结果经 /__measure 写到 /tmp/ys-remote-measure.json。
"""
import http.server, json, os, sys
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')
KT = os.path.join(ROOT, 'app/src/main/kotlin/com/yousheng/live/engine/remote/RemoteControlServer.kt')
MEASURE_FILE = '/tmp/ys-remote-measure.json'

def load_page():
    f = os.environ.get('YS_REMOTE_PAGE')
    if f: return open(f, encoding='utf-8').read()
    t = open(KT, encoding='utf-8').read()
    key = 'private const val PAGE = """'
    i = t.index(key) + len(key)
    return t[i:t.index('"""', i)]

PAGE = load_page()
FRAME = ('<!doctype html><meta charset=utf-8><body style="margin:0;background:#333;display:flex;justify-content:center;padding:12px">'
         '<iframe id=f src="%s" style="width:%spx;height:%spx;border:0;box-shadow:0 0 0 1px #555"></iframe>'
         '</body>')
MEASURE = """<script>
setTimeout(function(){
  var out=[]; var els=document.querySelectorAll('button,select,input,a');
  for (var i=0;i<els.length;i++){var e=els[i]; var r=e.getBoundingClientRect(); if(!r.width||!r.height) continue;
    var ov=(e.tagName==='BUTTON')?(e.scrollWidth>e.clientWidth+1):false;
    out.push([e.tagName,(e.textContent||e.placeholder||'').trim().slice(0,16),Math.round(r.x),Math.round(r.y),Math.round(r.width),Math.round(r.height),ov?1:0]);}
  fetch('/__measure',{method:'POST',body:JSON.stringify({vw:innerWidth,vh:innerHeight,docH:document.documentElement.scrollHeight,items:out})});
},1500);
</script>"""

class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def _send(self, body, ctype):
        b = body.encode() if isinstance(body, str) else body
        self.send_response(200); self.send_header('Content-Type', ctype); self.send_header('Content-Length', str(len(b)))
        self.end_headers(); self.wfile.write(b)
    def _json(self, obj): self._send(json.dumps(obj, ensure_ascii=False), 'application/json; charset=utf-8')
    def do_GET(self):
        if self.path.startswith('/frame'):
            spec = (self.path[7:] or 'pair-390x844').split('-')
            inner = '/main' if spec[0] == 'main' else '/measure'   # 配对屏也要量测（不带令牌）
            fw, fh = spec[1].split('x')
            return self._send(FRAME % (inner, fw, fh), 'text/html; charset=utf-8')
        if self.path.startswith('/main'):
            return self._send(PAGE.replace("var tok=localStorage.getItem('ys_token')||''", "var tok='mock-token'") + MEASURE, 'text/html; charset=utf-8')
        if self.path.startswith('/measure'): return self._send(PAGE + MEASURE, 'text/html; charset=utf-8')
        if self.path == '/': return self._send(PAGE, 'text/html; charset=utf-8')
        self._json({'error': 'not found'})
    def do_POST(self):
        n = int(self.headers.get('Content-Length') or 0)
        try: req = json.loads(self.rfile.read(n) or b'{}')
        except Exception: req = {}
        if self.path == '/__measure':
            open(MEASURE_FILE, 'w').write(json.dumps(req)); return self._json({'ok': True})
        tok = req.get('token')
        if self.path == '/api/pair':
            if req.get('code') == '123456': return self._json({'token': 'mock-token'})
            return self._json({'error': '配对码错误或已过期，请看主机上的新码'})
        if tok != 'mock-token': return self._json({'error': '未配对或令牌已失效'})
        if self.path == '/api/options':
            return self._json({'stages': [{'key': 'open', 'name': '开场'}, {'key': 'main', 'name': '正题'}, {'key': 'chat', 'name': '互动'}, {'key': 'end', 'name': '收尾'}],
                'plans': [{'key': 'p1', 'name': '静享手作'}, {'key': 'p2', 'name': '人间烟火'}, {'key': 'p3', 'name': '深夜电台 · 慢聊两小时，适合收尾前放松'}],
                'voices': [{'key': 'v1', 'name': '暖暖（女声）'}, {'key': 'v2', 'name': '阿远（男声）'}, {'key': 'v3', 'name': '本地克隆 · 小雅'}]})
        if self.path == '/api/command':
            a = req.get('action')
            if a in ('SET_STAGE', 'SET_PRESET', 'SET_VOICE', 'FAVORITE_CURRENT', 'BLOCK_CURRENT'):
                return self._json({'status': 'APPLIED', 'message': '已切换，正在按新设置编排接下来几条', 'undoToken': 'u-' + a})
            return self._json({'status': 'APPLIED', 'message': {'PAUSE': '已暂停', 'RESUME': '继续播讲', 'SKIP_ITEM': '已跳到下一条', 'HUMAN_TAKEOVER': '已接管，播讲暂停，底乐压低', 'STOP': '已停止播讲', 'SET_AUTOGEN': '已更新自动补货'}.get(a, '已执行')})
        if self.path == '/api/undo': return self._json({'status': 'APPLIED', 'message': '已撤销上一步'})
        if self.path == '/api/text': return self._json({'status': 'APPLIED', 'message': '已执行：音乐音量 -10%'})
        if self.path == '/api/unpair': return self._json({'ok': True})
        self._json({'error': 'not found'})

if __name__ == '__main__':
    print('serving page %d bytes on 127.0.0.1:%s' % (len(PAGE), sys.argv[1] if len(sys.argv) > 1 else 18081), file=sys.stderr)
    http.server.ThreadingHTTPServer(('127.0.0.1', int(sys.argv[1]) if len(sys.argv) > 1 else 18081), H).serve_forever()

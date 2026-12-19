
import sys, json, time, base64, urllib.request, urllib.error, os
from concurrent.futures import ThreadPoolExecutor
sys.path.insert(0, 'tools/tts-eval')
from texts import TEXTS
KEY = open('/tmp/sf.key').read().strip()
BASE = 'https://api.siliconflow.cn/v1'
H = {'Authorization': 'Bearer ' + KEY}
MODEL = 'FunAudioLLM/CosyVoice2-0.5B'
OUT = 'docs/testing/evidence/poc09/cloud'
os.makedirs(OUT, exist_ok=True)

def upload_leijun():
    wav = open('models/downloads/poc09/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/test_wavs/leijun-1.wav', 'rb').read()
    b = '-----YSB'
    parts = []
    def field(n, v):
        parts.append(('--' + b + '\r\nContent-Disposition: form-data; name="' + n + '"\r\n\r\n' + v + '\r\n').encode())
    field('model', MODEL); field('customName', 'leijun'); field('text', '那还是36年前, 1987年. 我呢考上了武汉大学的计算机系.')
    parts.append(('--' + b + '\r\nContent-Disposition: form-data; name="file"; filename="leijun-1.wav"\r\nContent-Type: audio/wav\r\n\r\n').encode() + wav + ('\r\n--' + b + '--\r\n').encode())
    body = b''.join(parts)
    req = urllib.request.Request(BASE + '/uploads/audio/voice', data=body, headers={**H, 'Content-Type': 'multipart/form-data; boundary=' + b})
    try:
        r = urllib.request.urlopen(req, timeout=60); print('upload', r.read().decode()[:300])
    except urllib.error.HTTPError as e:
        print('upload HTTP', e.code, e.read().decode()[:300])

def synth(voice, tid, text):
    data = json.dumps({'model': MODEL, 'input': text, 'voice': voice, 'response_format': 'wav', 'speed': 1.0}).encode()
    req = urllib.request.Request(BASE + '/audio/speech', data=data, headers={**H, 'Content-Type': 'application/json'})
    t0 = time.time()
    try:
        r = urllib.request.urlopen(req, timeout=120); bts = r.read(); wall = time.time() - t0
        p = f'{OUT}/{voice.replace("/", "_").replace(":", "-")}-{tid}.wav'
        open(p, 'wb').write(bts)
        dur = (len(bts) - 44) / 2 / 24000
        print(f'{voice} {tid} wall {wall:.2f}s dur {dur:.2f}s rtf {wall/dur:.2f} ok', flush=True)
        return {'voice': voice, 'tid': tid, 'file': p, 'wall': wall, 'dur': dur, 'rtf': wall / dur}
    except urllib.error.HTTPError as e:
        print(voice, tid, 'HTTP', e.code, e.read().decode()[:200], flush=True)
        return None

if __name__ == '__main__':
    mode = sys.argv[1] if len(sys.argv) > 1 else 'all'
    if mode in ('upload', 'all'): upload_leijun()
    if mode in ('synth', 'all'):
        voices = [MODEL + ':' + n for n in ('alex', 'charles', 'anna', 'claire', 'benjamin', 'bella', 'david', 'diana')] + ['leijun']
        jobs = [(v, tid, TEXTS[tid]) for v in voices for tid in ('poetry', 'life', 'joke', 'story')]
        res = []
        with ThreadPoolExecutor(4) as ex:
            for r in ex.map(lambda a: synth(*a), jobs):
                if r: res.append(r)
        json.dump(res, open('/tmp/cloud_res2.json', 'w'), ensure_ascii=False, indent=1)
        print('done', len(res), '/', len(jobs))

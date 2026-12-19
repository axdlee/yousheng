import copy, shutil, docx
from docx.oxml.ns import qn
SRC='docs/有声小筑.产品需求与技术实施方案 V1.1.docx'
DST='docs/有声小筑.产品需求与技术实施方案 V1.2.docx'
d = docx.Document(SRC)
P = d.paragraphs
def set_text(p, text):
    runs = p.runs
    if not runs:
        p.add_run(text); return
    runs[0].text = text
    for r in runs[1:]: r._r.getparent().remove(r._r)
def insert_after(p, text, style):
    np_ = d.add_paragraph(text, style=style)
    anchor = p._tbl if hasattr(p, '_tbl') else p._p
    anchor.addnext(np_._p)
    return np_
def set_cell(cell, text):
    ps = cell.paragraphs
    set_text(ps[0], text)
    for q in ps[1:]: q._p.getparent().remove(q._p)
def clone_table_after(p, src, rows):
    tbl = copy.deepcopy(src._tbl)
    trs = tbl.findall(qn("w:tr"))
    while len(trs) < len(rows):
        tbl.append(copy.deepcopy(trs[-1])); trs = tbl.findall(qn("w:tr"))
    while len(trs) > len(rows):
        tbl.remove(trs[-1]); trs = tbl.findall(qn("w:tr"))
    p._p.addnext(tbl)
    t = docx.table.Table(tbl, d._body)
    for r, data in zip(t.rows, rows):
        for c, txt in zip(r.cells, data): set_cell(c, txt)
    return t
def clone_lines_after(p, lines, style):
    cur = p
    for ln in lines: cur = insert_after(cur, ln, style)
    return cur

# E1 版本行与修订说明
set_text(P[8], '版本 V1.2  ·  2026 年 12 月 19 日（V1.1 + TTS 选型修订）')
insert_after(P[9], 'V1.2 修订：TTS 主力改为 Ming-3.0-TTS / CosyVoice3（经 VoiceBag 本地推理，POC-07 盲听定稿），Kokoro 降为低资源兜底；新增 AI 语音导演与声音剧本契约、副语言标签与朗读指令控制、情感音色与音色克隆规划。', 'Small')

# E2 复用决策
set_text(P[51], P[51].text + ' TTS 推理体系优先复用 VoiceBag（AGPL-3.0，家庭自用允许）：先用 VoiceBag 1.3.0 本地 HTTP API 在真机验证 Ming / CosyVoice3 的感染力与性能，确定模型后再把推理桥集成进有声小筑单 APP；sherpa-onnx 保留用于 ASR 与 Kokoro 兜底。')
set_text(P[52], P[52].text + ' 2026-12-19 补充：已核对 VoiceBag 本地 HTTP API（/infer 载荷与 Ming、CosyVoice3 选项）源码，尚未真机验证。')
T = d.tables
set_cell(T[6].rows[1].cells[1], '离线 ASR/小模型 TTS，多语言 Kotlin API、Android 示例、ONNX Runtime。ASR 首选（SenseVoice）与 Kokoro 兜底 TTS；Apache-2.0。')
set_cell(T[6].rows[2].cells[1], 'Android 多模型离线语音工作站（AGPL-3.0）：Ming-TTS 0.5B、CosyVoice3、Qwen3-TTS、VoxCPM、GPT-SoVITS；按需模型包与推理桥、GPU/NPU、音色克隆、本地 HTTP API。V1.2 起作为 TTS 推理首选复用对象：先用 1.3.0 本地 API 验证效果，再集成推理模块。')

# E3 语音导演与声音剧本（插在 F-12 JSON 契约说明段之后）
cur = insert_after(P[131], '语音导演与声音剧本契约（V1.2 新增）', 'Heading 2')
cur = insert_after(cur, '文本模型同时担任编剧与语音导演：生成内容时一并产出与 TTS 模型解耦的「声音剧本 SoundScript」，由各 TTS Adapter 转成模型参数或标签（Ming：情绪任务、ip 情感音色、正文内副语言标签；CosyVoice3：instruction、<strong> 重读、[laughter] 等）。模型不支持的能力必须明确降级，禁止把标签读成正文；不要过度切分语音，避免情绪不连贯或音色变化；精确停顿由音频引擎插入。剧本随内容缓存，缓存键包含剧本。', 'Normal')
cur = clone_lines_after(cur, [
    'soundScript = {categoryId, voiceProfileId,',
    '  delivery: {emotion, intensity, style, pace},',
    '  segments: [',
    '    {type: "speech", text, emotion?, emphasis?[...],',
    '     paralinguistic?: "laughter" | "sigh" | "breath" | ...},',
    '    {type: "pause", durationMs},',
    '    {type: "expression", expression, intensity}]}'], 'CodeText')
cur = insert_after(cur, '示例（冷笑话）：「为什么葫芦从来不焦虑？」好奇语气、一本正经 → 停顿 1500 ms → 「因为它遇到什么事情，都能装得下。」俏皮重读「装得下」→ 轻笑收尾。每类栏目的默认表演策略如下，AI 生成时读取并允许用户覆盖：', 'Normal')
clone_table_after(cur, T[17], [
    ['栏目', '表演策略（情绪 / 节奏 / 断句与技巧）'],
    ['古典诗词', '典雅沉静 / 舒缓 / 韵律断句、留白；原文锁定不改，AI 仅赏析'],
    ['人生哲理', '真诚感慨 / 中慢 / 重音与余韵'],
    ['冷笑话', '一本正经俏皮 / 先慢后快 / 包袱前停顿、反转重读'],
    ['搞笑故事', '活泼惊讶 / 动态 / 笑声、感叹词'],
    ['温暖治愈', '温柔亲切 / 舒缓 / 轻声、自然呼吸'],
    ['悬念故事', '好奇紧张 / 渐变 / 停顿、压低声音'],
    ['葫芦知识', '自然热情 / 中速 / 聊天感、关键词强调'],
    ['怀旧故事', '怀念感慨 / 中慢 / 情绪递进'],
    ['猜谜', '调皮神秘 / 分段 / 揭晓前等待'],
    ['双人对话', '动态 / 自然交替 / 接话、反问、笑声'],
    ['东方美学', '从容典雅 / 慢 / 诗意留白'],
    ['日常陪伴', '随和轻松 / 自然 / 口语语气词']])

# E4 第 14 章 TTS
set_text(P[150], '手机端离线 TTS：表现力优先，稳定兜底（V1.2 修订）')
set_text(P[151], '必须不依赖外部 TTS API。主力为具备表演能力的生成式模型（Ming-3.0-TTS / CosyVoice3 0.5B），经 VoiceBag 本地推理；宁可牺牲 1–3 倍合成速度，也不牺牲中文语音的感染力。Kokoro 作为低资源兜底，系统 TTS 为最后兜底。')
rows16 = [
    ['模型 / 路线', '特点与优先级'],
    ['Ming-3.0-TTS 0.5B [O17]', '主力候选（极高）。原生副语言标签（[Laughter] [Sigh] [Breathing] 等共 14 个）、情绪/方言/自然语言朗读指令、93 个官方音色含情感变体、单段音色克隆；MIT。经 VoiceBag 推理（GPU+NPU）。'],
    ['CosyVoice3 0.5B [O2]', '主力候选（极高）。<strong> 重读、[breath] [laughter] [sigh] 标签、自然语言指令、拼音纠音（对古诗词有价值）；移植版是否识别标签需实测。'],
    ['GPT-SoVITS V5 Turbo / VoxCPM 1.5 [O2]', '高：VoxCPM 44.1 kHz、RTF 最低；V5 Turbo 音色克隆成熟。Ming / CosyVoice3 够好则不集成。'],
    ['OmniVoice / Qwen3-TTS 0.6B [O2][O8]', '较高 / 中：按设备测试选择，不强行全内置。'],
    ['Kokoro-82M v1.1-zh [O15]', '低资源故障兜底（不再是主力）。清晰、快、省内存（Ace 3 实测 4 线程 RTF 0.89、PSS +540 MB），但只会朗读、无表演能力；sherpa-onnx 直接集成，不再调优。'],
    ['Android 系统离线 TTS', '最后兜底；只选已安装且无需网络的语言/音色。']]
for r, data in zip(T[16].rows, rows16):
    for c, txt in zip(r.cells, data): set_cell(c, txt)
set_text(P[154], P[154].text + ' V1.2：TtsEngine 实现为「声音剧本 Adapter」——输入 SoundScript，输出模型参数或标签；capabilities() 声明支持的副语言/指令能力，不支持时明确降级。')
set_text(P[155], P[155].text + ' 多音字纠音优先用模型原生能力（CosyVoice 拼音）叠加本地字典。')
set_text(P[157], P[157].text + ' 主力模型（Ming / CosyVoice3 约 0.5B，含推理桥）作为可选下载包，直播前预合成；Kokoro 随基础包作为兜底。')
set_text(P[158], '试听：[O17] Ming-3.0-TTS；[O2] VoiceBag Releases；[O15] Kokoro 中文音色；[O16] Qwen3-TTS。真实性能需目标手机实测（POC-07）。')

# E5 第 15 章 音色
set_text(P[166], P[166].text + ' 主力音色从 Ming 官方 93 个（含情感变体，如灵晓声、灵风信、灵惜梦、灵逸风）与 CosyVoice3 中盲听挑选 4–8 个；音色克隆（单段参考音频）纳入正式规划，阶段 05 实现。')
set_text(P[167], P[167].text + ' V1.2：params 增加情绪/朗读指令/副语言预设，capabilities 标注模型支持的表演能力。')
set_cell(T[17].rows[1].cells[0], '感染力 / 自然度 / 纠音')
set_cell(T[17].rows[1].cells[1], '主播与家人盲听，5 分制，至少评 10 段；关注像不像真人聊天、感染力、长时间听是否舒服，而非清晰度；从 Ming / CosyVoice3 选 4–8 个音色。')
set_cell(T[17].rows[2].cells[1], 'RTF=合成耗时/音频时长；记录首 PCM、峰值内存、功耗；主力引擎允许 RTF 0.5–1.5，用预合成与缓存抵消，直播中默认以稳定补货为准。')

# E6 架构层表与工程结构
for r in T[23].rows:
    if r.cells[0].text.startswith('TTS'):
        set_cell(r.cells[1], 'VoiceBag 推理体系（ONNX Runtime / ggml / MNN，GPU·NPU）承载 Ming / CosyVoice3 主力 TTS；sherpa-onnx + ONNX Runtime 承载 SenseVoice ASR 与 Kokoro 兜底 TTS；JNI；TtsEngine 以声音剧本 Adapter 插拔。')
last_engine = None
for p in d.paragraphs:
    if p.style.name == 'CodeText' and p.text.startswith('  engine/'): last_engine = p
if last_engine is not None:
    insert_after(last_engine, '  engine/{voice-director, tts-adapter}/  # 声音剧本 → 模型参数/标签（Ming / CosyVoice3 / Kokoro）', 'CodeText')

# E7 路线表
def patch_table(tbl, key, old, new):
    for r in tbl.rows:
        if r.cells[0].text.startswith(key):
            c = r.cells[1]; set_text(c.paragraphs[0], c.text.replace(old, new))
patch_table(T[25], '00', '输出设备报告及 A/B/C 路径决策。', '输出设备报告及 A/B/C 路径决策；POC-07：VoiceBag 本地 API 试听 Ming / CosyVoice3 / VoxCPM（感染力、RTF、内存、温控、直播同开）。')
patch_table(T[25], '03', '预算与错误回退。', '预算与错误回退、语音导演与声音剧本、TTS Adapter。')
patch_table(T[25], '05', '高品质引擎', '高品质引擎与音色克隆')
# E8 验收表
patch_table(T[26], 'T04', '默认本地 TTS', '默认本地 TTS（含 VoiceBag 本地推理）')
patch_table(T[26], 'T07', '无明显爆音、断裂、过载。', '无明显爆音、断裂、过载；声音剧本不把标签读成正文、情绪连贯、停顿精确。')
# E9 待确认
set_text(P[297], P[297].text + ' V1.2 新增待验证（POC-07）：VoiceBag 本地 API 对 Ming 任务模式/副语言标签与 CosyVoice3 标签的支持范围；Ace 3 / Ace 3 Pro 上的 RTF、内存、温控；与直播 App 同开时的 GPU/NPU 竞争。')
# E10 附录
set_text(P[301], P[301].text.replace('2026-12-18', '2026-12-19'))
cur = insert_after(P[326], '[O17] Ming-3.0-TTS 官方仓库  https://github.com/inclusionAI/Ming-3.0-tts', 'Small')
insert_after(cur, '[O18] CosyVoice3-MNN Android 移植  https://github.com/Nian27/CosyVoice3-MNN', 'Small')

# ===== V1.2 ASR 修订 =====
def find_para(prefix, start=0):
    for p in d.paragraphs[start:]:
        if p.text.startswith(prefix): return p
    raise SystemExit('missing para: '+prefix)
def find_row(header, rowkey):
    for t in d.tables:
        if t.rows[0].cells[0].text.strip()==header:
            for r in t.rows:
                if r.cells[0].text.startswith(rowkey): return r
    raise SystemExit('missing row: '+rowkey)
set_text(P[8], '版本 V1.2  ·  2026 年 12 月 19 日（V1.1 + TTS / ASR 选型修订）')
for p in d.paragraphs:
    if p.text.startswith('V1.2 修订：'):
        set_text(p, p.text + ' ASR 改为轻量优先：SenseVoiceSmall / X-ASR / Paraformer Small 三模型同批实测后只集成一个，并新增本地优先的语音指令引擎与指令执行成功率验收。')
row = find_row('项目 / 资料', 'SenseVoice')
set_cell(row.cells[1], row.cells[1].text + ' V1.2：ASR 轻量优先——SenseVoiceSmall INT8（228 MB）默认候选，X-ASR Zipformer INT8（真流式、热词增强）[O19] 与 Paraformer Small INT8（79 MB）为竞争者，同一批 100–200 条真实指令实测后只集成一个；ONNX Runtime CPU、INT8、2 线程起。')
p = find_para('ASR 首选 sherpa-onnx SenseVoice')
set_text(p, 'ASR 轻量优先（V1.2 修订）：候选 SenseVoiceSmall INT8（228 MB，默认）、X-ASR Zipformer INT8 流式（约 134 MB，160/480/960/1920 ms 分块，优先 480 ms；Transducer 热词增强可提升栏目/音色/标签名命中率，如「葫说八道」）、Paraformer Small INT8（79 MB）。均在 sherpa-onnx 上运行：ONNX Runtime CPU、INT8、2 线程起、16 kHz 单声道、固定普通话，直播开始前预加载、结束后释放；用同一批 100–200 条真实指令比较后只集成一个。按住说话已确定起止，VAD 仅用于空录音判断与裁剪；不用唤醒词与持续监听。')
cur = insert_after(p, '本地优先的语音指令引擎（V1.2 新增）', 'Heading 2')
cur = insert_after(cur, '不要把每句识别结果都交给云端模型。链路如下：本地规则先行、AI 仅处理复杂语义；90% 以上日常高频指令离线完成是开发目标。实时显示识别文字需流式模型（X-ASR），非流式模型在松手后显示结果。', 'Normal')
cur = clone_table_after(cur, T[17], [
    ['环节', '职责与要求'],
    ['悬浮窗按住说话', '暂停 AI 播讲、降低音乐、采集语音；显式录音标识'],
    ['本地音频预处理', '降噪（RNNoise / Android NS 测试）、语音检测（Silero VAD 可选）、静音裁剪'],
    ['ASR 离线识别', 'SenseVoice / X-ASR / Paraformer Small，CPU INT8，固定普通话'],
    ['文本标准化与专属词纠错', '栏目名、音色名、方案名、同音字、数字'],
    ['本地指令引擎', '规则、同义词、参数提取；无网络、无 Token 消耗，处理 90% 以上高频指令'],
    ['云端 AI 意图引擎', 'GLM / DeepSeek / 自定义 API，仅复杂语义与组合任务'],
    ['统一命令校验与执行', '权限、参数、状态、撤销、错误处理；暂停/静音/停止最高优先级，不等大模型'],
    ['执行反馈', '手机轻微振动 + 悬浮窗文字提示，不语音播报（避免被观众听见）']])
cur = insert_after(cur, '验收目标（建议值，非实测）：常用指令执行成功率 ≥99%（安静环境）、≥97%（直播环境含背景音乐与手作噪声）；松手到本地指令执行 ≤500 ms（P95，模型预加载）；待机麦克风占用为 0。', 'Normal')
cur = insert_after(cur, '哪些指令可以完全离线处理：', 'Normal')
clone_table_after(cur, T[17], [
    ['你媳妇说的话', '执行方式'],
    ['暂停一下', '本地'],
    ['继续播放', '本地'],
    ['换一个', '本地'],
    ['这个不好听', '本地，跳过并记录偏好'],
    ['换个女声', '本地'],
    ['音乐声音小一点', '本地'],
    ['音乐声音降到百分之二十', '本地'],
    ['讲几个冷笑话', '本地'],
    ['先讲三个故事', '本地'],
    ['切换到开心茶馆', '本地'],
    ['只放音乐五分钟', '本地'],
    ['这条挺好的，收藏起来', '本地'],
    ['把今天的内容全部换一批', '本地触发焕新任务'],
    ['今天想热闹一点，不要总讲那些伤感的话', 'AI'],
    ['来一些适合中年女性听的温暖故事', 'AI'],
    ['先说点有意思的，再慢慢过渡到古诗词', 'AI'],
    ['帮我重新安排一下接下来半小时的节目', 'AI']])
p = find_para('按下：检查授权与录音安全能力')
set_text(p, p.text + ' V1.2：单次最长录音默认 30 秒；录音期间暂缓新的 TTS 合成任务。')
p = find_para('本地词典/正则/数字解析先匹配')
set_text(p, p.text + ' 本地词典含栏目、音色、音乐、方案名与同音字，并随用户新建的内容动态更新；评估口径是指令执行成功率而非字面准确率（「换成胡说八道」匹配到「葫说八道」算成功，「不要暂停」执行成暂停算严重错误）。')
row = find_row('层', 'TTS / ASR')
set_cell(row.cells[1], row.cells[1].text + ' ASR 用 sherpa-onnx（SenseVoice / X-ASR / Paraformer Small，CPU INT8）；本地指令引擎 + 云端意图引擎双层。')
row = find_row('阶段', '00')
set_cell(row.cells[1], row.cells[1].text + ' POC-08：SenseVoice / X-ASR / Paraformer Small 同批 100–200 条真实指令对比（指令执行成功率、延迟、内存、直播发热）与麦克风并发 7 项验收。')
row = find_row('阶段', '04')
set_cell(row.cells[1], row.cells[1].text.replace('PTT 与安全降级', 'PTT 与安全降级、本地指令引擎、热词词典'))
row = find_row('测试域', 'T03')
set_cell(row.cells[1], row.cells[1].text + ' 按住悬浮窗录音时 ASR 能获取有效声音、直播正常、松手立即释放、连续 100 次不死锁、识别失败不误执行。')
row = find_row('测试域', 'T08')
set_cell(row.cells[1], row.cells[1].text + ' 指令执行成功率 ≥99%（安静）/ ≥97%（直播环境）；松手到本地执行 ≤500 ms；错别字但正确匹配栏目算成功，「不要暂停」不得执行成暂停。')
row = find_row('项目', '权限')
set_cell(row.cells[1], row.cells[1].text + ' Android 14+ 限制后台启动麦克风前台服务：录音只由可见界面（悬浮窗/通知/页面）触发；麦克风被抢占时及时提示并提供快捷操作。')
p = find_para('直播手机型号、Android/OEM')
set_text(p, p.text + ' V1.2 ASR：三模型在 Ace 3 / Ace 3 Pro 的实测尚未进行，X-ASR 缺少第三方移动端评测。')
p = find_para('[O18]')
insert_after(p, '[O19] X-ASR 官方仓库  https://github.com/Gilgamesh-J/X-ASR  ·  sherpa-onnx 部署与模型下载  https://k2-fsa.github.io/sherpa/onnx/x-asr/index.html', 'Small')

d.save(DST)
print('saved', DST)

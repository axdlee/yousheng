package com.yousheng.live.engine.tts

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 多音字消歧（2026-12-20 用户要求，ADR 0015）：只改送给 TTS 的文本，不动素材原文、不改模型、不进 LLM 提示词。
 * 思路：把在特定搭配里容易读错的字，换成只有一种读法的同音字/同音词，TTS 想读错都没有余地。
 *  - 内置规则：词级（干燥→甘燥、角色→爵色…约 200 条）+ 两条语法规照（副词「地」→「的」、「跑得快」的「得」→「的」），
 *    全部是保守搭配，可整体关闭；规则里刻意不放会与常见句子撞子串的词（论语/可汗/的士/补给/着想…）
 *  - 用户规则：听到读错就在「语音控制」页加一条「原文 → 替换」，全局子串替换，先于内置执行，可覆盖内置规则
 * 换了更强的 TTS 模型后可关掉内置开关。
 */
object PolyphoneFixer {
    @Serializable
    data class Rule(val from: String, val to: String)

    private val json = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(Rule.serializer())

    fun encode(rules: List<Rule>): String = json.encodeToString(listSerializer, rules)

    fun decode(raw: String?): List<Rule> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(listSerializer, raw) }.getOrDefault(emptyList())
            .filter { it.from.isNotBlank() && it.to.isNotBlank() }
    }

    /** 词级内置规则：左边的词在该搭配里读法唯一，右边是同音且单读法的写法 */
    val BUILTIN_WORDS: List<Rule> = listOf(
        // 干 gān（TTS 常读成 gàn）
        Rule("干燥", "甘燥"), Rule("干枯", "甘枯"), Rule("干旱", "甘旱"), Rule("干涸", "甘涸"), Rule("干涩", "甘涩"),
        Rule("干瘪", "甘瘪"), Rule("干柴", "甘柴"), Rule("干粮", "甘粮"), Rule("干货", "甘货"), Rule("干洗", "甘洗"),
        Rule("风干", "风甘"), Rule("晾干", "晾甘"), Rule("晒干", "晒甘"), Rule("烘干", "烘甘"), Rule("干杯", "甘杯"),
        Rule("干酪", "甘酪"), Rule("干贝", "甘贝"), Rule("干红", "甘红"), Rule("干白", "甘白"),
        // 的 dì
        Rule("目的", "目帝"), Rule("标的", "标帝"), Rule("有的放矢", "有帝放矢"),
        // 还 huán
        Rule("还钱", "环钱"), Rule("还债", "环债"), Rule("还书", "环书"), Rule("还手", "环手"), Rule("还击", "环击"),
        Rule("还嘴", "环嘴"), Rule("还价", "环价"), Rule("还礼", "环礼"), Rule("还乡", "环乡"), Rule("还俗", "环俗"), Rule("还给", "环给"),
        // 重 chóng
        Rule("重逢", "虫逢"), Rule("重申", "虫申"), Rule("重温", "虫温"), Rule("重现", "虫现"), Rule("重播", "虫播"),
        Rule("重提", "虫提"), Rule("重蹈", "虫蹈"), Rule("重奏", "虫奏"), Rule("重围", "虫围"), Rule("重做", "虫做"),
        Rule("重写", "虫写"), Rule("重来", "虫来"), Rule("重拍", "虫拍"), Rule("重印", "虫印"), Rule("重叠", "虫叠"),
        // 角 jué
        Rule("角色", "爵色"), Rule("主角", "主爵"), Rule("配角", "配爵"), Rule("角逐", "爵逐"),
        // 强 qiǎng
        Rule("勉强", "勉抢"), Rule("强迫", "抢迫"), Rule("强求", "抢求"), Rule("强词夺理", "抢词夺理"), Rule("强笑", "抢笑"),
        // 载 zǎi / 盛 chéng / 数 shǔ
        Rule("记载", "记宰"), Rule("转载", "转宰"), Rule("刊载", "刊宰"), Rule("一年半载", "一年半宰"),
        Rule("盛饭", "成饭"), Rule("盛汤", "成汤"), Rule("盛满", "成满"), Rule("大腹便便", "大腹骈骈"),
        Rule("数不清", "蜀不清"), Rule("数落", "蜀落"), Rule("数九", "蜀九"), Rule("数一数二", "蜀一蜀二"), Rule("数不上", "蜀不上"),
        Rule("相声", "象声"),
        // 削 xuē / 省 xǐng / 咽 yè
        Rule("削减", "薛减"), Rule("削弱", "薛弱"), Rule("瘦削", "瘦薛"),
        Rule("反省", "反醒"), Rule("省悟", "醒悟"), Rule("发人深省", "发人深醒"),
        Rule("呜咽", "呜叶"), Rule("哽咽", "哽叶"),
        // 杂项
        Rule("佣金", "用金"), Rule("挣扎", "挣闸"), Rule("扎辫子", "匝辫子"), Rule("包扎", "包匝"), Rule("占卜", "沾卜"),
        Rule("正月", "争月"), Rule("症结", "争结"), Rule("执着", "执卓"), Rule("执著", "执卓"), Rule("着陆", "卓陆"), Rule("著落", "卓落"),
        Rule("一幢", "一壮"), Rule("这幢", "这壮"), Rule("那幢", "那壮"), Rule("埋怨", "蛮怨"), Rule("模板", "母板"), Rule("模具", "母具"),
        Rule("转弯抹角", "转弯墨角"), Rule("抹布", "妈布"), Rule("踏实", "塌实"), Rule("舌苔", "舌抬"), Rule("星宿", "星秀"), Rule("一宿", "一朽"),
        Rule("游说", "游税"), Rule("杉木", "沙木"), Rule("扫帚", "嫂帚"), Rule("塞外", "赛外"), Rule("边塞", "边赛"), Rule("要塞", "要赛"), Rule("塞责", "涩责"),
        Rule("鲜见", "显见"), Rule("鲜为人知", "显为人知"), Rule("压根", "亚根"), Rule("妥帖", "妥贴"), Rule("前仆后继", "前扑后继"), Rule("独辟蹊径", "独辟溪径"),
        Rule("结实", "接实"), Rule("结巴", "接巴"), Rule("芥蓝", "盖蓝"), Rule("劲敌", "净敌"), Rule("苍劲", "苍净"), Rule("刚劲", "刚净"), Rule("劲旅", "净旅"),
        Rule("地壳", "地窍"), Rule("甲壳", "甲窍"), Rule("躯壳", "躯窍"), Rule("空隙", "控隙"), Rule("空闲", "控闲"), Rule("填空", "填控"), Rule("空缺", "控缺"), Rule("空地", "控地"),
        Rule("擂台", "类台"), Rule("打擂", "打类"), Rule("擂鼓", "雷鼓"), Rule("撩拨", "聊拨"), Rule("笼络", "拢络"), Rule("绿林", "路林"), Rule("鸭绿江", "鸭路江"),
        Rule("落枕", "烙枕"), Rule("蚂蚱", "骂蚱"), Rule("脉脉含情", "莫莫含情"), Rule("藤蔓", "藤万"), Rule("婀娜", "婀挪"), Rule("袅娜", "袅挪"),
        Rule("番禺", "攀禺"), Rule("心广体胖", "心广体盘"), Rule("成吉思汗", "成吉思寒"), Rule("号叫", "嚎叫"), Rule("号啕", "嚎啕"), Rule("负荷", "负贺"), Rule("电荷", "电贺"),
        Rule("明晃晃", "明谎谎"), Rule("晃眼", "谎眼"), Rule("混蛋", "浑蛋"), Rule("给予", "挤予"), Rule("自给自足", "自挤自足"), Rule("恐吓", "恐贺"),
        Rule("纤夫", "欠夫"), Rule("拉纤", "拉欠"), Rule("拓片", "踏片"), Rule("逮捕", "代捕"), Rule("半身不遂", "半身不随"), Rule("喝彩", "贺彩"), Rule("喝止", "贺止"), Rule("喝令", "贺令"),
        Rule("附和", "附贺"), Rule("和面", "活面"), Rule("和稀泥", "活稀泥"), Rule("奇数", "基数"), Rule("奇偶", "基偶"), Rule("人才济济", "人才挤挤"), Rule("济济一堂", "挤挤一堂"),
        Rule("系鞋带", "记鞋带"), Rule("系绳子", "记绳子"), Rule("如法炮制", "如法刨制"), Rule("翘首", "桥首"), Rule("什锦", "时锦"), Rule("似的", "是的"),
        Rule("颤栗", "战栗"), Rule("称心", "趁心"), Rule("对称", "对趁"), Rule("称职", "趁职"), Rule("相称", "相趁"), Rule("创伤", "疮伤"), Rule("果脯", "果府"), Rule("肉脯", "肉府"),
        Rule("否极泰来", "痞极泰来"), Rule("骨碌", "咕碌"), Rule("雪茄", "雪加"), Rule("柏林", "博林"), Rule("投奔", "投笨"), Rule("复辟", "复毕"), Rule("扁舟", "篇舟"), Rule("血泊", "血坡"),
        Rule("宝藏", "宝葬"), Rule("禅让", "善让"), Rule("压轴", "压纣"), Rule("瓦刀", "袜刀"), Rule("尉迟", "玉迟"), Rule("吁请", "玉请"), Rule("长吁短叹", "长虚短叹"), Rule("择菜", "宅菜"),
    )

    private const val CJK = "[\\u4e00-\\u9fa5]"

    /** 语法规照：副词「地」→「的」。ABAB（一步一步地）、AA（慢慢地、高高兴兴地）、常用副词白名单 */
    private val ADVERB_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("($CJK)($CJK)\\1\\2地") to "$1$2$1$2的",
        Regex("($CJK)\\1地") to "$1$1的",
        Regex("(认真|仔细|飞快|温柔|平静|自然|顺手|习惯性|习惯|下意识|本能|特别|格外|悄然|坦然|淡然|安然|毅然|蓦然|不停|不断|随意|故意|特意|有意|无意|轻轻|慢慢|静静|渐渐|深深|默默|偷偷|狠狠|大大|远远|久久|好好|淡淡|缓缓|微微|紧紧|稍稍|略微|尽量|专心|专注|情不自禁|不由自主|一丝不苟|不紧不慢)地") to "$1的",
    )

    /** 语法规照：补语「得」→「的」（跑得快、觉得、记得、显得）；动词白名单后接汉字才算 */
    private val COMPLEMENT_DE: Pair<Regex, String> =
        Regex("([跑走做写唱跳玩吃睡过活觉懂晓显值认记气急累忙闲坐站躺拿提举抬飞转卖买读学舍来省免使落剩])得(?=$CJK)") to "$1的"

    /** 内置规则条数（设置页展示用） */
    val builtinCount: Int get() = BUILTIN_WORDS.size + ADVERB_PATTERNS.size + 1

    /**
     * 送 TTS 前的处理。enabled=false 只跳过内置规则，用户规则始终生效（用户加的规则是明确的意图）。
     * 用户规则先执行，所以能覆盖内置规则（用户把「干燥」定成「干噪」，内置的「甘燥」就不再插手）。
     */
    fun apply(text: String, enabled: Boolean = true, userRules: List<Rule> = emptyList()): String {
        if (text.isBlank()) return text
        var out = text
        for (r in userRules) if (out.contains(r.from)) out = out.replace(r.from, r.to)
        if (enabled) {
            for (r in BUILTIN_WORDS) if (out.contains(r.from)) out = out.replace(r.from, r.to)
            for ((re, rep) in ADVERB_PATTERNS) out = out.replace(re, rep)
            out = out.replace(COMPLEMENT_DE.first, COMPLEMENT_DE.second)
        }
        return out
    }
}

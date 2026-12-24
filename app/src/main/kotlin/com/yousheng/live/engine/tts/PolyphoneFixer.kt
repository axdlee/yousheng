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
        // 第二版（2026-12-20）：用 ZipVoice 词典逐条核对过，只收词典读法会错的搭配；括号里是目标读法 / 词典原读
        Rule("地走", "的走"),  // de5 zou3（词典原读 di4 zou3）
        Rule("地看", "的看"),  // de5 kan4（词典原读 di4 kan4）
        Rule("地想", "的想"),  // de5 xiang3（词典原读 di4 xiang3）
        Rule("地笑", "的笑"),  // de5 xiao4（词典原读 di4 xiao4）
        Rule("地哭", "的哭"),  // de5 ku1（词典原读 di4 ku1）
        Rule("地问", "的问"),  // de5 wen4（词典原读 di4 wen4）
        Rule("受得了", "受的瞭"),  // shou4 de5 liao3（词典原读 shou4 de2 le5）
        Rule("重新来", "虫新来"),  // chong2 xin1 lai2（词典原读 zhong4 xin1 lai2）
        Rule("多重", "多虫"),  // duo1 chong2（词典原读 duo1 zhong4）
        Rule("长辈", "肠辈"),  // chang2 bei4（词典原读 zhang3 bei4）
        Rule("一行字", "一航字"),  // yi1 hang2 zi4（词典原读 yi1 xing2 zi4）
        Rule("数一数", "属一属"),  // shu3 yi1 shu3（词典原读 shu4 yi1 shu4）
        Rule("数不过来", "属不过来"),  // shu3 bu4 guo4 lai2（词典原读 shu4 bu4 guo4 lai2）
        Rule("数不胜数", "属不胜数"),  // shu3 bu4 sheng4 shu4（词典原读 shu3 bu2 sheng4 shu3）
        Rule("屈指可数", "屈指可属"),  // qu1 zhi3 ke3 shu3（词典原读 qu1 zhi2 ke2 shu3）
        Rule("睡一觉", "睡一教"),  // shui4 yi1 jiao4（词典原读 shui4 yi1 jue2）
        Rule("睡个好觉", "睡个好教"),  // shui4 ge4 hao3 jiao4（词典原读 shui4 ge4 hao3 jue2）
        Rule("便便", "骈骈"),  // pian2 pian2（词典原读 bian4 bian4）
        Rule("菲薄", "菲伯"),  // fei1 bo2（词典原读 fei3 bo2）
        Rule("剥橘子", "包橘子"),  // bao1 ju2 zi5（词典原读 bo1 ju2 zi5）
        Rule("剥开", "包开"),  // bao1 kai1（词典原读 bo1 kai1）
        Rule("剥掉", "包掉"),  // bao1 diao4（词典原读 bo1 diao4）
        Rule("剥玉米", "包玉米"),  // bao1 yu4 mi3（词典原读 bo1 yu4 mi3）
        Rule("生剥", "生包"),  // sheng1 bao1（词典原读 sheng1 bo1）
        Rule("流了点血", "流了点写"),  // liu2 le5 dian3 xie3（词典原读 liu2 le5 dian3 xue4）
        Rule("四舍五入", "四射五入"),  // si4 she4 wu3 ru4（词典原读 si4 she3 wu3 ru4）
        Rule("牛舍", "牛射"),  // niu2 she4（词典原读 niu2 she3）
        Rule("朝鲜", "朝险"),  // chao2 xian3（词典原读 chao2 xian1）
        Rule("倒车", "导车"),  // dao3 che1（词典原读 dao4 che1）
        // 倒：竖立的东西躺下来 = dao3（摔/跌/扳倒在词典里有，这些常用词没有，逐字回退成 倒 dao4；用户 12-20 反馈「推倒」）
        Rule("推倒", "推岛"), Rule("打倒", "打岛"), Rule("撞倒", "撞岛"), Rule("弄倒", "弄岛"),
        Rule("绊倒", "绊岛"), Rule("翻倒", "翻岛"), Rule("晕倒", "晕岛"), Rule("压倒", "压岛"),
        Rule("颠倒", "颠岛"), Rule("倒下", "岛下"),  // 全部 dao3；「倒水/倒是/倒掉/倒贴」保持 dao4
        Rule("背包客", "悲包客"),  // bei1 bao1 ke4（词典原读 bei4 bao1 ke4）
        Rule("处理", "楚理"),  // chu3 li3（词典原读 chu2 li3）
        Rule("处女", "楚女"),  // chu3 nv3（词典原读 chu2 nv3）
        Rule("稳当", "稳荡"),  // wen3 dang4（词典原读 wen3 dang1）
        Rule("卷子", "倦子"),  // juan4 zi5（词典原读 juan3 zi5）
        Rule("和药", "活药"),  // huo2 yao4（词典原读 huo4 yao4）
        Rule("和牌", "糊牌"),  // hu2 pai2（词典原读 he2 pai2）
        Rule("看孩子", "刊孩子"),  // kan1 hai2 zi5（词典原读 kan4 hai2 zi5）
        Rule("间距", "见距"),  // jian4 ju4（词典原读 jian1 ju4）
        Rule("给养", "己养"),  // ji3 yang3（词典原读 ji2 yang3）
        Rule("给水", "己水"),  // ji3 shui3（词典原读 ji2 shui3）
        Rule("时差", "时叉"),  // shi2 cha1（词典原读 shi2 cha4）
        Rule("缘分", "缘份"),  // yuan2 fen4（词典原读 yuan2 fen1）
        Rule("福分", "福份"),  // fu2 fen4（词典原读 fu2 fen1）
        Rule("情分", "情份"),  // qing2 fen4（词典原读 qing2 fen1）
        Rule("猪圈", "猪倦"),  // zhu1 juan4（词典原读 zhu1 quan1）
        Rule("圈起来", "捐起来"),  // juan1 qi3 lai2（词典原读 quan1 qi3 lai2）
        Rule("圈养", "捐养"),  // juan1 yang3（词典原读 quan1 yang3）
        Rule("圈地", "捐地"),  // juan1 di4（词典原读 quan1 di4）
        Rule("圈住", "捐住"),  // juan1 zhu4（词典原读 quan1 zhu4）
        Rule("直奔", "直笨"),  // zhi2 ben4（词典原读 zhi2 ben1）
        Rule("缝了", "逢了"),  // feng2 le5（词典原读 feng4 le5）
        Rule("缝缝补补", "逢逢补补"),  // feng2 feng2 bu3 bu3（词典原读 feng4 feng4 bu3 bu3）
        Rule("笼统", "拢统"),  // long3 tong3（词典原读 long2 tong3）
        Rule("请帖", "请铁"),  // qing3 tie3（词典原读 qing2 tie3）
        Rule("穿着", "穿卓"),  // chuan1 zhuo2（词典原读 chuan1 zhe5）
        Rule("着实", "卓实"),  // zhuo2 shi2（词典原读 zhe5 shi2）
        Rule("单县", "善县"),  // shan4 xian4（词典原读 dan1 xian4）
        Rule("单雄信", "善雄信"),  // shan4 xiong2 xin4（词典原读 dan1 xiong2 xin4）
        Rule("仇英", "求英"),  // qiu2 ying1（词典原读 chou2 ying1）
        Rule("蒙古", "猛古"),  // meng3 gu3（词典原读 meng2 gu3）
        Rule("膈应", "各硬"),  // ge4 ying（词典单字 膈 ge2 应 ying1；用户真机反馈）
        Rule("转转", "赚赚"), Rule("转一圈", "赚一圈"), Rule("转了一圈", "赚了一圈"), Rule("转两圈", "赚两圈"), Rule("转了几圈", "赚了几圈"),  // zhuan4（词典原读 zhuan3；用户真机反馈「去市场转转」）
        Rule("倒是", "道是"),  // dao4 shi4（词典原读 dao3 shi4）
        Rule("用处", "用楚"),  // yong4 chu4（词典原读 yong4 chu3）
        Rule("卷帘", "捐帘"),  // juan3 lian2（词典原读 juan4 lian2）
    )

    private const val CJK = "[\\u4e00-\\u9fa5]"

    /** 上下文规则（2026-12-20 第二版，用户举的例子：晒干了 gān / 干了件事 gàn / 水干了 gān / 谁干了 gàn）：
     *  词典里单字「干」只有 gàn 一种读法，跨词搭配没有词条就按单字拼，所以靠前后字判断；顺序 = 先判 gān 搭配，再判 gàn 搭配 */
    /** 「干」gān/gàn 三段消歧（2026-12-24 V6）：sherpa 词典里单字「干」只有 gàn；顺序固定为「白名单词 → 上下文正则 → 词表补丁」，不可重排。
     *  离线评测主集 210/210、泛化集 53/55、盲测 32/34。 */
    private val GAN_W_FIRST: List<Rule> = listOf(
        Rule("不干不净", "不甘不净"), Rule("不干胶", "不甘胶"), Rule("不干系", "不甘系"), Rule("果干", "果甘"),  // 「包干」读 bāo gān（词典已对），不列：列了会把「一包干粮」改成 gàn
        Rule("工地干", "工地赣"), Rule("麻利地干", "麻利地赣"), Rule("轻松地干", "轻松地赣"), Rule("麻溜地干", "麻溜地赣")
    )

    private val GAN_BUILTIN: List<Rule> = listOf(
        Rule("干燥", "甘燥"), Rule("干枯", "甘枯"), Rule("干旱", "甘旱"), Rule("干涸", "甘涸"), Rule("干涩", "甘涩"),
        Rule("干瘪", "甘瘪"), Rule("干柴", "甘柴"), Rule("干粮", "甘粮"), Rule("干货", "甘货"), Rule("干洗", "甘洗"),
        Rule("风干", "风甘"), Rule("晾干", "晾甘"), Rule("晒干", "晒甘"), Rule("烘干", "烘甘"), Rule("干杯", "甘杯"),
        Rule("干酪", "甘酪"), Rule("干贝", "甘贝"), Rule("干红", "甘红"), Rule("干白", "甘白")
    )

    private val GAN_W_LAST: List<Rule> = listOf(
        Rule("鱼干", "鱼甘"), Rule("肉干", "肉甘"), Rule("笋干", "笋甘"), Rule("菜干", "菜甘"), Rule("薯干", "薯甘"),
        Rule("葡萄干", "葡萄甘"), Rule("干妈", "甘妈"), Rule("干爹", "甘爹"), Rule("干亲", "甘亲"), Rule("干热", "甘热"),
        Rule("干制", "甘制"), Rule("干海参", "甘海参"), Rule("干鲍鱼", "甘鲍鱼"), Rule("干香菇", "甘香菇"), Rule("干木耳", "甘木耳"),
        Rule("干鱿鱼", "甘鱿鱼"), Rule("干辣椒", "甘辣椒"), Rule("干腐竹", "甘腐竹"), Rule("干豆角", "甘豆角"), Rule("干茄子", "甘茄子"),
        Rule("干虾仁", "甘虾仁"), Rule("干丝", "甘丝"), Rule("干拌面", "甘拌面"), Rule("干豆腐", "甘豆腐"), Rule("干桂圆", "甘桂圆"),
        Rule("干红枣", "甘红枣"), Rule("干冰", "甘冰"), Rule("干巴", "甘巴"), Rule("干结", "甘结"), Rule("干嚎", "甘嚎"),
        Rule("未干", "未甘"), Rule("干毛巾", "甘毛巾"), Rule("干衣服", "甘衣服"), Rule("干袜子", "甘袜子"), Rule("干面条", "甘面条"),
        Rule("干抹布", "甘抹布"), Rule("嗓子干", "嗓子甘"), Rule("口干", "口甘"), Rule("点干的", "点甘的"), Rule("干燥", "甘燥"),
        Rule("干枯", "甘枯"), Rule("干旱", "甘旱"), Rule("干涸", "甘涸"), Rule("干涩", "甘涩"), Rule("干瘪", "甘瘪"),
        Rule("干柴", "甘柴"), Rule("干粮", "甘粮"), Rule("干货", "甘货"), Rule("干洗", "甘洗"), Rule("风干", "风甘"),
        Rule("晾干", "晾甘"), Rule("晒干", "晒甘"), Rule("烘干", "烘甘"), Rule("干杯", "甘杯"), Rule("干酪", "甘酪"),
        Rule("干贝", "甘贝"), Rule("干红", "甘红"), Rule("干白", "甘白")
    )

    private val GAN_CONTEXT: List<Pair<Regex, String>> = listOf(
        Regex("(?<=[晒晾烘烤蒸煮烧擦拧吹风抹揩沥干阴冻焐])干") to "甘",
        Regex("(地面|地板|水泥地|土地|田地|路面|墙面|衣服)干(?=了|透|的|得)") to "$1甘",
        Regex("(地面|地板|路面|泥土|衣服|衣裳|水|汗|土)没干") to "$1没甘",
        Regex("(?<=[水汗泪布衣嘴碗锅柴粮果菜茶墨血迹杯澡盘池河井田路叶纸泥沙盐糖米饭菜汤药酒油巾漆土裳])干(?=了|透|的|得)") to "甘",
        Regex("(?<=子)干(?=了(?=$|[，。！？、,.!?; ])|透)") to "甘",
        Regex("(?<=地)干(?=了(?=$|[，。！？、,.!?; ]))|(?<=地)干(?=透)") to "甘",
        Regex("(?<!顺)(?<!亲)手干(?=了|透|的|得)") to "甘",
        Regex("干(?=得掉|得起皮|得开裂|得发硬|得裂)") to "甘",
        Regex("干(?=透)") to "甘",
        Regex("(早就|早已)干(?=了?(啦|了)?(?=$|[，。！？、,.!?;]))") to "\$1甘",
        Regex("([晒晾烘烤压吹拧][^，。]{0,8})干(?=$|[，。！？、,.!?;])") to "\$1甘",
        Regex("干(?=净|裂|枯|涸|旱|涩|瘪|柴|粮|货|洗|酪|贝|红|草|花|姜|笋|菜|粉|面|松|爽|脆|巴巴|热|冰|结|制|挂面)") to "甘",
        Regex("(还没|尚未|未曾)干(?=透|$|[，。！？、；：,.!?; ]|呢|吧|嘛)") to "$1甘",
        Regex("(?<=[你我他她它谁咱])干(?=的|了|过|不|得|成|完)") to "赣",
        Regex("干(?=了[件一个点些半多几这那啥什好两整三四五六七八九十百千万很不少嘛吗呢吧0-9A-Za-z]|[点活事劲嘛吗部完掉仗架票]|起来|下去|到底|革命|事业|工作|生意|多久|过)") to "赣",
        Regex("(?<=[不没别])干(?=活|事|得|完|过|了|点|到|下|起|出|成|好|坏|久|动|钱|这|那|啥|什|吗|嘛|呢|吧|[0-9A-Za-z])") to "赣",
        Regex("(?<=[不没别])干$") to "赣",
        Regex("(?<=昨天|今天|明天|前天|后天|今晚|昨晚|今早|早上|晚上|白天|夜里|刚才|刚刚|现在|平时|平常|周末|整天|一天|成天|常年|上周|今年|去年)干(?=了|过|着|完|得|点|下|起|到|出|一|二|两|三|四|五|六|七|八|九|十|百|几|活|事|啥|什|这|那|[0-9])") to "赣",
        Regex("一干(?=就|是|了|下|到|起|十|三|五|两|几|这|那)") to "一赣",
        Regex("(?<=[能肯实苦蛮盲死硬巧大大小])干") to "赣"
    )
    private val CONTEXT: List<Pair<Regex, String>> = listOf(
        // 动词 + 干 → gān（晒干、晾干、烘干、吹干、拧干…）
        // 名词 + 干了/干透/干的 → gān（水干了、汗干了、衣服干了）
        // 干 + 形容词/名词 → gān（干净、干裂、干枯…）；放在「不干」之前，否则「不干净」会变 gàn
        // 干 + 了 + 量词 / 动名词 → gàn（干了件事、干了点活、干了些…、干活、干事、干劲、干嘛、干部、干得、干完、干掉…）
        // 代词 + 干 + 的/了/过/不/得/成/完 → gàn（谁干了、我干的、他不干）
        // 能干/肯干/实干/苦干/蛮干；不干/没干/别干 → gàn
        // 「地」+ 动词 → 轻声 de（说道地看着他笑）；词典单字「地」只有 dì
        Regex("($CJK)地(?=说|看|想|笑|哭|问|走|听|读|写|唱|站|坐|等|望|讲|聊|叹|喊|叫|回|躺|睡|摇头|点头|拍|指|盯|瞧)") to "$1的",
        // 教 + 人/事 → jiāo（教我、教课、教唱歌）；请教/指教/家教/宗教 仍是 jiào
        Regex("(?<![请指领身言家宗佛道基])教(?=[你我他她大家课唱画做打写读念认算煮绣钓])") to "交",
        // 动词 + 中 → zhòng（选中、猜中、击中、看中）；中 + 了/奖/毒/标/招/计 → zhòng（用户真机反馈「被选中了」读成一声）
        Regex("(?<=[选猜击射投考])中") to "众",
        Regex("看中(?![间午级心部文年国])") to "看众",
        Regex("中(?=了|奖|毒|标|招|计|圈套|埋伏|风|暑|弹|意)") to "众",
    )

    /** 语法规照：副词「地」→「的」。ABAB（一步一步地）、AA（慢慢地、高高兴兴地）、常用副词白名单 */
    private val ADVERB_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("($CJK)($CJK)\\1\\2地") to "$1$2$1$2的",
        Regex("($CJK)\\1地") to "$1$1的",
        Regex("(认真|仔细|飞快|温柔|平静|自然|顺手|习惯性|习惯|下意识|本能|特别|格外|悄然|坦然|淡然|安然|毅然|蓦然|不停|不断|随意|故意|特意|有意|无意|轻轻|慢慢|静静|渐渐|深深|默默|偷偷|狠狠|大大|远远|久久|好好|淡淡|缓缓|微微|紧紧|稍稍|略微|尽量|专心|专注|情不自禁|不由自主|一丝不苟|不紧不慢)地") to "$1的",
    )

    /** 语法规照：补语「得」→「的」（跑得快、觉得、记得、显得）；动词白名单后接汉字才算 */
    private val COMPLEMENT_DE: Pair<Regex, String> =
        Regex("([跑走做写唱跳玩吃睡过活觉懂晓显值认记气急累忙闲坐站躺拿提举抬飞转卖买读学舍来省免使落剩])得(?=$CJK|[，。！？、；：,.!?;:]|$)") to "$1的"

    /** 读法规则版本：改动任何规则（词级 / 上下文 / 副词 / SpokenText 文本归一）必须 +1；播放服务启动时据此作废旧音频缓存（PRD 缓存键含 pronunciationVersion）。
     *  5：2026-12-22 第六轮审计，加入 SpokenText（数字/字母/Markdown/emoji 归一），之前合成的音频里数字是无声消失的 */
    const val VERSION = 6

    /** 内置规则条数（设置页展示用） */
    val builtinCount: Int get() = BUILTIN_WORDS.size + GAN_W_FIRST.size + GAN_W_LAST.size + GAN_CONTEXT.size + CONTEXT.size + ADVERB_PATTERNS.size + 1

    /**
     * 送 TTS 前的处理。enabled=false 只跳过内置规则，用户规则始终生效（用户加的规则是明确的意图）。
     * 用户规则先执行，所以能覆盖内置规则（用户把「干燥」定成「干噪」，内置的「甘燥」就不再插手）。
     */
    fun apply(text: String, enabled: Boolean = true, userRules: List<Rule> = emptyList()): String {
        if (text.isBlank()) return text
        var out = text
        for (r in userRules) if (out.contains(r.from)) out = out.replace(r.from, r.to)
        if (enabled) {
            for (r in GAN_W_FIRST) if (out.contains(r.from)) out = out.replace(r.from, r.to)
            for ((re, rep) in GAN_CONTEXT) out = out.replace(re, rep)
            for (r in GAN_W_LAST) if (out.contains(r.from)) out = out.replace(r.from, r.to)
            for ((re, rep) in CONTEXT) out = out.replace(re, rep)
            for (r in BUILTIN_WORDS) if (out.contains(r.from)) out = out.replace(r.from, r.to)
            for ((re, rep) in ADVERB_PATTERNS) out = out.replace(re, rep)
            out = out.replace(COMPLEMENT_DE.first, COMPLEMENT_DE.second)
        }
        return out
    }
}

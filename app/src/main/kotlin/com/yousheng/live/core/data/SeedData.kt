package com.yousheng.live.core.data

import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialSegment
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentKind

/**
 * 示例内容包（2026-12-20 起不再随包自动种入，ADR 0019）。
 * 新用户首次引导时由 AI 按主播档案生成栏目/方案/素材；没配 AI 或想先听听的用户可以在
 * 素材库 / 方案页空态、引导最后一步选择「导入示例内容包」。内容只用公版原文（唐诗宋词、成语典故、
 * 民间谜语）与本项目自写的通用短文，不含任何行业（原「葫芦文化 / 工艺知识 / 作品故事」已删除）。
 * 栏目 id 沿用历史值（craft 现在是「生活小知识」），老库升级时按 id 对账。
 */
object SeedData {

    data class Cat(val id: String, val name: String, val description: String, val cooldownDays: Int = 7, val sortOrder: Int = 0)

    val categories: List<com.yousheng.live.core.model.Category> = listOf(
        Cat("poetry", "诗词", "公版唐诗宋词与一句话感悟", cooldownDays = 1, sortOrder = 1),
        Cat("craft", "生活小知识", "做饭、收纳、日常的小窍门", sortOrder = 2),
        Cat("thoughts", "生活感悟", "关于慢下来、留白与日常的短文", sortOrder = 3),
        Cat("nostalgia", "怀旧故事", "旧物件与旧时光的记忆片段", sortOrder = 4),
        Cat("warm", "温暖寄语", "给直播间每一位的温暖话语", sortOrder = 5),
        Cat("jokes", "笑话", "一两分钟的家庭-friendly 小笑话", sortOrder = 6),
        Cat("riddles", "猜谜", "谜面、停顿、答案为一组", sortOrder = 7),
        Cat("dialogue", "双人对话", "主播与搭档的轻松对答", sortOrder = 8),
        Cat("aesthetics", "东方美学", "留白、器物与四季之美", sortOrder = 9),
        Cat("history", "历史典故", "成语背后的故事与道理", sortOrder = 10),
    ).map { com.yousheng.live.core.model.Category(id = it.id, name = it.name, description = it.description, cooldownDays = it.cooldownDays, sortOrder = it.sortOrder, builtin = true) }

    /** 已下线的内置栏目 id：老库里若已空（没有未删除的素材且没被方案引用）就在升级时删行 */
    val retiredCategoryIds = setOf("gourd-culture", "gourd-craft", "work-story")

    /** 解读风格默认库（用户 2026-12-19 方向调整）；首次启动种进知识库 category=style，已确认，可在知识库改/删/加 */
    val stylePresets: List<Pair<String, String>> = listOf(
        "意境漫步" to "从一句画面感最强的地方切入，慢慢展开，多留白；语速偏慢，声音压低一点，像带观众走进诗里的那个场景。",
        "生活感悟" to "把内容和普通人的工作、家庭、中年心境连起来说，真诚、不鸡汤；用自己的经历或直播间常见的小事举例，让人觉得「说的就是我」。",
        "轻松拆解" to "接地气、有梗但不油腻；用现代人的说法去讲古人的事，允许自嘲和反差，包袱前停顿一下再说。",
        "深情治愈" to "温柔、缓慢、共情为主，像深夜电台；句子短，多呼吸感，结尾留一句能让人安心的话。适合晚上和深夜。",
        "冷知识趣谈" to "从一个大家不知道的小知识切入，节奏明快，层层递进，有「原来如此」的爽感；事实要可靠，不编。",
        "从业者视角" to "以一个真正干这行的人的眼光去讲：手上的活、行业的门道、外行不知道的细节，比喻和类比自然出现，不牵强；只用主播档案里写的主题和特长，不要编造经历。",
        "人生哲理" to "讲得有点深度但不说教：先讲故事或场景，再轻轻点出感悟，最后一句留白让观众自己想。",
        "互动聊天" to "像和直播间里的朋友聊天：多提问、多邀请留言，语气词自然，段落短，随时能把话头交回给观众。",
    )

    private class M(
        val cat: String, val title: String, val text: String, val tags: String = "",
        val tone: String = "warm", val author: String? = null, val voiceHint: String? = null, val musicHint: String? = null,
        val segments: List<MaterialSegment>? = null,
    )

    private fun poem(title: String, author: String, body: String, note: String, tags: String) =
        M("poetry", title, "$title，$author。$body $note", tags = tags, tone = "calm", author = author, musicHint = "古风", segments = listOf(
            MaterialSegment(role = "host", text = "$title，$author。", pauseMs = 400),
            MaterialSegment(role = "host", text = body, pauseMs = 600),
            MaterialSegment(role = "host", text = note, pauseMs = 0),
        ))

    private fun riddle(title: String, question: String, answer: String, hint: String) = M("riddles", title, "$question 猜猜看。$answer", tags = "谜语,互动", tone = "playful", segments = listOf(
        MaterialSegment(role = "host", text = question + "猜猜看是什么？", pauseMs = 3000),
        MaterialSegment(role = "host", text = "答案是：$answer。$hint", pauseMs = 0),
    ))

    private fun dialogue(title: String, vararg lines: Pair<String, String>) = M("dialogue", title, lines.joinToString(" ") { it.second }, tags = "对话,轻松", tone = "playful", segments = lines.map { MaterialSegment(role = it.first, text = it.second, pauseMs = 300) })

    private fun story(title: String, text: String, cat: String = "history", tags: String = "典故,成语", tone: String = "calm") =
        M(cat, title, text, tags = tags, tone = tone, author = "公版典故")

    val materials: List<Material> = listOf(
        // ---------- 诗词（公版原文 + 自写一句话感悟） ----------
        poem("静夜思", "唐·李白", "床前明月光，疑是地上霜。举头望明月，低头思故乡。", "千年过去，月光还是那片月光，想家的心情也没有变。", "唐诗,思乡"),
        poem("春晓", "唐·孟浩然", "春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。", "一夜风雨，花落了多少没人去数，这大概就是春天的随意。", "唐诗,春天"),
        poem("登鹳雀楼", "唐·王之涣", "白日依山尽，黄河入海流。欲穷千里目，更上一层楼。", "想看得更远，就再往上走一层，做事也是这样。", "唐诗,励志"),
        poem("悯农", "唐·李绅", "锄禾日当午，汗滴禾下土。谁知盘中餐，粒粒皆辛苦。", "一饭一粥都来得不容易，手里的东西也一样。", "唐诗,惜物"),
        poem("咏鹅", "唐·骆宾王", "鹅，鹅，鹅，曲项向天歌。白毛浮绿水，红掌拨清波。", "七岁孩子眼里的一只鹅，也能流传一千多年。", "唐诗,童趣"),
        poem("江雪", "唐·柳宗元", "千山鸟飞绝，万径人踪灭。孤舟蓑笠翁，独钓寒江雪。", "天地都安静下来的时候，一个人也可以很从容。", "唐诗,冬日,孤独"),
        poem("相思", "唐·王维", "红豆生南国，春来发几枝。愿君多采撷，此物最相思。", "小小一颗红豆，装的是最长的牵挂。", "唐诗,思念"),
        poem("鹿柴", "唐·王维", "空山不见人，但闻人语响。返景入深林，复照青苔上。", "看不见人，只听见声音，林子的静反而更清楚了。", "唐诗,山林"),
        poem("望庐山瀑布", "唐·李白", "日照香炉生紫烟，遥看瀑布挂前川。飞流直下三千尺，疑是银河落九天。", "李白一抬头，就把一条瀑布挂到了银河上。", "唐诗,山水"),
        poem("夜宿山寺", "唐·李白", "危楼高百尺，手可摘星辰。不敢高声语，恐惊天上人。", "站得高了，连说话都会不自觉地放轻。", "唐诗,夜晚"),
        poem("小池", "宋·杨万里", "泉眼无声惜细流，树阴照水爱晴柔。小荷才露尖尖角，早有蜻蜓立上头。", "再小的水池，也有它自己的热闹。", "宋诗,夏天"),
        poem("池上", "唐·白居易", "小娃撑小艇，偷采白莲回。不解藏踪迹，浮萍一道开。", "小孩子以为自己藏得很好，其实水面早把一切都说了。", "唐诗,童趣"),
        poem("赋得古原草送别·节选", "唐·白居易", "离离原上草，一岁一枯荣。野火烧不尽，春风吹又生。", "烧掉的只是上面那部分，根一直在土里等着。", "唐诗,坚韧"),
        poem("竹里馆", "唐·王维", "独坐幽篁里，弹琴复长啸。深林人不知，明月来相照。", "一个人在竹林里弹琴，有月亮听就够了。", "唐诗,竹林"),
        poem("天净沙·秋思", "元·马致远", "枯藤老树昏鸦，小桥流水人家，古道西风瘦马。夕阳西下，断肠人在天涯。", "二十八个字，没有一个是多余的，像一幅画。", "元曲,秋天"),
        poem("如梦令", "宋·李清照", "常记溪亭日暮，沉醉不知归路。兴尽晚回舟，误入藕花深处。争渡，争渡，激起一滩鸥鹭。", "玩到忘了回家路，这种快乐今天也一样。", "宋词,夏日"),
        poem("忆江南", "唐·白居易", "江南好，风景旧曾谙。日出江花红胜火，春来江水绿如蓝。能不忆江南？", "红胜火，绿如蓝，白居易把江南的颜色记了一辈子。", "唐诗,江南"),

        // ---------- 生活小知识（通用常识，不编造具体数据） ----------
        M("craft", "烧水别急着开大火", "水快开的时候先把火调小一点，既不会扑锅，也省气。做饭这种事，很多都是早一步想到就不慌。", "厨房,小窍门", tone = "plain"),
        M("craft", "切洋葱不流泪", "切洋葱前把它放进冰箱冷藏十分钟，切的时候刺激眼睛的东西挥发得少，眼泪自然就少。一个小办法，省得一边做饭一边抹眼泪。", "厨房,小窍门", tone = "plain"),
        M("craft", "白鞋边为什么发黄", "白鞋洗完别直接晒太阳，用纸巾包住鞋边再晾，黄得慢一些。阳光晒到的胶边最容易变黄，包一层纸就挡住了。", "收纳,衣物", tone = "plain"),
        M("craft", "手机随用随充就好", "手机不必等到没电再充，随用随充对电池更友好；长时间放着不用，留一半电最合适。", "数码,常识", tone = "plain"),
        M("craft", "暖水瓶里的水垢", "暖水瓶用久了有一层白垢，倒点白醋加水泡一晚上，第二天冲干净就好。别用硬东西去刮，容易刮伤内壁。", "家居,清洁", tone = "plain"),

        // ---------- 生活感悟（原创） ----------
        M("thoughts", "慢一点，没关系", "很多人一开始想让生活慢下来，结果做着做着，又开始追求做得多、做得快。其实慢一点没关系，一个晚上只做一件小事，也是很好的一个晚上。", "慢生活,心态", tone = "warm"),
        M("thoughts", "留白的地方", "画画的人都知道，纸上要留白。日子也是，不要把每一分钟都排满，留一点什么也不做的空，才装得下新的东西。", "留白,生活", tone = "calm"),
        M("thoughts", "旧物件的温度", "家里的旧椅子、旧杯子，用久了会有一种说不出的顺手。东西用久了，就有了人的温度，这也是为什么很多人舍不得换。", "旧物,惜物", tone = "calm"),
        M("thoughts", "做完比做好更重要", "很多人卡在“要做好”上，于是一直不敢开始。其实先做一个不太好的出来，再一点点改，才是真的路。做完比做好更重要。", "开始,行动", tone = "warm"),
        M("thoughts", "一个小角落", "不必有专门的工作室，桌上一个小角落，放上一盏灯、一杯茶，坐下来就能开始。角落越小，越容易坐下来。", "日常,习惯", tone = "plain"),

        // ---------- 怀旧故事（原创） ----------
        M("nostalgia", "外婆的针线盒", "小时候外婆有一个铁皮针线盒，打开来总有一股旧布料的味道。盒子里的线轴五颜六色，但最常用的永远是那卷黑线和白线。现在看到针线盒，还是会想起那个味道。", "童年,外婆", tone = "calm"),
        M("nostalgia", "夏天的竹床", "那时候的夏天，家家户户晚上把竹床搬到院子里，大人摇着蒲扇，小孩躺着数星星。竹床睡久了，背上会印上一道一道的竹纹，第二天早上才消。", "童年,夏天", tone = "calm"),
        M("nostalgia", "第一次自己做东西", "第一次自己做出来的东西，是一只用木头削的小船，歪歪扭扭，底还不平，放进水里就往一边倒。但那只小船在窗台上放了很久，谁也不许碰。", "童年,第一次", tone = "warm"),
        M("nostalgia", "巷口的修鞋匠", "巷口以前有个修鞋匠，一个小摊，一把伞，一坐就是一天。鞋跟断了、开胶了，到他手里都是几分钟的事。现在很难再见到这样的小摊了。", "旧时光,手艺人", tone = "calm"),

        // ---------- 温暖寄语（原创） ----------
        M("warm", "晚上好", "晚上好，来到直播间的每一位。不管你今天过得怎么样，坐下来歇一会儿，手里有活儿的继续干，没有活儿的就听听。这里不着急。", "问候,晚安", tone = "warm"),
        M("warm", "给加班的你", "如果现在还在加班，记得喝一口水，肩膀放松一下。活是干不完的，但身体是自己的。做完这一件，就早点休息。", "加班,关心", tone = "warm"),
        M("warm", "给睡不着的人", "睡不着的时候，不要逼自己睡。听点轻的，让脑子慢下来，困意自己会来。今晚就让我陪你一会儿。", "失眠,晚安", tone = "calm"),
        M("warm", "周末愉快", "周末到了，放下手机，出门走走，或者就在家里做点小东西。时间是自己安排的，别让它在刷屏里悄悄溜走。", "周末,休息", tone = "bright"),

        // ---------- 笑话（原创） ----------
        M("jokes", "鹦鹉学舌", "家里养了一只鹦鹉，教会它说“你好”。有一天客人来，鹦鹉一声不吭。客人走了，它突然说：“你好。”我说你怎么现在才说，它回答：“你好。”——得，白教了。", "动物,冷笑话", tone = "playful"),
        M("jokes", "搬家", "朋友搬家，叫我帮忙抬一个箱子。我问他里面装的什么，这么沉。他说：“书，都是舍不得扔的书。”搬完我发现，他一本书都没看过，全是买回来纪念的。", "朋友,日常", tone = "playful"),
        M("jokes", "减肥计划", "决定减肥的第一天，我制定了一份详细计划，写在纸上，贴在冰箱上。写完饿了，打开冰箱吃了一块蛋糕。计划还在，蛋糕没了。", "减肥,自嘲", tone = "playful"),
        M("jokes", "方言", "北方朋友来南方，我说“你去哪儿”，他说“我出去遛弯”。我说“遛弯是什么”，他说“就是散步”。我说“那你说散步就行了”。他说“那你说去哪儿就行了”。", "方言,南北", tone = "playful"),
        M("jokes", "养花", "我养了一盆多肉，三个月浇一次水，它活得很好。后来我良心发现，一周浇一次，它没了。原来它不是需要我，是需要我别管它。", "植物,冷笑话", tone = "playful"),
        M("jokes", "记性", "我妈让我下楼买瓶醋，我答应了。到了楼下，买了酱油、纸巾、瓜子，回家才发现没买醋。我妈说：“你这记性，比你爸强一点，你爸连去都没去。”", "家庭,日常", tone = "playful"),

        // ---------- 猜谜（民间谜语，谜面+答案一组） ----------
        riddle("谜语·白胖子", "麻屋子，红帐子，里面住着个白胖子。", "花生", "麻屋子是壳，红帐子是红衣，白胖子就是花生仁。"),
        riddle("谜语·千条线", "千条线，万条线，掉到水里看不见。", "雨", "雨落进水里，一下就和水融在一起了。"),
        riddle("谜语·水中央", "一个小姑娘，坐在水中央，穿着粉红袄，模样真漂亮。", "荷花", "夏天池塘里，一朵粉红的荷花站在水中央。"),
        riddle("谜语·绿衣裳", "身穿绿衣裳，肚里水汪汪，生的子儿多，个个黑脸膛。", "西瓜", "绿皮、红瓤、黑瓜子，夏天的主角。"),
        riddle("谜语·吹泡泡", "白嫩小宝宝，洗澡吹泡泡，洗洗身体小，再洗不见了。", "肥皂", "越洗越小的，就是肥皂。"),
        riddle("谜语·四只脚", "有面没有口，有脚没有手，虽有四只脚，自己不会走。", "桌子", "有面、有脚，却一步也走不了。"),
        riddle("谜语·靠墙角", "千只脚，万只脚，站不住，靠墙角。", "扫把", "扫把的枝条像很多脚，平时就靠在墙角。"),
        riddle("谜语·摇头", "一个老头，不跑不走，请他睡觉，他就摇头。", "不倒翁", "你把它按倒，它一摇头又站起来了。"),

        // ---------- 双人对话（原创，主播与搭档） ----------
        dialogue("对答·今天聊什么",
            "主播" to "搭档，今天咱们聊点什么？",
            "搭档" to "我看大家刚进来，不如先来一个谜语热热场。",
            "主播" to "行，你来出题，我喝口水。",
            "搭档" to "好嘞，麻屋子红帐子，大家猜猜是什么？"),
        dialogue("对答·嗓子干了",
            "主播" to "搭档，我讲了一下午，嗓子有点干。",
            "搭档" to "那您歇十分钟，我来给大家讲个谜语。",
            "主播" to "你讲，我喝口水。",
            "搭档" to "千条线万条线，掉到水里看不见——大家猜猜是什么？"),
        dialogue("对答·第一次做坏了",
            "主播" to "我第一次做东西，做坏了一个，直接扔了。",
            "搭档" to "后来呢？",
            "主播" to "后来才知道，很多做坏的，改一改还能用。",
            "搭档" to "这叫化腐朽为神奇，谁都有第一次。"),

        // ---------- 东方美学（原创） ----------
        M("aesthetics", "留白", "中国画里，常常只画一叶小舟，四周全是空白。但你看久了，会觉得那空白就是水，就是雾，就是天。留白不是没画，是让你自己去画。", "留白,国画", tone = "calm"),
        M("aesthetics", "器物的分量", "一只好的茶杯，拿在手里要有分量，但又不能太沉。杯口要薄，杯壁要厚。这些东西说不清，手一摸就知道。", "器物,茶", tone = "calm"),
        M("aesthetics", "四季的颜色", "春天的绿是嫩的，夏天的绿是深的，秋天的绿里带一点黄，冬天的绿几乎是灰的。一年四季，光是一个绿，就有这么多层。", "四季,颜色", tone = "calm"),
        M("aesthetics", "竹的气节", "竹子是空的，却很硬；能弯，却不容易断。古人喜欢竹子，大概就是喜欢它这种又谦虚又有骨头的样子。", "竹,君子", tone = "calm"),
        M("aesthetics", "旧的东西", "一张用了几十年的桌子，边角磨圆了，漆掉了一半，但它的光泽是新桌子比不了的。这种光泽叫包浆，是时间给的。", "旧物,包浆", tone = "calm"),

        // ---------- 历史典故（公版成语故事） ----------
        story("守株待兔", "宋国有个农夫，看见一只兔子撞在树桩上死了，白捡了一只兔子。从此他不再种地，天天守在树桩旁等兔子。兔子再没来，地却荒了。守株待兔，说的是把偶然当成必然。"),
        story("拔苗助长", "宋国有人嫌禾苗长得慢，就把苗一棵棵往上拔高，回家还说今天帮苗长高了。儿子跑到地里一看，苗全枯了。拔苗助长，说的是急于求成反而坏事。"),
        story("掩耳盗铃", "有人想偷别人家门口的铃铛，铃铛一碰就响。他想了个办法：把自己的耳朵捂住。掩耳盗铃，骗得了自己，骗不了别人。"),
        story("刻舟求剑", "楚国人坐船过江，剑掉进水里。他在船舷上刻了个记号，说剑是从这里掉的。船靠岸后，他从记号处下水找剑，当然找不到。世界在变，记号不变，就会出问题。"),
        story("狐假虎威", "老虎抓到一只狐狸，狐狸说自己是天帝派来管百兽的，不信就跟在它后面走一趟。百兽见了都跑，老虎不知道它们怕的是自己。狐假虎威，说的是借别人的威风吓人。"),
        story("亡羊补牢", "牧羊人的羊圈破了个洞，丢了一只羊。邻居劝他修，他说羊已经丢了还修什么。第二天又丢了一只，他这才把洞补上，从此再没丢过羊。亡羊补牢，为时不晚。"),
        story("井底之蛙", "井里的青蛙对东海的鳖说，我这里快乐极了。鳖告诉它大海有多大，青蛙听了半天说不出话。井底之蛙，说的是眼界小，还以为世界就那么大。"),
        story("画蛇添足", "几个人分一壶酒，约定谁先在地上画好蛇谁喝。一人先画完，又给蛇添了四只脚。另一人说，蛇没有脚，你画的是别的东西，于是把酒喝了。画蛇添足，多此一举。"),
        story("自相矛盾", "卖矛和盾的人说，我的盾什么都刺不穿；又说我的矛什么都能刺穿。有人问：用你的矛刺你的盾呢？他答不上来。自相矛盾，说的是前后说法打架。"),
        story("滥竽充数", "齐宣王爱听三百人一起吹竽，南郭先生不会吹也混在里面。齐湣王继位后喜欢听一个一个独奏，南郭先生只好连夜跑了。滥竽充数，混得了一时，混不了一世。"),
    ).map { it.toEntity() }

    private fun M.toEntity(): Material {
        val fullText = segments?.joinToString(" ") { it.text } ?: text
        return Material(
            id = "seed-" + cat + "-" + TextNormalizer.sha256(title).take(10),
            title = title, displayText = title, speechText = fullText, categoryId = cat, tags = tags,
            origin = com.yousheng.live.core.model.MaterialOrigin.CURATED,
            author = author, sourceUrl = null, rightsStatus = if (author != null || cat == "riddles") "public-domain" else "original",
            emotion = tone, tone = tone, durationMs = TextNormalizer.estimateSpeechMs(fullText),
            voiceHint = voiceHint, musicHint = musicHint,
            normalizedHash = TextNormalizer.sha256(fullText), similaritySignature = TextNormalizer.simhash(fullText).toString(),
            createdAt = 1_700_000_000_000L + (title.hashCode().toLong() and 0xFFFFL) * 1000L,
            segmentsJson = segments?.let { PlanCodec.encodeMaterialSegments(it) },
        )
    }

    private fun seg(id: String, cat: String, count: Int, order: OrderMode = OrderMode.SMART, gap: Int = 1, music: String? = null) =
        ProgramSegment(id = id, categoryId = cat, orderMode = order, value = count, gapSeconds = gap, musicHint = music)

    private fun minutes(id: String, kind: SegmentKind, value: Int, music: String? = null) =
        ProgramSegment(id = id, kind = kind, unit = com.yousheng.live.core.model.SegmentUnit.MINUTES, value = value, musicHint = music)

    /** 四张示例方案（PRD ch.07 五种内置方案去掉行业专属的「葫芦小课堂」）；AI 编排属于阶段 03。 */
    val plans: List<ProgramPlan> = listOf(
        ProgramPlan(
            id = "plan-calm", name = "安静时光", description = "诗词、生活小知识、音乐留白、感悟，语速偏慢", speed = 0.95f,
            segmentsJson = PlanCodec.encodeSegments(listOf(seg("calm-poem", "poetry", 2, music = "古风"), seg("calm-tips", "craft", 2, gap = 2), minutes("calm-music", SegmentKind.MUSIC, 4, "古风"), seg("calm-thought", "thoughts", 2, gap = 2))),
            createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_000_000L,
        ),
        ProgramPlan(
            id = "plan-life", name = "人间烟火", description = "生活感悟、怀旧故事、轻松音乐、温暖寄语", speed = 1.0f,
            segmentsJson = PlanCodec.encodeSegments(listOf(seg("life-thought", "thoughts", 3), seg("life-story", "nostalgia", 2), minutes("life-music", SegmentKind.MUSIC, 2, "轻音乐"), seg("life-warm", "warm", 2))),
            createdAt = 1_700_000_000_100L, updatedAt = 1_700_000_000_100L,
        ),
        ProgramPlan(
            id = "plan-joy", name = "开心茶馆", description = "笑话、猜谜、双人对话、轻音乐", speed = 1.0f,
            segmentsJson = PlanCodec.encodeSegments(listOf(seg("joy-joke", "jokes", 3), seg("joy-riddle", "riddles", 2), seg("joy-dialogue", "dialogue", 1, order = OrderMode.LOOP), minutes("joy-music", SegmentKind.MUSIC, 2, "轻音乐"))),
            createdAt = 1_700_000_000_200L, updatedAt = 1_700_000_000_200L,
        ),
        ProgramPlan(
            id = "plan-guofeng", name = "国风雅集", description = "诗词、东方美学、历史典故、古风乐", speed = 0.95f,
            segmentsJson = PlanCodec.encodeSegments(listOf(seg("guofeng-poem", "poetry", 3, music = "古风"), seg("guofeng-aes", "aesthetics", 2), seg("guofeng-history", "history", 2), minutes("guofeng-music", SegmentKind.MUSIC, 3, "古风"))),
            createdAt = 1_700_000_000_300L, updatedAt = 1_700_000_000_300L,
        ),
    )

    /** 内置底乐库（Kevin MacLeod，CC BY 4.0）：曲目与署名见 BuiltinMusic */
    val music: List<com.yousheng.live.core.model.MusicAsset> = BuiltinMusic.tracks.map { it.toAsset() }

    /**
     * 导入示例内容包（栏目 + 素材 + 方案，幂等：素材/方案按 id 忽略已存在的，栏目同 id 不覆盖）。
     * 供三处调用：引导没配 AI 的最后一步、素材库空态、方案页空态。返回新导入的素材数。
     */
    suspend fun importInto(db: YouShengDatabase): Int {
        val before = db.materialDao().count()
        val existingCats = db.categoryDao().all().map { it.id }.toSet()
        // 示例素材可能在回收站里（首启清理或用户删过）：放回示例时一并恢复，而不是当成「已存在」跳过
        val trashed = materials.mapNotNull { m -> db.materialDao().byId(m.id)?.takeIf { it.deletedAt != null }?.id }
        if (trashed.isNotEmpty()) db.materialDao().restoreAll(trashed)
        db.seedDao().importSeed(
            categories.filter { it.id !in existingCats }, materials.filter { db.materialDao().byId(it.id) == null }, plans.filter { db.planDao().byId(it.id) == null },
            emptyList(), emptyList(), db.categoryDao(), db.materialDao(), db.planDao(), db.voiceProfileDao(), db.musicAssetDao(),
        )
        if (db.materialFtsDao().count() != db.materialDao().count()) MaterialRepository(db).rebuildFts()
        return db.materialDao().count() - before
    }
}

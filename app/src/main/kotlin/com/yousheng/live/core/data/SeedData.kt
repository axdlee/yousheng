package com.yousheng.live.core.data

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialSegment
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SegmentUnit

/**
 * 随包种子内容（阶段 01「初始精选可断网播放」）。
 * 原则：只用公版原文（唐诗宋词、成语典故、民间谜语）与本项目自写的原创短文；
 * 作品故事类仅为示例占位，明确标注可替换，不编造事实。阶段 02 开放导入后由用户素材替换。
 */
object SeedData {

    data class Cat(val id: String, val name: String, val description: String, val cooldownDays: Int = 7, val sortOrder: Int = 0)

    val categories: List<com.yousheng.live.core.model.Category> = listOf(
        Cat("poetry", "诗词", "公版唐诗宋词与一句话感悟", cooldownDays = 1, sortOrder = 1),
        Cat("craft", "手作知识", "打磨、上色、养护与耐心的小常识", sortOrder = 2),
        Cat("thoughts", "生活感悟", "关于慢下来、留白与日常的短文", sortOrder = 3),
        Cat("nostalgia", "怀旧故事", "旧物件与旧时光的记忆片段", sortOrder = 4),
        Cat("warm", "温暖寄语", "给直播间每一位的温暖话语", sortOrder = 5),
        Cat("jokes", "笑话", "一两分钟的家庭-friendly 小笑话", sortOrder = 6),
        Cat("riddles", "猜谜", "谜面、停顿、答案为一组", sortOrder = 7),
        Cat("dialogue", "双人对话", "主播与小葫芦的轻松对答", sortOrder = 8),
        Cat("aesthetics", "东方美学", "留白、器物与四季之美", sortOrder = 9),
        Cat("history", "历史典故", "成语背后的故事与道理", sortOrder = 10),
        Cat("gourd-culture", "葫芦文化", "葫芦的寓意与民俗", sortOrder = 11),
        Cat("gourd-craft", "工艺知识", "葫芦种植、晾晒与加工的通用知识", sortOrder = 12),
        Cat("work-story", "作品故事", "每件手作背后的故事（示例，可替换）", sortOrder = 13),
    ).map { com.yousheng.live.core.model.Category(id = it.id, name = it.name, description = it.description, cooldownDays = it.cooldownDays, sortOrder = it.sortOrder, builtin = true) }

    /** 解读风格默认库（用户 2026-12-19 方向调整）；首次启动种进知识库 category=style，已确认，可在知识库改/删/加 */
    val stylePresets: List<Pair<String, String>> = listOf(
        "意境漫步" to "从一句画面感最强的地方切入，慢慢展开，多留白；语速偏慢，声音压低一点，像带观众走进诗里的那个场景。",
        "生活感悟" to "把作品和普通人的工作、家庭、中年心境连起来说，真诚、不鸡汤；用自己的经历或直播间常见的小事举例，让人觉得「说的就是我」。",
        "轻松拆解" to "接地气、有梗但不油腻；用现代人的说法去讲古人的事，允许自嘲和反差，包袱前停顿一下再说。",
        "深情治愈" to "温柔、缓慢、共情为主，像深夜电台；句子短，多呼吸感，结尾留一句能让人安心的话。适合晚上和深夜。",
        "冷知识趣谈" to "从一个大家不知道的小知识切入，节奏明快，层层递进，有「原来如此」的爽感；事实要可靠，不编。",
        "手作人视角" to "以一个做葫芦手作的人的眼光去看作品：手上的活、材料的脾气、慢工出细活，比喻和类比自然出现，不牵强。",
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
        poem("登鹳雀楼", "唐·王之涣", "白日依山尽，黄河入海流。欲穷千里目，更上一层楼。", "想看得更远，就再往上走一层，手作也是这样。", "唐诗,励志"),
        poem("悯农", "唐·李绅", "锄禾日当午，汗滴禾下土。谁知盘中餐，粒粒皆辛苦。", "一饭一粥都来得不容易，手上的作品也一样。", "唐诗,惜物"),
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

        // ---------- 手作知识（通用常识，不编造具体数据） ----------
        M("craft", "打磨的顺序", "打磨木作或者葫芦，一般从粗目数砂纸开始，一步步换到细目数。每一道砂纸都要把上一道留下的划痕磨掉，再换下一道。跳号省时间，但成品摸上去总会有一点不顺。打磨这件事，急不来。", "打磨,木作,葫芦", tone = "plain"),
        M("craft", "上色前先试一试", "不管是在木头上还是在葫芦上，正式上色前，先在背面或者边角试一小块。同样的颜料，在不同底子上颜色会差很多。试这一小块，能省下后面很多后悔。", "上色,颜料", tone = "plain"),
        M("craft", "让胶干透", "粘东西的时候，最难的其实是等。胶没干透就搬动，看起来是粘上了，其实里面还是软的，过几天就开。宁可多等一个晚上，也别少等一个小时。", "胶水,耐心", tone = "plain"),
        M("craft", "工具要干净", "刻刀、画笔、砂纸，用完随手擦干净再收起来。工具干净，下次拿起来就能直接用；工具脏了，第一件事就是先清理，手作的兴致往往就凉在这一步。", "工具,习惯", tone = "plain"),
        M("craft", "给作品留一点余地", "做东西的时候，不要总想着做到满分。留一点不完美的地方，作品反而更耐看，也更像一个真正被人做出来的东西。机器才追求一模一样。", "心态,手作", tone = "warm"),

        // ---------- 生活感悟（原创） ----------
        M("thoughts", "慢一点，没关系", "很多人一开始做手作，是想让生活慢下来，结果做着做着，又开始追求做得多、做得快。其实慢一点没关系，一个晚上只磨一个小葫芦，也是很好的一个晚上。", "慢生活,手作", tone = "warm"),
        M("thoughts", "留白的地方", "画画的人都知道，纸上要留白。日子也是，不要把每一分钟都排满，留一点什么也不做的空，才装得下新的东西。", "留白,生活", tone = "calm"),
        M("thoughts", "旧物件的温度", "家里的旧椅子、旧杯子，用久了会有一种说不出的顺手。东西用久了，就有了人的温度，这也是为什么很多人舍不得换。", "旧物,惜物", tone = "calm"),
        M("thoughts", "做完比做好更重要", "很多人卡在“要做好”上，于是一直不敢开始。其实先做一个不太好的出来，再一点点改，才是真的路。做完比做好更重要。", "开始,行动", tone = "warm"),
        M("thoughts", "一个小角落", "不必有专门的工作室，桌上一个小角落，放上一盏灯、一把刀、一块布，坐下来就能开始。角落越小，越容易坐下来。", "工作台,日常", tone = "plain"),

        // ---------- 怀旧故事（原创） ----------
        M("nostalgia", "外婆的针线盒", "小时候外婆有一个铁皮针线盒，打开来总有一股旧布料的味道。盒子里的线轴五颜六色，但最常用的永远是那卷黑线和白线。现在看到针线盒，还是会想起那个味道。", "童年,外婆", tone = "calm"),
        M("nostalgia", "夏天的竹床", "那时候的夏天，家家户户晚上把竹床搬到院子里，大人摇着蒲扇，小孩躺着数星星。竹床睡久了，背上会印上一道一道的竹纹，第二天早上才消。", "童年,夏天", tone = "calm"),
        M("nostalgia", "第一次自己做东西", "第一次自己做出来的东西，是一只用木头削的小船，歪歪扭扭，底还不平，放进水里就往一边倒。但那只小船在窗台上放了很久，谁也不许碰。", "童年,第一次", tone = "warm"),
        M("nostalgia", "巷口的修鞋匠", "巷口以前有个修鞋匠，一个小摊，一把伞，一坐就是一天。鞋跟断了、开胶了，到他手里都是几分钟的事。现在很难再见到这样的小摊了。", "旧时光,手艺人", tone = "calm"),

        // ---------- 温暖寄语（原创） ----------
        M("warm", "晚上好", "晚上好，来到小筑的每一位。不管你今天过得怎么样，坐下来歇一会儿，手里有活儿的继续干，没有活儿的就听听。这里不着急。", "问候,晚安", tone = "warm"),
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

        // ---------- 双人对话（原创） ----------
        dialogue("茶馆·今天做什么",
            "主播" to "小葫芦，今天咱们做点什么？",
            "小葫芦" to "我看您桌子上有半个葫芦，不如就磨它。",
            "主播" to "行，那边角先打磨，你来帮我换砂纸。",
            "小葫芦" to "好嘞，粗的换细的，细的换更细的，今晚就交给它了。"),
        dialogue("茶馆·手酸了",
            "主播" to "小葫芦，我手酸了，刻了一下午。",
            "小葫芦" to "那您歇十分钟，我来给大家讲个谜语。",
            "主播" to "你讲，我喝口水。",
            "小葫芦" to "千条线万条线，掉到水里看不见——大家猜猜是什么？"),
        dialogue("茶馆·第一次做坏了",
            "主播" to "我第一次做葫芦，刻穿了一个洞。",
            "小葫芦" to "后来呢？",
            "主播" to "后来我把那个洞做成了一个小口，当笔筒用了。",
            "小葫芦" to "这叫化腐朽为神奇，手作人的基本操作。"),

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

        // ---------- 葫芦文化（公版民俗常识） ----------
        M("gourd-culture", "福禄谐音", "葫芦的“葫”和“福”音近，“芦”和“禄”音近，所以民间常把葫芦当作福禄的象征，挂在门口或者摆在桌上，图个吉利。", "葫芦,寓意", tone = "plain"),
        M("gourd-culture", "悬壶济世", "古时候行医的人常背一个葫芦装药，“悬壶济世”说的就是医生。葫芦口小肚大，装东西方便，也成了医药的代名词。", "葫芦,典故,医药", tone = "plain"),
        M("gourd-culture", "八仙的葫芦", "八仙里的铁拐李，背着一个大葫芦。民间故事里，这个葫芦能装酒，也能装药，还能救人。葫芦在传统形象里，常常和仙道连在一起。", "葫芦,八仙,民俗", tone = "plain"),

        // ---------- 工艺知识（通用知识） ----------
        M("gourd-craft", "去皮", "葫芦摘下来之后，表面有一层青皮。要把外皮刮掉，里面才不容易发霉，颜色也更均匀。去皮要趁新鲜，干了就难刮了。", "葫芦,去皮", tone = "plain"),
        M("gourd-craft", "晾晒", "刮好皮的葫芦要放在通风的地方慢慢阴干，不要暴晒。晒得太急，表皮会裂，颜色也会发黑。晾上几个月，等它彻底干透，敲起来声音清脆，就可以动手了。", "葫芦,晾晒", tone = "plain"),
        M("gourd-craft", "开口与封口", "做葫芦笔筒或者容器，开口要慢，用小刀一点一点扩，不要一刀到位。用完的葫芦口可以加个木塞，既防尘，也好看。", "葫芦,开口", tone = "plain"),

        // ---------- 作品故事（示例占位，明确标注可替换） ----------
        M("work-story", "示例·第一只葫芦笔筒", "这是一段示例作品故事，可以在素材页替换成你自己的。第一只葫芦笔筒做得很粗糙，口开歪了，但它一直在桌上，装着最常用的几支笔。", "示例,葫芦", tone = "warm"),
        M("work-story", "示例·给女儿的小木船", "这是一段示例作品故事，可以在素材页替换成你自己的。一只小木船磨了三个晚上，最后船底还是不平，放在水里会打转，但它被放在窗台上很久。", "示例,木作", tone = "warm"),
    ).map { it.toEntity() }

    private fun M.toEntity(): Material {
        val fullText = segments?.joinToString(" ") { it.text } ?: text
        return Material(
            id = "seed-" + cat + "-" + TextNormalizer.sha256(title).take(10),
            title = title, displayText = title, speechText = fullText, categoryId = cat, tags = tags,
            origin = if (cat == "poetry" || cat == "history" || cat == "riddles" || cat == "gourd-culture") com.yousheng.live.core.model.MaterialOrigin.CURATED else com.yousheng.live.core.model.MaterialOrigin.CURATED,
            author = author, sourceUrl = null, rightsStatus = if (author != null || cat == "riddles" || cat == "gourd-culture") "public-domain" else "original",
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
        ProgramSegment(id = id, kind = kind, unit = SegmentUnit.MINUTES, value = value, musicHint = music)

    /** PRD ch.07 五种内置方案；AI 智能编排属于阶段 03。 */
    val plans: List<ProgramPlan> = listOf(
        ProgramPlan(
            id = "plan-calm", name = "静享手作", description = "古诗、手作知识、音乐留白、感悟，语速偏慢", speed = 0.95f,
            segmentsJson = PlanCodec.encodeSegments(listOf(seg("calm-poem", "poetry", 2, music = "古风"), seg("calm-craft", "craft", 2, gap = 2), minutes("calm-music", SegmentKind.MUSIC, 4, "古风"), seg("calm-thought", "thoughts", 2, gap = 2))),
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
        ProgramPlan(
            id = "plan-gourd", name = "葫芦小课堂", description = "葫芦文化、工艺知识、作品故事、留白", speed = 1.0f,
            segmentsJson = PlanCodec.encodeSegments(listOf(seg("gourd-culture", "gourd-culture", 3), seg("gourd-craft", "gourd-craft", 3), seg("gourd-work", "work-story", 1), minutes("groud-silence", SegmentKind.SILENCE, 2))),
            createdAt = 1_700_000_000_400L, updatedAt = 1_700_000_000_400L,
        ),
    )

    val music: List<com.yousheng.live.core.model.MusicAsset> = listOf(
        com.yousheng.live.core.model.MusicAsset(id = "music-bed-probe", title = "小筑底乐", category = "轻音乐", path = "asset:///probe/music_bed.mp3", durationMs = 60_000L, builtin = true),
    )
}

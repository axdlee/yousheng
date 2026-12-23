package com.yousheng.live.engine.tts

import java.math.BigDecimal
import java.util.Locale

/**
 * MOSS-TTS-Nano 的数字读法归一（只给 MOSS 用，2026-12-23）。
 * 官方管线（OpenMOSS/MOSS-TTS-Nano 的 text_normalization_pipeline.py）默认在分词前跑 WeTextProcessing 做语义展开；
 * 我们此前只做了 [SpokenText.clean]，而官方 BPE 分词器会把 1234 切成 [12,3,4]、2024年 切成 [202,4,年]，模型容易顺着碎片逐位念。
 * 与 [SpokenText.localize] 分开的原因：localize 面向无英文能力的词典引擎，会把英文词翻成中文谐音、丢掉 >8 字母单词；
 * MOSS 是多语种模型，这里只展开数字与单位，英文单词/字母原样保留给模型读，纯英文句（无汉字但有字母）整体不动。
 * 改 [normalize] 任何规则必须 [VERSION] +1（缓存签名只对 MOSS 引擎行带它，只作废 MOSS 的缓存）。
 */
object NumberSpeech {
    const val VERSION = 1

    private val DIGITS = "零一二三四五六七八九"
    private val CJK = Regex("[\\u3400-\\u9FFF]")
    private val HAS_LATIN = Regex("[A-Za-z]")
    private val SPACES = Regex("[ \\t\\u3000]{2,}")

    // 占位符用中文数字作键（绝不含 ASCII 数字或拉丁字母，后续任何数字/英文正则都碰不到它），最后查表原样恢复
    private val PLACEHOLDER = Regex("\\uE000([零一二三四五六七八九十百千]+)\\uE001")

    private class Vault {
        private val back = HashMap<String, String>()
        private var seq = 0L
        fun put(s: String): String {
            val key = cn(seq++)
            back[key] = s
            return "\uE000" + key + "\uE001"
        }
        fun restore(text: String): String =
            if (back.isEmpty()) text else PLACEHOLDER.replace(text) { m -> back[m.groupValues[1]] ?: m.value }
    }

    // ---- 阶段 A（保护英文字母前） ----
    private val NUM_DASH = Regex("(?<=\\d)\\s*[—–―]{1,2}\\s*(?=\\d)")
    private val UNIT_PER = Regex("(元|块|角|克|千克|公斤|斤|米|公里|千米)\\s*[/／]\\s*(斤|公斤|千克|克|个|件|次|张|本|米|公里|人|天|月|年)")
    private val SPEED_UNIT = Regex("(?<=\\d)\\s*(km/h|m/s)(?![A-Za-z])", RegexOption.IGNORE_CASE)
    private val THOUSANDS = Regex("(?<![\\d.])\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?(?!\\d)")
    private val ID_CARD = Regex("(?<!\\d)(\\d{17})([\\dXx])(?!\\d)")
    private val NEG_TEMP = Regex("零下\\s*[+-]?(\\d+(?:\\.\\d+)?)\\s*(℃|°C|°c|度)?")
    private val AREA_VOL = Regex("([+-]?\\d+(?:\\.\\d+)?)\\s*(km²|m²|cm²|mm²|km2|m2|cm2|mm2|km³|m³|cm³|mm³|km3|m3|cm3|mm3)(?![\\dA-Za-z])", RegexOption.IGNORE_CASE)
    private val AREA_VOL_UNITS = mapOf(
        "km²" to "平方千米", "m²" to "平方米", "cm²" to "平方厘米", "mm²" to "平方毫米",
        "km2" to "平方千米", "m2" to "平方米", "cm2" to "平方厘米", "mm2" to "平方毫米",
        "km³" to "立方千米", "m³" to "立方米", "cm³" to "立方厘米", "mm³" to "立方毫米",
        "km3" to "立方千米", "m3" to "立方米", "cm3" to "立方厘米", "mm3" to "立方毫米",
    )
    private val TEMP_C = Regex("([+-]?\\d+(?:\\.\\d+)?)\\s*(?:℃|°C|°c)")
    private val W_AS_WAN_CTX = Regex("(月薪|年薪|工资|底薪|存款|预算|身价|粉丝|阅读|播放|销量)\\s*(\\d+(?:\\.\\d+)?)\\s*W")
    private val W_AS_WAN = Regex("(?<![\\d.])(\\d+0|[1-9])\\s*W(?=[+万]|[人元块粉]|$|[\\s，。！？,.!?])")
    private val UNIT = Regex("([+-]?\\d+(?:\\.\\d+)?)\\s*(kwh|kWh|KWH|kw|kW|KW|wh|Wh|WH|mah|mAh|MAH|min|ghz|GHz|mhz|MHz|khz|KHz|km|KM|kg|KG|Kg|cm|mm|mg|ml|mL|ML|gb|GB|Gb|mb|MB|Mb|kb|KB|Kb|tb|TB|Tb|[mgtlGLTVWwAaHh])(?![A-Za-z级])")
    // 容量用 G/M/T 单字母最贴近日常口语（恢复占位符后原样留给模型读字母），其余用中文单位
    private val UNITS = mapOf(
        "kg" to "千克", "KG" to "千克", "Kg" to "千克", "km" to "公里", "KM" to "公里",
        "cm" to "厘米", "mm" to "毫米", "mg" to "毫克", "ml" to "毫升", "mL" to "毫升", "ML" to "毫升",
        "m" to "米", "g" to "克", "l" to "升", "L" to "升", "t" to "吨",
        "kw" to "千瓦", "kW" to "千瓦", "KW" to "千瓦", "w" to "瓦", "W" to "瓦",
        "wh" to "瓦时", "Wh" to "瓦时", "WH" to "瓦时", "kwh" to "千瓦时", "kWh" to "千瓦时", "KWH" to "千瓦时",
        "mah" to "毫安时", "mAh" to "毫安时", "MAH" to "毫安时",
        "v" to "伏", "V" to "伏", "a" to "安", "A" to "安",
        "hz" to "赫兹", "Hz" to "赫兹", "khz" to "千赫兹", "KHz" to "千赫兹",
        "mhz" to "兆赫兹", "MHz" to "兆赫兹", "ghz" to "吉赫兹", "GHz" to "吉赫兹",
        // 大写 G/M/T 在数码口语里是容量/网络单位（5G、256G、1T），不当克/米/吨，保留字母给多语种模型读
        "G" to "G", "M" to "M", "T" to "T",
        "gb" to "G", "GB" to "G", "Gb" to "G", "mb" to "M", "MB" to "M", "Mb" to "M",
        "tb" to "T", "TB" to "T", "Tb" to "T", "kb" to "K", "KB" to "K", "Kb" to "K",
        "min" to "分钟",
    )
    private val NO_PREFIX = Regex("(?<![A-Za-z])No\\.(\\d+)", RegexOption.IGNORE_CASE)
    private val LETTER_DASH_NUM = Regex("([A-Za-z]+)-(\\d+(?:\\.\\d+)?)(?![\\dA-Za-z])")
    private val LATIN_RUN = Regex("[A-Za-z]+")

    // ---- 阶段 B（英文已占位保护后） ----
    private val DATE_FULL = Regex("(?<!\\d)(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})(?:\\s*(日|号))?(?!\\d)")
    private val YEAR_ERA = Regex("(公元前|公元)\\s*(\\d{1,4})(?=年)")
    private val YEAR_MODERN = Regex("(?<!\\d)(19\\d{2}|20\\d{2})(?=年)")
    private val MONTH_DAY = Regex("(?<!\\d)(\\d{1,2})月(\\d{1,2})(日|号)?(?![\\d日号天个周年次])")
    private val WEEK = Regex("(周|星期|礼拜)\\s*([1-7])(?!\\d)")
    private val MULTI_DASH_CODE = Regex("(?<!\\d)(\\d{2,}(?:-\\d+){2,})(?!\\d)")
    private val PHONE_SEP = Regex("(?<!\\d)(1[3-9]\\d)[-\\s](\\d{4})[-\\s](\\d{4})(?!\\d)")
    private val PHONE_PLAIN = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val TEL_LANDLINE = Regex("(?<!\\d)(0\\d{2,3})\\s*-\\s*(\\d{7,8})(?!\\d)")
    private val TEL_SERVICE_DASH = Regex("(?<!\\d)([48]00\\d?)\\s*[-\\s]\\s*(\\d{3,4})\\s*[-\\s]\\s*(\\d{3,4})(?!\\d)")
    private val TEL_SERVICE_PLAIN = Regex("(?<!\\d)([48]00\\d{7})(?!\\d)")
    // 急救/报警短号只在有呼叫语境时逐位读，避免「120厘米」「110米」被当电话号码
    private val EMERGENCY_PREFIX = Regex("((?:拨打|打|呼叫|拨))\\s*(110|119|120|122|114)(?!\\d)")
    private val EMERGENCY_SUFFIX = Regex("(?<!\\d)(110|119|120|122|114)(?=急救|火警|报警|匪警|和1[12]0|与1[12]0)")
    // 123xx 政务热线、955xx/95xxx 银行客服、100xx 运营商客服；紧跟完整计量单位的当数量不逐位读
    private val SHORT_HOTLINE = Regex("(?<![\\d])(12315|12345|12306|10086|10010|10000|10001|955\\d{2}|95\\d{3}|123\\d{2})(?!(?:\\d|\\s*(?:公里|千米|厘米|毫米|米|千克|公斤|克|毫克|吨|升|毫升|平方米|平方|立方|元|块|角|分|人|个|名|台|件|次|条|只|天|年|月|日|号|岁|小时|分钟|秒|瓦|千瓦|度|伏|安|倍|折|到|至)))")
    private val KEYWORD_SERIAL = Regex("((?:手机号|手机号码|联系电话|电话号码|电话|手机|座机|尾号|编号|订单号|订单编号|快递单号|运单号|单号|序列号|身份证号|银行卡号|卡号|账号|帐号|学号|工号|车牌号|车牌|房号|门牌号|验证码|密码|邮编|邮政编码|票号|航班号|车次号|号码)\\s*(?:是|为|：|:)?\\s*)((?:\\d[\\s-]?){2,20})(?!\\d)")
    private val LONG_SERIAL = Regex("(?<!\\d)(\\d{7,})(?!\\d|\\s*(?:公里|千米|米|厘米|毫米|千克|公斤|克|吨|升|毫升|元|块|人|个|名|台|件|次|条|天|年|月|日|号|岁|小时|分钟|秒|平方米|立方米|平方千米))")
    private val ROOM_NO = Regex("(?<!\\d)(\\d{3,4})(?=室)")
    private val TIME = Regex("(?<!\\d)(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?!\\d|:)")
    private val HOUR_MIN = Regex("(?<!\\d)(\\d{1,2})时(\\d{1,2})分")
    private val IP_ADDR = Regex("(?<!\\d)((?:\\d{1,3}\\.){3}\\d{1,3})(?!\\d)")
    private val VER_DOTS = Regex("(?<![\\d.])(\\d+(?:\\.\\d+){2,3})(?![\\d.])")
    private val MONEY_YUAN = Regex("[¥￥]\\s*([+-]?\\d+(?:\\.\\d+)?)(?:\\s*[元块])?")
    private val MONEY_FOREIGN = Regex("([\\$€£])\\s*([+-]?\\d+(?:\\.\\d+)?)(?:\\s*元)?")
    private val TEMP_DEG = Regex("([+-]?\\d+(?:\\.\\d+)?)\\s*°")
    private val PERCENT = Regex("(?:百分之\\s*)?([+-]?\\d+(?:\\.\\d+)?)\\s*[%％]")
    private val PERMILLE = Regex("(?:千分之\\s*)?([+-]?\\d+(?:\\.\\d+)?)\\s*‰")
    private val DISCOUNT = Regex("([+-]?\\d+(?:\\.\\d+)?)\\s*折")
    private val WAN_PLUS = Regex("(\\d+(?:\\.\\d+)?)万\\+")
    private val WAN_YI_DEC = Regex("([+-]?\\d+(?:\\.\\d+)?)([万亿])")
    private val PLUS_METER = Regex("(\\d+(?:\\.\\d+)?)\\+(?=[个名人条次])")
    private val RATIO = Regex("(?<!\\d)(\\d+):(\\d+)(?!\\d)")
    private val FRACTION = Regex("(?<!\\d)(\\d+)\\s*/\\s*(\\d+)(?!\\d)")
    private val RANGE_UNIT = Regex("([+-]?\\d+(?:\\.\\d+)?)(万|亿|千|百|元|块|岁|度|米|公里|千克|斤|%)\\s*~\\s*([+-]?\\d+(?:\\.\\d+)?)(?:\\2)?")
    private val RANGE = Regex("([+-]?\\d+(?:\\.\\d+)?)\\s*[-~～]\\s*([+-]?\\d+(?:\\.\\d+)?)")
    private val DECIMAL = Regex("(?<![\\d.零一二三四五六七八九十百千万两点])([+-]?)(\\d*)\\.(\\d+)(?![\\d.])")
    private val ARITH_PLUS = Regex("(?<=\\d)\\s*\\+\\s*(?=\\d)")
    private val ARITH_EQ = Regex("(?<=\\d)\\s*=\\s*(?=\\d)")
    private val NEG = Regex("(?<!\\d)-(?!\\s)(?=\\d)")
    private val NUMBER = Regex("\\d+")
    private val TWO = Regex("(?<![十百千零一二三四五六七八九两第])二(?=[个位人天年种只条次岁块件句页斤元倍成折])")

    fun normalize(raw: String): String {
        var pre = NUM_DASH.replace(raw, "~")
        pre = UNIT_PER.replace(pre) { m -> m.groupValues[1] + "每" + m.groupValues[2] }
        pre = SPEED_UNIT.replace(pre) { m -> if (m.groupValues[1].lowercase(Locale.ROOT) == "km/h") "千米每小时" else "米每秒" }
        val cleaned = SpokenText.clean(pre).trim()
        if (cleaned.isEmpty()) return ""
        // 纯英文句交给模型原生英文读法；纯数字（如试听「1234」）与含汉字句按中文规则展开
        if (!CJK.containsMatchIn(cleaned) && HAS_LATIN.containsMatchIn(cleaned)) return cleaned

        var out = cleaned
        // 1. 温度「零下」先行，避免与负号叠加成「零下负五」
        out = NEG_TEMP.replace(out) { m ->
            val u = m.groupValues[2]
            val unit = when { u == "度" -> "度"; u.isNotEmpty() -> "摄氏度"; else -> "" }
            "零下" + num(m.groupValues[1]) + unit
        }
        // 带千分位逗号的必是数量（非编号），当场连读，不留给后面的长串编号逐位规则
        out = THOUSANDS.replace(out) { m -> num(m.value.replace(",", "")) }
        out = ID_CARD.replace(out) { m -> digits(m.groupValues[1]) + if (m.groupValues[2].equals("X", true)) "叉" else digits(m.groupValues[2]) }
        out = AREA_VOL.replace(out) { m -> signedNum(m.groupValues[1]) + AREA_VOL_UNITS[m.groupValues[2].lowercase(Locale.ROOT)].orEmpty() }
        out = TEMP_C.replace(out) { m -> signedNum(m.groupValues[1]) + "摄氏度" }
        // 型号 GPT-4 → GPT四、XR-2000 → XR杠二零零零；须在 UNIT 与负数规则前处理
        out = LETTER_DASH_NUM.replace(out) { m ->
            val n = m.groupValues[2]
            m.groupValues[1] + (if (n.length <= 2 && !n.contains('.')) num(n) else "杠" + digits(n))
        }
        out = NO_PREFIX.replace(out) { m -> "编号" + m.groupValues[1] }
        out = W_AS_WAN_CTX.replace(out, "$1$2万")
        out = W_AS_WAN.replace(out, "$1万")
        out = UNIT.replace(out) { m -> signedNum(m.groupValues[1]) + UNITS[m.groupValues[2]].orEmpty() }

        // 2. 保护剩余英文单词/字母串
        val vault = Vault()
        out = LATIN_RUN.replace(out) { m -> vault.put(m.value) }

        // 3. 日期、年份、星期（先日期后年份，生成中文后不再含 \\d，不会二次命中）
        out = DATE_FULL.replace(out) { m ->
            val tail = if (m.groupValues[4] == "号") "号" else "日"
            digits(m.groupValues[1]) + "年" + cn(m.groupValues[2].toLong()) + "月" + cn(m.groupValues[3].toLong()) + tail
        }
        out = YEAR_ERA.replace(out) { m -> m.groupValues[1] + digits(m.groupValues[2]) }
        out = YEAR_MODERN.replace(out) { m -> digits(m.groupValues[1]) }
        out = MONTH_DAY.replace(out) { m ->
            val tail = m.groupValues[3].ifEmpty { "日" }
            cn(m.groupValues[1].toLong()) + "月" + cn(m.groupValues[2].toLong()) + tail
        }
        out = WEEK.replace(out) { m -> m.groupValues[1] + (if (m.groupValues[2] == "7") "日" else DIGITS[m.groupValues[2][0] - '0'].toString()) }

        // 4. 电话号码与编号数字串
        out = MULTI_DASH_CODE.replace(out) { m -> digits(m.groupValues[1].replace("-", "")) }
        out = PHONE_SEP.replace(out) { m -> digits(m.groupValues[1] + m.groupValues[2] + m.groupValues[3]) }
        out = PHONE_PLAIN.replace(out) { digits(it.value) }
        out = TEL_LANDLINE.replace(out) { m -> digits(m.groupValues[1]) + digits(m.groupValues[2]) }
        out = TEL_SERVICE_DASH.replace(out) { m -> digits(m.groupValues[1] + m.groupValues[2] + m.groupValues[3]) }
        out = TEL_SERVICE_PLAIN.replace(out) { digits(it.value) }
        out = EMERGENCY_PREFIX.replace(out) { m -> m.groupValues[1] + digits(m.groupValues[2]) }
        out = EMERGENCY_SUFFIX.replace(out) { digits(it.value) }
        out = SHORT_HOTLINE.replace(out) { digits(it.value) }
        out = KEYWORD_SERIAL.replace(out) { m -> m.groupValues[1] + digits(m.groupValues[2].filter { it.isDigit() }) }
        out = LONG_SERIAL.replace(out) { m ->
            val s = m.groupValues[1]
            // 末尾零很多的整十万/百万（如 10000000）按数量读「一千万」，零散长串按编号逐位读
            if (s.takeLastWhile { it == '0' }.length >= 3) readInt(s) else digits(s)
        }
        out = ROOM_NO.replace(out) { digits(it.groupValues[1]) }

        // 5. 时间（合法 HH:mm 优先；不合法的如 25:30 留给后面的比分读「比」）
        out = TIME.replace(out) { m ->
            val h = m.groupValues[1].toInt(); val mm = m.groupValues[2].toInt(); val ss = m.groupValues[3]
            if (h > 23 || mm > 59 || (ss.isNotEmpty() && ss.toInt() > 59)) m.value
            else {
                val minPart = if (ss.isNotEmpty() && mm == 0) "" else minute(mm)
                val secPart = if (ss.isNotEmpty()) cn(ss.toLong()) + "秒" else ""
                cn(h.toLong()) + "点" + minPart + secPart
            }
        }
        out = HOUR_MIN.replace(out) { m ->
            val mm = m.groupValues[2].toInt()
            cn(m.groupValues[1].toLong()) + "时" + (if (mm < 10) "零" else "") + cn(mm.toLong()) + "分"
        }
        out = IP_ADDR.replace(out) { m ->
            val segs = m.groupValues[1].split('.')
            if (segs.all { it.toInt() <= 255 }) segs.joinToString("点") { digits(it) } else m.value
        }
        out = VER_DOTS.replace(out) { m -> m.groupValues[1].split('.').joinToString("点") { seg -> readInt(seg) } }

        // 6. 货币、温度残留、百分比/千分比、折扣
        out = MONEY_YUAN.replace(out) { m -> signedNum(m.groupValues[1]) + "元" }
        out = MONEY_FOREIGN.replace(out) { m ->
            val unit = when (m.groupValues[1]) { "\$" -> "美元"; "€" -> "欧元"; else -> "英镑" }
            signedNum(m.groupValues[2]) + unit
        }
        out = TEMP_DEG.replace(out) { m -> signedNum(m.groupValues[1]) + "度" }
        out = PERCENT.replace(out) { m -> pctWord(m.groupValues[1], "百分之") }
        out = PERMILLE.replace(out) { m -> pctWord(m.groupValues[1], "千分之") }
        out = DISCOUNT.replace(out) { m ->
            val s = m.groupValues[1]
            // 两位整数折扣按口语连读（95折→九五折、85折→八五折），一位与小数照常（5折、8.5折）
            (if (s.length == 2 && s != "10") digits(s) else signedNum(s)) + "折"
        }

        // 7. 小数万/亿按精确值展开（1.2万 → 一万二千）、万+ 与 1000+人
        out = PLUS_METER.replace(out) { m -> num(m.groupValues[1]) + "多" }

        // 8. 比分/比例、分数、数值区间（先于小数与负号）
        out = RATIO.replace(out) { m -> cn(m.groupValues[1].toLong()) + "比" + cn(m.groupValues[2].toLong()) }
        out = FRACTION.replace(out) { m ->
            val top = m.groupValues[1]; val bottom = m.groupValues[2]
            val a = top.toLong(); val b = bottom.toLong()
            when {
                top.length == 4 && bottom.length == 4 -> digits(top) + "到" + digits(bottom)
                a < b && b < 1000L -> cn(b) + "分之" + cn(a)
                else -> cn(a) + "到" + cn(b)
            }
        }
        out = RANGE_UNIT.replace(out) { m -> num(m.groupValues[1]) + m.groupValues[2] + "到" + num(m.groupValues[3]) + m.groupValues[2] }
        out = RANGE.replace(out) { m -> signedNum(m.groupValues[1]) + "到" + signedNum(m.groupValues[2]) }
        out = WAN_PLUS.replace(out) { m -> wanYi(m.groupValues[1], "万") + "加" }
        out = WAN_YI_DEC.replace(out) { m -> wanYi(m.groupValues[1], m.groupValues[2]) }
        out = DECIMAL.replace(out) { m ->
            val ip = m.groupValues[2].ifEmpty { "0" }.toLong()
            val sign = if (m.groupValues[1] == "-") "负" else ""
            sign + cn(ip) + "点" + digits(m.groupValues[3])
        }
        out = ARITH_PLUS.replace(out, "加")
        out = ARITH_EQ.replace(out, "等于")

        // 9. 剩余负号与普通数字兜底连读（超过 12 位或带前导零的 ≥3 位编号按位读）
        out = NEG.replace(out, "负")
        out = NUMBER.replace(out) { m ->
            val s = m.value
            if (s.length >= 3 && s.startsWith('0')) digits(s) else readInt(s)
        }
        out = out.replace("℃", "摄氏度").replace("%", "百分比").replace("％", "百分比").replace("‰", "千分比")
        out = TWO.replace(out, "两")
        out = vault.restore(out)
        return out.replace(SPACES, " ").trim()
    }

    private fun pctWord(s: String, head: String): String =
        if (s.startsWith("-")) "负" + head + num(s.drop(1)) else head + num(s.removePrefix("+"))

    private fun wanYi(numStr: String, unit: String): String {
        val factor = if (unit == "万") BigDecimal(10_000) else BigDecimal(100_000_000)
        val v = BigDecimal(numStr).multiply(factor).stripTrailingZeros()
        if (v.scale() <= 0) {
            val l = v.longValueExactOrNull()
            if (l != null && l >= -999_999_999_999L && l <= 999_999_999_999L) {
                return if (l < 0) "负" + cn(-l) else cn(l)
            }
        }
        return signedNum(numStr) + unit
    }

    private fun BigDecimal.longValueExactOrNull(): Long? = try { toBigIntegerExact().longValueExact() } catch (e: ArithmeticException) { null }

    private fun minute(mm: Int): String = when {
        mm == 0 -> "整"
        mm < 10 -> "零" + DIGITS[mm] + "分"
        else -> cn(mm.toLong()) + "分"
    }

    private fun signedNum(s: String): String = if (s.startsWith("-")) "负" + num(s.drop(1)) else num(s.removePrefix("+"))

    private fun num(s: String): String {
        if (s.contains('.')) {
            val parts = s.split('.')
            return readInt(parts[0]) + "点" + digits(parts[1])
        }
        return readInt(s)
    }

    private fun readInt(s: String): String =
        s.toLongOrNull()?.takeIf { it in 0..999_999_999_999L }?.let { cn(it) } ?: digits(s)

    private fun digits(s: String): String = s.map { if (it in '0'..'9') DIGITS[it - '0'] else it }.joinToString("")

    private val UNIT4 = intArrayOf(1000, 100, 10, 1)

    private fun four(x: Int): String {
        val sb = StringBuilder(); var y = x; var zero = false
        for (u in UNIT4) {
            val k = y / u; y %= u
            if (k == 0) { if (sb.isNotEmpty()) zero = true } else {
                if (zero) sb.append('零'); zero = false
                sb.append(DIGITS[k])
                if (u == 1000) sb.append('千') else if (u == 100) sb.append('百') else if (u == 10) sb.append('十')
            }
        }
        return sb.toString()
    }

    private fun cn(n: Long): String {
        if (n == 0L) return "零"
        val yi = (n / 100_000_000L).toInt(); val wan = ((n / 10_000L) % 10_000L).toInt(); val ge = (n % 10_000L).toInt()
        val parts = ArrayList<String>(3)
        if (yi > 0) parts += four(yi) + "亿"
        if (wan > 0) { if (yi > 0 && wan < 1000) parts += "零"; parts += four(wan) + "万" }
        if (ge > 0) { if ((wan > 0 && ge < 1000) || (wan == 0 && yi > 0)) parts += "零"; parts += four(ge) }
        return parts.joinToString("").let { if (it.startsWith("一十")) it.removePrefix("一") else it }
    }
}

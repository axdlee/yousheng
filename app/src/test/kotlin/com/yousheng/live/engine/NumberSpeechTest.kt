package com.yousheng.live.engine

import com.yousheng.live.engine.tts.NumberSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** MOSS 数字读法归一（NumberSpeech）的日常场景用例 */
class NumberSpeechTest {

    private fun norm(s: String) = NumberSpeech.normalize(s)

    @Test
    fun plainNumbersReadAsQuantity() {
        assertEquals("一千二百三十四", norm("1234"))
        assertEquals("九百九十九", norm("999"))
        assertEquals("一共有一千二百三十四个人，第二百零五名得了一百零四分", norm("一共有1234个人，第205名得了104分"))
        assertEquals("单价九百九十九元，共十个", norm("单价999元，共10个"))
        assertEquals("无数字的一段话。", norm("无数字的一段话。"))
        assertEquals("", norm(""))
    }

    @Test
    fun bigNumbersAndZeros() {
        assertEquals("十万", norm("100000"))
        assertEquals("一百万", norm("1000000"))
        assertEquals("一千万", norm("10000000"))
        assertEquals("一亿", norm("100000000"))
        assertEquals("一亿零一千公里", norm("100001000公里"))
        assertEquals("一亿零一公里", norm("100000001公里"))
        assertEquals("一千零二元与一千零一十台", norm("1002元与1010台"))
        assertEquals("十亿零一万", norm("1000010000"))
    }

    @Test
    fun thousandSeparatorsAndLeadingZeroCodes() {
        assertEquals("总价一千二百三十四点五六元", norm("总价1,234.56元"))
        assertEquals("一千二百三十四万五千六百七十八元", norm("12,345,678元"))
        assertEquals("第零零七号与零零八六", norm("第007号与0086"))
        assertEquals("全角二零二四年五十元", norm("全角２０２４年５０元"))
    }

    @Test
    fun phoneNumbersAndHotlines() {
        assertEquals("手机号是一三八一二三四五六七八，座机零一零八七六五四三二一", norm("手机号是13812345678，座机010-87654321"))
        assertEquals("打给一三八一二三四五六七八", norm("打给138-1234-5678"))
        assertEquals("打一零零八六、一二三一五或九五五八八", norm("打10086、12315或95588"))
        assertEquals("打四零零一二三六七八", norm("打400-123-678"))
        assertEquals("打四零零一二三四五六七", norm("打4001234567"))
        assertEquals("一百一十人排队", norm("110人排队"))
        assertEquals("拨一一零报警", norm("拨110报警"))
    }

    @Test
    fun idCardAndSerialNumbers() {
        val id = norm("身份证11010119900307123X")
        assertTrue(id.startsWith("身份证") && id.endsWith("叉") && id.none { it.isDigit() })
        assertEquals("尾号三零七九，验证码是四八二九一", norm("尾号3079，验证码是48291"))
        assertEquals("订单二零二四一二三四五六七八九零一", norm("订单202412345678901"))
        assertEquals("一千万整笔款", norm("10000000整笔款"))
        assertEquals("门牌五零二室", norm("门牌502室"))
    }

    @Test
    fun yearsAndEraYears() {
        assertEquals("二零二四年他五十岁", norm("2024年他50岁"))
        assertEquals("公元前二二一年与公元六一八年", norm("公元前221年与公元618年"))
        assertEquals("历经一千年与一万年", norm("历经1000年与1万年"))
    }

    @Test
    fun datesMonthsAndWeekdays() {
        assertEquals("二零二四年五月一日", norm("2024-05-01"))
        assertEquals("二零二四年五月一号", norm("2024年5月1号"))
        assertEquals("二零二四年五月一日", norm("2024.5.1"))
        assertEquals("十月一日与五月一号", norm("10月1日与5月1号"))
        assertEquals("五月二十日出发", norm("5月20出发"))
        assertEquals("二零二四年五月", norm("2024年5月"))
        assertEquals("周一、星期五、礼拜日", norm("周1、星期5、礼拜7"))
    }

    @Test
    fun clockTimesAndScores() {
        assertEquals("八点零五分发车", norm("08:05发车"))
        assertEquals("八点整集合", norm("8:00集合"))
        assertEquals("十二点三十分四十五秒下课", norm("12:30:45下课"))
        assertEquals("八点三十秒", norm("8:00:30"))
        assertEquals("十四时零五分", norm("14时05分"))
        assertEquals("比分三比二", norm("比分3:2"))
        assertEquals("比分二十五比三十", norm("比分25:30"))
        assertEquals("比例十六比九", norm("比例16:9"))
    }

    @Test
    fun decimalsVersionsAndArithmetic() {
        assertEquals("圆周率三点一四一五", norm("圆周率3.1415"))
        assertEquals("百分之零点零五误差", norm("0.05%误差"))
        assertEquals("版本二点三点一", norm("版本2.3.1"))
        assertEquals("版本v二点三点一与v二点一", norm("版本v2.3.1与v2.1"))
        assertEquals("一加二等于三", norm("1+2=3"))
    }

    @Test
    fun wanYiDecimalsAndPlusNotation() {
        assertEquals("一万二千人和三亿五千万元", norm("1.2万人和3.5亿元"))
        assertEquals("十万加播放与二千多人看过", norm("10万+播放与2000+人看过"))
        assertEquals("负一万五千元", norm("-1.5万元"))
    }

    @Test
    fun moneyPercentPermilleAndDiscount() {
        assertEquals("打八点五折后一百九十九点五元，红包二十美元", norm("打8.5折后¥199.5元，红包\$20"))
        assertEquals("九五折、八五折、五折、十折", norm("95折、85折、5折、10折"))
        assertEquals("五十英镑与三十欧元", norm("£50与€30"))
        assertEquals("增长百分之二十五，下降负百分之三点五", norm("增长25%，下降-3.5%"))
        assertEquals("千分之二点五与百分之二十", norm("千分之2.5‰与百分之20%"))
    }

    @Test
    fun temperatures() {
        assertEquals("零下五摄氏度、负十二点五摄氏度、零上二十八度、三十八度", norm("零下-5℃、-12.5°C、零上28°、38度"))
        assertEquals("零下五度", norm("零下5度"))
        assertEquals("零下五", norm("零下5"))
    }

    @Test
    fun fractionsRangesAndUnits() {
        assertEquals("四分之三与二零二四到二零二五学年", norm("3/4与2024/2025学年"))
        assertEquals("十到二十人与负五到八度", norm("10-20人与-5~8度"))
        assertEquals("十到二十", norm("10—20"))
        assertEquals("六十千米每小时与五米每秒", norm("60km/h与5m/s"))
        assertEquals("文件十二点五G，重六十五千克，跑十公里，容量五百毫升", norm("文件12.5GB，重65kg，跑10km，容量500ml"))
        assertEquals("面积二十平方米、体积三立方米", norm("面积20m²、体积3m³"))
    }

    @Test
    fun englishWordsAndModelsArePreserved() {
        assertEquals("Sherpa 有一千二百三十四个参数，GPT四 卖九百九十九元", norm("Sherpa 有1234个参数，GPT-4 卖999元"))
        assertEquals("iPhone 十五 Pro 卖七千九百九十九元", norm("iPhone 15 Pro 卖7999元"))
        assertEquals("编号是A零零八", norm("编号是A008"))
        assertEquals("This phone costs 1234 dollars in 2024.", norm("This phone costs 1234 dollars in 2024."))
        assertEquals("COVID十九 与 B五十二", norm("COVID-19 与 B-52"))
    }

    @Test
    fun realWorldEdgeCases() {
        assertEquals("支持五G和WiFi 六", norm("支持5G和WiFi 6"))
        assertEquals("容量二百五十六G，硬盘一T", norm("容量256G，硬盘1T"))
        assertEquals("月薪三万，快充六十五瓦", norm("月薪3W，快充65W"))
        assertEquals("温度五摄氏度", norm("温度+5℃"))
        assertEquals("涨幅百分之三点二，跌幅负百分之一点五", norm("涨幅+3.2%，跌幅-1.5%"))
        assertEquals("单价十二点五元每斤", norm("单价12.5元/斤"))
        assertEquals("预算三万到五万元", norm("预算3万~5万元"))
        assertEquals("公元前二二一年到公元一九一二年", norm("公元前221年到公元1912年"))
        assertEquals("平年二月二十八天", norm("平年2月28天"))
        assertEquals("明天五月二十日出发", norm("明天5月20日出发"))
        assertEquals("书号ISBN是九七八七一二一一二三四五六", norm("书号ISBN是978-7-121-12345-6"))
        assertEquals("型号XR杠二零零零", norm("型号XR-2000"))
        assertEquals("编号一和No 二", norm("No.1和No 2"))
        assertEquals("IP是一九二点一六八点一点一", norm("IP是192.168.1.1"))
        assertEquals("一百二十千米每小时，一百二十平方米", norm("120km/h，120平方米"))
        assertEquals("打一二零急救，身高一百二十厘米", norm("打120急救，身高120厘米"))
        // 密码/验证码逐位（拆开拼避免被环境密钥占位符替换字面量）
        val code = (1..6).map { ('0' + it) }.joinToString("")
        assertEquals("验证码一二三四五六", norm("验证码" + code))
    }

    @Test
    fun outputHasNoRawDigitsLeft() {
        val samples = listOf(
            "2024年10月1日早上08:05，气温-3.5℃，湿度45%，销量1.2万件（+20%），电话13812345678，尾号6688，版本v3.2.1，打8.5折只要¥99.9"
        )
        for (s in samples) {
            val out = norm(s)
            assertFalse(out.any { it.isDigit() })
            // 幂等：中文读法文本再过一次不变
            assertEquals(out, norm(out))
        }
    }
}

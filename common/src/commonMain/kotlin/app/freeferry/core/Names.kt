package app.freeferry.core

private val aliases = buildMap {
    fun region(code: String, names: String) {
        put(code, code)
        for (name in names.split('|')) put(name.uppercase(), code)
    }
    region("CN", "中国|中國|大陆|大陸|上海|北京|广州|廣州|深圳|杭州|成都|重庆|China|Beijing|Shanghai|Guangzhou|Shenzhen|PVG|PEK|SZX|CAN")
    region("HK", "香港|香江|九龙|九龍|深港|沪港|滬港|广港|廣港|京港|粤港|穗港|莞港|Hong Kong|HongKong|HKG")
    region("MO", "澳门|澳門|Macau|Macao|MFM")
    region("TW", "台湾|臺灣|台灣|台北|臺北|台中|高雄|桃园|Taiwan|Taipei|Kaohsiung|TPE|KHH")
    region("JP", "日本|东京|東京|大阪|埼玉|名古屋|福冈|北海道|Japan|Tokyo|Osaka|Nagoya|JPN|NRT|HND|TYO|KIX|FUK")
    region("KR", "韩国|韓國|南韩|首尔|首爾|仁川|釜山|Korea|Seoul|Busan|KOR|ICN|SEL|GMP")
    region("SG", "新加坡|狮城|獅城|星加坡|坡县|Singapore|SGP|SIN")
    region("US", "美国|美國|美西|美东|美東|洛杉矶|洛杉磯|圣何塞|聖荷西|西雅图|西雅圖|纽约|紐約|芝加哥|旧金山|舊金山|达拉斯|硅谷|波特兰|拉斯维加斯|迈阿密|凤凰城|United States|USA|America|Los Angeles|San Jose|Silicon Valley|San Francisco|Seattle|New York|Chicago|Dallas|Miami|Portland|Las Vegas|Phoenix|Ashburn|Atlanta|Boston|LAX|SJC|SFO|SEA|JFK|EWR|NYC|ORD|DFW|IAD|ATL|PDX|MIA|LAS|PHX|BOS")
    region("CA", "加拿大|多伦多|多倫多|温哥华|溫哥華|蒙特利尔|Canada|Vancouver|Toronto|Montreal|YYZ|YVR|YUL")
    region("GB", "英国|英國|伦敦|倫敦|曼彻斯特|UK|United Kingdom|Britain|England|London|Manchester|LHR|LON|LGW")
    region("DE", "德国|德國|法兰克福|法蘭克福|柏林|慕尼黑|Germany|Deutschland|Frankfurt|Berlin|Munich|FRA|MUC|BER")
    region("FR", "法国|法國|巴黎|马赛|France|Paris|Marseille|CDG|PAR|MRS")
    region("NL", "荷兰|荷蘭|阿姆斯特丹|鹿特丹|Netherlands|Holland|Amsterdam|AMS")
    region("AU", "澳大利亚|澳大利亞|澳洲|悉尼|雪梨|墨尔本|布里斯班|珀斯|Australia|Sydney|Melbourne|Brisbane|Perth|AUS|SYD|MEL|BNE|PER")
    region("NZ", "新西兰|新西蘭|紐西蘭|奥克兰|New Zealand|Auckland|AKL")
    region("AE", "阿联酋|阿聯酋|迪拜|杜拜|阿布扎比|UAE|United Arab Emirates|Dubai|Abu Dhabi|DXB|AUH")
    region("IN", "印度|孟买|孟買|新德里|班加罗尔|India|Mumbai|Delhi|Bangalore|Chennai|BOM|DEL|BLR|MAA")
    region("ID", "印尼|印度尼西亚|印度尼西亞|雅加达|雅加達|Indonesia|Jakarta|CGK")
    region("MY", "马来西亚|馬來西亞|大马|吉隆坡|Malaysia|Kuala Lumpur|KUL")
    region("TH", "泰国|泰國|曼谷|Thailand|Bangkok|BKK")
    region("PH", "菲律宾|菲律賓|马尼拉|馬尼拉|Philippines|Manila|MNL")
    region("VN", "越南|河内|胡志明|Vietnam|Hanoi|Ho Chi Minh|SGN|HAN")
    region("KH", "柬埔寨|金边|Cambodia|Phnom Penh|PNH")
    region("MM", "缅甸|仰光|Myanmar|Yangon|RGN")
    region("PK", "巴基斯坦|卡拉奇|Pakistan|Karachi|KHI")
    region("BD", "孟加拉|达卡|Bangladesh|Dhaka|DAC")
    region("NP", "尼泊尔|加德满都|Nepal|Kathmandu|KTM")
    region("LK", "斯里兰卡|科伦坡|Sri Lanka|Colombo|CMB")
    region("MN", "蒙古|乌兰巴托|Mongolia|Ulaanbaatar|UBN")
    region("KZ", "哈萨克斯坦|阿拉木图|Kazakhstan|Almaty|ALA")
    region("RU", "俄罗斯|俄羅斯|莫斯科|圣彼得堡|海参崴|Russia|Moscow|St Petersburg|Vladivostok|SVO|DME|MOW|LED|VVO")
    region("UA", "乌克兰|烏克蘭|基辅|Ukraine|Kyiv|Kiev|KBP")
    region("TR", "土耳其|伊斯坦布尔|Turkey|Türkiye|Istanbul|IST")
    region("IL", "以色列|特拉维夫|Israel|Tel Aviv|TLV")
    region("SA", "沙特|利雅得|Saudi Arabia|Riyadh|RUH")
    region("QA", "卡塔尔|多哈|Qatar|Doha|DOH")
    region("BH", "巴林|麦纳麦|Bahrain|Manama|BAH")
    region("IR", "伊朗|德黑兰|Iran|Tehran|IKA")
    region("IS", "冰岛|雷克雅未克|Iceland|Reykjavik|KEF")
    region("IE", "爱尔兰|愛爾蘭|都柏林|Ireland|Dublin|DUB")
    region("FI", "芬兰|芬蘭|赫尔辛基|Finland|Helsinki|HEL")
    region("NO", "挪威|奥斯陆|Norway|Oslo|OSL")
    region("SE", "瑞典|斯德哥尔摩|Sweden|Stockholm|ARN")
    region("DK", "丹麦|哥本哈根|Denmark|Copenhagen|CPH")
    region("BE", "比利时|布鲁塞尔|Belgium|Brussels|BRU")
    region("LU", "卢森堡|Luxembourg|LUX")
    region("CH", "瑞士|苏黎世|日内瓦|Switzerland|Zurich|Zürich|Geneva|ZRH|GVA")
    region("AT", "奥地利|维也纳|Austria|Vienna|VIE")
    region("IT", "意大利|義大利|米兰|罗马|Italy|Milan|Rome|MXP|FCO")
    region("ES", "西班牙|马德里|巴塞罗那|Spain|Madrid|Barcelona|MAD|BCN")
    region("PT", "葡萄牙|里斯本|Portugal|Lisbon|LIS")
    region("PL", "波兰|波蘭|华沙|Poland|Warsaw|WAW")
    region("CZ", "捷克|布拉格|Czech|Czechia|Prague|PRG")
    region("HU", "匈牙利|布达佩斯|Hungary|Budapest|BUD")
    region("RO", "罗马尼亚|布加勒斯特|Romania|Bucharest|OTP")
    region("BG", "保加利亚|索非亚|Bulgaria|Sofia|SOF")
    region("GR", "希腊|雅典|Greece|Athens|ATH")
    region("EE", "爱沙尼亚|塔林|Estonia|Tallinn|TLL")
    region("LV", "拉脱维亚|里加|Latvia|Riga|RIX")
    region("LT", "立陶宛|维尔纽斯|Lithuania|Vilnius|VNO")
    region("RS", "塞尔维亚|贝尔格莱德|Serbia|Belgrade|BEG")
    region("MX", "墨西哥|Mexico|MEX")
    region("BR", "巴西|圣保罗|里约热内卢|Brazil|Sao Paulo|São Paulo|GRU|GIG")
    region("AR", "阿根廷|布宜诺斯艾利斯|Argentina|Buenos Aires|EZE")
    region("CL", "智利|圣地亚哥|Chile|Santiago|SCL")
    region("CO", "哥伦比亚|波哥大|Colombia|Bogota|BOG")
    region("PE", "秘鲁|利马|Peru|Lima|LIM")
    region("ZA", "南非|约翰内斯堡|开普敦|South Africa|Johannesburg|Cape Town|JNB|CPT")
    region("EG", "埃及|开罗|Egypt|Cairo|CAI")
    region("NG", "尼日利亚|拉各斯|Nigeria|Lagos|LOS")
    region("KE", "肯尼亚|内罗毕|Kenya|Nairobi|NBO")
}

private val regions = aliases.values.toSet()

/** 搜索框里的字像哪些地区。电视键盘打不出中文，搜「tai」也要能找到台湾。 */
fun regionsLike(text: String): Set<String> {
    val head = text.trim().uppercase()
    return if (head.length < 2) emptySet() else aliases.filterKeys { it.startsWith(head) }.values.toSet()
}
private val chinese = aliases.keys.filter { it.first() in '\u3400'..'\u9fff' }
    .sortedByDescending { it.length }.groupBy { it.first() }

/** 也是常用词或单位的代码：「香港 NO.1」「100 GB」。别处认不出地区时才算数。 */
private val vague = setOf("NO", "IN", "IT", "IS", "AT", "BE", "MY", "ID", "GB", "CO", "PE", "PER", "CAN", "LED", "LAS", "LOS", "SEA", "MAD", "BUD")

internal fun cleanLabel(input: String): String = buildString {
    var space = false
    for (i in 0 until minOf(256, input.length)) {
        val c = input[i]
        if (c.isWhitespace()) {
            space = isNotEmpty()
        } else if (!c.isISOControl() && c.category != CharCategory.FORMAT) {
            if (space) append(' ')
            space = false
            append(c)
        }
    }
    if (lastOrNull()?.isHighSurrogate() == true) deleteAt(lastIndex)
}

internal fun sourceName(input: String): String = cleanLabel(input).takeUnless {
    "://" in it || '@' in it || '?' in it || '=' in it || it.length > 96
}.orEmpty()

private fun String.flag(at: Int): String? {
    if (at + 4 > length || this[at] != '\uD83C' || this[at + 2] != '\uD83C') return null
    val a = this[at + 1] - '\uDDE6'
    val b = this[at + 3] - '\uDDE6'
    return if (a in 0..25 && b in 0..25) "" + ('A' + a) + ('A' + b) else null
}

private fun Char.word() = this in 'A'..'Z' || this in '0'..'9' || this == 'Ü' || this == 'Ã'

// 按出现顺序取最后一个完整地名，长词优先，避免把印度尼西亚拆成印度。
internal fun regionOf(name: String): String? {
    val text = cleanLabel(name).uppercase()
    var result: String? = null
    var guess: String? = null
    var i = 0
    while (i < text.length) {
        val flag = text.flag(i)
        if (flag != null) {
            if (flag in regions) result = flag
            i += 4
            continue
        }
        if (text[i].word()) {
            val start = i
            while (i < text.length && text[i].word()) i++
            var end = i
            repeat(2) {
                if (text.getOrNull(end) == ' ') {
                    end++
                    while (end < text.length && text[end].word()) end++
                    if (text.substring(start, end) in aliases) i = end
                }
            }
            val word = text.substring(start, i)
            if (word in vague) guess = aliases[word] else aliases[word]?.let { result = it }
        } else {
            val place = chinese[text[i]]?.firstOrNull { text.startsWith(it, i) }
            if (place != null) {
                result = aliases[place]
                i += place.length
            } else i++
        }
    }
    return result ?: guess
}

internal fun displayName(name: String, protocol: String, index: Int): String {
    var label = cleanLabel(name)
    while (label.flag(0) != null) label = label.drop(4).trimStart('\uFE0F', ' ')
    return label.ifEmpty { "$protocol $index" }
}

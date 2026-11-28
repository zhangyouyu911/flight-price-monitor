"""城市名与三字码互查（看板/配置里用户只填中文城市名）。"""

# 中文城市名 -> 三字码（城市级，用于各平台搜索）
NAME_TO_CODE = {
    "北京": "BJS", "上海": "SHA", "天津": "TSN", "重庆": "CKG",
    "香港": "HKG", "澳门": "MFM", "石家庄": "SJW", "唐山": "TVS",
    "秦皇岛": "BPE", "邯郸": "HDG", "张家口": "ZQZ", "承德": "CDE",
    "太原": "TYN", "大同": "DAT", "长治": "CIH", "运城": "YCU",
    "吕梁": "LLV", "忻州": "WUT", "临汾": "LFQ", "呼和浩特": "HET",
    "包头": "BAV", "鄂尔多斯": "DSN", "赤峰": "CIF", "通辽": "TGO",
    "海拉尔": "HLD", "呼伦贝尔": "HLD", "乌兰浩特": "HLH", "锡林浩特": "XIL",
    "乌兰察布": "UCB", "满洲里": "NZH", "二连浩特": "ERL", "乌海": "WUA",
    "巴彦淖尔": "RLK", "阿尔山": "YIE", "阿拉善左旗": "AXF", "阿拉善右旗": "RHT",
    "额济纳旗": "EJN", "霍林郭勒": "HUO", "扎兰屯": "NZL", "沈阳": "SHE",
    "大连": "DLC", "丹东": "DDG", "锦州": "JNZ", "营口": "YKH",
    "朝阳": "CHG", "鞍山": "AOG", "长春": "CGQ", "延吉": "YNJ",
    "长白山": "NBS", "通化": "TNH", "白城": "DBC", "松原": "YSQ",
    "哈尔滨": "HRB", "牡丹江": "MDG", "齐齐哈尔": "NDG", "佳木斯": "JMU",
    "大庆": "DQA", "鸡西": "JXA", "伊春": "LDS", "黑河": "HEK",
    "漠河": "OHE", "加格达奇": "JGD", "抚远": "FYJ", "建三江": "JSJ",
    "五大连池": "DTU", "南京": "NKG", "无锡": "WUX", "苏州": "WUX",
    "常州": "CZX", "南通": "NTG", "徐州": "XUZ", "扬州": "YTY",
    "盐城": "YNZ", "淮安": "HIA", "连云港": "LYG", "杭州": "HGH",
    "宁波": "NGB", "温州": "WNZ", "舟山": "HSN", "义乌": "YIW",
    "台州": "HYN", "衢州": "JUZ", "合肥": "HFE", "黄山": "TXN",
    "安庆": "AQG", "阜阳": "FUG", "池州": "JUH", "芜湖": "WHA",
    "福州": "FOC", "厦门": "XMN", "泉州": "JJN", "武夷山": "WUS",
    "三明": "SQJ", "龙岩": "LCX", "南昌": "KHN", "赣州": "KOW",
    "景德镇": "JDZ", "井冈山": "JGS", "上饶": "SQD", "宜春": "YIC",
    "济南": "TNA", "青岛": "TAO", "烟台": "YNT", "威海": "WEH",
    "临沂": "LYI", "东营": "DOY", "潍坊": "WEF", "济宁": "JNG",
    "日照": "RIZ", "郑州": "CGO", "洛阳": "LYA", "南阳": "NNY",
    "信阳": "XAI", "武汉": "WUH", "宜昌": "YIH", "襄阳": "XFN",
    "恩施": "ENH", "十堰": "WDS", "神农架": "HPG", "长沙": "CSX",
    "张家界": "DYG", "常德": "CGD", "衡阳": "HNY", "怀化": "HJJ",
    "岳阳": "YYA", "邵阳": "WGN", "永州": "LLF", "广州": "CAN",
    "深圳": "SZX", "珠海": "ZUH", "佛山": "FUO", "惠州": "HUZ",
    "湛江": "ZHA", "揭阳": "SWA", "汕头": "SWA", "潮州": "SWA",
    "梅州": "MXZ", "梅县": "MXZ", "南宁": "NNG", "桂林": "KWL",
    "北海": "BHY", "柳州": "LZH", "百色": "AEB", "河池": "HCJ",
    "梧州": "WUZ", "海口": "HAK", "三亚": "SYX", "琼海": "BAR",
    "成都": "CTU", "绵阳": "MIG", "西昌": "XIC", "攀枝花": "PZI",
    "南充": "NAO", "达州": "DZH", "广元": "GYS", "泸州": "LZO",
    "宜宾": "YBP", "稻城": "DCY", "九寨沟": "JZH", "红原": "AHJ",
    "阿坝": "AHJ", "康定": "KGT", "甘孜": "GZG", "巴中": "BZX",
    "贵阳": "KWE", "遵义": "ZYI", "茅台": "WMT", "铜仁": "TEN",
    "兴义": "ACX", "毕节": "BFJ", "六盘水": "LPF", "安顺": "AVA",
    "荔波": "LLB", "黎平": "HZH", "昆明": "KMG", "丽江": "LJG",
    "大理": "DLU", "西双版纳": "JHG", "香格里拉": "DIG", "迪庆": "DIG",
    "腾冲": "TCZ", "芒市": "LUM", "德宏": "LUM", "保山": "BSD",
    "昭通": "ZAT", "临沧": "LNJ", "普洱": "SYM", "思茅": "SYM",
    "文山": "WNH", "宁蒗": "NLH", "沧源": "CWJ", "澜沧": "JMJ",
    "拉萨": "LXA", "昌都": "BPX", "林芝": "LZY", "日喀则": "RKZ",
    "阿里": "NGQ", "万州": "WXN", "黔江": "JIQ", "巫山": "WSK",
    "西安": "SIA", "延安": "ENY", "榆林": "UYN", "汉中": "HZG",
    "安康": "AKA", "兰州": "LHW", "嘉峪关": "JGN", "敦煌": "DNH",
    "张掖": "YZY", "庆阳": "IQN", "天水": "THQ", "陇南": "LNL",
    "夏河": "GXH", "甘南": "GXH", "金昌": "JIC", "西宁": "XNN",
    "格尔木": "GOQ", "玉树": "YUS", "德令哈": "HXD", "花土沟": "HTT",
    "祁连": "HBQ", "果洛": "GMQ", "银川": "INC", "中卫": "ZHY",
    "固原": "GYU", "乌鲁木齐": "URC", "喀什": "KHG", "库尔勒": "KRL",
    "伊宁": "YIN", "阿克苏": "AKU", "和田": "HTN", "克拉玛依": "KRY",
    "哈密": "HMI", "阿勒泰": "AAT", "库车": "KCA", "且末": "IQM",
    "若羌": "RQA", "莎车": "QSZ", "塔城": "TCG", "博乐": "BPL",
    "富蕴": "FYN", "那拉提": "NLT", "新源": "NLT", "吐鲁番": "TLQ",
    "图木舒克": "TWC", "布尔津": "KJI", "石河子": "SHF", "台北": "TPE",
    "高雄": "KHH", "台中": "RMQ", "台南": "TNN", "台东": "TTT",
    "花莲": "HUN", "嘉义": "CYI", "金门": "KNH", "澎湖": "MZG",
    "马公": "MZG", "马祖": "MFK", "南竿": "LZN",
}

# 三字码 -> 中文城市名（含机场码别名）
CITY_NAMES = {}
for _name, _code in NAME_TO_CODE.items():
    CITY_NAMES.setdefault(_code, _name)
CITY_NAMES.update({"PEK": "北京", "PKX": "北京", "PVG": "上海", "XIY": "西安", "TFU": "成都"})


def normalize(name: str) -> str:
    return str(name or "").strip().removesuffix("市")


def code_for(name: str):
    """中文城市名 -> 三字码；未收录返回 None。"""
    return NAME_TO_CODE.get(normalize(name))


def name_for(code: str) -> str:
    """三字码 -> 中文城市名；未知时原样返回。"""
    c = str(code or "").strip().upper()
    return CITY_NAMES.get(c, c)


def city_names() -> list:
    return sorted(NAME_TO_CODE)

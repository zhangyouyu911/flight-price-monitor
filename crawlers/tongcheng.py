"""同程旅行机票：m.ly.com H5 + 移动端 UA + 响应读取

同程旅行（17u / ly.com）与智行同源，价格与携程/飞猪存在差异。
H5 入口为 m.ly.com 机票预订页 book1，列表通过 XHR 异步加载。

首跑请保持 debug=true，解析不到价格会把所有捕获的 XHR dump 到
debug/tongcheng_xhr_<date>.txt，据此再精确化字段解析。
"""
import os
import json
import urllib.parse
from typing import List

from core.cities import name_for
from core.models import FlightPrice
from .base import BaseCrawler


class TongchengCrawler(BaseCrawler):
    name = "tongcheng"
    use_mobile = True

    # 同程旅行 H5 机票单程预订页（用户提供的真实入口）
    URL_TPL = (
        "https://m.ly.com/ft/touch/book1"
        "?date={date}&childticket=0,0&an=1&cn=0&baby=0"
        "&fromCity={from_name}&toCity={to_name}"
        "&fromcitycode={from_city}&fromCode={from_city}"
        "&tocitycode={to_city}&toCode={to_city}"
        "&acn={to_name}&dcn={from_name}"
        "&refId=&cabin=0&platcode=518&direct=0&thirdMemberId="
        "&fPassType=&nametype=0,0&frompage=HOME&outrefid="
    )

    # 同程机票真实列表接口（book1/flights）。connection/flights 是中转，单列即可
    XHR_KEYS = [
        "flightbffv2/book1/flights",
    ]

    def login_url(self) -> str:
        return "https://m.ly.com/member/login.html"

    def fetch(self, from_city: str, to_city: str, dates: List[str],
              window=None) -> List[FlightPrice]:
        results: List[FlightPrice] = []
        with self.browser() as ctx:
            page = self.new_page(ctx)
            for date in dates:
                fc, tc = from_city.upper(), to_city.upper()
                url = self.URL_TPL.format(
                    from_city=fc,
                    to_city=tc,
                    from_name=urllib.parse.quote(name_for(fc)),
                    to_name=urllib.parse.quote(name_for(tc)),
                    date=date,
                )
                self.logger.info("[tongcheng] GET %s", url)
                captured = self.attach_xhr_collector(page, self.XHR_KEYS)
                try:
                    page.goto(url, wait_until="domcontentloaded")
                    page.wait_for_timeout(8000)
                    for _ in range(4):
                        try:
                            page.mouse.wheel(0, 2000)
                        except Exception:
                            pass
                        page.wait_for_timeout(1200)

                    offer = self._pick_lowest(captured, page, window)
                    self._dump_xhr(captured, f"tongcheng_xhr_{date}")
                    if offer is not None:
                        results.append(FlightPrice(
                            platform=self.name,
                            from_city=from_city, to_city=to_city,
                            depart_date=date, price=offer["price"],
                            airline=offer.get("airline") or "",
                            flight_no=offer.get("flight_no") or "",
                            depart_time=offer.get("depart_time") or "",
                            arrive_time=offer.get("arrive_time") or "",
                            cabin=offer.get("cabin") or "",
                        ))
                        self.logger.info("[tongcheng] %s 最低价 ¥%.0f (%s %s %s)",
                                         date, offer["price"], offer.get("flight_no") or "",
                                         offer.get("airline") or "", offer.get("cabin") or "")
                    else:
                        self.logger.warning("[tongcheng] %s 未解析到价格", date)
                        self._debug_snapshot(page, f"nopx_{date}")
                except Exception as e:
                    self.logger.exception("[tongcheng] %s 抓取异常: %s", date, e)
                self._sleep()
        return results

    # 同程舱位类型 ccid -> 名称
    CABIN_MAP = {1: "经济舱", 2: "公务舱", 3: "头等舱", 4: "超级经济舱"}

    def _pick_lowest(self, captured: list, page, window=None) -> dict | None:
        offers: list = []
        for item in captured:
            offers.extend(self._extract_offers(item.get("text", "")))
        if window:
            offers = [o for o in offers if self.in_window(o.get("depart_time"), window)]
            if not offers:
                self.logger.warning("[tongcheng] 起飞时间段 %s-%s 内没有可售航班", *window)
                return None
        if offers:
            return min(offers, key=lambda o: o["price"])
        return None

    @classmethod
    def _extract_offers(cls, text: str) -> list:
        """从 book1/flights 接口提取有票航班报价（含航班号/航司/时间/舱位）。"""
        if not text:
            return []
        try:
            obj = json.loads(text)
        except Exception:
            return []
        data = obj.get("data")
        if not isinstance(data, dict):
            return []

        offers: list = []

        def add(price, flt=None, policy=None):
            try:
                v = float(price)
            except Exception:
                return
            if not (100 <= v <= 50000):
                return
            flt = flt or {}
            ccid = (policy or {}).get("ccid")
            offers.append({
                "price": v,
                "airline": flt.get("asn") or flt.get("ac") or "",
                "flight_no": flt.get("fn") or "",
                "depart_time": flt.get("dst") or "",
                "arrive_time": flt.get("ast") or "",
                "cabin": cls.CABIN_MAP.get(ccid, f"舱位{ccid}" if ccid else ""),
            })

        fl = data.get("fl")
        if isinstance(fl, list):
            for flt in fl:
                if not isinstance(flt, dict):
                    continue
                for policy in flt.get("lps") or []:
                    if not isinstance(policy, dict):
                        continue
                    if cls._has_ticket(policy.get("brs")):
                        add(policy.get("atp"), flt, policy)

        # data.lp 是权威最低价；若低于航班明细价，用它但保留最低价航班的展示信息
        try:
            lpv = float(data.get("lp"))
            if 100 <= lpv <= 50000:
                if offers:
                    base = min(offers, key=lambda o: o["price"])
                    if lpv < base["price"]:
                        adjusted = dict(base)
                        adjusted["price"] = lpv
                        offers.append(adjusted)
                else:
                    add(lpv)
        except Exception:
            pass

        return offers

    @classmethod
    def _extract_prices(cls, text: str) -> list:
        return [o["price"] for o in cls._extract_offers(text)]

    @staticmethod
    def _has_ticket(brs) -> bool:
        """brs[].al 为余票数，-1 表示充足，>0 表示有票，0 表示无票。"""
        if not isinstance(brs, list) or not brs:
            return True  # 无余票信息时不误杀
        for b in brs:
            if isinstance(b, dict):
                al = b.get("al")
                try:
                    if al is None or int(al) != 0:
                        return True
                except Exception:
                    return True
        return False

    def _dump_xhr(self, captured: list, tag: str):
        if not self.debug or not captured:
            return
        os.makedirs(self.debug_dir, exist_ok=True)
        path = os.path.join(self.debug_dir, tag + ".txt")
        try:
            with open(path, "w", encoding="utf-8") as f:
                for i, item in enumerate(captured):
                    f.write(f"\n----- [{i}] {item['url']} -----\n")
                    f.write((item.get("text") or "")[:200000])
                    f.write("\n")
            self.logger.info("[tongcheng] 已保存 XHR: %s", path)
        except Exception:
            pass

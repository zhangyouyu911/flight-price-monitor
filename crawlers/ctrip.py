"""携程机票：m.ctrip.com H5 + 移动端 UA + 响应解析。

数据源有两类：
  1) flightListSearchForH5 —— 航班列表（含航班明细），部分网络环境下可能返回
     432 或空响应，稳定性有限；
  2) FlightIntlAndInlandLowestPriceSearch —— 同页面加载的低价日历，
     匿名可返回，priceList[] 内含未来多天每天的最低价。
     该接口没有航班号/时间/舱位明细，只能作为最低价兜底。

策略：优先用列表接口的价格；列表拿不到时，精确匹配目标日期的日历价。
"""
import os
import re
import json
import urllib.parse
from datetime import datetime, timedelta, timezone
from typing import List, Optional

from core.cities import name_for
from core.models import FlightPrice
from .base import BaseCrawler


class CtripCrawler(BaseCrawler):
    name = "ctrip"
    use_mobile = True  # 移动端 H5

    # 携程 H5 机票单程列表入口
    URL_TPL = ("https://m.ctrip.com/html5/flight/taro/first?from=inner"
               "&tripType=ONE_WAY"
               "&dcity={from_city}&dcityName={from_name}"
               "&acity={to_city}&acityName={to_name}"
               "&ddate={date}")

    XHR_KEYS = [
        "flightListSearchForH5",
        "FlightIntlAndInlandLowestPriceSearch",
    ]

    def login_url(self) -> str:
        return "https://m.ctrip.com/webapp/passenger/login"

    def fetch(self, from_city: str, to_city: str, dates: List[str],
              window=None) -> List[FlightPrice]:
        results: List[FlightPrice] = []
        if window:
            self.logger.info("[ctrip] 起飞时间段筛选对携程不生效（接口无起飞时间字段）")
        with self.browser() as ctx:
            page = self.new_page(ctx)
            for date in dates:
                url = self.URL_TPL.format(
                    from_city=from_city.upper(),
                    to_city=to_city.upper(),
                    from_name=urllib.parse.quote(name_for(from_city)),
                    to_name=urllib.parse.quote(name_for(to_city)),
                    date=date,
                )
                self.logger.info("[ctrip] GET %s", url)
                captured = self.attach_xhr_collector(page, self.XHR_KEYS)
                try:
                    page.goto(url, wait_until="domcontentloaded")
                    page.wait_for_timeout(7000)
                    for _ in range(3):
                        try:
                            page.mouse.wheel(0, 2000)
                        except Exception:
                            pass
                        page.wait_for_timeout(1000)

                    self._dump_xhr(captured, f"ctrip_xhr_{date}")

                    price = self._pick_list_price(captured)
                    source = "航班列表"
                    if price is None:
                        price = self._pick_calendar_price(captured, date)
                        source = "低价日历"

                    if price is not None:
                        results.append(FlightPrice(
                            platform=self.name,
                            from_city=from_city, to_city=to_city,
                            depart_date=date, price=price,
                        ))
                        self.logger.info("[ctrip] %s 最低价 ¥%.0f（来源: %s）",
                                         date, price, source)
                    else:
                        self.logger.warning("[ctrip] %s 未解析到价格", date)
                        self._debug_snapshot(page, f"nopx_{date}")
                except Exception as e:
                    self.logger.exception("[ctrip] %s 抓取异常: %s", date, e)
                self._sleep()
        return results

    # ---------- 航班列表接口 ----------
    def _pick_list_price(self, captured: list) -> Optional[float]:
        prices: list = []
        for item in captured:
            if "flightListSearchForH5" not in (item.get("url") or ""):
                continue
            prices.extend(self._extract_ctrip_prices(item.get("text", "")))
        prices = [p for p in prices if 100 <= p <= 50000]
        return float(min(prices)) if prices else None

    @staticmethod
    def _extract_ctrip_prices(text: str) -> list:
        """解析携程 flightListSearchForH5 JSON，返回所有"有票"政策的含税价。

        逐航班递归遍历 policyinfo，配对 (tprice, quantity)，
        quantity 为 null/0 的政策剔除（无票诱饵价）。
        """
        if not text:
            return []
        try:
            obj = json.loads(text)
        except Exception:
            return CtripCrawler._regex_fallback(text)

        flts = obj.get("fltitem")
        if not isinstance(flts, list):
            return CtripCrawler._regex_fallback(text)

        prices: list = []

        def scan(node):
            if isinstance(node, dict):
                if "tprice" in node:
                    tp = node.get("tprice")
                    qty = node.get("quantity", None)
                    try:
                        tpv = int(float(tp))
                    except Exception:
                        tpv = None
                    has_ticket = qty is not None
                    if has_ticket:
                        try:
                            has_ticket = int(qty) > 0
                        except Exception:
                            has_ticket = True
                    if tpv is not None and has_ticket:
                        prices.append(tpv)
                for v in node.values():
                    scan(v)
            elif isinstance(node, list):
                for v in node:
                    scan(v)

        for f in flts:
            scan(f)
        return prices

    @staticmethod
    def _regex_fallback(text: str) -> list:
        prices: list = []
        for m in re.finditer(
            r'"tprice"\s*:\s*(\d+(?:\.\d+)?)\s*,\s*"quantity"\s*:\s*(null|"?\d+"?)',
            text,
        ):
            qty = m.group(2)
            if qty == "null":
                continue
            try:
                if int(qty.strip('"')) <= 0:
                    continue
            except Exception:
                pass
            prices.append(int(float(m.group(1))))
        return prices

    # ---------- 低价日历接口 ----------
    @classmethod
    def _pick_calendar_price(cls, captured: list, date: str) -> Optional[float]:
        prices: list = []
        for item in captured:
            if "FlightIntlAndInlandLowestPriceSearch" not in (item.get("url") or ""):
                continue
            try:
                obj = json.loads(item.get("text") or "")
            except Exception:
                continue
            for entry in obj.get("priceList") or []:
                if cls._date_of(entry.get("departDate")) != date:
                    continue
                v = cls._first_positive(entry, ("price", "totalPrice", "transportPrice"))
                if v is not None:
                    prices.append(v)
        return min(prices) if prices else None

    @staticmethod
    def _first_positive(entry: dict, keys) -> Optional[float]:
        for k in keys:
            try:
                v = float(entry.get(k))
            except (TypeError, ValueError):
                continue
            if v > 0:
                return v
        return None

    @staticmethod
    def _date_of(value) -> Optional[str]:
        """携程日期格式为 /Date(1795104000000+0800)/，转成 YYYY-MM-DD。"""
        m = re.search(r"/Date\((\d+)([+-]\d{4})\)/", str(value or ""))
        if not m:
            return None
        ms = int(m.group(1))
        off = m.group(2)
        sign = 1 if off[0] == "+" else -1
        tz = timezone(sign * timedelta(hours=int(off[1:3]), minutes=int(off[3:5])))
        return datetime.fromtimestamp(ms / 1000, tz=tz).strftime("%Y-%m-%d")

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
            self.logger.info("[ctrip] 已保存 XHR: %s", path)
        except Exception:
            pass

"""飞猪 (Fliggy) 机票：PC 结果页 + JSONP 响应解析。

旧版 MTOP 接口 mtop.trip.flight.flightSearch 已下线（返回 NOT_SUPPORT），
H5 搜索页也强制淘宝登录。实测匿名可用的数据源是 PC 结果页：

  https://sjipiao.fliggy.com/homeow/trip_flight_search.htm
      ?depCity=SZX&arrCity=TNA&tripType=0&depDate=2026-12-31&searchBy=1314

页面加载时请求 searchow/search.htm（JSONP），匿名即可返回完整航班列表：
  data.aircodeNameMap  航司三字码 -> 中文名
  data.flight[]        每个航班含 flightNo / airlineCode / depTime / arrTime /
                       cabin.bestPrice（不含税费，与页面展示一致）/
                       cabin.specialType（舱位类型）
"""
import os
import json
from typing import Any, List, Optional

from core.models import FlightPrice
from .base import BaseCrawler


class FliggyCrawler(BaseCrawler):
    name = "fliggy"
    use_mobile = False  # PC 结果页

    URL_TPL = ("https://sjipiao.fliggy.com/homeow/trip_flight_search.htm?"
               "depCity={fc}&arrCity={tc}&tripType=0&depDate={date}&searchBy=1314")

    XHR_KEYS = ["searchow/search.htm"]

    def login_url(self) -> str:
        return "https://login.taobao.com/member/login.jhtml"

    def fetch(self, from_city: str, to_city: str, dates: List[str],
              window=None) -> List[FlightPrice]:
        results: List[FlightPrice] = []
        fc, tc = from_city.upper(), to_city.upper()
        with self.browser() as ctx:
            page = self.new_page(ctx)
            for date in dates:
                url = self.URL_TPL.format(fc=fc, tc=tc, date=date)
                self.logger.info("[fliggy] GET %s", url)
                captured = self.attach_xhr_collector(page, self.XHR_KEYS)
                try:
                    page.goto(url, wait_until="domcontentloaded")
                    page.wait_for_timeout(6000)
                    # 等 JSONP 返回，最多再等 10 秒
                    for _ in range(10):
                        if any((i.get("text") or "").strip() for i in captured):
                            break
                        page.wait_for_timeout(1000)
                    try:
                        page.mouse.wheel(0, 1500)
                    except Exception:
                        pass
                    page.wait_for_timeout(1500)

                    self._dump_captured(captured, f"fliggy_xhr_{date}")
                    offers = self._parse_captured(captured, date)
                    if window:
                        offers = [o for o in offers if self.in_window(o.get("depart_time"), window)]
                        if not offers:
                            self.logger.warning("[fliggy] 起飞时间段 %s-%s 内没有可售航班", *window)
                            self._sleep()
                            continue
                    best = self._lowest_offer(offers)
                    if best and best.get("price"):
                        results.append(FlightPrice(
                            platform=self.name,
                            from_city=from_city, to_city=to_city,
                            depart_date=date, price=float(best["price"]),
                            airline=best.get("airline") or "",
                            flight_no=best.get("flight_no") or "",
                            depart_time=best.get("depart_time") or "",
                            arrive_time=best.get("arrive_time") or "",
                            cabin=best.get("cabin") or "",
                        ))
                        self.logger.info("[fliggy] %s 最低价 ¥%.0f (%s %s %s)",
                                         date, best["price"], best.get("airline") or "",
                                         best.get("flight_no") or "",
                                         best.get("depart_time") or "")
                    else:
                        self.logger.warning("[fliggy] %s 未解析到价格", date)
                        self._debug_snapshot(page, f"nopx_{date}")
                except Exception as e:
                    self.logger.exception("[fliggy] %s 抓取异常: %s", date, e)
                self._sleep()
        return results

    # ---------- 解析 ----------
    @classmethod
    def _parse_captured(cls, captured: list, date: str) -> List[dict]:
        offers: List[dict] = []
        seen = set()
        for item in captured:
            if "searchow/search.htm" not in (item.get("url") or ""):
                continue
            obj = cls._jsonp_load(item.get("text") or "")
            if not obj:
                continue
            data = obj.get("data") or {}
            name_map = data.get("aircodeNameMap") or {}
            for f in data.get("flight") or []:
                dep = (f.get("depTime") or "") if isinstance(f, dict) else ""
                if date and dep and not dep.startswith(date):
                    continue
                offer = cls._flight_to_offer(f, name_map)
                if not offer or not offer.get("price"):
                    continue
                key = (offer["flight_no"], offer["depart_time"], offer["price"])
                if key in seen:
                    continue
                seen.add(key)
                offers.append(offer)
        return offers

    @staticmethod
    def _flight_to_offer(f: dict, name_map: dict) -> Optional[dict]:
        if not isinstance(f, dict):
            return None
        cabin = f.get("cabin") or {}
        price = FliggyCrawler._to_price(cabin.get("bestPrice")) \
            or FliggyCrawler._to_price(cabin.get("price"))
        if not price:
            return None
        code = f.get("airlineCode") or ""
        return {
            "airline": name_map.get(code) or code,
            "flight_no": f.get("flightNo") or "",
            "depart_time": (f.get("depTime") or "")[11:16],
            "arrive_time": (f.get("arrTime") or "")[11:16],
            "cabin": cabin.get("specialType") or "",
            "price": price,
        }

    @staticmethod
    def _jsonp_load(text: str) -> Optional[dict]:
        if not text:
            return None
        s = text.strip()
        i, j = s.find("{"), s.rfind("}")
        if i < 0 or j <= i:
            return None
        try:
            return json.loads(s[i:j + 1])
        except Exception:
            return None

    @staticmethod
    def _to_price(v: Any) -> Optional[float]:
        try:
            f = float(v)
            return f if f > 0 else None
        except (TypeError, ValueError):
            return None

    @staticmethod
    def _lowest_offer(offers: List[dict]) -> Optional[dict]:
        priced = [o for o in offers if o.get("price")]
        return min(priced, key=lambda o: o["price"]) if priced else None

    def _dump_captured(self, captured: list, tag: str):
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
            self.logger.info("[fliggy] 已保存 XHR: %s", path)
        except Exception:
            pass

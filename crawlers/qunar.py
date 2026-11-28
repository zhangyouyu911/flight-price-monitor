"""去哪儿机票：浏览器会话 + 公开报价页解析。

报价接口有访问频率限制，因此采用「浏览器获取会话 + 会话复用」的方式：
1. 每轮第一条航线优先复用已有会话；
2. 会话失效或返回受限时，回退浏览器重新获取；
3. 浏览器运行后会刷新会话，供后续查询复用。
"""
import os
import re
import json
import time
import urllib.parse
from typing import List, Optional

import httpx

from core.cities import name_for
from core.models import FlightPrice
from .base import BaseCrawler


class QunarCrawler(BaseCrawler):
    name = "qunar"
    use_mobile = True

    # 去哪儿单程列表 H5（用户提供的真实入口）
    URL_TPL = (
        "https://touch.qunar.com/ncs/page/flightlist"
        "?depCity={from_name}&arrCity={to_name}"
        "&goDate={date}&from=touch_index_search"
        "&child=0&baby=0&cabinType=0"
    )

    # 页面兼容脚本：让运行环境与移动端页面保持一致
    # 关键：移动端 UA 与桌面渲染参数不一致时，页面可能不下发会话参数
    _STEALTH_JS = r"""
    (function(){
      const define = (obj, prop, val) => {
        try { Object.defineProperty(obj, prop, {get: () => val, configurable: true}); } catch(e){}
      };
      // 基础导航器：对齐 iPhone Safari
      define(navigator, 'webdriver', undefined);
      define(navigator, 'languages', ['zh-CN','zh']);
      define(navigator, 'platform', 'iPhone');
      define(navigator, 'maxTouchPoints', 5);
      define(navigator, 'hardwareConcurrency', 6);
      define(navigator, 'vendor', 'Apple Computer, Inc.');
      try { delete navigator.deviceMemory; } catch(e){}
      // plugins 真机 Safari 为空
      define(navigator, 'plugins', []);
      window.chrome = undefined;

      // WebGL：对齐移动端 GPU 信息
      const APPLE_VENDOR = 'Apple Inc.';
      const APPLE_RENDERER = 'Apple GPU';
      const patchGL = (proto) => {
        if (!proto || !proto.getParameter) return;
        const orig = proto.getParameter;
        proto.getParameter = function(p){
          // UNMASKED_VENDOR_WEBGL=37445, UNMASKED_RENDERER_WEBGL=37446
          if (p === 37445) return APPLE_VENDOR;
          if (p === 37446) return APPLE_RENDERER;
          // VENDOR=7936, RENDERER=7937
          if (p === 7936) return 'WebKit';
          if (p === 7937) return 'WebKit WebGL';
          return orig.call(this, p);
        };
      };
      try { patchGL(WebGLRenderingContext.prototype); } catch(e){}
      try { patchGL(WebGL2RenderingContext.prototype); } catch(e){}

      // 触摸事件支持标记
      try {
        define(window, 'ontouchstart', null);
      } catch(e){}
    })();
    """

    # 去哪儿单程列表真实数据接口
    API_URL = "https://touch.qunar.com/flight/api/touchInnerList"

    # 受限占位响应特征
    RISK_CODE = 1999
    # token 有效期（保守取 20h，实际约 24h）
    TOKEN_TTL_S = 20 * 3600

    def login_url(self) -> str:
        # 触屏版登录入口，登录后 cookie 作用于 touch.qunar.com，与抓取同源
        return "https://user.qunar.com/mobile/login.jsp"

    # ==================== 主流程 ====================
    def fetch(self, from_city: str, to_city: str, dates: List[str],
              window=None) -> List[FlightPrice]:
        results: List[FlightPrice] = []
        for date in dates:
            try:
                offer = self._fetch_one(from_city, to_city, date, window)
            except Exception as e:
                self.logger.exception("[qunar] %s 抓取异常: %s", date, e)
                offer = None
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
                self.logger.info("[qunar] %s 最低价 ¥%.0f (%s %s %s)", date, offer["price"],
                                 offer.get("flight_no") or "", offer.get("airline") or "",
                                 offer.get("cabin") or "")
            else:
                self.logger.warning("[qunar] %s 未解析到价格", date)
            self._sleep()
        return results

    def _fetch_one(self, from_city: str, to_city: str, date: str,
                   window=None) -> Optional[dict]:
        """单日期抓取：优先 httpx，缺航班明细或失败时回退浏览器。返回含航班信息的报价。"""
        # 1) 优先 httpx（用缓存 token，省浏览器开销）
        offer = self._fetch_via_httpx(from_city, to_city, date, window)
        if offer is not None and offer.get("flight_no"):
            self.logger.info("[qunar] httpx 命中，省去浏览器")
            return offer
        # 2) httpx 缺明细（data 被前端混淆）或失败 → 浏览器单条查，从页面取明细
        if offer is None:
            self.logger.info("[qunar] httpx 未命中，回退浏览器")
        else:
            self.logger.info("[qunar] httpx 只有价格、缺航班明细，回退浏览器补全")
        browser_offer = self._fetch_via_browser(from_city, to_city, date, window)
        if browser_offer is not None:
            if offer is not None and not browser_offer.get("flight_no"):
                browser_offer = dict(browser_offer, price=offer["price"])
            return browser_offer
        return offer

    # ==================== httpx 续航 ====================
    def _fetch_via_httpx(self, from_city: str, to_city: str, date: str,
                         window=None) -> Optional[dict]:
        """用缓存 token 直接 httpx POST，返回价格或 None。"""
        token = self._load_token()
        if not token:
            return None

        from_name = name_for(from_city)
        to_name = name_for(to_city)

        # 按模板构造新 body：替换城市/日期/时间戳，保留会话字段
        body = dict(token["body_template"])
        body["depCity"] = from_name
        body["arrCity"] = to_name
        body["goDate"] = date
        body["firstRequest"] = True
        body["startNum"] = 0
        body["sort"] = 5
        body["_v"] = 2
        body["underageOption"] = ""
        now_ms = int(time.time() * 1000)
        body["r"] = now_ms
        body["st"] = now_ms - 1

        headers = dict(token["headers"])
        headers["referer"] = "https://touch.qunar.com/ncs/page/flightlist"
        cookies = dict(token["cookies"])

        try:
            r = httpx.post(
                self.API_URL,
                headers=headers,
                content=json.dumps(body, ensure_ascii=False, separators=(",", ":")),
                cookies=cookies,
                timeout=25,
            )
        except Exception as e:
            self.logger.warning("[qunar] httpx 请求异常: %s", e)
            return None

        if r.status_code != 200:
            self.logger.warning("[qunar] httpx status=%d", r.status_code)
            return None

        text = r.text
        self._dump_raw_text(text, f"httpx_{from_name}_{to_name}_{date}")

        if self._is_risk_text(text):
            self.logger.warning("[qunar] httpx 返回受限(1999)，可能是限流或会话过期")
            return None

        prices = self._extract_qunar_prices(text)
        if not prices:
            self.logger.warning("[qunar] httpx 响应无价格，len=%d", len(text))
            return None
        self.logger.info("[qunar] httpx 提取价格列表: %s", sorted(set(prices)))
        offer = self._extract_qunar_offer(text, window)
        if offer is None and window:
            self.logger.warning("[qunar] 起飞时间段 %s-%s 内未解析到航班明细", *window)
            return None
        return offer or {"price": float(min(prices))}

    @staticmethod
    def _is_risk_text(text: str) -> bool:
        try:
            obj = json.loads(text)
        except Exception:
            return False
        bstatus = obj.get("bstatus") or {}
        if bstatus.get("code") == QunarCrawler.RISK_CODE:
            return True
        if obj.get("ret") is False and obj.get("data") is None:
            return True
        return False

    # ==================== 浏览器单条查（兜底 + 刷新 token） ====================
    def _fetch_via_browser(self, from_city: str, to_city: str, date: str,
                           window=None) -> Optional[dict]:
        """浏览器跑一次页面：拦请求刷新 token + 解析响应拿价。

        一次浏览器调用同时完成三件事：
        1. 读取 touchInnerList 响应，保存请求参数（headers+cookies+body模板）
        2. 解析响应，提取价格
        3. 返回价格
        """
        from_name = name_for(from_city)
        to_name = name_for(to_city)
        url = self.URL_TPL.format(
            from_name=urllib.parse.quote(from_name),
            to_name=urllib.parse.quote(to_name),
            date=date,
        )
        self.logger.info("[qunar] 浏览器 GET %s", url)

        snap = {
            "headers": None, "body_template": None,
            "cookies": None, "response_text": None,
        }

        with self.browser() as ctx:
            try:
                ctx.add_init_script(self._STEALTH_JS)
            except Exception:
                pass
            page = self.new_page(ctx)

            def on_request(req):
                if "touchInnerList" in req.url and snap["headers"] is None:
                    snap["headers"] = dict(req.headers)
                    try:
                        snap["body_template"] = json.loads(req.post_data or "{}")
                    except Exception:
                        snap["body_template"] = {}
                    self.logger.info("[qunar] 读取请求，会话参数长度=%d",
                                    len(snap["body_template"].get("Bella", "")))

            def on_response(resp):
                if "touchInnerList" in resp.url and snap["response_text"] is None:
                    try:
                        snap["response_text"] = resp.text()
                    except Exception:
                        pass

            page.on("request", on_request)
            page.on("response", on_response)

            try:
                page.goto(url, wait_until="load")
                # 轮询等待请求+响应都拿到
                for _ in range(12):
                    page.wait_for_timeout(2000)
                    try:
                        page.mouse.wheel(0, 1500)
                    except Exception:
                        pass
                    if snap["response_text"] is not None:
                        break
            except Exception as e:
                self.logger.warning("[qunar] 浏览器页面异常: %s", e)

            # 导出 cookies
            try:
                ck = ctx.cookies()
                snap["cookies"] = {c["name"]: c["value"] for c in ck}
            except Exception:
                snap["cookies"] = {}

            # 页面渲染文本：响应 data 被前端混淆脚本处理时，用它补全航班明细
            try:
                snap["dom_text"] = page.inner_text("body")
            except Exception:
                snap["dom_text"] = ""

        # 存 token（供下次 httpx）
        if snap["headers"] and snap["body_template"] and snap["body_template"].get("Bella"):
            self._save_token(snap)
            self.logger.info("[qunar] token 已刷新，有效期 %dh", self.TOKEN_TTL_S // 3600)

        # 解析响应价格
        offer = None
        prices = []
        if snap["response_text"]:
            self._dump_raw_text(snap["response_text"], f"browser_{from_name}_{to_name}_{date}")
            prices = self._extract_qunar_prices(snap["response_text"])
            if prices:
                self.logger.info("[qunar] 浏览器提取价格列表: %s", sorted(set(prices)))
                offer = self._extract_qunar_offer(snap["response_text"], window)

        # 响应里没有结构化明细时，从页面渲染结果里取
        if (offer is None or not offer.get("flight_no")) and snap.get("dom_text"):
            dom_offers = self._extract_dom_offers(snap["dom_text"])
            if window:
                dom_offers = [o for o in dom_offers if self.in_window(o.get("depart_time"), window)]
            if dom_offers:
                best = min(dom_offers, key=lambda o: o["price"])
                if offer is None:
                    offer = best
                else:
                    merged = dict(best)
                    merged["price"] = offer["price"]
                    offer = merged
                self.logger.info("[qunar] 从页面补全航班明细: %s %s %s",
                                 best.get("flight_no"), best.get("airline"), best.get("depart_time"))

        if offer is None and prices:
            if window:
                self.logger.warning("[qunar] 起飞时间段 %s-%s 内未解析到航班明细", *window)
                return None
            offer = {"price": float(min(prices))}
        return offer

    # ==================== 页面文本解析（响应乱码时兜底） ====================
    @staticmethod
    def _extract_dom_offers(text: str) -> list:
        """从去哪儿列表页 innerText 解析航班报价。

        页面每条航班大致为：
            06:25 / 宝安T3 / 2时35分 / 09:00 / 遥墙 / 新海航｜金鹏航空Y87903 737-800 / 680
        """
        if not text:
            return []
        lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
        time_re = re.compile(r"^(\d{2}:\d{2})$")
        price_re = re.compile(r"^[¥￥]?\s*(\d{2,5})$")
        flight_re = re.compile(
            r"^(?P<air>[\u4e00-\u9fa5A-Za-z｜|·\s]+?)(?P<code>[A-Z0-9]{2}\d{3,4})(?:\s|$)")
        offers = []
        for i, line in enumerate(lines):
            m = flight_re.match(line)
            if not m:
                continue
            # 向上回溯取最近的两个时间（第一个是到达，第二个是起飞）
            times = []
            for j in range(i - 1, max(-1, i - 9), -1):
                if flight_re.match(lines[j]):
                    break
                t = time_re.match(lines[j])
                if t:
                    times.append(t.group(1))
                if len(times) == 2:
                    break
            if len(times) < 2:
                continue
            # 向下找最近的价格
            price = None
            for j in range(i + 1, min(len(lines), i + 4)):
                pm = price_re.match(lines[j])
                if pm:
                    price = float(pm.group(1))
                    break
            if price is None or not (100 <= price <= 50000):
                continue
            offers.append({
                "price": price,
                "airline": m.group("air").strip(),
                "flight_no": m.group("code"),
                "depart_time": times[1],
                "arrive_time": times[0],
                "cabin": "经济舱",
            })
        return offers


    # ==================== token 持久化 ====================
    @property
    def _token_path(self) -> str:
        return os.path.join(self.user_data_root, self.name, "token.json")

    def _load_token(self) -> Optional[dict]:
        try:
            with open(self._token_path, "r", encoding="utf-8") as f:
                obj = json.load(f)
        except Exception:
            return None
        updated_at = obj.get("updated_at", 0)
        if time.time() - updated_at > self.TOKEN_TTL_S:
            return None
        return obj

    def _save_token(self, snap: dict):
        os.makedirs(os.path.dirname(self._token_path), exist_ok=True)
        data = {
            "headers": snap["headers"],
            "body_template": snap["body_template"],
            "cookies": snap["cookies"],
            "updated_at": time.time(),
        }
        try:
            with open(self._token_path, "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False, indent=2)
        except Exception as e:
            self.logger.warning("[qunar] 保存 token 失败: %s", e)

    def _dump_raw_text(self, text: str, tag: str):
        """保存原始响应文本到 debug 目录，用于排查价格异常。"""
        if not self.debug or not text:
            return
        os.makedirs(self.debug_dir, exist_ok=True)
        safe_tag = re.sub(r'[^\w]', '_', tag)
        path = os.path.join(self.debug_dir, f"qunar_raw_{safe_tag}.txt")
        try:
            with open(path, "w", encoding="utf-8") as f:
                f.write(text)
            self.logger.info("[qunar] 已保存响应: %s (len=%d)", path, len(text))
        except Exception:
            pass

    # ==================== 价格解析 ====================
    @staticmethod
    def _extract_qunar_prices(text: str) -> list:
        """解析 touchInnerList JSON，提取航班最低价。

        去哪儿接口 data 字段是字符串化的 JSON（引号被转义为 \\"）。
        实测只有 minPrice 字段可信（航班最低价，与 DOM 渲染价一致）；
        totalPrice 字段含非价格数据（如 "127b"、4、42 等编码/附加费），
        不可作为价格候选。

        解析优先级：
        1) json.loads 全量解析 data 字符串，递归取 minPrice
        2) 兜底正则（兼容转义引号 \\" 形式）只取 minPrice
        """
        if not text:
            return []
        try:
            obj = json.loads(text)
        except Exception:
            return QunarCrawler._regex_extract_prices(text)

        data = obj.get("data")
        if isinstance(data, str):
            try:
                data = json.loads(data)
            except Exception:
                return QunarCrawler._regex_extract_prices(text)
        if not isinstance(data, dict):
            return QunarCrawler._regex_extract_prices(text)

        prices: list = []

        # 1) 顶层 minPrice（最可信，实测与 DOM 渲染价一致）
        v = data.get("minPrice")
        try:
            iv = int(float(v))
            if 100 <= iv <= 50000:
                prices.append(iv)
        except Exception:
            pass
        if prices:
            return prices

        # 2) 递归遍历航班节点，只取 minPrice（totalPrice 含非价格数据）
        def scan(node):
            if isinstance(node, dict):
                v = node.get("minPrice")
                if v is not None:
                    try:
                        iv = int(float(v))
                        if 100 <= iv <= 50000:
                            prices.append(iv)
                    except Exception:
                        pass
                for v in node.values():
                    if isinstance(v, (dict, list)):
                        scan(v)
            elif isinstance(node, list):
                for v in node:
                    scan(v)

        scan(data)
        if prices:
            return prices

        # 3) 兜底正则
        return QunarCrawler._regex_extract_prices(text)

    CABIN_DEGREE = {"P": "经济舱", "C": "公务舱", "F": "头等舱"}

    @staticmethod
    def _cabin_from_ext(node: dict) -> str:
        """直飞航班没有 cabinDegree，用 extparams 里的经济/公务最低价判断舱位。"""
        raw = node.get("extparams")
        if isinstance(raw, str):
            try:
                ext = json.loads(raw)
            except Exception:
                return ""
        elif isinstance(raw, dict):
            ext = raw
        else:
            return ""
        try:
            price = float(node.get("minPrice"))
        except (TypeError, ValueError):
            return ""
        try:
            if ext.get("businessClassMinPrice") is not None and float(ext["businessClassMinPrice"]) == price:
                return "公务舱"
            if ext.get("economyClassMinPrice") is not None and float(ext["economyClassMinPrice"]) == price:
                return "经济舱"
        except (TypeError, ValueError):
            pass
        return ""

    @classmethod
    def _extract_qunar_offer(cls, text: str, window=None) -> Optional[dict]:
        """从 touchInnerList 中取最低价报价，并附带航班号/航司/时间/舱位。"""
        if not text:
            return None
        offers: list = []
        try:
            obj = json.loads(text)
            data = obj.get("data")
            if isinstance(data, str):
                try:
                    data = json.loads(data)
                except Exception:
                    data = None
            if isinstance(data, dict):
                offers = cls._scan_offers(data)
        except Exception:
            offers = []

        # data 字符串被截断/插入干扰内容时，改用正则从转义 JSON 片段中提取明细
        if not offers:
            offers = cls._regex_offers(text)
        if not offers:
            return None
        if window:
            offers = [o for o in offers if cls.in_window(o.get("depart_time"), window)]
            if not offers:
                return None
        best = min(offers, key=lambda o: o["price"])
        if not best.get("flight_no"):
            detailed = [o for o in offers if o.get("flight_no")]
            if detailed:
                merged = dict(min(detailed, key=lambda o: o["price"]))
                merged["price"] = best["price"]
                best = merged
        return best

    @classmethod
    def _scan_offers(cls, data: dict) -> list:
        offers: list = []

        def scan(node):
            if isinstance(node, dict):
                v = node.get("minPrice")
                if v is not None:
                    try:
                        price = float(v)
                    except Exception:
                        price = None
                    if price is not None and 100 <= price <= 50000:
                        # 直飞在 binfo，中转在 binfo1
                        b = node.get("binfo") or node.get("binfo1") or {}
                        degree = b.get("cabinDegree") or ""
                        flight_no = node.get("code") or node.get("flightKey") or ""
                        airline = b.get("carrierSimpleName") or ""
                        if not airline:
                            names = b.get("name")
                            name0 = names[0] if isinstance(names, list) and names else (names or "")
                            if name0:
                                airline = (name0[:-len(flight_no)]
                                           if flight_no and name0.endswith(flight_no) else name0)
                        if not airline:
                            airline = node.get("mixFlightName") or ""
                        airline = str(airline).replace("\n", " ").strip()
                        offers.append({
                            "price": price,
                            "airline": airline,
                            "flight_no": flight_no,
                            "depart_time": b.get("depTime") or "",
                            "arrive_time": b.get("arrTime") or "",
                            "cabin": cls.CABIN_DEGREE.get(degree, "") or cls._cabin_from_ext(node),
                        })
                for v in node.values():
                    if isinstance(v, (dict, list)):
                        scan(v)
            elif isinstance(node, list):
                for v in node:
                    scan(v)

        scan(data)
        return offers

    @staticmethod
    def _regex_offers(text: str) -> list:
        """从被截断或插入干扰内容的 JSON 文本中按片段提取航班明细。

        响应 data 字符串会被截断/插入脏片段，无法整体 json.loads，
        但 binfo 中 depTime/arrTime/code/name 与后续 minPrice 基本完整，
        故以每个 minPrice 为锚点，向前回溯最近的 binfo 片段解析。
        """
        B = r'\\{0,6}"'
        re_code = re.compile(B + r'code' + B + r'\s*:\s*' + B + r'([A-Z0-9]{2}\d{3,4})')
        re_dep = re.compile(B + r'depTime' + B + r'\s*:\s*' + B + r'(\d{2}:\d{2})')
        re_arr = re.compile(B + r'arrTime' + B + r'\s*:\s*' + B + r'(\d{2}:\d{2})')
        re_name = re.compile(B + r'name' + B + r'\s*:\s*\[\s*' + B + r'([^"\\]+)')
        re_go = re.compile(B + r'goTime' + B + r'\s*:\s*' + B + r'(\d{2}:\d{2})')
        re_degree = re.compile(B + r'cabinDegree' + B + r'\s*:\s*' + B + r'([A-Z])')
        re_econ = re.compile(B + r'economyClassMinPrice' + B + r'\s*:\s*(\d+)')
        re_biz = re.compile(B + r'businessClassMinPrice' + B + r'\s*:\s*(\d+)')
        re_min = re.compile(B + r'minPrice' + B + r'\s*:\s*' + B + r'(\d{3,5})')
        re_dur = re.compile(B + r'totalDuration' + B + r'\s*:\s*' + B + r'(\d+)时(\d+)分')

        merged: dict = {}
        order: list = []
        for m in re_min.finditer(text):
            price = int(m.group(1))
            if not (100 <= price <= 50000):
                continue
            binstart = text.rfind("binfo", 0, m.start())
            seg = text[max(0, binstart - 10):m.start()][-2500:] if binstart != -1 \
                else text[max(0, m.start() - 2000):m.start()]
            tail = text[m.start():m.start() + 1000]

            code_m = re_code.search(seg)
            dep_m = re_dep.search(seg) or re_go.search(tail)
            arr_m = re_arr.search(seg)
            name_m = re_name.search(seg)
            degree_m = re_degree.search(seg)

            flight_no = code_m.group(1) if code_m else ""
            airline = (name_m.group(1).strip() if name_m else "")
            if airline and flight_no and airline.endswith(flight_no):
                airline = airline[:-len(flight_no)].strip()

            depart_time = dep_m.group(1) if dep_m else ""
            arrive_time = arr_m.group(1) if arr_m else ""
            if not arrive_time and depart_time:
                dur = re_dur.search(seg)
                if dur:
                    arrive_time = QunarCrawler._add_minutes(
                        depart_time, int(dur.group(1)) * 60 + int(dur.group(2)))

            cabin = QunarCrawler.CABIN_DEGREE.get(degree_m.group(1), "") if degree_m else ""
            if not cabin:
                econ = re_econ.search(tail)
                biz = re_biz.search(tail)
                if econ and int(econ.group(1)) == price:
                    cabin = "经济舱"
                elif biz and int(biz.group(1)) == price:
                    cabin = "公务舱"

            key = (flight_no, price)
            item = {
                "price": float(price),
                "airline": airline,
                "flight_no": flight_no,
                "depart_time": depart_time,
                "arrive_time": arrive_time,
                "cabin": cabin,
            }
            cur = merged.get(key)
            if cur is None:
                merged[key] = item
                order.append(key)
            else:
                for f in ("airline", "depart_time", "arrive_time", "cabin"):
                    if not cur[f] and item[f]:
                        cur[f] = item[f]
        return [merged[k] for k in order]

    @staticmethod
    def _add_minutes(hhmm: str, minutes: int) -> str:
        try:
            h, m = hhmm.split(":")
            total = (int(h) * 60 + int(m) + minutes) % (24 * 60)
        except Exception:
            return ""
        return f"{total // 60:02d}:{total % 60:02d}"

    @staticmethod
    def _regex_extract_prices(text: str) -> list:
        """正则兜底：只取 minPrice，要求值后跟引号闭合（排除 "127b" 等非数字值）。

        实测 totalPrice 字段含 "127b"、"4" 等非价格数据，
        故正则只匹配 minPrice 且要求数字后紧跟引号。
        """
        prices: list = []
        # minPrice":"910" 或 minPrice\":\"910\"  要求数字后有引号闭合
        for m in re.finditer(
            r'minPrice\\?["\']\s*:\s*\\?["\'](\d{3,5})\\?["\']',
            text,
        ):
            try:
                prices.append(int(m.group(1)))
            except Exception:
                pass
        return [p for p in prices if 100 <= p <= 50000]

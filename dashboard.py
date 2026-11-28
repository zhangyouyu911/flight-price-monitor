"""机票监控 · 本地可视化看板（零额外依赖）

用法:
    python dashboard.py                    # 默认 http://127.0.0.1:8000
    python dashboard.py --port 8765        # 指定端口
    python dashboard.py -c my.yaml         # 指定配置文件
"""
from __future__ import annotations

import argparse
import json
import os
import re
import socket
import sqlite3
import subprocess
import sys
import threading
from datetime import date, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import yaml

from core.cities import CITY_NAMES, city_names, code_for, name_for

BASE_DIR = Path(__file__).resolve().parent
WEB_DIR = BASE_DIR / "web"
CONFIG_PATH = BASE_DIR / "config.yaml"

PLATFORMS = {
    "ctrip": "携程",
    "fliggy": "飞猪",
    "tongcheng": "同程",
    "qunar": "去哪儿",
    "tuniu": "途牛",
}

_run_lock = threading.Lock()
_run_state: dict = {"proc": None, "started_at": "", "returncode": None, "log_path": ""}


# ---------- 配置读写 ----------
def load_config() -> dict:
    if not CONFIG_PATH.exists():
        return {}
    with open(CONFIG_PATH, "r", encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def save_config(cfg: dict) -> None:
    text = yaml.safe_dump(cfg, allow_unicode=True, sort_keys=False,
                          default_flow_style=False)
    with open(CONFIG_PATH, "w", encoding="utf-8") as f:
        f.write("# 本文件由可视化看板保存生成（原注释不再保留）\n" + text)


def jsonable(obj):
    """把 YAML 解析出的 date 等类型转成可 JSON 序列化的值。"""
    if isinstance(obj, dict):
        return {str(k): jsonable(v) for k, v in obj.items()}
    if isinstance(obj, (list, tuple)):
        return [jsonable(v) for v in obj]
    if isinstance(obj, (datetime, date)):
        return obj.isoformat()
    return obj


def db_path() -> Path:
    rel = ((load_config().get("output") or {}).get("db_path")) or "data/prices.db"
    p = Path(rel)
    return p if p.is_absolute() else BASE_DIR / p


# ---------- 数据查询 ----------
def config_series(cfg: dict) -> list:
    out = []
    for r in cfg.get("routes") or []:
        from_code = str(r.get("from") or code_for(r.get("from_name")) or "")
        to_code = str(r.get("to") or code_for(r.get("to_name")) or "")
        from_name = str(r.get("from_name") or name_for(from_code))
        to_name = str(r.get("to_name") or name_for(to_code))
        threshold = float(r.get("alert_threshold") or 0)
        round_trip = bool(r.get("return_dates"))
        dep_from = str(r.get("dep_time_from") or "")
        dep_to = str(r.get("dep_time_to") or "")
        ret_from = str(r.get("return_dep_time_from") or "")
        ret_to = str(r.get("return_dep_time_to") or "")
        win_map = {}
        for w in r.get("date_windows") or []:
            d = str(w.get("date") or "")
            if d:
                win_map[d] = (str(w.get("from") or ""), str(w.get("to") or ""))
        for d in r.get("dates") or []:
            day = str(d)
            day_from, day_to = win_map.get(day, (dep_from, dep_to))
            out.append({
                "key": f"{from_code}-{to_code}-{day}",
                "from": from_code,
                "from_name": from_name,
                "to": to_code,
                "to_name": to_name,
                "date": day,
                "threshold": threshold,
                "history": False,
                "leg": "out" if round_trip else "",
                "dep_from": day_from,
                "dep_to": day_to,
            })
        # 往返：返程按反向航线抓取
        ret_win_map = {}
        for w in r.get("return_date_windows") or []:
            d = str(w.get("date") or "")
            if d:
                ret_win_map[d] = (str(w.get("from") or ""), str(w.get("to") or ""))
        for d in r.get("return_dates") or []:
            day = str(d)
            day_from, day_to = ret_win_map.get(day, (ret_from, ret_to))
            out.append({
                "key": f"{to_code}-{from_code}-{day}",
                "from": to_code,
                "from_name": to_name,
                "to": from_code,
                "to_name": from_name,
                "date": day,
                "threshold": threshold,
                "history": False,
                "leg": "return",
                "dep_from": day_from,
                "dep_to": day_to,
            })
    return out


def build_overview() -> dict:
    cfg = load_config()
    series = config_series(cfg)
    known = {s["key"] for s in series}
    latest: dict = {}
    p = db_path()

    if p.exists():
        conn = sqlite3.connect(str(p))
        conn.row_factory = sqlite3.Row
        try:
            rows = conn.execute(
                "SELECT from_city, to_city, depart_date, platform, price, fetched_at, "
                "airline, flight_no, depart_time, arrive_time, cabin "
                "FROM flight_prices ORDER BY id DESC"
            ).fetchall()
        finally:
            conn.close()

        seen = set()
        for row in rows:
            key = f"{row['from_city']}-{row['to_city']}-{row['depart_date']}"
            if key not in known:
                known.add(key)
                series.append({
                    "key": key,
                    "from": row["from_city"], "from_name": name_for(row["from_city"]),
                    "to": row["to_city"], "to_name": name_for(row["to_city"]),
                    "date": row["depart_date"], "threshold": 0,
                    "history": True, "leg": "",
                    "dep_from": "", "dep_to": "",
                })
            sk = (key, row["platform"])
            if sk in seen:
                continue
            seen.add(sk)
            latest.setdefault(key, []).append({
                "platform": row["platform"],
                "price": row["price"],
                "fetched_at": row["fetched_at"],
                "airline": row["airline"] or "",
                "flight_no": row["flight_no"] or "",
                "depart_time": row["depart_time"] or "",
                "arrive_time": row["arrive_time"] or "",
                "cabin": row["cabin"] or "",
            })

    for items in latest.values():
        items.sort(key=lambda x: x["price"])

    return {
        "routes": series,
        "latest": latest,
        "platforms": PLATFORMS,
        "cities": city_names(),
        "db_path": str(p),
        "config": jsonable(cfg),
    }


def build_history(from_city: str, to_city: str, depart_date: str) -> dict:
    p = db_path()
    points = []
    if p.exists():
        conn = sqlite3.connect(str(p))
        conn.row_factory = sqlite3.Row
        try:
            rows = conn.execute(
                "SELECT platform, price, fetched_at FROM flight_prices "
                "WHERE from_city=? AND to_city=? AND depart_date=? "
                "ORDER BY fetched_at ASC, id ASC LIMIT 5000",
                (from_city, to_city, depart_date),
            ).fetchall()
        finally:
            conn.close()
        points = [{"platform": r["platform"], "price": r["price"],
                   "fetched_at": r["fetched_at"]} for r in rows]

    threshold = 0
    for s in config_series(load_config()):
        if (s["from"], s["to"], s["date"]) == (from_city, to_city, depart_date):
            threshold = s["threshold"]
            break
    return {"points": points, "threshold": threshold}


def _threshold_for(from_city: str, to_city: str, depart_date: str) -> float:
    for s in config_series(load_config()):
        if (s["from"], s["to"], s["date"]) == (from_city, to_city, depart_date):
            return float(s["threshold"])
    return 0


def _curve_point(row: sqlite3.Row, x: str) -> dict:
    return {
        "x": x,
        "price": float(row["price"]),
        "platform": row["platform"],
        "airline": row["airline"] or "",
        "flight_no": row["flight_no"] or "",
        "depart_time": row["depart_time"] or "",
        "arrive_time": row["arrive_time"] or "",
        "cabin": row["cabin"] or "",
    }


_DETAIL_FIELDS = ("airline", "flight_no", "depart_time", "arrive_time", "cabin")


def _detail_score(pt: dict) -> int:
    """同价位时优先选明细更全的一条（有航班号/舱位等）。"""
    return sum(1 for k in _DETAIL_FIELDS if pt.get(k))


def build_curve(from_city: str, to_city: str, depart_date: str, scope: str = "month") -> dict:
    """价格曲线：
    - daily: 本月（或全部）每天的最低价
    - hourly: 每小时的最低价
    - refreshes: 每轮抓取的全平台最低价；连续价格相同则不新增点
    """
    now = datetime.now()
    start_dt = None if scope == "all" else datetime(now.year, now.month, 1)

    sql = ("SELECT platform, price, fetched_at, airline, flight_no, depart_time, "
           "arrive_time, cabin FROM flight_prices "
           "WHERE from_city=? AND to_city=? AND depart_date=?")
    args: list = [from_city, to_city, depart_date]
    if start_dt is not None:
        sql += " AND fetched_at>=?"
        args.append(start_dt.strftime("%Y-%m-%d %H:%M:%S"))
    sql += " ORDER BY fetched_at ASC, id ASC"

    rows: list = []
    p = db_path()
    if p.exists():
        conn = sqlite3.connect(str(p))
        conn.row_factory = sqlite3.Row
        try:
            rows = conn.execute(sql, args).fetchall()
        finally:
            conn.close()

    # 每天最低价：同价取明细更全的一条
    by_day: dict = {}
    for row in rows:
        day = row["fetched_at"][:10]
        pt = _curve_point(row, row["fetched_at"])
        cur = by_day.get(day)
        if (cur is None or pt["price"] < cur["price"]
                or (pt["price"] == cur["price"] and _detail_score(pt) >= _detail_score(cur))):
            by_day[day] = pt

    daily = [dict(pt, day=pt["x"][:10]) for pt in by_day.values()]
    daily.sort(key=lambda pt: pt["x"])

    # 每小时最低价：同一小时内取最低，便于当天也能看到多个点
    by_hour: dict = {}
    for row in rows:
        hour = row["fetched_at"][:13] + ":00:00"
        pt = _curve_point(row, hour)
        cur = by_hour.get(hour)
        if (cur is None or pt["price"] < cur["price"]
                or (pt["price"] == cur["price"] and _detail_score(pt) >= _detail_score(cur))):
            by_hour[hour] = pt
    hourly = sorted(by_hour.values(), key=lambda pt: pt["x"])

    # 每轮抓取：时间相近（<=10 分钟）的各平台记录视为同一轮，取全平台最低价
    round_gap = 10 * 60
    rounds: list = []
    last_epoch = None
    for row in rows:
        try:
            epoch = datetime.strptime(row["fetched_at"], "%Y-%m-%d %H:%M:%S").timestamp()
        except ValueError:
            continue
        pt = _curve_point(row, row["fetched_at"])
        if last_epoch is None or epoch - last_epoch > round_gap:
            rounds.append([row["fetched_at"], pt])
        else:
            cur = rounds[-1][1]
            if (pt["price"] < cur["price"]
                    or (pt["price"] == cur["price"] and _detail_score(pt) > _detail_score(cur))):
                rounds[-1][1] = pt
        last_epoch = epoch

    refreshes: list = []
    prev = None
    for first_ts, pt in rounds:
        if prev is not None and pt["price"] == prev:
            # 价格未变化：不新增曲线点，但可用更完整的明细补全上一个点
            last = refreshes[-1]
            if _detail_score(pt) > _detail_score(last):
                last.update({k: pt[k] for k in ("platform",) + _DETAIL_FIELDS})
            continue
        pt["x"] = first_ts
        refreshes.append(pt)
        prev = pt["price"]

    # 全部记录：每轮抓取都保留（不按价格去重），用于看到所有刷新点
    all_rounds: list = []
    for first_ts, pt in rounds:
        p = dict(pt)
        p["x"] = first_ts
        all_rounds.append(p)

    start = start_dt.strftime("%Y-%m-%d") if start_dt else (daily[0]["day"] if daily else "")
    return {
        "scope": scope,
        "start": start,
        "end": now.strftime("%Y-%m-%d %H:%M:%S"),
        "daily": daily,
        "hourly": hourly,
        "refreshes": refreshes,
        "all": all_rounds,
        "threshold": _threshold_for(from_city, to_city, depart_date),
    }


# ---------- 配置保存校验 ----------
def _pick(value, default):
    return default if value is None or value == "" else value


def _num(value, name: str, minimum=None, maximum=None) -> float:
    try:
        v = float(value)
    except (TypeError, ValueError):
        raise ValueError(f"{name} 必须是数字，当前填写的是「{value}」")
    if minimum is not None and maximum is not None and not (minimum <= v <= maximum):
        raise ValueError(f"{name} 必须在 {minimum} 到 {maximum} 之间，当前填写的是 {_tidy(v)}")
    if minimum is not None and v < minimum:
        raise ValueError(f"{name} 不能小于 {minimum}，当前填写的是 {_tidy(v)}")
    if maximum is not None and v > maximum:
        raise ValueError(f"{name} 不能大于 {maximum}，当前填写的是 {_tidy(v)}")
    return v


def _tidy(v: float):
    return int(v) if float(v).is_integer() else round(v, 2)


def _parse_dates(raw, name: str = "日期") -> list:
    """把 'YYYY-MM-DD' 字符串或数组整理成去重后的日期列表，并校验格式。"""
    if isinstance(raw, str):
        raw = [raw]
    if not isinstance(raw, list):
        return []
    dates = []
    for value in raw:
        d = str(value).strip()
        if not d:
            continue
        try:
            datetime.strptime(d, "%Y-%m-%d")
        except ValueError:
            raise ValueError(f"{name}：{d} 格式错误（应为 YYYY-MM-DD）")
        if d not in dates:
            dates.append(d)
    return dates


_TIME_RE = re.compile(r"^(\d{1,2}):([0-5]\d)$")


def _time(value, name: str) -> str:
    """校验可选的 HH:MM 起飞时间，统一补零；空值返回空串。"""
    s = str(value or "").strip()
    if not s:
        return ""
    m = _TIME_RE.match(s)
    if not m or int(m.group(1)) > 23:
        raise ValueError(f"{name} 格式错误: {s}（应为 HH:MM，例如 08:00）")
    return f"{int(m.group(1)):02d}:{m.group(2)}"


def _minutes(hhmm: str) -> int:
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def _date_windows(raw, name: str):
    """把 [{date, dep_time_from, dep_time_to}] 解析成 [{date, from, to}]，按日期去重。"""
    result = []
    seen = set()
    for idx, w in enumerate(raw, 1):
        if not isinstance(w, dict):
            raise ValueError(f"{name} 第 {idx} 行：日期行格式错误")
        day_list = _parse_dates(w.get("date"), f"{name} 第 {idx} 行日期")
        if not day_list:
            raise ValueError(f"{name} 第 {idx} 行：未选择日期")
        day = day_list[0]
        if day in seen:
            continue
        seen.add(day)
        w_from = _time(w.get("dep_time_from"), f"{name} {day} 最早起飞时间")
        w_to = _time(w.get("dep_time_to"), f"{name} {day} 最晚起飞时间")
        if w_from and w_to and _minutes(w_from) > _minutes(w_to):
            raise ValueError(f"{name} {day} 最早 {w_from} 不能晚于最晚 {w_to}")
        result.append({"date": day, "from": w_from, "to": w_to})
    return result


def apply_payload(payload: dict) -> dict:
    if not isinstance(payload, dict):
        raise ValueError("请求体必须是 JSON 对象")
    cfg = json.loads(json.dumps(jsonable(load_config())))

    raw_routes = payload.get("routes")
    if not isinstance(raw_routes, list):
        raise ValueError("配置格式错误：routes 必须是数组")
    routes = []
    for i, r in enumerate(raw_routes, 1):
        def resolve_city(name_value, code_value, label):
            city_name = str(name_value or "").strip()
            code = str(code_value or "").strip().upper()
            if city_name:
                c = code_for(city_name)
                if not c:
                    raise ValueError(
                        f"第 {i} 条航线：{label}「{city_name}」未收录，请从下拉候选中选择")
                return c
            if not code:
                raise ValueError(f"第 {i} 条航线：{label}不能为空")
            if code not in CITY_NAMES:
                raise ValueError(f"第 {i} 条航线：{label}代码「{code}」无法识别")
            return code

        frm = resolve_city(r.get("from_name"), r.get("from"), "出发城市")
        to = resolve_city(r.get("to_name"), r.get("to"), "到达城市")
        from_name, to_name = name_for(frm), name_for(to)
        route_label = f"第 {i} 条航线（{from_name}→{to_name}）"

        raw_windows = r.get("date_windows")
        if isinstance(raw_windows, list) and raw_windows:
            date_windows = _date_windows(raw_windows, f"{route_label}出发")
            dates = [w["date"] for w in date_windows]
        else:
            # 兼容旧格式：全局日期列表 + 统一时间段
            dates = _parse_dates(r.get("dates"), f"{route_label}出发日期")
            dep_from = _time(r.get("dep_time_from"), f"{route_label} 最早起飞时间")
            dep_to = _time(r.get("dep_time_to"), f"{route_label} 最晚起飞时间")
            if dep_from and dep_to and _minutes(dep_from) > _minutes(dep_to):
                raise ValueError(f"{route_label}：最早 {dep_from} 不能晚于最晚 {dep_to}")
            date_windows = [{"date": d, "from": dep_from, "to": dep_to} for d in dates]
        if not dates:
            raise ValueError(f"{route_label}：至少需要选择一个出发日期")

        raw_ret_windows = r.get("return_date_windows")
        if isinstance(raw_ret_windows, list) and raw_ret_windows:
            return_windows = _date_windows(raw_ret_windows, f"{route_label}返程")
            return_dates = [w["date"] for w in return_windows]
        else:
            return_dates = _parse_dates(r.get("return_dates"), f"{route_label}返程日期")
            ret_from = _time(r.get("return_dep_time_from"), f"{route_label} 返程最早起飞时间")
            ret_to = _time(r.get("return_dep_time_to"), f"{route_label} 返程最晚起飞时间")
            if ret_from and ret_to and _minutes(ret_from) > _minutes(ret_to):
                raise ValueError(f"{route_label}返程：最早 {ret_from} 不能晚于最晚 {ret_to}")
            return_windows = [{"date": d, "from": ret_from, "to": ret_to} for d in return_dates]

        item = {
            "from": frm,
            "from_name": from_name,
            "to": to,
            "to_name": to_name,
            "dates": dates,
            "alert_threshold": _tidy(_num(_pick(r.get("alert_threshold"), 0),
                                          f"{route_label} 低价阈值", 0)),
        }
        windows_with_time = [w for w in date_windows if w["from"] or w["to"]]
        if windows_with_time:
            item["date_windows"] = windows_with_time
        if return_dates:
            item["return_dates"] = return_dates
            ret_with_time = [w for w in return_windows if w["from"] or w["to"]]
            if ret_with_time:
                item["return_date_windows"] = ret_with_time
        routes.append(item)
    if not routes:
        raise ValueError("航线配置：至少需要保留一条航线")

    raw_platforms = payload.get("platforms")
    if not isinstance(raw_platforms, list):
        raise ValueError("配置格式错误：platforms 必须是数组")
    platforms = [p for p in raw_platforms if p in PLATFORMS]
    if not platforms:
        raise ValueError("监控平台：至少需要选择一个平台")

    sch = payload.get("schedule") or {}
    interval = _num(_pick(sch.get("interval_minutes"), 90), "调度-抓取间隔（分钟）", 1, 1440)
    jitter = _num(_pick(sch.get("jitter_minutes"), 0), "调度-随机扰动（分钟）", 0, 1440)

    crawler = payload.get("crawler") or {}
    timeout = _num(_pick(crawler.get("timeout_seconds"), 45), "爬虫-超时时间（秒）", 5, 300)
    dmin = _num(_pick(crawler.get("delay_min"), 5), "爬虫-最小请求间隔（秒）", 0, 300)
    dmax = _num(_pick(crawler.get("delay_max"), 15), "爬虫-最大请求间隔（秒）", 0, 300)
    if dmin > dmax:
        raise ValueError(f"爬虫设置：最小请求间隔 {_tidy(dmin)} 秒不能大于最大请求间隔 {_tidy(dmax)} 秒")

    notifier = payload.get("notifier") or {}
    sc = notifier.get("serverchan") or {}
    drop = _num(_pick(notifier.get("push_drop_min"), 30), "推送-降价阈值（元）", 0)
    rise = _num(_pick(notifier.get("push_rise_min"), 50), "推送-涨价阈值（元）", 0)

    cfg["routes"] = routes
    cfg["platforms"] = platforms
    cfg.setdefault("schedule", {}).update({
        "interval_minutes": _tidy(interval),
        "jitter_minutes": _tidy(jitter),
        "run_on_start": bool(sch.get("run_on_start", True)),
    })
    cfg.setdefault("crawler", {}).update({
        "headless": bool(crawler.get("headless", True)),
        "timeout_seconds": _tidy(timeout),
        "delay_min": _tidy(dmin),
        "delay_max": _tidy(dmax),
        "debug": bool(crawler.get("debug", False)),
    })
    nt = cfg.setdefault("notifier", {})
    nt["push_drop_min"] = _tidy(drop)
    nt["push_rise_min"] = _tidy(rise)
    nt.setdefault("serverchan", {}).update({
        "enabled": bool(sc.get("enabled", False)),
        "send_key": str(sc.get("send_key") or "").strip(),
        "channel": str(sc.get("channel") or "").strip(),
    })
    return cfg


# ---------- 触发抓取 ----------
def start_run():
    with _run_lock:
        proc = _run_state.get("proc")
        if proc is not None and proc.poll() is None:
            return False, "已有抓取任务在运行"
        log_path = BASE_DIR / "logs" / "web_run.log"
        log_path.parent.mkdir(parents=True, exist_ok=True)
        env = dict(os.environ, PYTHONIOENCODING="utf-8")
        with open(log_path, "w", encoding="utf-8") as f:
            proc = subprocess.Popen(
                [sys.executable, "main.py", "--once", "-c", str(CONFIG_PATH)],
                cwd=str(BASE_DIR),
                stdout=f, stderr=subprocess.STDOUT, env=env,
            )
        _run_state.update(
            proc=proc,
            started_at=datetime.now().strftime("%H:%M:%S"),
            returncode=None,
            log_path=str(log_path),
        )
        return True, "已开始抓取"


def run_status() -> dict:
    proc = _run_state.get("proc")
    running = bool(proc is not None and proc.poll() is None)
    if proc is not None and not running:
        _run_state["returncode"] = proc.returncode
    log = []
    lp = _run_state.get("log_path")
    if lp and Path(lp).exists():
        try:
            lines = Path(lp).read_text(encoding="utf-8", errors="ignore").splitlines()
            log = lines[-80:]
        except OSError:
            pass
    return {
        "running": running,
        "returncode": _run_state.get("returncode"),
        "started_at": _run_state.get("started_at"),
        "log": log,
    }


# ---------- HTTP ----------
class Handler(BaseHTTPRequestHandler):
    server_version = "FlightPriceMonitor/1.0"

    def log_message(self, fmt, *args):  # 静默访问日志
        pass

    def _json(self, obj, code: int = 200):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _error(self, message: str, code: int = 400):
        self._json({"error": message}, code)

    def _body(self) -> dict:
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        try:
            data = json.loads(raw.decode("utf-8") or "{}")
        except (ValueError, UnicodeDecodeError):
            raise ValueError("请求体不是合法 JSON")
        if not isinstance(data, dict):
            raise ValueError("请求体必须是 JSON 对象")
        return data

    def _index(self):
        file = WEB_DIR / "index.html"
        if not file.exists():
            return self._error("web/index.html 不存在", 500)
        data = file.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        path = url.path
        try:
            if path in ("/", "/index.html"):
                self._index()
            elif path == "/api/overview":
                self._json(build_overview())
            elif path == "/api/history":
                q = parse_qs(url.query)
                self._json(build_history(
                    (q.get("from") or [""])[0],
                    (q.get("to") or [""])[0],
                    (q.get("date") or [""])[0],
                ))
            elif path == "/api/curve":
                q = parse_qs(url.query)
                self._json(build_curve(
                    (q.get("from") or [""])[0],
                    (q.get("to") or [""])[0],
                    (q.get("date") or [""])[0],
                    (q.get("scope") or ["month"])[0],
                ))
            elif path == "/api/run/status":
                self._json(run_status())
            else:
                self._error("not found", 404)
        except Exception as e:  # noqa: BLE001
            self._error(str(e), 500)

    def do_POST(self):
        path = urlparse(self.path).path
        try:
            if path == "/api/config":
                cfg = apply_payload(self._body())
                save_config(cfg)
                self._json({"ok": True, "config": jsonable(load_config())})
            elif path == "/api/run":
                ok, msg = start_run()
                self._json({"ok": ok, "message": msg}, 200 if ok else 409)
            else:
                self._error("not found", 404)
        except ValueError as e:
            self._error(str(e), 400)
        except Exception as e:  # noqa: BLE001
            self._error(str(e), 500)


def local_ip_addresses() -> list:
    """列出本机可被手机访问的局域网 IPv4 地址。"""
    ips = set()
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if not ip.startswith("127."):
                ips.add(ip)
    except OSError:
        pass
    # 通过默认出口网卡探测，避免多网卡时遗漏
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("223.5.5.5", 80))
            ips.add(s.getsockname()[0])
    except OSError:
        pass
    return sorted(ips)


def main():
    global CONFIG_PATH
    ap = argparse.ArgumentParser(description="机票监控 可视化看板")
    ap.add_argument("-c", "--config", default="config.yaml", help="配置文件路径")
    ap.add_argument("--host", default="127.0.0.1", help="监听地址")
    ap.add_argument("--port", type=int, default=8000, help="监听端口")
    ap.add_argument("--lan", action="store_true",
                    help="监听 0.0.0.0，供同一局域网的手机访问")
    args = ap.parse_args()

    CONFIG_PATH = Path(args.config)
    if not CONFIG_PATH.is_absolute():
        CONFIG_PATH = BASE_DIR / CONFIG_PATH
    if not CONFIG_PATH.exists():
        print(f"配置文件不存在: {CONFIG_PATH}", file=sys.stderr)
        sys.exit(1)

    host = "0.0.0.0" if args.lan else args.host
    httpd = ThreadingHTTPServer((host, args.port), Handler)
    print(f"看板已启动: http://{host}:{args.port}  (Ctrl+C 退出)")
    if host in ("0.0.0.0", "::"):
        for ip in local_ip_addresses():
            print(f"手机访问: http://{ip}:{args.port}")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()

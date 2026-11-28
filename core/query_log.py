"""查询流水落盘：把每次平台查询结果追加到按天 CSV，方便事后查看。

每个自然日一个文件：data/queries/queries-YYYY-MM-DD.csv
表头只用中文，UTF-8 BOM，可直接用 Excel 打开。
"""
from __future__ import annotations

import csv
import threading
from datetime import datetime
from pathlib import Path

PLATFORM_NAMES = {
    "ctrip": "携程",
    "fliggy": "飞猪",
    "tongcheng": "同程",
    "qunar": "去哪儿",
    "tuniu": "途牛",
}

FIELDS = [
    "查询时间", "轮次", "平台", "出发城市", "到达城市", "出发日期",
    "起飞时间段", "是否成功", "价格", "航司", "航班号",
    "起飞时间", "到达时间", "舱位", "耗时(毫秒)", "备注",
]


class QueryLogger:
    """按天追加 CSV 的查询流水；写盘失败不影响抓取主流程。"""

    def __init__(self, directory: str = "data/queries"):
        self.dir = Path(directory)
        self._lock = threading.Lock()

    def log_many(self, route, platform: str, prices, elapsed_ms: int, round_id: str,
                 date: str = "", window=None) -> None:
        if window is None:
            window = route.window()
        if not date:
            date = ",".join(route.dates)
        base = {
            "round_id": round_id,
            "platform": platform,
            "from_city": route.from_code,
            "from_name": route.from_name,
            "to_city": route.to_code,
            "to_name": route.to_name,
            "window": window,
            "elapsed_ms": elapsed_ms,
        }
        if prices:
            for p in prices:
                self._write(dict(
                    base, depart_date=p.depart_date, ok=True, price=p.price,
                    airline=p.airline, flight_no=p.flight_no,
                    depart_time=p.depart_time, arrive_time=p.arrive_time, cabin=p.cabin,
                ))
        else:
            self._write(dict(
                base, depart_date=date, ok=False, note="未返回价格",
            ))

    def _write(self, record: dict) -> None:
        now = datetime.now()
        window = record.get("window")
        price = record.get("price")
        row = [
            now.strftime("%Y-%m-%d %H:%M:%S"),
            record.get("round_id", ""),
            PLATFORM_NAMES.get(record.get("platform", ""), record.get("platform", "")),
            record.get("from_name") or record.get("from_city", ""),
            record.get("to_name") or record.get("to_city", ""),
            record.get("depart_date", ""),
            "-".join(window) if window else "",
            "成功" if record.get("ok") else "失败",
            f"{price:.0f}" if isinstance(price, (int, float)) else "",
            record.get("airline", ""),
            record.get("flight_no", ""),
            record.get("depart_time", ""),
            record.get("arrive_time", ""),
            record.get("cabin", ""),
            record.get("elapsed_ms", ""),
            record.get("note", ""),
        ]
        path = self.dir / f"queries-{now:%Y-%m-%d}.csv"
        try:
            self.dir.mkdir(parents=True, exist_ok=True)
            with self._lock:
                new_file = not path.exists() or path.stat().st_size == 0
                if new_file:
                    with open(path, "w", encoding="utf-8-sig", newline="") as f:
                        w = csv.writer(f)
                        w.writerow(FIELDS)
                        w.writerow(row)
                else:
                    with open(path, "a", encoding="utf-8", newline="") as f:
                        csv.writer(f).writerow(row)
        except OSError:
            pass

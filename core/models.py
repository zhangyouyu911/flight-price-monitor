"""数据模型"""
from dataclasses import dataclass, field, asdict
from datetime import datetime
from typing import Optional


@dataclass
class FlightPrice:
    platform: str           # ctrip / fliggy / tongcheng / qunar
    from_city: str          # 出发地（三字码）
    to_city: str            # 目的地（三字码）
    depart_date: str        # YYYY-MM-DD
    price: float            # 最低价（含税或裸价，视平台展示）
    airline: str = ""       # 航司
    flight_no: str = ""     # 航班号
    depart_time: str = ""   # HH:MM
    arrive_time: str = ""   # HH:MM
    cabin: str = ""         # 舱位/座位类型，如 经济舱 / 公务舱
    fetched_at: str = field(default_factory=lambda: datetime.now().strftime("%Y-%m-%d %H:%M:%S"))
    extra: str = ""         # 备用字段（JSON 字符串等）

    def to_dict(self) -> dict:
        return asdict(self)


@dataclass
class Route:
    from_code: str
    from_name: str
    to_code: str
    to_name: str
    dates: list
    alert_threshold: float = 0
    dep_from: str = ""      # 最早起飞时间 HH:MM（可选，旧版全局配置）
    dep_to: str = ""        # 最晚起飞时间 HH:MM（可选，旧版全局配置）
    windows: dict = field(default_factory=dict)  # {日期: (最早, 最晚)}，按日期单独设置

    def window(self):
        """返回可选的最早/最晚起飞时间段，未设置则为 None。"""
        if not self.dep_from and not self.dep_to:
            return None
        return (self.dep_from or "00:00", self.dep_to or "23:59")

    def window_for(self, date):
        """返回指定日期的时间段；该日期未单独设置时回退到全局配置。"""
        w = self.windows.get(str(date))
        if w:
            start, end = w
            if start or end:
                return (start or "00:00", end or "23:59")
        return self.window()

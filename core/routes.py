"""从 YAML 配置展开为监控 Route 列表（去程 / 返程）。

main.py 与 dashboard 共用，避免两处 DSL 漂移。
"""
from __future__ import annotations

from core.cities import code_for, name_for
from core.models import Route


def build_routes(cfg: dict) -> list:
    routes = []
    for r in cfg.get("routes", []) or []:
        from_name = r.get("from_name") or name_for(r.get("from"))
        to_name = r.get("to_name") or name_for(r.get("to"))
        from_code = r.get("from") or code_for(from_name) or from_name
        to_code = r.get("to") or code_for(to_name) or to_name
        threshold = float(r.get("alert_threshold", 0) or 0)
        dates = [str(d) for d in (r.get("dates") or [])]
        windows = {}
        for w in r.get("date_windows") or []:
            d = str(w.get("date") or "")
            if d:
                windows[d] = (str(w.get("from") or ""), str(w.get("to") or ""))
        if dates:
            routes.append(Route(
                from_code=from_code,
                from_name=from_name,
                to_code=to_code,
                to_name=to_name,
                dates=dates,
                alert_threshold=threshold,
                dep_from=str(r.get("dep_time_from") or ""),
                dep_to=str(r.get("dep_time_to") or ""),
                windows=windows,
            ))
        # 往返：返程为反向航线
        return_dates = [str(d) for d in (r.get("return_dates") or [])]
        ret_windows = {}
        for w in r.get("return_date_windows") or []:
            d = str(w.get("date") or "")
            if d:
                ret_windows[d] = (str(w.get("from") or ""), str(w.get("to") or ""))
        if return_dates:
            ret_threshold = float(
                r.get("return_alert_threshold", threshold) or 0
            )
            routes.append(Route(
                from_code=to_code,
                from_name=to_name,
                to_code=from_code,
                to_name=from_name,
                dates=return_dates,
                alert_threshold=ret_threshold,
                dep_from=str(r.get("return_dep_time_from") or ""),
                dep_to=str(r.get("return_dep_time_to") or ""),
                windows=ret_windows,
            ))
    return routes

# 机票监控（Flight Price Monitor）

多平台机票价格监控工具，包含两套可独立使用的实现：

| 端 | 说明 |
|----|------|
| **桌面 Python** | 定时查询 + SQLite + 本地看板 + 微信提醒 |
| **安卓 App** | 手机独立查询与监控，支持系统通知与微信提醒，不依赖电脑 |

## 功能

- 多平台比价（支持多家主流机票平台）
- 多航线、多日期、往返、返程不同城市、多个出发城市
- 去程 / 返程独立起飞时段与提醒阈值
- 性价比推荐（多方案切换）、双目的地对比、价格曲线
- 后台定时监控、开机恢复、系统通知、微信提醒

---

## 1. 桌面端安装

```powershell
git clone https://github.com/<your-name>/flight-price-monitor.git
cd flight-price-monitor
pip install -r requirements.txt
python -m playwright install chromium
```

依赖见 `requirements.txt`：`playwright`、`PyYAML`、`APScheduler`、`httpx`。

## 2. 配置

```powershell
Copy-Item config.example.yaml config.yaml
```

主要字段见 `config.example.yaml`，支持：

- 多航线 / 多日期 / 往返（`return_dates`）
- 按日起飞时段（`date_windows` / `return_date_windows`）
- 去程 / 返程提醒阈值（`alert_threshold` / `return_alert_threshold`）
- 平台列表、调度抖动、查询流水目录 `output.query_log_dir`

城市三字码见 `core/cities.py` / 安卓 `CityMap`（全国主要民航城市约 250+，含省会、计划单列市与常用支线；苏州按苏南硕放 `WUX`）。

## 3. 运行（桌面）

```powershell
python main.py                # 按 config.yaml 启动定时监控
python main.py --once         # 只跑一次
python main.py -c my.yaml     # 指定配置
```

后台（Windows）：

```powershell
.\start.ps1      # 后台启动
.\status.ps1     # 状态与最近日志
.\stop.ps1       # 停止
```

## 4. 可视化看板

```powershell
python dashboard.py              # http://127.0.0.1:8000
python dashboard.py --lan        # 局域网可访问
python dashboard.py -c my.yaml   # 看板与「立即查询」均使用该配置
```

看板可查看报价、价格曲线、修改配置、手动触发查询。

## 5. 安卓 App

`dist/flight-price-monitor-<version>.apk` 为带版本号的已签名安装包（包名 `com.flightpricemonitor.app`，minSdk 26 / Android 8.0+）。版本号来自 `android/AndroidManifest.xml` 的 `versionName`。

功能概览：底部三栏（监控 / 航班设置 / 我）、多平台比价、性价比推荐、目的地对比、价格曲线、开机恢复监控、系统通知、微信提醒。

### USB 一键安装

1. 手机开启「开发者选项 → USB 调试」并连接电脑；
2. 首次准备工具链：

```powershell
powershell -ExecutionPolicy Bypass -File android\setup-toolchain.ps1
```

3. 安装（可选重新打包、安装后打开）：

```powershell
powershell -ExecutionPolicy Bypass -File android\install.ps1
powershell -ExecutionPolicy Bypass -File android\install.ps1 -Build -Launch
# 或：powershell -ExecutionPolicy Bypass -File android\build.ps1 -Install -Launch
```

多设备时加 `-Serial <设备号>`。

### 手动安装 / 重新打包

把 `dist/flight-price-monitor-<version>.apk` 拷到手机安装即可。重新打包：

```powershell
powershell -ExecutionPolicy Bypass -File android\build.ps1
# 输出示例：dist/flight-price-monitor-0.0.5.apk
```

首次安装默认航线为 **深圳 → 北京**；若本机已有配置则保留不变。查询需要「悬浮窗」权限（在「我」页开启）。

### 正式签名打包

侧载 APK 会提示「来源不明」；正式分发建议使用自己的证书：

1. **只生成一次正式证书并备份**（勿提交 Git）：

```powershell
powershell -ExecutionPolicy Bypass -File android\create-release-keystore.ps1
```

2. **打正式包**：

```powershell
powershell -ExecutionPolicy Bypass -File android\build.ps1 -Release
# 输出：dist/flight-price-monitor-<version>-release.apk
```

3. 商店材料可参考 `docs/store-listing.md` 与 `docs/privacy-policy.html`。

## 6. 输出说明

- **控制台 / `logs/monitor.log`**：每轮最低价、对比与提醒
- **`data/prices.db`**：历史报价 + `alert_state` 去抖
- **`data/queries/`**：查询流水 CSV（桌面）
- **`debug/`**：开启 debug 时的截图 / HTML
- **提醒**：桌面端与安卓端均支持微信提醒

## 7. 项目结构

```
flight-price-monitor/
├── main.py                 # 桌面入口：调度 / --once
├── dashboard.py            # 本地看板
├── web/index.html          # 看板前端
├── android/                # 安卓 App（build.ps1 / install.ps1 / create-release-keystore.ps1）
├── docs/                   # 隐私政策、上架文案
├── dist/                   # flight-price-monitor-<version>.apk（gitignore）
├── config.example.yaml
├── requirements.txt
├── start.ps1 / status.ps1 / stop.ps1
├── core/
│   ├── routes.py           # YAML → Route 展开（main 共用）
│   ├── models.py / storage.py / alerter.py / notifier.py
│   ├── scheduler.py / logger.py / cities.py / query_log.py
├── crawlers/               # 平台适配
└── data/ logs/ debug/      # 运行产物（gitignore）
```

## 8. 常见问题

- **查不到价**：桌面端把 `crawler.headless` 改为 `false`；安卓确认悬浮窗权限。
- **查询失败**：稍后重试，并适当提高查询间隔。
- **微信收不到提醒**：检查微信提醒配置、可用额度与网络。
- **想看历史走势**：桌面看板曲线，或 App 内「曲线」页。

## 9. 说明

报价可能存在延迟或差异，下单请以平台官方为准；请合理控制查询频率。

## 10. License

MIT，详见 [LICENSE](LICENSE)。

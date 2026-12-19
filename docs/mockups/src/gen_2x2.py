#!/usr/bin/env python3
"""miwidget 2×2 mockup generator（设计稿，不是实现）。

运行：python3 docs/mockups/src/gen_2x2.py [名称片段]
输出：docs/mockups/2x2-*.png（2x 分辨率），中间 HTML 在 /tmp/mocks/2x2。
依赖：google-chrome-stable（headless 截图）+ Pillow（自动裁边）。
复用 gen.py 的看板骨架（board / notes / mk / phone / 弹窗）与调色板变量；2×2 自己的外壳、
竖条、内容面板、额度条全部对照**已实现的 4×1**（ui/strip/StripContent.kt、QuotaBar.kt、Palette.kt）取值：
  根底板 Palette.bg + 6dp 内边距；左侧竖条 2 个半块（btnBg / btnBgOn，圆角 10，间距 4）；
  内容面板 = panelEdge 1dp 描边 + panel 底（圆角 14 / 13）；
  额度条 = QuotaBar 位图（6dp 条 + 10dp 高刻度；填充浅→深渐变；白芯 + 深色描边刻度）。
1 CSS px = 1 dp/sp。
"""
import os, re, subprocess, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gen as base  # noqa: E402  复用 v2 看板骨架与弹窗

OUT_HTML = "/tmp/mocks/2x2"
OUT_PNG = base.OUT_PNG
ico, mk, notes, board = base.ico, base.mk, base.notes, base.board
P_BUS, P_QUOTA = base.P_BUS, base.P_QUOTA

CSS2 = """
.dark{--panel:#262A34;--edge:#383D4A}
.light{--panel:#F1F3F8;--edge:#DDE1EA}
.grid22{display:grid;gap:26px 30px;align-items:start}
.cell22{display:flex;flex-direction:column;gap:9px;position:relative}
.cap2{font-size:12px;color:rgba(255,255,255,.80);letter-spacing:.3px;line-height:1.45}
.stage.light .cap2{color:rgba(0,0,0,.64)}
.cap2 b{color:#FFD54F;font-weight:700}
.stage.light .cap2 b{color:#B45309}
.tag{display:inline-block;font-size:10.5px;font-weight:700;padding:0 6px;border-radius:7px;background:rgba(255,213,79,.18);color:#FFD54F;margin-left:4px}
.tag.gray{background:rgba(255,255,255,.12);color:rgba(255,255,255,.7)}
.stage.light .tag{background:rgba(180,83,9,.12);color:#B45309}
/* ---------- 2×2 shell（对照 StripContent）---------- */
.w22{position:relative;background:var(--bg);color:var(--pri);box-shadow:0 6px 24px rgba(0,0,0,.28);display:flex;flex:none;
 width:170px;height:170px;border-radius:22px;padding:6px;gap:6px}
.w22.cmp{width:130px;height:130px;border-radius:18px;padding:5px;gap:5px}
.r22{display:flex;flex-direction:column;gap:4px;width:26px;flex:none}
.w22.cmp .r22{width:22px}
.r22 .h{position:relative;flex:1;border-radius:10px;background:var(--chip);color:var(--sec);display:flex;align-items:center;justify-content:center}
.w22.cmp .r22 .h{border-radius:9px}
.r22 .h.on{background:var(--chipOn);color:var(--chipOnT)}
.r22 .h .spin{width:14px;height:14px}
.pe{position:relative;flex:1;min-width:0;border-radius:14px;background:var(--edge);padding:1px}
.pn{height:100%;border-radius:13px;background:var(--panel);overflow:hidden;position:relative}
.dim .pri,.dim .red,.dim .blue,.dim .amber,.dim .tn{color:var(--sec)!important}
.dim .qb .f{filter:grayscale(1) opacity(.7)}
.dim .dot{background:#8E93A0}
/* ---------- 公交（推荐：首班大字 + 车次列表）---------- */
.b22{height:100%;display:flex;flex-direction:column;padding:8px 10px 7px}
.w22.cmp .b22{padding:6px 7px 6px}
.b22 .hd{flex:none;display:flex;align-items:baseline;gap:4px;white-space:nowrap;overflow:hidden;font-size:11.5px;line-height:14px}
.b22 .hd b{font-weight:700;flex:none}
.b22 .hd span{color:var(--sec);font-size:10.5px;overflow:hidden;text-overflow:ellipsis}
.w22.cmp .b22 .hd{font-size:10.5px}
.w22.cmp .b22 .hd span{font-size:9.5px}
.hero{flex:none;display:flex;align-items:baseline;gap:5px;margin-top:4px;padding-bottom:4px;border-bottom:1px solid var(--sep)}
.hero .l{display:flex;align-items:baseline;gap:5px;min-width:0}
.hero .ln{font-size:13px;font-weight:700;color:var(--sec)}
.hero .mn{font-size:31px;font-weight:700;line-height:32px;letter-spacing:-.5px;white-space:nowrap;font-variant-numeric:tabular-nums}
.hero .mn small{font-size:12px;font-weight:600;color:var(--sec);margin-left:2px;letter-spacing:0}
.hero .mn.zz{font-size:22px}
.hero .ar{margin-left:auto;flex:none;font-size:10.5px;color:var(--sec);white-space:nowrap}
.w22.cmp .hero{margin-top:3px;padding-bottom:3px}
.w22.cmp .hero .ln{font-size:11px}
.w22.cmp .hero .mn{font-size:25px;line-height:26px}
.w22.cmp .hero .mn.zz{font-size:18px}
.w22.cmp .hero .mn small{font-size:10.5px}
.w22.cmp .hero .ar{font-size:9.5px}
.lst{flex:1;display:flex;flex-direction:column;justify-content:space-evenly}
.er{display:flex;align-items:baseline;white-space:nowrap;line-height:17px}
.er .ln{width:32px;font-size:11px;font-weight:700;color:var(--sec);flex:none}
.er .mn{font-size:14.5px;font-weight:700;font-variant-numeric:tabular-nums}
.er .mn small{font-size:9.5px;font-weight:600;color:var(--sec);margin-left:1px}
.er .ar{margin-left:auto;font-size:10px;color:var(--sec)}
.w22.cmp .er{line-height:15px}
.w22.cmp .er .ln{width:25px;font-size:10px}
.w22.cmp .er .mn{font-size:12.5px}
.w22.cmp .er .mn small{font-size:8.5px}
.w22.cmp .er .ar{font-size:9px}
.ft22{flex:none;display:flex;align-items:center;gap:4px;white-space:nowrap;font-size:9.5px;color:var(--sec);line-height:12px;overflow:hidden}
.ft22 .more{margin-left:auto;font-weight:700;color:var(--chipOnT);font-size:10.5px}
.w22.cmp .ft22{font-size:9px}
.ctr{flex:1;display:flex;flex-direction:column;justify-content:center;gap:3px}
.ctr .big{font-size:16px;font-weight:700;line-height:20px}
.ctr .s{font-size:10.5px;color:var(--sec);line-height:14px}
.w22.cmp .ctr .big{font-size:14px;line-height:18px}
.w22.cmp .ctr .s{font-size:9.5px}
.skel{display:inline-block;border-radius:5px;background:var(--track)}
/* 对照：纯列表 */
.flat .er{line-height:19px}
.flat .er .mn{font-size:16px}
/* ---------- 额度（推荐：每行一个订阅）---------- */
.q22{height:100%;display:flex;flex-direction:column;padding:6px 10px 5px}
.w22.cmp .q22{padding:5px 8px 5px}
.qrs{flex:1;display:flex;flex-direction:column;justify-content:space-evenly}
.qrw{display:flex;flex-direction:column}
.qh2{display:flex;align-items:center;gap:5px;white-space:nowrap;line-height:17px}
.dot{width:6px;height:6px;border-radius:3px;flex:none;background:#4C8DF6}
.dot.amber{background:#F5A623}.dot.red{background:#F2554D}.dot.sec{background:#8E93A0}
.qh2 .nm{font-size:11.5px;font-weight:600;color:var(--sec)}
.qh2 .pc{margin-left:auto;font-size:18px;font-weight:700;font-variant-numeric:tabular-nums;letter-spacing:-.3px}
.qh2 .pc.err{font-size:11.5px}
.qm{font-size:9.5px;color:var(--sec);line-height:11px;white-space:nowrap}
.w22.cmp .qh2{line-height:16px;gap:4px}
.w22.cmp .qh2 .nm{font-size:10.5px}
.w22.cmp .qh2 .pc{font-size:15.5px}
.w22.cmp .qh2 .pc.err{font-size:10px}
.qb{position:relative;height:10px;flex:none}
.qb .t{position:absolute;left:0;right:0;top:2px;height:6px;border-radius:3px;background:rgba(142,147,160,.227)}
.qb .f{position:absolute;left:0;top:2px;height:6px;border-radius:3px;min-width:6px;background:linear-gradient(90deg,#85B1F9,#4C8DF6)}
.qb .f.amber{background:linear-gradient(90deg,#F8C269,#F5A623)}
.qb .f.red{background:linear-gradient(90deg,#F68B86,#F2554D)}
.qb .k{position:absolute;top:0;width:4.2px;height:10px;margin-left:-2.1px;border-radius:2px;background:rgba(0,0,0,.45)}
.qb .k:after{content:"";position:absolute;left:.9px;right:.9px;top:.5px;bottom:.5px;border-radius:1.2px;background:#fff}
/* 对照：2×2 网格 */
.qg{height:100%;display:grid;grid-template-columns:1fr 1fr;grid-template-rows:1fr 1fr;padding:4px 4px}
.qg .c{display:flex;flex-direction:column;justify-content:center;padding:0 6px;gap:1px;min-width:0}
.qg .c .nm{font-size:10.5px;font-weight:600;color:var(--sec);line-height:13px}
.qg .c .pc{font-size:20px;font-weight:700;line-height:23px;letter-spacing:-.4px}
.qg .c .pc.err{font-size:11px;line-height:23px}
.qg .c .tm{font-size:9.5px;color:var(--sec)}
/* ---------- 切换示意 ---------- */
.flow{display:flex;align-items:center;gap:14px}
.flow .arr{font-size:22px;color:#FFD54F;font-weight:700}
.clock{font-size:12px;font-weight:700;color:#fff;margin-bottom:-2px}
.clock span{font-weight:500;color:rgba(255,255,255,.7);margin-left:4px}
.hs{display:flex;gap:14px;padding:0 12px;align-items:flex-start}
.apps{display:grid;grid-template-columns:repeat(2,52px);gap:20px 18px;padding-top:8px}
.apps i{display:block;width:52px;height:52px;border-radius:15px;background:rgba(255,255,255,.18)}
.phone.light .apps i{background:rgba(255,255,255,.7)}
"""


def page(body):
    return f'<!doctype html><html><head><meta charset="utf-8"><style>{base.CSS}{CSS2}</style></head><body>{body}</body></html>'


def strip_marks(html):
    return re.sub(r'<span class="mk"[^>]*>\d+</span>', "", html)


# ---------------- tones ----------------
def tone_min(m):
    return base.tone_min(m)


def quota_tone(used, elapsed):
    """= ui/body/QuotaBody.kt quotaTone：≥90 红；≥75 琥珀；超速（已用 − 已过 ≥ 15）琥珀。"""
    if used >= 90:
        return "red"
    if used >= 75 or (elapsed is not None and used - elapsed >= 15):
        return "amber"
    return "pri"


# ---------------- shell ----------------
DEFAULT_MARKS = {"content": 1, "bus": 2, "quota": 3}


def rail(mode, busy=None, marks=None, cmp=False):
    marks = marks or {}
    sz = 16 if cmp else 18

    def half(t, path):
        on = " on" if mode == t else ""
        m = mk(marks[t], -6, -6) if t in marks else ""
        inner = '<span class="spin"></span>' if busy == t else ico(path, sz)
        return f'<div class="h{on}">{m}{inner}</div>'
    return f'<div class="r22">{half("bus", P_BUS)}{half("quota", P_QUOTA)}</div>'


def w22(mode, content, busy=None, cmp=False, dim=False, marks=DEFAULT_MARKS):
    marks = marks or {}
    mc = mk(marks["content"], -7, None, right=-7) if "content" in marks else ""
    return (f'<div class="w22{" cmp" if cmp else ""}">{rail(mode, busy, marks, cmp)}'
            f'<div class="pe{" dim" if dim else ""}">{mc}<div class="pn">{content}</div></div></div>')


# ---------------- 公交 ----------------
def mins(m, cls="mn"):
    if m <= 0:
        return f'<span class="{cls} red zz">进站</span>' if cls == "mn" else f'<span class="{cls} red">进站</span>'
    return f'<span class="{cls} {tone_min(m)}">{m}<small>分</small></span>'


def header(trip, station):
    return f'<div class="hd"><b>{trip}</b><span>· {station}</span></div>'


def hero(e, cmp=False):
    ln, m, ar = e
    suffix = "" if (cmp or m <= 0) else " 到"
    big = (f'<div class="mn red zz">进站</div>' if m <= 0 else
           f'<div class="mn {tone_min(m)}">{m}<small>分</small></div>')
    return (f'<div class="hero"><div class="l"><span class="ln">{ln}</span>{big}</div>'
            f'<span class="ar">{ar}{suffix}</span></div>')


def erow(e):
    ln, m, ar = e
    mm = '<span class="mn red">进站</span>' if m <= 0 else f'<span class="mn {tone_min(m)}">{m}<small>分</small></span>'
    return f'<div class="er"><span class="ln">{ln}</span>{mm}<span class="ar">{ar}</span></div>'


def footer(qtime, more=0, failed=None, extra=None):
    f = f'<span class="amber">· {failed}</span>' if failed else ""
    x = f"<span>{extra}</span>" if extra else ""
    m = f'<span class="more">+{more}</span>' if more > 0 else ""
    return f'<div class="ft22"><span>{qtime}</span>{f}{x}{m}</div>'


def bus22(trip, station, qtime, entries, cmp=False, failed=None):
    """entries 已按到站时间全局升序（同线多辆交错）。容量：标准 4 班（首班 + 3），紧凑 3 班（首班 + 2）。"""
    cap = 3 if cmp else 4
    shown, more = entries[:cap], max(0, len(entries) - cap)
    lst = "".join(erow(e) for e in shown[1:])
    return (f'<div class="b22">{header(trip, station)}{hero(shown[0], cmp)}'
            f'<div class="lst">{lst}</div>{footer(qtime + " 查询", more, failed)}</div>')


def bus22_flat(trip, station, qtime, entries):
    """对照方案：不设首班大字，纯列表 5 班。"""
    shown, more = entries[:5], max(0, len(entries) - 5)
    lst = "".join(erow(e) for e in shown)
    return (f'<div class="b22 flat">{header(trip, station)}<div class="lst" style="margin-top:3px">{lst}</div>'
            f'{footer(qtime + " 查询", more)}</div>')


def bus22_center(trip, station, big, big_cls, s1, s2=None, ft=None):
    s2h = f'<div class="s">{s2}</div>' if s2 else ""
    fth = f'<div class="ft22">{ft}</div>' if ft else ""
    return (f'<div class="b22">{header(trip, station)}<div class="ctr"><div class="big {big_cls}">{big}</div>'
            f'<div class="s">{s1}</div>{s2h}</div>{fth}</div>')


def bus22_loading(trip, station, lines, cmp=False):
    w1, w2 = (40, 26) if cmp else (52, 30)
    sk_hero = (f'<div class="hero" style="align-items:center"><div class="l" style="align-items:center"><span class="ln">{lines[0]}</span>'
               f'<span class="skel" style="width:{w1}px;height:{22 if cmp else 26}px;margin:3px 0"></span></div></div>')
    rows = "".join(f'<div class="er"><span class="ln">{l}</span><span class="skel" style="width:{w2}px;height:11px"></span></div>'
                   for l in lines[1:])
    return (f'<div class="b22">{header(trip, station)}{sk_hero}<div class="lst">{rows}</div>'
            f'{footer("查询中…")}</div>')


# ---------------- 额度 ----------------
# (name, short, win, used, elapsed, reset)
Q_NORMAL = [("GLM", "GLM", "5h", 48, 40, "15:00"), ("gpt-mfr", "GPT", "1W", 61, 55, "11-10"),
            ("Claude", "CL", "1W", 30, 20, "11-12")]
Q_WARN = [("GLM", "GLM", "5h", 93, 60, "15:00"), ("gpt-mfr", "GPT", "1W", 81, 70, "11-10"),
          ("Claude", "CL", "1W", 52, 30, "11-12")]


def qbar(used, elapsed, tone):
    if used is None:
        return '<div class="qb"><div class="t"></div></div>'
    fc = "" if tone == "pri" else tone
    k = f'<div class="k" style="left:{min(max(elapsed,2),98)}%"></div>' if elapsed is not None else ""
    return f'<div class="qb"><div class="t"></div><div class="f {fc}" style="width:{min(used,100)}%"></div>{k}</div>'


def qrow22(r, cmp=False, err=None):
    name, short, win, used, elapsed, reset = r
    nm = short if cmp else name
    if err:
        head = (f'<div class="qh2"><i class="dot sec"></i><span class="nm">{nm}</span>'
                f'<span class="pc err red">{err}</span></div>')
        meta = "" if cmp else f'<div class="qm">{win} · 点开查看原因</div>'
        return f'<div class="qrw">{head}{qbar(None, None, "sec")}{meta}</div>'
    t = quota_tone(used, elapsed)
    dot = "" if t == "pri" else t
    head = (f'<div class="qh2"><i class="dot {dot}"></i><span class="nm">{nm}</span>'
            f'<span class="pc {t}">{used}%</span></div>')
    meta = "" if cmp else f'<div class="qm">{win} · {reset} 重置</div>'
    return f'<div class="qrw">{head}{qbar(used, elapsed, t)}{meta}</div>'


def quota22(rows, qtime="20:05", cmp=False, errs=None):
    errs = errs or {}
    body = "".join(qrow22(r, cmp, errs.get(r[0])) for r in rows)
    return f'<div class="q22"><div class="qrs">{body}</div><div class="ft22"><span>查询时间 {qtime}</span></div></div>'


def quota22_grid(rows, qtime="20:05"):
    """对照方案：沿用 4×1 现实现的 2×2 网格（三订阅 + 查询时刻格）放大。"""
    cells = []
    for name, short, win, used, elapsed, reset in rows:
        t = quota_tone(used, elapsed)
        cells.append(f'<div class="c"><span class="nm">{short}</span><span class="pc {t}">{used}%</span>{qbar(used, elapsed, t)}</div>')
    cells.append(f'<div class="c"><span class="tm">查询时间 {qtime}</span></div>')
    return f'<div class="qg">{"".join(cells)}</div>'


def quota22_center(big, big_cls, s1, s2=None):
    s2h = f'<div class="s">{s2}</div>' if s2 else ""
    return (f'<div class="b22"><div class="hd"><b>额度</b></div><div class="ctr"><div class="big {big_cls}">{big}</div>'
            f'<div class="s">{s1}</div>{s2h}</div></div>')


# ---------------- data ----------------
WORK = [("B1", 5, "07:36"), ("B22", 12, "07:43"), ("B1", 17, "07:48"), ("B22", 26, "07:57")]
GYM = [("B1", 2, "12:10"), ("B22", 9, "12:17"), ("B1", 14, "12:22"), ("1路", 16, "12:24"),
       ("B22", 23, "12:31"), ("B1", 27, "12:35"), ("1路", 31, "12:39")]
GYM_ARR = [("B1", 0, "12:11"), ("B22", 6, "12:17"), ("B1", 11, "12:22"), ("B22", 20, "12:31")]


# ---------------- helpers ----------------
def cap2(t):
    return f'<div class="cap2">{t}</div>'


def item(caption, widget):
    return f'<div class="cell22">{cap2(caption)}{widget}</div>'


def grid(items, ncol, colw=200):
    return f'<div class="grid22" style="grid-template-columns:repeat({ncol},{colw}px)">{"".join(items)}</div>'


# ---------------- boards ----------------
def b_pick(theme="dark"):
    its = [
        item('额度 A · <b>每行一个订阅</b><span class="tag">推荐</span>', w22("quota", quota22(Q_NORMAL), marks=None)),
        item('额度 B · 2×2 网格放大<span class="tag gray">对照</span>', w22("quota", quota22_grid(Q_NORMAL), marks=None)),
        item('公交 A · <b>首班大字 + 列表</b><span class="tag">推荐</span>', w22("bus", bus22("去健身", "测试站B①", "12:08", GYM), marks=None)),
        item('公交 B · 纯列表 5 班<span class="tag gray">对照</span>', w22("bus", bus22_flat("去健身", "测试站B①", "12:08", GYM), marks=None)),
    ]
    st = grid(its, 2)
    nt = notes([
        ("额度：选 A（每行一个订阅）", [
            "<b>条长 ≈ 网格的 2 倍</b>（约 106dp 对 52dp）。额度条的核心信息是「填充 vs 白刻度」谁在前，条越长越容易一眼看出超速/富余。",
            "多出的一行放 <b>窗口 + 重置时刻</b>（「5h · 15:00 重置」）——4×1 因宽度放不下，只能去弹窗看；2×2 是第一个能在面板上看到重置时刻的尺寸。",
            "名称用全名（GLM / gpt-mfr / Claude）；紧凑档才回落 4×1 的短名（GLM / GPT / CL）。",
            "B（网格）的百分比更大，但条只有一半长、第 4 格只能放查询时刻，信息量反而少；保留为备选。",
        ]),
        ("公交：选 A（首班大字 + 列表）", [
            "面板最常被问的问题是「下一班还有几分钟」→ 首班用 31sp 大字，扫一眼就够。",
            "其后按<b>全局到站时间</b>列 3 班（同线多辆交错，与 4×1 主行同一排序），放不下的折成右下角「+K」。",
            "B（纯列表）多放 1 班，但 5 行等大，失去视觉焦点；时段只有 20–40 分钟，第 5 班的价值低于首班的醒目度。",
        ]),
    ])
    return board("2x2-00 · 版式选型", "高度翻倍后怎么用 · 暗色 · 标准档 170×170dp", st, nt, theme)


def b_bus(theme="dark"):
    its = [
        item("A · 上班 07:31 · 2 条线 4 班（正常）", w22("bus", bus22("上班", "测试站A", "07:31", WORK))),
        item("B · 去健身 · 多车次：同线交错，折「+3」", w22("bus", bus22("去健身", "测试站B①", "12:08", GYM), marks=None)),
        item("C · 首班进站 + 1路 失败（页脚琥珀）", w22("bus", bus22("去健身", "测试站B①", "12:11", GYM_ARR, failed="1路 失败"), marks=None)),
        item("D · 窗口内无车", w22("bus", bus22_center("下班", "测试站B①", "20 分钟内无车", "pri", "B1、B22", ft="17:41 查询"), marks=None)),
    ]
    st = grid(its, 2)
    nt = notes([
        ("2×2 · 时段内 = 只显示公交", [
            "#1 点内容区 → 公交弹窗（与 4×1 / 4×2 同一个 DetailActivity）。",
            "#2 竖条上半 = 公交，高亮 = 当前模式；点它同样打开公交弹窗。",
            "#3 竖条下半 = 额度；点它打开额度弹窗，<b>面板不变</b>。",
        ]),
        ("版式（标准档 170dp）", [
            "第 1 行：<b>行程名</b> · 站名（站名过长省略）。",
            "首班：线路名小字 + <b>31sp 候车分钟</b>（&lt;3 红、&gt;15 蓝、0 =「进站」），右侧「HH:mm 到」。",
            "列表：后续 3 班，每行「线路 分钟 到站时刻」；与 4×1 主行同一份全局排序（StripText.busEntries）。",
            "页脚：「HH:mm 查询」；有失败线时追加琥珀「· 1路 失败」（原因只在弹窗）；被截掉的车次数在右下「+K」。",
            "无车：居中「N 分钟内无车」+ 线路名单（沿用 noCarText 的数据）。",
        ]),
    ])
    return board("2x2-01 · 时段内（公交）", "正常 / 多车次 / 进站 + 部分失败 / 无车 · 暗色", st, nt, theme)


def b_bus_state(theme="dark"):
    its = [
        item("E · 整体失败（网络异常）", w22("bus", bus22_center("上班", "测试站A", "⚠ 查询失败", "amber", "网络异常", "07:31 · 点开重试"))),
        item("F · 时段刚开始，首次查询中（无旧数据）", w22("bus", bus22_loading("上班", "测试站A", ["B1", "B22"]), busy="bus", marks=None)),
        item("G · 刷新中：旧数据灰显 + 竖条转圈", w22("bus", bus22("去健身", "测试站B①", "12:08", GYM), busy="bus", dim=True, marks=None)),
        item("H · 紧凑档 130dp：首班 + 2 班", w22("bus", bus22("去健身", "测试站B①", "12:08", GYM, cmp=True), cmp=True, marks=None)),
    ]
    st = grid(its, 2)
    nt = notes([
        ("失败与加载（沿用 4×1 现实现的表达）", [
            "<b>整体失败</b>：居中琥珀「⚠ 查询失败」+ 原因短语（ErrorKind.short）+「HH:mm · 点开重试」；点任何位置照旧只打开弹窗，重试在弹窗里。",
            "<b>加载中</b>：与 4×1 相同——对应半块竖条换成转圈，内容区文字灰显、保留旧数据（G）。全局仍只有一个 loading。",
            "<b>首次查询</b>（时段刚开始，当前时段还没有快照）：线路名 + 占位块（F）。4×1 此时显示「点击查询公交」；2×2 空间够，改成骨架更安静——属于纯视觉差异，不改交互。",
        ]),
        ("紧凑档（≈130dp，小网格桌面）", [
            "竖条 22dp、首班 25sp、列表 2 班（容量 3），页脚只留查询时刻与 +K。",
        ]),
    ])
    return board("2x2-02 · 时段内 · 失败与加载", "整体失败 / 首次加载 / 刷新中 / 紧凑档 · 暗色", st, nt, theme)


def b_quota(theme="dark"):
    its = [
        item("A · 时段外 20:05 · 额度正常", w22("quota", quota22(Q_NORMAL))),
        item("B · 告警：GLM 93% 红；gpt-mfr 81% 琥珀；Claude 超速琥珀", w22("quota", quota22(Q_WARN), marks=None)),
        item("C · 单项失败：Claude 认证过期", w22("quota", quota22(Q_NORMAL, errs={"Claude": "认证过期"}), marks=None)),
        item("D · 额度未配置（点击直达设置）", w22("quota", quota22_center("额度未配置", "amber", "点此设置"), marks=None)),
        item("E · 刷新中：旧数据灰显 + 竖条转圈", w22("quota", quota22(Q_NORMAL), busy="quota", dim=True, marks=None)),
        item("F · 紧凑档 130dp：短名、无窗口行", w22("quota", quota22(Q_WARN, cmp=True), cmp=True, marks=None)),
    ]
    st = grid(its, 2)
    nt = notes([
        ("2×2 · 时段外 = 只显示额度", [
            "#1 点内容区 → 额度弹窗。未配置时（D）直达 App「额度接口设置」——与 4×1 现行为相同。",
            "#2 点竖条上半 → 公交弹窗（行程列表展开，选行程即查）；面板仍显示额度。",
            "#3 竖条下半高亮 = 当前显示额度。",
        ]),
        ("每行一个订阅", [
            "第 1 行：<b>色点</b> + 名称 + 右侧大号百分比（18sp）。色点与百分比同色调：常态蓝点、琥珀、红（≥90，例 93%）。",
            "第 2 行：QuotaBar 条——填充 = 已用，<b>白刻度 = 窗口已流逝</b>；填充越过刻度 = 用得比时间快。",
            "第 3 行：「5h · 15:00 重置」（当天写 HH:mm，跨天写 MM-dd，同 Fmt.dayOrTime）。",
            "页脚：「查询时间 HH:mm」（StripText.quotaSub）。单项失败：百分比位置写红色原因短语，条只留底轨，第 3 行写「点开查看原因」。",
        ]),
    ])
    return board("2x2-03 · 时段外（额度）", "正常 / 告警 / 单项失败 / 未配置 / 刷新中 / 紧凑档 · 暗色", st, nt, theme)


def b_light(theme="light"):
    its = [
        item("公交 · 正常", w22("bus", bus22("上班", "测试站A", "07:31", WORK), marks=None)),
        item("公交 · 进站 + 部分失败", w22("bus", bus22("去健身", "测试站B①", "12:11", GYM_ARR, failed="1路 失败"), marks=None)),
        item("公交 · 整体失败", w22("bus", bus22_center("上班", "测试站A", "⚠ 查询失败", "amber", "网络异常", "07:31 · 点开重试"), marks=None)),
        item("额度 · 正常", w22("quota", quota22(Q_NORMAL), marks=None)),
        item("额度 · 告警", w22("quota", quota22(Q_WARN), marks=None)),
        item("额度 · 单项失败", w22("quota", quota22(Q_NORMAL, errs={"Claude": "认证过期"}), marks=None)),
    ]
    st = grid(its, 3)
    nt = notes([
        ("亮色", [
            "全部取 Palette 的 day 值：bg #FFFFFF·95%、panel #F1F3F8、panelEdge #DDE1EA、btnBg / btnBgOn。",
            "额度条沿用 QuotaBar 的中间色调位图（深浅底都成立，不随 uiMode 重绘），色点同用位图色。",
            "跟随系统深浅色（ColorProvider(day, night)），不在代码里读 uiMode。",
        ]),
    ])
    return board("2x2-04 · 亮色对照", "公交 + 额度 · 标准档", st, nt, "light")


def home22(widget, theme):
    return f'<div class="hs">{widget}<div class="apps"><i></i><i></i><i></i><i></i></div></div>'


def phone22(theme, dlg_html, widget, top):
    return (f'<div class="phone {theme}"><div class="home">{home22(widget, theme)}</div><div class="dim"></div>'
            f'<div class="dlg" style="--top:{top}px">{strip_marks(dlg_html)}</div></div>')


def b_switch(theme="dark"):
    q_am = w22("quota", quota22(Q_NORMAL, qtime="07:05"), marks=None)
    b_start = w22("bus", bus22_loading("上班", "测试站A", ["B1", "B22"]), busy="bus", marks=None)
    b_in = w22("bus", bus22("上班", "测试站A", "07:31", WORK), marks=None)
    q_end = w22("quota", quota22(Q_NORMAL, qtime="07:40"), marks=None)

    def clk(t, s):
        return f'<div class="clock">{t}<span>{s}</span></div>'

    flow = (f'<div class="flow">'
            f'<div class="cell22">{clk("07:19", "工作日 · 时段外")}{q_am}</div><span class="arr">→</span>'
            f'<div class="cell22">{clk("07:20", "上班时段开始")}{b_start}</div><span class="arr">→</span>'
            f'<div class="cell22">{clk("07:31", "时段中")}{b_in}</div><span class="arr">→</span>'
            f'<div class="cell22">{clk("07:40", "时段结束")}{q_end}</div></div>')
    w_in = w22("bus", bus22("去健身", "测试站B①", "12:08", GYM), marks={"quota": 1})
    w_off = w22("quota", quota22(Q_NORMAL, qtime="19:30"), marks={"bus": 2})
    ph1 = phone22(theme, base.quota_dialog(), w22("bus", bus22("去健身", "测试站B①", "12:08", GYM), marks=None), 210)
    ph2 = phone22(theme, base.bus_dialog_pick(), w22("quota", quota22(Q_NORMAL, qtime="19:30"), marks=None), 56)
    clicks = (f'<div class="cols"><div class="col">{cap2("时段内 12:08 · 点竖条下半（额度）")}{w_in}</div>'
              f'<div class="arrow">→</div>{ph1}'
              f'<div class="col" style="margin-left:24px">{cap2("时段外 19:42 · 点竖条上半（公交）")}{w_off}</div>'
              f'<div class="arrow">→</div>{ph2}</div>')
    st = cap2("<b>① 模式只由时间决定</b>（periodAt(now) ≠ null → 公交，否则额度；周末全天额度）") + flow + \
        cap2("<b>② 「切换」= 打开另一种模式的弹窗</b>，面板不跟着切") + clicks
    nt = notes([
        ("与 4×1 完全相同的规则", [
            "面板模式 = <b>UiSchedule.periodAt(now) != null ? BUS : QUOTA</b>；周末、节假日整天额度。不存储模式，没有手动切换状态。",
            "时段开始（07:20）：面板换成公交，竖条上半转圈、内容显示骨架；拉取由现有时点闹钟负责。",
            "时段结束（07:40）：面板换回额度（Rerender 已有时段结束候选）。",
        ]),
        ("点击（3 个热区，全部 actionStartActivity&lt;DetailActivity&gt;）", [
            "内容区 → 当前模式的弹窗。",
            "竖条上半 → 公交弹窗（TargetKey = BUS）；竖条下半 → 额度弹窗（TargetKey = QUOTA）。",
            "#1 时段内点额度 → 额度弹窗浮在桌面；关掉后面板仍是公交。",
            "#2 时段外点公交 → 公交弹窗，行程列表展开，选一个即查；结果只在弹窗里，面板仍是额度。",
            "弹窗本身沿用 docs/mockups/07–09，2×2 不新增弹窗样式。",
        ]),
    ])
    return board("2x2-05 · 模式切换示意", "时间驱动 + 点击打开弹窗 · 暗色", st, nt, theme)


SPECS = [
    ("2x2-00-版式选型", b_pick, 1000, 560),
    ("2x2-01-时段内-公交", b_bus, 1000, 560),
    ("2x2-02-时段内-失败与加载", b_bus_state, 1000, 560),
    ("2x2-03-时段外-额度", b_quota, 1000, 800),
    ("2x2-04-亮色对照", b_light, 1200, 560),
    ("2x2-05-模式切换示意", b_switch, 2100, 1250),
]


def main():
    os.makedirs(OUT_HTML, exist_ok=True)
    only = sys.argv[1:]
    for name, fn, w, h in SPECS:
        if only and not any(o in name for o in only):
            continue
        hp = os.path.join(OUT_HTML, name + ".html")
        with open(hp, "w") as f:
            f.write(page(fn()))
        png = os.path.join(OUT_PNG, name + ".png")
        r = subprocess.run(["google-chrome-stable", "--headless=new", "--disable-gpu", "--hide-scrollbars",
                            "--force-device-scale-factor=2", f"--window-size={w},{h+900}",
                            f"--screenshot={png}", "file://" + hp], capture_output=True, text=True, timeout=90)
        print(name, r.returncode, r.stderr.strip().splitlines()[-1:] if r.returncode else "ok")
        base.autocrop(png)


if __name__ == "__main__":
    main()

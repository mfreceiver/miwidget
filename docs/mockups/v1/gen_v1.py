#!/usr/bin/env python3
"""miwidget mockup generator: summary widgets (4x2 / 4x1) + detail dialogs.
Renders each board to HTML, then to PNG via headless chrome."""
import os, subprocess, sys

OUT_HTML = "/tmp/mocks/v2"  # 运行：mkdir -p /tmp/mocks/v2 && python3 docs/mockups/src/gen.py [名称片段]；需 google-chrome-stable + Pillow
OUT_PNG = "~/personal_projects/miwidget/docs/mockups"

P_BUS = "M4 16c0 .88.39 1.67 1 2.22V20c0 .55.45 1 1 1h1c.55 0 1-.45 1-1v-1h8v1c0 .55.45 1 1 1h1c.55 0 1-.45 1-1v-1.78c.61-.55 1-1.34 1-2.22V6c0-3.5-3.58-4-8-4s-8 .5-8 4v10zm3.5 1c-.83 0-1.5-.67-1.5-1.5S6.67 14 7.5 14s1.5.67 1.5 1.5S8.33 17 7.5 17zm9 0c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm1.5-6H6V6h12v5z"
P_QUOTA = "M13 2.05v3.03c3.39.49 6 3.39 6 6.92 0 .9-.18 1.75-.48 2.54l2.6 1.53c.56-1.24.88-2.62.88-4.070-5.18-3.95-9.45-9-9.95zM12 19c-3.87 0-7-3.13-7-7 0-3.53 2.61-6.43 6-6.92V2.05c-5.06.5-9 4.76-9 9.95 0 5.52 4.47 10 9.99 10 3.31 0 6.24-1.61 8.06-4.09l-2.6-1.53C16.170 17.98 14.21 19 12 19z"
P_REFRESH = "M17.65 6.35C16.2 4.9 14.21 4 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08c-.82 2.33-3.04 4-5.65 4-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z"
P_CLOSE = "M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z"


def ico(path, size=14, cls=""):
    return f'<svg class="ico {cls}" width="{size}" height="{size}" viewBox="0 0 24 24"><path d="{path}"/></svg>'


CSS = """
*{box-sizing:border-box;margin:0;padding:0}
html,body{background:#101216;font-family:"Source Han Sans CN","Noto Sans CJK SC",sans-serif;-webkit-font-smoothing:antialiased}
.dark{--bg:rgba(28,28,30,.95);--pri:#F2F2F7;--sec:#9A9AA0;--red:#FF6B60;--blue:#6CA8FF;--amber:#FFB74D;
 --pane:rgba(255,255,255,.07);--paneOn:rgba(138,180,248,.20);--track:rgba(255,255,255,.13);--chip:#2C2C2E;
 --chipOn:#1F3557;--chipOnT:#8AB4F8;--dlg:#1C1C1E;--sep:rgba(255,255,255,.09);--pill:rgba(255,183,77,.16)}
.light{--bg:rgba(255,255,255,.95);--pri:#1C1C1E;--sec:#6E6E73;--red:#D93025;--blue:#1A73E8;--amber:#B45309;
 --pane:rgba(0,0,0,.05);--paneOn:rgba(26,115,232,.14);--track:rgba(0,0,0,.10);--chip:#EDEDF0;
 --chipOn:#DCE8FD;--chipOnT:#1A73E8;--dlg:#FFFFFF;--sep:rgba(0,0,0,.08);--pill:rgba(180,83,9,.12)}
.board{padding:26px 30px 30px;color:#e8e8ec}
.board h1{font-size:21px;font-weight:700;letter-spacing:.5px}
.board .subt{font-size:13px;color:#9a9aa0;margin-top:4px}
.row{display:flex;gap:28px;margin-top:18px;align-items:flex-start}
.stage{border-radius:18px;padding:26px;display:flex;flex-direction:column;gap:22px;flex:none}
.stage.dark,.phone.dark{background:radial-gradient(circle at 18% 22%,#3b4a63 0,transparent 45%),radial-gradient(circle at 85% 80%,#4a3557 0,transparent 50%),linear-gradient(135deg,#1d2633,#2a2236)}
.stage.light,.phone.light{background:radial-gradient(circle at 18% 22%,#bcd3f2 0,transparent 45%),radial-gradient(circle at 85% 80%,#f2cfe0 0,transparent 50%),linear-gradient(135deg,#dfe8f3,#efe6f0)}
.cap{font-size:12px;color:rgba(255,255,255,.75);margin-bottom:6px;letter-spacing:.3px}
.stage.light .cap{color:rgba(0,0,0,.6)}
.notes{width:390px;flex:none;font-size:13.5px;line-height:1.6;color:#d6d6dc}
.notes h3{font-size:14px;color:#fff;margin:12px 0 4px}
.notes h3:first-child{margin-top:0}
.notes li{margin:0 0 7px 22px}
.notes b{color:#fff}
.notes .k{display:inline-block;min-width:18px;height:18px;line-height:18px;border-radius:9px;background:#FFD54F;color:#111;font-size:11px;font-weight:800;text-align:center;margin-right:6px}
.mk{position:absolute;z-index:5;width:18px;height:18px;border-radius:9px;background:#FFD54F;color:#111;font-size:11px;font-weight:800;line-height:18px;text-align:center;box-shadow:0 1px 4px rgba(0,0,0,.5)}
.ico{fill:currentColor;flex:none}
.sp{flex:1}
.pri{color:var(--pri)}.sec{color:var(--sec)}.red{color:var(--red)}.blue{color:var(--blue)}.amber{color:var(--amber)}
.spin{display:inline-block;width:12px;height:12px;border:2px solid var(--track);border-top-color:var(--blue);border-right-color:var(--blue);border-radius:50%;flex:none}
.pill{display:inline-flex;align-items:center;gap:3px;padding:1px 7px;border-radius:9px;background:var(--pill);color:var(--amber);font-size:11px;font-weight:600;white-space:nowrap}
/* ---------- widgets ---------- */
.w{position:relative;background:var(--bg);color:var(--pri);box-shadow:0 6px 24px rgba(0,0,0,.28)}
.pane{position:relative;background:var(--pane);border-radius:14px}
.pane.on{background:var(--paneOn)}
.w42{width:350px;height:170px;border-radius:22px;padding:7px;display:flex;flex-direction:column;gap:6px}
.w42 .bus{flex:1;min-height:0;padding:8px 12px 7px;display:flex;flex-direction:column}
.w42 .quota{flex:none}
.hd{display:flex;align-items:center;gap:5px;font-size:12.5px;white-space:nowrap}
.hd b{font-weight:700}
.chev{color:var(--sec);font-size:15px;line-height:1;margin-left:2px}
.etas{flex:1;display:flex;align-items:center;gap:6px}
.eta{flex:1;display:flex;flex-direction:column;align-items:flex-start}
.eta .ln{font-size:12px;font-weight:700;color:var(--sec)}
.eta .mn{font-size:27px;font-weight:700;line-height:1.05;letter-spacing:-.5px}
.eta .mn small{font-size:12px;font-weight:600;margin-left:2px;color:var(--sec)}
.eta .tip{font-size:12px;color:var(--sec);line-height:1.2;margin-top:7px}
.stale .mn,.stale .ln{color:var(--sec)!important}
.ft{font-size:11px;color:var(--sec);white-space:nowrap;display:flex;gap:6px;align-items:center}
.w42 .quota{height:46px;padding:6px 12px;display:flex;gap:14px;align-items:center}
.q{flex:1;display:flex;flex-direction:column;gap:4px}
.qh{display:flex;align-items:baseline;gap:4px;white-space:nowrap}
.qn{font-size:11px;color:var(--sec);font-weight:600}
.qp{font-size:15px;font-weight:700;margin-left:auto}
.bar{height:4px;border-radius:2px;background:var(--track);position:relative;overflow:hidden}
.bar i{position:absolute;left:0;top:0;bottom:0;border-radius:2px;background:var(--blue)}
.bar i.red{background:var(--red)}.bar i.amber{background:var(--amber)}
.offbig{font-size:22px;font-weight:700;letter-spacing:-.3px}
.ghost{font-size:12px;color:var(--chipOnT);background:var(--chipOn);padding:5px 10px;border-radius:12px;white-space:nowrap}
/* 4x1 */
.w41{width:350px;height:64px;border-radius:18px;padding:4px;display:flex;gap:4px}
.w41.slim{height:48px}
.w41 .pane{flex:1 1 0;padding:0 10px;display:flex;flex-direction:column;justify-content:center;gap:2px;border-radius:13px;min-width:0}
.r1{display:flex;align-items:baseline;gap:4px;white-space:nowrap;overflow:hidden}
.r1 .ln{font-size:11px;font-weight:700;color:var(--sec)}
.r1 .mn{font-size:15px;font-weight:700;margin-right:6px}
.r1 .mn small{font-size:10px;font-weight:600;color:var(--sec);margin-left:1px}
.r2{font-size:10px;color:var(--sec);white-space:nowrap;display:flex;align-items:center;gap:4px;overflow:hidden}
.w41 .quota{flex-direction:row;align-items:center;gap:9px}
.w41 .q{gap:2px;min-width:0}
.w41 .qh{flex-direction:column;align-items:flex-start;gap:0}
.w41 .qp{margin-left:0;line-height:1.1}
.w41 .qp{font-size:14px}
.w41 .qn{font-size:10px}
.w41 .bar{height:3px}
/* ---------- phone + dialog ---------- */
.phone{width:360px;height:760px;border-radius:30px;position:relative;overflow:hidden;flex:none;box-shadow:0 0 0 6px #2a2a2e}
.phone .home{position:absolute;left:5px;top:70px;display:flex;flex-direction:column;gap:14px;filter:blur(1.5px)}
.phone .dim{position:absolute;inset:0;background:rgba(0,0,0,.48)}
.dlg{position:absolute;left:16px;right:16px;top:var(--top,110px);background:var(--dlg);color:var(--pri);border-radius:26px;padding:16px 16px 14px;box-shadow:0 12px 40px rgba(0,0,0,.45)}
.dh{display:flex;align-items:center;gap:8px}
.dh .t{font-size:19px;font-weight:700}
.ib{width:34px;height:34px;border-radius:17px;background:var(--chip);display:flex;align-items:center;justify-content:center;color:var(--sec)}
.sel{margin-top:12px;background:var(--chip);border-radius:14px;padding:10px 12px;display:flex;align-items:center;gap:8px;position:relative}
.sel .tt{font-size:15.5px;font-weight:700}
.sel .ss{font-size:12px;color:var(--sec);margin-top:2px}
.badge{font-size:10.5px;font-weight:700;padding:1px 6px;border-radius:8px;background:var(--chipOn);color:var(--chipOnT);margin-left:6px;vertical-align:2px}
.badge.gray{background:var(--track);color:var(--sec)}
.chg{font-size:12.5px;color:var(--chipOnT);font-weight:600;white-space:nowrap}
.sect{font-size:11.5px;color:var(--sec);margin:14px 2px 6px;display:flex;gap:6px;align-items:center}
.lr{display:flex;align-items:center;gap:12px;padding:9px 2px;border-top:1px solid var(--sep);position:relative}
.lr:first-of-type{border-top:none}
.lchip{min-width:48px;text-align:center;font-size:15px;font-weight:700;background:var(--chip);border-radius:9px;padding:5px 6px}
.lmid{flex:1;min-width:0}
.lmid .big{font-size:24px;font-weight:700;line-height:1.1}
.lmid .big small{font-size:13px;color:var(--sec);margin-left:2px;font-weight:600}
.lmid .st{font-size:11.5px;color:var(--sec);margin-top:1px}
.lright{text-align:right;font-size:12.5px;color:var(--sec);white-space:nowrap}
.lright b{display:block;color:var(--pri);font-size:15px;font-weight:600}
.wx{margin-top:8px;font-size:12px;color:var(--sec);background:var(--pane);border-radius:10px;padding:7px 10px}
.dft{margin-top:10px;font-size:11.5px;color:var(--sec);display:flex;align-items:center;gap:6px}
.opt{display:flex;align-items:center;gap:10px;padding:10px 10px;border-radius:12px;position:relative}
.opt.on{background:var(--chipOn)}
.radio{width:18px;height:18px;border-radius:9px;border:2px solid var(--sec);flex:none;position:relative}
.opt.on .radio{border-color:var(--chipOnT)}
.opt.on .radio:after{content:"";position:absolute;inset:3px;border-radius:5px;background:var(--chipOnT)}
.opt .tt{font-size:14.5px;font-weight:700}
.opt .tt span{font-weight:500;color:var(--sec);font-size:13px;margin-left:6px}
.opt .ss{font-size:11.5px;color:var(--sec);margin-top:1px}
.optbox{margin-top:12px;background:var(--chip);border-radius:16px;padding:4px}
.qc{background:var(--chip);border-radius:16px;padding:12px 14px;margin-top:10px;position:relative}
.qc .top{display:flex;align-items:baseline;gap:6px}
.qc .nm{font-size:15.5px;font-weight:700}
.qc .win{font-size:12px;color:var(--sec)}
.qc .pct{margin-left:auto;font-size:24px;font-weight:700}
.qc .bar{height:8px;border-radius:4px;margin-top:8px;overflow:visible}
.qc .bar i{border-radius:4px}
.qc .bar u{position:absolute;top:-3px;bottom:-3px;width:2px;background:var(--pri);border-radius:1px}
.qc .meta{display:flex;font-size:12px;color:var(--sec);margin-top:8px;gap:8px}
.qc .meta b{color:var(--pri);font-weight:600}
"""


def page(body, theme_cls=""):
    return f'<!doctype html><html><head><meta charset="utf-8"><style>{CSS}</style></head><body>{body}</body></html>'


def mk(n, top=-8, left=-8, right=None):
    pos = f"top:{top}px;" + (f"right:{right}px;" if right is not None else f"left:{left}px;")
    return f'<span class="mk" style="{pos}">{n}</span>'


def notes(sections):
    """sections: list of (title, [items]); item may start with '#n ' to render key badge."""
    out = ['<div class="notes">']
    for title, items in sections:
        out.append(f"<h3>{title}</h3><ol style='list-style:none'>")
        for it in items:
            if it.startswith("#"):
                keys = []
                while it.startswith("#"):
                    n, it = it[1:].split(" ", 1)
                    keys.append(n)
                ks = "".join(f'<span class="k">{n}</span>' for n in keys)
                out.append(f'<li style="margin-left:0">{ks}{it}</li>')
            else:
                out.append(f"<li style='list-style:disc'>{it}</li>")
        out.append("</ol>")
    out.append("</div>")
    return "".join(out)


def board(title, subt, stage_html, notes_html, theme="dark"):
    return (f'<div class="board"><h1>{title}</h1><div class="subt">{subt}</div>'
            f'<div class="row"><div class="stage {theme}">{stage_html}</div>{notes_html}</div></div>')


def cap(t):
    return f'<div class="cap">{t}</div>'


# ---------------- data helpers ----------------
def tone_min(m):
    if m == 0:
        return "red"
    if m < 3:
        return "red"
    if m > 15:
        return "blue"
    return "pri"


def quota_tone(used, elapsed):
    if used >= 90:
        return "red"
    if used >= 75 or used - elapsed >= 15:
        return "amber"
    return "pri"


Q_NORMAL = [("GLM", "5h", 48, 40, "15:00 重置"), ("mfr", "1W", 61, 55, "11-10 重置"), ("Claude", "1W", 30, 20, "11-12 重置")]
Q_WARN = [("GLM", "5h", 93, 60, "15:00 重置"), ("mfr", "1W", 81, 70, "11-10 重置"), ("Claude", "1W", 30, 20, "11-12 重置")]


def q_cell(name, win, used, elapsed, err=None, show_win=True):
    if err:
        return (f'<div class="q"><div class="qh"><span class="qn">{name}{"·"+win if show_win else ""}</span>'
                f'<span class="qp amber">!</span></div><div class="bar"></div></div>')
    t = quota_tone(used, elapsed)
    bt = "" if t == "pri" else t
    return (f'<div class="q"><div class="qh"><span class="qn">{name}{"·"+win if show_win else ""}</span>'
            f'<span class="qp {t}">{used}%</span></div><div class="bar"><i class="{bt}" style="width:{min(used,100)}%"></i></div></div>')


# ---------------- 4x2 ----------------
def eta_col(ln, m=None, tip=None, fail=None):
    if fail:
        return f'<div class="eta"><div class="ln">{ln}</div><div class="mn amber" style="font-size:19px;line-height:28px">! 失败</div></div>'
    if m is None:
        return f'<div class="eta"><div class="ln">{ln}</div><div class="mn sec" style="font-size:19px;line-height:28px">无车</div></div>'
    if m == 0:
        return f'<div class="eta"><div class="ln">{ln}</div><div class="mn red">进站</div></div>'
    return f'<div class="eta"><div class="ln">{ln}</div><div class="mn {tone_min(m)}">{m}<small>分</small></div></div>'


def w42(bus_inner, quota_inner, bus_cls="", quota_cls="", marks=True, extra_bus="", extra_q=""):
    mb = mk(1) if marks else ""
    mq = mk(2) if marks else ""
    return (f'<div class="w w42"><div class="pane bus {bus_cls}">{mb}{extra_bus}{bus_inner}</div>'
            f'<div class="pane quota {quota_cls}">{mq}{extra_q}{quota_inner}</div></div>')


def quota42(rows, errs=None, loading=False):
    errs = errs or {}
    cells = "".join(q_cell(n, w, u, e, errs.get(n)) for n, w, u, e, _ in rows)
    if loading:
        cells += '<span class="spin" style="margin-left:-4px"></span>'
    return cells


def bus42_in(period="去健身", station="测试站B①", qtime="12:08", cols=None, weather="☂ 雨 15–18时 60%", loading=False, stale=False, right=None):
    right = right or f'<span class="sec">{qtime} 查询</span>'
    spin = '<span class="spin"></span>' if loading else ""
    cols = cols or [eta_col("B1", 2), eta_col("B22", 9), eta_col("1路")]
    st = " stale" if stale else ""
    return (f'<div class="hd">{ico(P_BUS,15,"sec")}<b>{period}</b><span class="sec">· {station}</span><span class="sp"></span>{spin}{right}<span class="chev">›</span></div>'
            f'<div class="etas{st}">{"".join(cols)}</div>'
            f'<div class="ft">{weather}</div>')


def bus42_off_nofocus():
    return (f'<div class="hd">{ico(P_BUS,15,"sec")}<b>公交</b><span class="sec">· 非查询时段</span><span class="sp"></span><span class="chev">›</span></div>'
            f'<div class="etas" style="align-items:center"><div style="flex:1"><div class="sec" style="font-size:11.5px">下一班次</div>'
            f'<div class="offbig">周一 07:20</div><div class="sec" style="font-size:12px">上班 · 测试站A · B1 / B22</div></div>'
            f'<div class="ghost">选行程查询 ›</div></div>')


def bus42_off_focus():
    return bus42_in(period="下班", station="测试站B① · 手动", qtime="19:42",
                    cols=[eta_col("B1", 9), eta_col("B22", None)],
                    weather="非查询时段 · 下一班次 周一 07:20 上班", stale=True,
                    right='<span class="pill">19:42 查询</span>')


# ---------------- 4x1 ----------------
def r1_eta(ln, m=None, fail=False, nocar=False):
    if fail:
        return f'<span class="ln">{ln}</span><span class="mn amber">!</span>'
    if m is None:
        return f'<span class="ln">{ln}</span><span class="mn sec" style="font-size:12px">无车</span>'
    return f'<span class="ln">{ln}</span><span class="mn {tone_min(m)}">{m}<small>分</small></span>'


def w41(left, right, lcls="", rcls="", slim=False, marks=True):
    ml = mk(1) if marks else ""
    mr = mk(2) if marks else ""
    return (f'<div class="w w41{" slim" if slim else ""}"><div class="pane {lcls}">{ml}{left}</div>'
            f'<div class="pane quota {rcls}">{mr}{right}</div></div>')


def quota41(rows, errs=None):
    errs = errs or {}
    return "".join(q_cell(n, w, u, e, errs.get(n), show_win=False) for n, w, u, e, _ in rows)


def left41(r1, r2=None):
    return f'<div class="r1">{r1}</div>' + (f'<div class="r2">{r2}</div>' if r2 else "")


# ---------------- phone / dialog ----------------
def phone(theme, dlg_html, top=110, home=None):
    home = home or (w42(bus42_in(), quota42(Q_NORMAL), marks=False) + w41(left41(r1_eta("B1", 2) + r1_eta("B22", 9)), quota41(Q_NORMAL), marks=False))
    return (f'<div class="phone {theme}"><div class="home">{home}</div><div class="dim"></div>'
            f'<div class="dlg" style="--top:{top}px">{dlg_html}</div></div>')


def dlg_head(title, sub=None, marks=None):
    m_ref = mk(marks[0], top=-6, left=-6) if marks else ""
    sub_html = f'<div class="sec" style="font-size:12px;margin-top:1px">{sub}</div>' if sub else ""
    return (f'<div class="dh"><div><div class="t">{title}</div>{sub_html}</div><span class="sp"></span>'
            f'<div class="ib" style="position:relative">{m_ref}{ico(P_REFRESH,18)}</div><div class="ib">{ico(P_CLOSE,18)}</div></div>')


def line_row(ln, m=None, arr=None, tip=None, fail=None, nocar=False, stale=False):
    if fail:
        mid = f'<div class="big amber" style="font-size:17px">查询失败</div><div class="st">{fail}</div>'
        right = '<span class="amber">!</span>'
    elif nocar:
        mid = f'<div class="big sec" style="font-size:17px">20分钟内无车</div><div class="st">{tip or ""}</div>'
        right = "—"
    else:
        t = "sec" if stale else tone_min(m)
        mid = f'<div class="big {t}">{m}<small>分</small></div><div class="st">{tip or ""}</div>'
        right = f'<b>{arr}</b>到站'
    return f'<div class="lr"><div class="lchip">{ln}</div><div class="lmid">{mid}</div><div class="lright">{right}</div></div>'


def bus_dialog_default():
    h = dlg_head("公交", marks=[2])
    sel = (f'<div class="sel">{mk(1,-6,-6)}<div style="flex:1"><div class="tt">去健身 12:00<span class="badge">时段中</span></div>'
           f'<div class="ss">测试站B① · 12:00–12:20</div></div><div class="chg">换行程 ▾</div></div>')
    rows = (line_row("B1", 2, "12:10", tip="即将到站") + line_row("B22", 9, "12:17", tip="约 9 分钟") +
            line_row("1路", fail="超时 · 点 ⟳ 重试"))
    body = f'<div class="sect">按候车时间排序 · 每条线最近一班</div><div style="position:relative">{mk(3,2,-22)}{rows}</div>'
    wx = '<div class="wx">☂ 雨 15–18时 60%</div>'
    ft = f'<div class="dft"><span>12:08 查询</span><span>·</span><span>时段内自动刷新</span></div>'
    return h + sel + body + wx + ft


def bus_dialog_pick():
    h = dlg_head("公交", sub="周五 19:42 · 非查询时段")
    opts = [
        ("上班", "07:20", "测试站A · B1 / B22", False, "下一班次 周一"),
        ("去健身", "12:00", "测试站B① · B1 / B22 / 1路", False, None),
        ("健身回来", "13:20", "3 站：测试站C① / 测试站C② / 测试站D②", False, None),
        ("下班", "17:30", "测试站B① · B1 / B22", True, None),
    ]
    oh = ""
    for i, (n, t, s, on, b) in enumerate(opts):
        badge = f'<span class="badge gray">{b}</span>' if b else ""
        m = mk(1, 10, -8) if i == 0 else ""
        oh += (f'<div class="opt{" on" if on else ""}">{m}<div class="radio"></div><div style="flex:1"><div class="tt">{n}<span>{t}</span>{badge}</div>'
               f'<div class="ss">{s}</div></div></div>')
    box = f'<div class="optbox">{oh}</div>'
    rows = line_row("B1", 9, "19:51", tip="约 9 分钟") + line_row("B22", nocar=True)
    res = (f'<div class="sect" style="position:relative">{mk(2,-2,-24)}<span>下班 · 测试站B①</span><span class="sp"></span>'
           f'<span class="pill">19:42 查询</span></div>{rows}')
    ft = '<div class="dft"><span>时段外不自动刷新；点 ⟳ 重查，或点别的行程</span></div>'
    return h + box + res + ft


def quota_card(name, win_txt, used, elapsed, reset, err=None, mark=None):
    m = mk(mark, -7, -7) if mark else ""
    if err:
        return (f'<div class="qc">{m}<div class="top"><span class="nm">{name}</span><span class="win">{win_txt}</span>'
                f'<span class="pct amber" style="font-size:16px">{err}</span></div>'
                f'<div class="bar"></div><div class="meta"><span>上次成功 06:10 · 48%</span><span class="sp"></span><span>需在电脑端更新 token</span></div></div>')
    t = quota_tone(used, elapsed)
    bt = "" if t == "pri" else t
    hint = ""
    if used - elapsed >= 15 and used < 90:
        hint = f'<span class="amber">偏快 +{used-elapsed}%</span>'
    return (f'<div class="qc">{m}<div class="top"><span class="nm">{name}</span><span class="win">{win_txt}</span>'
            f'<span class="pct {t}">{used}%</span></div>'
            f'<div class="bar"><i class="{bt}" style="width:{used}%"></i><u style="left:{elapsed}%"></u></div>'
            f'<div class="meta"><span>时间已过 <b>{elapsed}%</b></span>{hint}<span class="sp"></span><span><b>{reset}</b></span></div></div>')


def quota_dialog(with_err=False):
    h = dlg_head("额度", sub="07:30 更新", marks=[3])
    cards = (quota_card("GLM", "5 小时窗口", 48, 40, "今天 15:00 重置", mark=1) +
             quota_card("gpt-mfr", "1 周窗口", 81, 70, "11-10 周一 重置") +
             (quota_card("Claude", "1 周窗口", 30, 20, "", err="认证过期", mark=2) if with_err else
              quota_card("Claude", "1 周窗口", 30, 20, "11-12 周三 重置")))
    legend = ('<div class="dft"><span style="display:inline-block;width:2px;height:12px;background:var(--pri)"></span>'
              '<span>竖线 = 窗口时间进度；条 = 已用额度</span></div>')
    return h + cards + legend


# ---------------- boards ----------------
BOARDS = {}


def b_4x2_in(theme="dark"):
    st = (cap("4×2 · 时段内（去健身 12:00–12:20，现在 12:08）") +
          w42(bus42_in(), quota42(Q_NORMAL)) +
          cap("同一时段 · 有车进站 / 一条线失败") +
          w42(bus42_in(cols=[eta_col("B1", 0), eta_col("B22", 4), eta_col("1路", fail="查询失败")], qtime="12:11"), quota42(Q_NORMAL)))
    nt = notes([
        ("面板上只有两块：公交摘要 + 额度摘要", [
            "#1 <b>点公交区</b> → 打开<b>公交弹窗</b>（当前时段，打开即刷新一次）。",
            "#2 <b>点额度区</b> → 打开<b>额度弹窗</b>（快照超过 5 分钟就刷新）。",
        ]),
        ("规则", [
            "删掉左侧图标栏和模式切换：公交和额度<b>常驻上下两区</b>，各显各的。",
            "公交：每条线一列，大数字 = 最近一班候车分钟数；&lt;3 红、&gt;15 蓝、0 = 「进站」。",
            "单条线失败显示琥珀色「!」，失败原因放进弹窗。",
            "额度：三格「名称·窗口 + 百分比 + 细条」，颜色沿用 4x2 阈值（≥90 红；≥75 或比时间进度快 15% 琥珀）。",
            "右上角「12:08 查询」= 数据时刻；时段内由现有闹钟自动刷新。",
        ]),
    ])
    return board("4×2 新版 · 时段内", "摘要面板 + 点击弹详情 · 暗色", st, nt, theme)


def b_4x2_off(theme="dark"):
    st = (cap("4×2 · 时段外，未手动查过（周五 20:05）") +
          w42(bus42_off_nofocus(), quota42(Q_NORMAL)) +
          cap("4×2 · 时段外，19:42 在弹窗里手动查过「下班」（现在 20:05）") +
          w42(bus42_off_focus(), quota42(Q_NORMAL)))
    nt = notes([
        ("时段外", [
            "#1 <b>点公交区</b> → 打开公交弹窗，<b>行程列表默认展开</b>，选哪个就立即查哪个（见「公交弹窗 · 选行程」）。",
            "#2 点额度区 → 额度弹窗（与时段内相同）。",
        ]),
        ("显示什么", [
            "没手动查过：显示<b>下一班次的绝对时刻</b>「周一 07:20 上班」，不用倒计时（桌面画面是静态的，倒计时每分钟都得刷新）。",
            "「选行程查询 ›」只是提示，<b>整块公交区</b>都可以点；面板上<b>不放</b>时段选择器，切换行程只在弹窗里做，4×1 和 4×2 走同一条路。",
            "手动查过：显示那次结果，<b>不设有效期</b>；右上琥珀色标签「19:42 查询」，数字<b>淡化成灰色</b>（超过 5 分钟才淡化），避免被误当成实时。",
            "下一个真实时段开始时，自动切回时段内显示。",
        ]),
    ])
    return board("4×2 新版 · 时段外", "下一班次 / 手动查询结果 · 暗色", st, nt, theme)


def b_4x2_quota(theme="dark"):
    st = (cap("时段外 · 额度正常") + w42(bus42_off_nofocus(), quota42(Q_NORMAL)) +
          cap("额度告警：GLM 93% 红；mfr 81% 琥珀") + w42(bus42_off_nofocus(), quota42(Q_WARN)) +
          cap("Claude 认证过期；公交查询中（由弹窗打开或闹钟触发）") +
          w42(bus42_in(loading=True, qtime="12:08"), quota42(Q_NORMAL, errs={"Claude": "认证过期"}), bus_cls="on"))
    nt = notes([
        ("额度区（4×2 底部条）", [
            "#2 点额度区任意位置 → 额度弹窗：三项明细、时间进度、重置时刻、失败原因。",
            "面板上每项只显示「名称·窗口 / 百分比 / 细条」；重置时间、时间进度<b>只在弹窗里</b>显示。",
            "单项失败：琥珀色「!」+ 空条；原因（认证过期 / 超时 / 网络异常）在弹窗里。",
        ]),
        ("加载态", [
            "#1 正在查询的一区底色变亮 + 标题行出现转圈，<b>旧数据保留</b>，另一区不受影响。",
            "全局仍只有一个 loading（沿用现有状态），不新增并行加载。",
        ]),
    ])
    return board("4×2 新版 · 额度区与异常态", "额度告警 / 单项失败 / 查询中 · 暗色", st, nt, theme)


def b_4x1_in(theme="dark"):
    st = (cap("4×1 · 时段内（上班 07:20–07:40，现在 07:31）· 高 64dp") +
          w41(left41(r1_eta("B1", 5) + r1_eta("B22", 12), "上班 · 测试站A · 07:31 查询"), quota41(Q_NORMAL)) +
          cap("去健身 · 3 条线（放不下时尾部折成 +K）") +
          w41(left41(r1_eta("B1", 2) + r1_eta("B22", 9) + '<span class="ln">+1</span>', "去健身 · 12:08 查询"), quota41(Q_WARN)) +
          cap("HyperOS 只给 ~48dp 时（SLIM）：只留第一行") +
          w41(left41(r1_eta("B1", 5) + r1_eta("B22", 12)), quota41(Q_NORMAL), slim=True))
    nt = notes([
        ("左右两块常驻，各显各的", [
            "#1 <b>点左半</b> → 公交弹窗（与 4×2 完全相同）。",
            "#2 <b>点右半</b> → 额度弹窗（与 4×2 完全相同）。",
        ]),
        ("压缩规则", [
            "左半第一行：「线路 N分」按候车时间升序，去掉「路」字，颜色同 4×2；放不下的折成「+K」。",
            "左半第二行：「时段 · 站 · HH:mm 查询」，空间不够时先省略站名。",
            "右半：三项「名称 百分比 + 细条」，名称用简称 GLM / mfr / Claude，不写窗口（窗口在弹窗里）。",
            "全部无车时显示「20分钟内无车」。",
        ]),
    ])
    return board("4×1 新版 · 时段内", "单行左右分栏摘要 · 暗色", st, nt, theme)


def b_4x1_off(theme="dark"):
    st = (cap("4×1 · 时段外，未手动查过（周五 20:05）") +
          w41(left41('<span class="mn" style="margin-right:4px">周一 07:20</span><span class="ln">上班</span>', "非查询时段 · 点按选行程"), quota41(Q_NORMAL)) +
          cap("4×1 · 时段外，19:42 手动查过「下班」（现在 20:05）") +
          w41(left41('<span class="ln">B1</span><span class="mn sec">9<small>分</small></span><span class="ln">B22</span><span class="mn sec" style="font-size:12px">无车</span>',
                     '<span class="pill" style="font-size:10px;padding:0 6px">19:42 查询</span><span>下班 · 手动</span>'), quota41(Q_NORMAL)))
    nt = notes([
        ("时段外", [
            "#1 点左半 → 公交弹窗，行程列表展开，选一个就立即查（面板放不下选择器，切换行程<b>只在弹窗里</b>）。",
            "#2 点右半 → 额度弹窗。",
        ]),
        ("显示什么", [
            "没手动查过：显示「周一 07:20 上班」（下一班次的绝对时刻，不用倒计时）。",
            "手动查过：显示那次结果，<b>不设有效期</b>；数字淡化成灰色，加琥珀色「19:42 查询」标签。",
            "和 4×2 同一套数据、同一套规则，只是排成一行。",
        ]),
    ])
    return board("4×1 新版 · 时段外", "下一班次 / 手动查询结果 · 暗色", st, nt, theme)


def b_4x1_fail(theme="dark"):
    st = (cap("公交整体失败（超时）") +
          w41(left41('<span class="mn amber" style="font-size:14px">⚠ 查询失败</span>', "超时 · 07:31 · 点按查看"), quota41(Q_NORMAL)) +
          cap("部分失败：B22 失败；额度 mfr 认证过期") +
          w41(left41(r1_eta("B1", 5) + r1_eta("B22", fail=True), '<span class="amber">B22 查询失败</span><span>· 07:31</span>'),
              quota41(Q_NORMAL, errs={"mfr": "认证过期"})) +
          cap("额度整体失败；公交查询中（旧数据保留 + 转圈）") +
          w41(left41(r1_eta("B1", 5) + r1_eta("B22", 12) + '<span class="spin" style="margin-left:auto;align-self:center"></span>', "查询中…"),
              '<div style="display:flex;flex-direction:column;gap:2px;min-width:0"><div class="r1"><span class="mn amber" style="font-size:14px">⚠ 额度查询失败</span></div><div class="r2">网络异常 · 07:30</div></div>',
              lcls="on"))
    nt = notes([
        ("失败与加载", [
            "#1 #2 失败时<b>照样点开弹窗</b>（左右都一样），弹窗里写完整原因，并带 ⟳ 重试。",
            "整体失败：琥珀色「⚠ 查询失败」+ 第二行写原因短语（超时 / 认证过期 / 网络异常 / 接口异常）。",
            "部分失败：失败的线或额度项显示琥珀色「!」，其余照常显示。",
            "查询中：该半区底色变亮 + 转圈，<b>旧数据不清</b>，另一半不受影响。",
        ]),
    ])
    return board("4×1 新版 · 失败 / 加载态", "暗色", st, nt, theme)


def b_dlg_bus(theme="dark"):
    st = phone(theme, bus_dialog_default(), top=96)
    nt = notes([
        ("公交弹窗 · 默认（时段内打开）", [
            "<b>4×1 左半、4×2 公交区点开的是同一个弹窗</b>（透明 Dialog 主题 Activity）。",
            "打开时立即刷新一次当前行程（正在加载时不重复发起）。",
            "#1 行程卡：当前行程 + 「时段中」标记；点「换行程 ▾」展开 4 个行程（见下一张）。",
            "#2 ⟳ 手动刷新；✕ 或点弹窗外关闭。",
            "#3 线路列表：<b>所有线</b>，每条线一行 = 线路、候车分钟数、到站时刻（arrivalTime 格式化成 HH:mm）、提示语。",
            "无车显示「20分钟内无车」；<b>失败显示具体原因</b>（超时 / 认证过期 / 网络异常 / 接口异常）。",
            "健身回来（3 站）：每行提示语里带站名。",
            "底部：天气 + 查询时刻。",
        ]),
    ])
    return board("公交弹窗 · 默认", "4×1 / 4×2 共用 · 暗色", st, nt, theme)


def b_dlg_pick(theme="dark"):
    st = phone(theme, bus_dialog_pick(), top=70)
    nt = notes([
        ("公交弹窗 · 选行程（时段外打开时默认就是这一态）", [
            "#1 四个行程单选：上班 / 去健身 / 健身回来 / 下班，每项写上车站和线路。",
            "<b>点一项 = 立即查询该行程</b>（沿用现有 FetchPeriod 语义：写 busFocus 后拉取）；列表下方原地显示结果。",
            "#2 结果标题带「19:42 查询」：手动结果<b>不设有效期</b>，以后再看也知道是什么时候的数据。",
            "时段内打开时列表默认收起（上一张图），点「换行程 ▾」展开；可以在时段内临时查别的行程。",
            "关掉弹窗后，两种 widget 面板都显示这次选择的结果，直到下一个真实时段开始。",
        ]),
    ])
    return board("公交弹窗 · 选行程", "4×1 / 4×2 共用 · 暗色", st, nt, theme)


def b_dlg_quota(theme="dark"):
    st = (phone(theme, quota_dialog(), top=140) +
          '<div style="height:0"></div>')
    st = f'<div style="display:flex;gap:26px">{phone(theme, quota_dialog(), top=150)}{phone(theme, quota_dialog(with_err=True), top=150)}</div>'
    nt = notes([
        ("额度弹窗（4×1 右半 / 4×2 额度区 共用）", [
            "打开时额度快照超过 5 分钟就自动刷新；#3 ⟳ 强制刷新。",
            "#1 每个订阅一张卡：名称、窗口（5 小时 / 1 周）、已用 %、进度条、时间进度竖线、重置时刻（当天写 HH:mm，否则写 MM-dd + 星期）。",
            "比时间进度快 ≥15% 时琥珀色提示「偏快 +N%」。",
            "#2 单项失败（右图）：写原因（认证过期 / 超时 / 网络异常 / 无数据），附上次成功的值和时刻，以及处理提示。",
        ]),
    ])
    return board("额度弹窗", "左：正常 · 右：Claude 认证过期 · 暗色", st, nt, theme)


def b_light(theme="light"):
    st = (cap("4×2 · 时段内 · 亮色") + w42(bus42_in(), quota42(Q_NORMAL)) +
          cap("4×1 · 时段内 · 亮色") + w41(left41(r1_eta("B1", 5) + r1_eta("B22", 12), "上班 · 测试站A · 07:31 查询"), quota41(Q_NORMAL)) +
          cap("4×1 · 时段外手动结果 · 亮色") +
          w41(left41('<span class="ln">B1</span><span class="mn sec">9<small>分</small></span><span class="ln">B22</span><span class="mn sec" style="font-size:12px">无车</span>',
                     '<span class="pill" style="font-size:10px;padding:0 6px">19:42 查询</span><span>下班 · 手动</span>'), quota41(Q_WARN)))
    st = f'<div style="display:flex;gap:26px;align-items:flex-start"><div style="display:flex;flex-direction:column;gap:22px">{st}</div>{phone(theme, bus_dialog_default(), top=96, home=w42(bus42_in(), quota42(Q_NORMAL), marks=False))}</div>'
    nt = notes([
        ("亮色", [
            "调色板沿用 4x2 §5 的亮色值，只新增：半透明分区底色、加载亮态、琥珀色标签底。",
            "弹窗跟随系统深浅色。",
        ]),
    ])
    return board("亮色对照", "widget + 公交弹窗", st, nt, "light")


SPECS = [
    ("01-4x2-时段内", b_4x2_in, 1000, 560),
    ("02-4x2-时段外", b_4x2_off, 1000, 560),
    ("03-4x2-额度与异常", b_4x2_quota, 1000, 760),
    ("04-4x1-时段内", b_4x1_in, 1000, 480),
    ("05-4x1-时段外", b_4x1_off, 1000, 400),
    ("06-4x1-失败与加载", b_4x1_fail, 1000, 480),
    ("07-弹窗-公交默认", b_dlg_bus, 1000, 930),
    ("08-弹窗-公交选行程", b_dlg_pick, 1000, 930),
    ("09-弹窗-额度", b_dlg_quota, 1300, 930),
    ("10-亮色对照", b_light, 1300, 930),
]


def main():
    only = sys.argv[1:]
    for name, fn, w, h in SPECS:
        if only and not any(o in name for o in only):
            continue
        html = page(fn())
        hp = os.path.join(OUT_HTML, name + ".html")
        with open(hp, "w") as f:
            f.write(html)
        png = os.path.join(OUT_PNG, name + ".png")
        r = subprocess.run(["google-chrome-stable", "--headless=new", "--disable-gpu", "--hide-scrollbars",
                            "--force-device-scale-factor=2", f"--window-size={w},{h+900}",
                            f"--screenshot={png}", "file://" + hp], capture_output=True, text=True, timeout=60)
        print(name, r.returncode, r.stderr.strip().splitlines()[-1:] if r.returncode else "ok")
        autocrop(png)


def autocrop(png):
    from PIL import Image
    im = Image.open(png).convert("RGB")
    W, H = im.size
    bg = (0x10, 0x12, 0x16)
    px = im.load()
    last = 0
    for y in range(H - 1, -1, -4):
        if any(abs(px[x, y][0] - bg[0]) + abs(px[x, y][1] - bg[1]) + abs(px[x, y][2] - bg[2]) > 12 for x in range(0, W, 6)):
            last = y
            break
    lastx = 0
    for x in range(W - 1, -1, -4):
        if any(abs(px[x, y][0] - bg[0]) + abs(px[x, y][1] - bg[1]) + abs(px[x, y][2] - bg[2]) > 12 for y in range(0, last, 6)):
            lastx = x
            break
    im.crop((0, 0, min(W, lastx + 60), min(H, last + 60))).save(png, optimize=True)


if __name__ == "__main__":
    main()

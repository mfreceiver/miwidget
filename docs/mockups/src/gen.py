#!/usr/bin/env python3
"""miwidget mockup generator v2: 同屏单模式（时段内公交 / 时段外额度）+ 图标栏入口 + 弹窗详情。
运行：mkdir -p /tmp/mocks/v3 && python3 docs/mockups/src/gen.py [名称片段]
依赖：google-chrome-stable（headless 截图）+ Pillow（自动裁边）。v1 生成器见 docs/mockups/v1/gen_v1.py。"""
import os, subprocess, sys

OUT_HTML = "/tmp/mocks/v3"
OUT_PNG = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

P_BUS = "M4 16c0 .88.39 1.67 1 2.22V20c0 .55.45 1 1 1h1c.55 0 1-.45 1-1v-1h8v1c0 .55.45 1 1 1h1c.55 0 1-.45 1-1v-1.78c.61-.55 1-1.34 1-2.22V6c0-3.5-3.58-4-8-4s-8 .5-8 4v10zm3.5 1c-.83 0-1.5-.67-1.5-1.5S6.67 14 7.5 14s1.5.67 1.5 1.5S8.33 17 7.5 17zm9 0c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm1.5-6H6V6h12v5z"
P_QUOTA = "M13 2.05v3.03c3.39.49 6 3.39 6 6.92 0 .9-.18 1.75-.48 2.54l2.6 1.53c.56-1.24.88-2.62.88-4.07 0-5.18-3.95-9.45-9-9.95zM12 19c-3.87 0-7-3.13-7-7 0-3.53 2.61-6.43 6-6.92V2.05c-5.06.5-9 4.76-9 9.95 0 5.52 4.47 10 9.99 10 3.31 0 6.24-1.61 8.06-4.09l-2.6-1.53C16.17 17.98 14.21 19 12 19z"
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
.cols{display:flex;gap:30px;align-items:flex-start}
.col{display:flex;flex-direction:column;gap:22px}
.cap{font-size:12px;color:rgba(255,255,255,.78);margin-bottom:-12px;letter-spacing:.3px;max-width:350px}
.stage.light .cap{color:rgba(0,0,0,.62)}
.notes{width:400px;flex:none;font-size:13.5px;line-height:1.6;color:#d6d6dc}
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
/* ---------- widget shell ---------- */
.w{position:relative;background:var(--bg);color:var(--pri);box-shadow:0 6px 24px rgba(0,0,0,.28);display:flex}
.pane{position:relative;background:var(--pane);border-radius:14px;flex:1;min-width:0}
.pane.on{background:var(--paneOn)}
.rail{display:flex;flex-direction:column;justify-content:center;gap:8px;flex:none}
.rb{position:relative;display:flex;align-items:center;justify-content:center;background:var(--chip);color:var(--sec)}
.rb.on{background:var(--chipOn);color:var(--chipOnT)}
.w42{width:350px;height:170px;border-radius:22px;padding:7px;gap:6px}
.w42 .rail{width:38px}
.w42 .rb{width:38px;height:44px;border-radius:13px}
.w41{width:350px;height:64px;border-radius:18px;padding:4px;gap:4px}
.w41.slim{height:48px}
.w41 .rail{width:30px;gap:4px}
.w41 .rb{width:30px;height:26px;border-radius:9px}
.w41.slim .rail{flex-direction:row;width:56px;align-items:center}
.w41.slim .rb{width:26px;height:36px}
/* 4x2 bus content */
.bc{padding:8px 12px 7px;display:flex;flex-direction:column;height:100%}
.hd{display:flex;align-items:center;gap:5px;font-size:12.5px;white-space:nowrap}
.hd b{font-weight:700}
.chev{color:var(--sec);font-size:15px;line-height:1;margin-left:2px}
.g{flex:1;display:grid;align-content:center;column-gap:8px;row-gap:4px}
.cell{display:flex;flex-direction:column;align-items:flex-start;min-width:0}
.cell .ln{font-size:12px;font-weight:700;color:var(--sec);white-space:nowrap}
.cell .mn{font-size:27px;font-weight:700;line-height:1.05;letter-spacing:-.5px;white-space:nowrap}
.cell .mn small{font-size:12px;font-weight:600;margin-left:2px;color:var(--sec)}
.cell .sub{font-size:10.5px;color:var(--sec);white-space:nowrap;margin-top:1px}
.g.dense .cell{flex-direction:row;align-items:baseline;gap:5px}
.g.dense .cell .mn{font-size:19px}
.g.dense .cell .mn small{font-size:11px}
.more{font-size:12px;color:var(--chipOnT);font-weight:700;align-self:center}
.solo{flex:1;display:flex;align-items:center;gap:14px}
.solo .mn{font-size:40px;font-weight:700;line-height:1}
.solo .mn small{font-size:14px;color:var(--sec);margin-left:2px;font-weight:600}
.solo .side{font-size:12px;color:var(--sec);line-height:1.55}
.solo .side b{color:var(--pri);font-weight:600}
.ft{font-size:11px;color:var(--sec);white-space:nowrap;display:flex;gap:6px;align-items:center}
.skel{display:inline-block;height:22px;width:44px;border-radius:6px;background:var(--track)}
/* 4x2 quota content */
.qrows{flex:1;display:flex;flex-direction:column;justify-content:center;gap:9px}
.qr{display:grid;grid-template-columns:52px 22px 1fr 40px 38px;align-items:center;column-gap:6px;white-space:nowrap}
.qr .nm{font-size:12.5px;font-weight:700}
.qr .wn{font-size:10.5px;color:var(--sec)}
.qr .pc{font-size:15px;font-weight:700;text-align:right}
.qr .rs{font-size:10.5px;color:var(--sec);text-align:right}
.bar{height:6px;border-radius:3px;background:var(--track);position:relative}
.bar i{position:absolute;left:0;top:0;bottom:0;border-radius:3px;background:var(--blue)}
.bar i.red{background:var(--red)}.bar i.amber{background:var(--amber)}
.bar u{position:absolute;top:-3px;bottom:-3px;width:2px;background:var(--pri);border-radius:1px;opacity:.75}
/* 4x1 content */
.c41{padding:0 10px;display:flex;flex-direction:column;justify-content:center;gap:2px;height:100%;border-radius:13px}
.r1{display:flex;align-items:baseline;gap:4px;white-space:nowrap;overflow:hidden}
.r1 .ln{font-size:11px;font-weight:700;color:var(--sec)}
.r1 .mn{font-size:16px;font-weight:700;margin-right:7px}
.r1 .mn small{font-size:10px;font-weight:600;color:var(--sec);margin-left:1px}
.r2{font-size:10px;color:var(--sec);white-space:nowrap;display:flex;align-items:center;gap:4px;overflow:hidden}
.q41{display:flex;gap:12px;align-items:center;padding:0 10px;height:100%}
.q41 .q{flex:1;display:flex;flex-direction:column;gap:3px;min-width:0}
.q41 .qh{display:flex;align-items:baseline;gap:4px;white-space:nowrap}
.q41 .qn{font-size:10.5px;color:var(--sec);font-weight:600}
.q41 .qp{font-size:15px;font-weight:700;margin-left:auto}
.q41 .bar{height:4px}
/* ---------- phone + dialog ---------- */
.phone{width:360px;height:760px;border-radius:30px;position:relative;overflow:hidden;flex:none;box-shadow:0 0 0 6px #2a2a2e}
.phone .home{position:absolute;left:5px;top:70px;display:flex;flex-direction:column;gap:14px;filter:blur(1.5px)}
.phone .dim{position:absolute;inset:0;background:rgba(0,0,0,.48)}
.dlg{position:absolute;left:14px;right:14px;top:var(--top,90px);background:var(--dlg);color:var(--pri);border-radius:26px;padding:16px 16px 14px;box-shadow:0 12px 40px rgba(0,0,0,.45)}
.dh{display:flex;align-items:center;gap:8px}
.dh .t{font-size:19px;font-weight:700}
.ib{width:34px;height:34px;border-radius:17px;background:var(--chip);display:flex;align-items:center;justify-content:center;color:var(--sec);position:relative}
.sel{margin-top:12px;background:var(--chip);border-radius:14px;padding:10px 12px;display:flex;align-items:center;gap:8px;position:relative}
.sel .tt{font-size:15.5px;font-weight:700}
.sel .ss{font-size:12px;color:var(--sec);margin-top:2px}
.badge{font-size:10.5px;font-weight:700;padding:1px 6px;border-radius:8px;background:var(--chipOn);color:var(--chipOnT);margin-left:6px;vertical-align:2px}
.badge.gray{background:var(--track);color:var(--sec)}
.chg{font-size:12.5px;color:var(--chipOnT);font-weight:600;white-space:nowrap}
.sect{font-size:11.5px;color:var(--sec);margin:12px 2px 4px;display:flex;gap:6px;align-items:center;position:relative}
.seg{display:inline-flex;background:var(--chip);border-radius:10px;padding:2px;margin-left:auto}
.seg span{font-size:11.5px;padding:2px 9px;border-radius:8px;color:var(--sec)}
.seg span.on{background:var(--chipOn);color:var(--chipOnT);font-weight:700}
.tl{display:flex;align-items:center;gap:10px;padding:7px 2px;border-top:1px solid var(--sep)}
.tl:first-child{border-top:none}
.tl .at{width:44px;font-size:15px;font-weight:700;font-variant-numeric:tabular-nums}
.tl .mm{width:46px;font-size:19px;font-weight:700;text-align:right}
.tl .mm small{font-size:11px;color:var(--sec);margin-left:1px;font-weight:600}
.lchip{min-width:42px;text-align:center;font-size:13.5px;font-weight:700;background:var(--chip);border-radius:8px;padding:3px 6px;flex:none}
.dlg .lchip{background:var(--pane)}
.tl .tp{flex:1;min-width:0;font-size:11.5px;color:var(--sec);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;text-align:right}
.tl.first .at,.tl.first .mm{font-size:21px}
.bad{margin-top:6px;background:var(--pane);border-radius:12px;padding:7px 10px;font-size:12px;display:flex;flex-direction:column;gap:4px}
.bad div{display:flex;align-items:center;gap:8px}
.ln2{display:flex;align-items:center;gap:10px;padding:9px 2px;border-top:1px solid var(--sep)}
.ln2:first-child{border-top:none}
.ln2 .bs{flex:1;display:flex;gap:6px;flex-wrap:wrap}
.bus{background:var(--pane);border-radius:9px;padding:3px 8px;display:flex;flex-direction:column;align-items:center;min-width:52px}
.bus b{font-size:16px;font-weight:700;line-height:1.15}
.bus b small{font-size:10px;color:var(--sec);margin-left:1px}
.bus span{font-size:10.5px;color:var(--sec)}
.wx{margin-top:8px;font-size:12px;color:var(--sec);background:var(--pane);border-radius:10px;padding:7px 10px}
.dft{margin-top:10px;font-size:11.5px;color:var(--sec);display:flex;align-items:center;gap:6px;white-space:nowrap}
.opt{display:flex;align-items:center;gap:10px;padding:9px 10px;border-radius:12px;position:relative}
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
.qc .bar{height:8px;border-radius:4px;margin-top:8px}
.qc .bar i{border-radius:4px}
.qc .meta{display:flex;font-size:12px;color:var(--sec);margin-top:8px;gap:8px}
.qc .meta b{color:var(--pri);font-weight:600}
/* ---------- rule board ---------- */
.tlbar{position:relative;width:740px;height:178px;background:var(--bg);border-radius:18px;padding:16px 18px;color:var(--pri)}
.tlbar .axis{position:absolute;left:18px;right:18px;top:86px;height:30px;border-radius:8px;background:var(--pane);overflow:hidden}
.tlbar .seg2{position:absolute;top:0;bottom:0;background:var(--paneOn);border-left:2px solid var(--chipOnT);border-right:2px solid var(--chipOnT)}
.tlbar .lab{position:absolute;top:120px;font-size:11px;color:var(--sec);transform:translateX(-50%);white-space:nowrap;text-align:center;line-height:1.35}
.tlbar .lab b{color:var(--chipOnT);font-size:11.5px}
.mtx{border-collapse:separate;border-spacing:0;background:var(--bg);color:var(--pri);border-radius:18px;overflow:hidden;width:740px;font-size:13px}
.mtx th,.mtx td{padding:10px 14px;text-align:left;border-top:1px solid var(--sep);vertical-align:top;line-height:1.5}
.mtx tr:first-child th{border-top:none;color:var(--sec);font-weight:600;font-size:12px}
.mtx td b{color:var(--chipOnT)}
.arrow{font-size:30px;color:#FFD54F;align-self:center;font-weight:700}
"""


def page(body):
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


def cols(*columns):
    return '<div class="cols">' + "".join(f'<div class="col">{c}</div>' for c in columns) + "</div>"


# ---------------- data helpers ----------------
def tone_min(m):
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


Q_NORMAL = [("GLM", "5h", 48, 40, "15:00"), ("mfr", "1W", 61, 55, "11-10"), ("Claude", "1W", 30, 20, "11-12")]
Q_WARN = [("GLM", "5h", 93, 60, "15:00"), ("mfr", "1W", 81, 70, "11-10"), ("Claude", "1W", 30, 20, "11-12")]


# ---------------- widget shells ----------------
def rail(mode, marks=None, size=17):
    """mode: 'bus' | 'quota'. marks: dict {'bus': n, 'quota': n}"""
    marks = marks or {}
    b = mk(marks["bus"], -6, -6) if "bus" in marks else ""
    q = mk(marks["quota"], -6, -6) if "quota" in marks else ""
    return (f'<div class="rail"><div class="rb{" on" if mode=="bus" else ""}">{b}{ico(P_BUS,size)}</div>'
            f'<div class="rb{" on" if mode=="quota" else ""}">{q}{ico(P_QUOTA,size)}</div></div>')


DEFAULT_MARKS = {"content": 1, "bus": 2, "quota": 3}


def w42(mode, content, pane_cls="", marks=DEFAULT_MARKS):
    marks = marks or {}
    mc = mk(marks["content"], -7, None, right=-7) if "content" in marks else ""
    return (f'<div class="w w42">{rail(mode, marks)}'
            f'<div class="pane {pane_cls}">{mc}{content}</div></div>')


def w41(mode, content, pane_cls="", slim=False, marks=DEFAULT_MARKS):
    marks = marks or {}
    mc = mk(marks["content"], -7, None, right=-7) if "content" in marks else ""
    return (f'<div class="w w41{" slim" if slim else ""}">{rail(mode, marks, 14)}'
            f'<div class="pane {pane_cls}" style="border-radius:13px">{mc}{content}</div></div>')


# ---------------- 4x2 bus content ----------------
def cell(ln, m=None, sub=None, fail=False, nocar=False, dense=False):
    if fail:
        mn = '<div class="mn amber" style="font-size:%dpx">! 失败</div>' % (16 if dense else 19)
    elif nocar:
        mn = '<div class="mn sec" style="font-size:%dpx">无车</div>' % (15 if dense else 19)
    elif m == 0:
        mn = '<div class="mn red">进站</div>'
    else:
        mn = f'<div class="mn {tone_min(m)}">{m}<small>分</small></div>'
    s = f'<div class="sub">{sub}</div>' if (sub and not dense) else ""
    return f'<div class="cell"><div class="ln">{ln}</div>{mn}{s}</div>'


def bus42(period, station, qtime, cells, ncols=None, dense=False, weather="☂ 雨 15–18时 60%",
          loading=False, right=None, more=None):
    ncols = ncols or len(cells)
    right = right if right is not None else f'<span class="sec">{qtime} 查询</span>'
    spin = '<span class="spin"></span>' if loading else ""
    more_html = f'<div class="more">{more}</div>' if more else ""
    g = (f'<div class="g{" dense" if dense else ""}" style="grid-template-columns:repeat({ncols},minmax(0,1fr))">'
         f'{"".join(cells)}{more_html}</div>')
    ft = f'<div class="ft">{weather}</div>' if weather else ""
    return (f'<div class="bc"><div class="hd"><b>{period}</b><span class="sec">· {station}</span><span class="sp"></span>{spin}{right}<span class="chev">›</span></div>'
            f'{g}{ft}</div>')


def bus42_solo(period, station, qtime, ln, m, arr, later, tip):
    return (f'<div class="bc"><div class="hd"><b>{period}</b><span class="sec">· {station}</span><span class="sp"></span><span class="sec">{qtime} 查询</span><span class="chev">›</span></div>'
            f'<div class="solo"><div><div class="cell"><div class="ln">{ln}</div></div><div class="mn {tone_min(m)}">{m}<small>分</small></div></div>'
            f'<div class="side"><b>{arr}</b> 到站 · {tip}<br>之后 {later}</div></div>'
            f'<div class="ft">☂ 雨 15–18时 60%</div></div>')


def bus42_starting(period, station):
    sk = '<div class="cell"><div class="ln">{}</div><span class="skel" style="margin-top:4px"></span></div>'
    return (f'<div class="bc"><div class="hd"><b>{period}</b><span class="sec">· {station}</span><span class="sp"></span><span class="spin"></span><span class="sec">查询中…</span><span class="chev">›</span></div>'
            f'<div class="g" style="grid-template-columns:repeat(2,1fr)">{sk.format("B1")}{sk.format("B22")}</div>'
            f'<div class="ft">时段开始 07:20 · 首次查询</div></div>')


def bus42_fail(period, station, kind, at):
    return (f'<div class="bc"><div class="hd"><b>{period}</b><span class="sec">· {station}</span><span class="sp"></span><span class="chev">›</span></div>'
            f'<div style="flex:1;display:flex;flex-direction:column;justify-content:center;gap:3px">'
            f'<div class="amber" style="font-size:20px;font-weight:700">⚠ 查询失败</div>'
            f'<div class="sec" style="font-size:12px">{kind} · {at} · 点开查看并重试</div></div>'
            f'<div class="ft">闹钟仍按时段节奏重试</div></div>')


# ---------------- 4x2 quota content ----------------
def qrow(name, win, used, elapsed, reset, err=None):
    if err:
        return (f'<div class="qr"><span class="nm">{name}</span><span class="wn">{win}</span><div class="bar"></div>'
                f'<span class="pc amber" style="font-size:12px">{err}</span><span class="rs">!</span></div>')
    t = quota_tone(used, elapsed)
    bt = "" if t == "pri" else t
    return (f'<div class="qr"><span class="nm">{name}</span><span class="wn">{win}</span>'
            f'<div class="bar"><i class="{bt}" style="width:{min(used,100)}%"></i><u style="left:{elapsed}%"></u></div>'
            f'<span class="pc {t}">{used}%</span><span class="rs">{reset}</span></div>')


def quota42(rows, utime="07:30", errs=None, loading=False):
    errs = errs or {}
    spin = '<span class="spin"></span>' if loading else ""
    body = "".join(qrow(n, w, u, e, r, errs.get(n)) for n, w, u, e, r in rows)
    return (f'<div class="bc"><div class="hd"><b>额度</b><span class="sp"></span>{spin}<span class="sec">{utime} 更新</span><span class="chev">›</span></div>'
            f'<div class="qrows">{body}</div></div>')


# ---------------- 4x1 content ----------------
def r1(ln, m=None, fail=False, nocar=False):
    if fail:
        return f'<span class="ln">{ln}</span><span class="mn amber">!</span>'
    if nocar:
        return f'<span class="ln">{ln}</span><span class="mn sec" style="font-size:12px">无车</span>'
    if m == 0:
        return f'<span class="ln">{ln}</span><span class="mn red">进站</span>'
    return f'<span class="ln">{ln}</span><span class="mn {tone_min(m)}">{m}<small>分</small></span>'


def bus41(items, line2=None, spin=False, more=None):
    sp = '<span class="spin" style="margin-left:auto;align-self:center"></span>' if spin else ""
    mo = f'<span class="ln" style="color:var(--chipOnT)">{more}</span>' if more else ""
    l2 = f'<div class="r2">{line2}</div>' if line2 else ""
    return f'<div class="c41"><div class="r1">{"".join(items)}{mo}{sp}</div>{l2}</div>'


def quota41(rows, errs=None, spin=False, show_win=False):
    errs = errs or {}
    out = []
    for n, w, u, e, _ in rows:
        if errs.get(n):
            out.append(f'<div class="q"><div class="qh"><span class="qn">{n}</span><span class="qp amber" style="font-size:12px">{errs[n]}</span></div><div class="bar"></div></div>')
        else:
            t = quota_tone(u, e)
            bt = "" if t == "pri" else t
            out.append(f'<div class="q"><div class="qh"><span class="qn">{n}{"·"+w if show_win else ""}</span><span class="qp {t}">{u}%</span></div>'
                       f'<div class="bar"><i class="{bt}" style="width:{min(u,100)}%"></i><u style="left:{e}%"></u></div></div>')
    if spin:
        out.append('<span class="spin"></span>')
    return f'<div class="q41">{"".join(out)}</div>'


# ---------------- phone / dialog ----------------
def home_default(mode="bus"):
    if mode == "bus":
        return (w42("bus", bus42("去健身", "测试站B①", "12:08", [cell("B1", 2, "12:10 到"), cell("B22", 9, "12:17 到"), cell("1路", fail=True)]), marks=None) +
                w41("bus", bus41([r1("B1", 2), r1("B22", 9), r1("1路", fail=True)], "去健身 · 测试站B① · 12:08 查询"), marks=None))
    return (w42("quota", quota42(Q_NORMAL), marks=None) + w41("quota", quota41(Q_NORMAL), marks=None))


def phone(theme, dlg_html, top=90, home=None):
    home = home if home is not None else home_default()
    return (f'<div class="phone {theme}"><div class="home">{home}</div><div class="dim"></div>'
            f'<div class="dlg" style="--top:{top}px">{dlg_html}</div></div>')


def dlg_head(title, sub=None, mark=None):
    m_ref = mk(mark, -6, -6) if mark else ""
    sub_html = f'<div class="sec" style="font-size:12px;margin-top:1px">{sub}</div>' if sub else ""
    return (f'<div class="dh"><div><div class="t">{title}</div>{sub_html}</div><span class="sp"></span>'
            f'<div class="ib">{m_ref}{ico(P_REFRESH,18)}</div><div class="ib">{ico(P_CLOSE,18)}</div></div>')


def tl_row(at, m, ln, tip="", first=False, station=None):
    t = tone_min(m)
    mm = '<span class="red">进站</span>' if m == 0 else f'{m}<small>分</small>'
    tp = ' · '.join(x for x in (station, tip) if x)
    return (f'<div class="tl{" first" if first else ""}"><span class="at">{at}</span><span class="mm {t}">{mm}</span>'
            f'<span class="lchip">{ln}</span><span class="tp">{tp}</span></div>')


def seg(on="time"):
    return (f'<span class="seg"><span class="{"on" if on=="time" else ""}">按时间</span>'
            f'<span class="{"on" if on=="line" else ""}">按线路</span></span>')


def bad_box(items):
    rows = "".join(f'<div><span class="lchip">{ln}</span><span class="{cls}">{txt}</span></div>' for ln, txt, cls in items)
    return f'<div class="bad">{rows}</div>'


GYM_TL = [("12:10", 2, "B1", "还有 1 站"), ("12:17", 9, "B22", "还有 4 站"), ("12:22", 14, "B1", "还有 7 站"),
          ("12:31", 23, "B22", "还有 11 站"), ("12:35", 27, "B1", "还有 13 站")]


def trip_card(title, sub, badge="时段中", mark=None):
    m = mk(mark, -6, -6) if mark else ""
    return (f'<div class="sel">{m}<div style="flex:1"><div class="tt">{title}<span class="badge">{badge}</span></div>'
            f'<div class="ss">{sub}</div></div><div class="chg">换行程 ▾</div></div>')


def bus_dialog_time():
    h = dlg_head("公交", mark=4)
    sel = trip_card("去健身 12:00", "测试站B① · 12:00–12:20", mark=1)
    rows = "".join(tl_row(a, m, l, t, first=(i == 0)) for i, (a, m, l, t) in enumerate(GYM_TL))
    sect = f'<div class="sect">{mk(2,-4,-24)}<span>全部来车 · 按到站时间</span>{seg("time")}</div>'
    bad = f'<div style="position:relative">{mk(3,-2,-24)}{bad_box([("1路", "查询失败 · 超时（12:08）· 点 ⟳ 重试", "amber")])}</div>'
    wx = '<div class="wx">☂ 雨 15–18时 60%</div>'
    ft = '<div class="dft"><span>12:08 查询</span><span>·</span><span>分钟数每 30 秒按到站时刻重算</span></div>'
    return h + sel + sect + f'<div>{rows}</div>' + bad + wx + ft


def bus_dialog_line():
    h = dlg_head("公交")
    sel = trip_card("去健身 12:00", "测试站B① · 12:00–12:20")
    def bus(m, at):
        return f'<div class="bus"><b class="{tone_min(m)}">{m}<small>分</small></b><span>{at}</span></div>'
    lines = (f'<div class="ln2"><span class="lchip">B1</span><div class="bs">{bus(2,"12:10")}{bus(14,"12:22")}{bus(27,"12:35")}</div></div>'
             f'<div class="ln2"><span class="lchip">B22</span><div class="bs">{bus(9,"12:17")}{bus(23,"12:31")}</div></div>'
             f'<div class="ln2"><span class="lchip">1路</span><div class="bs"><span class="amber" style="font-size:13px">查询失败 · 超时 · 点 ⟳ 重试</span></div></div>')
    sect = f'<div class="sect"><span>每条线的全部来车</span>{seg("line")}</div>'
    wx = '<div class="wx">☂ 雨 15–18时 60%</div>'
    ft = '<div class="dft"><span>12:08 查询</span><span>·</span><span>线路顺序 = 最近一班先到的在前</span></div>'
    return h + sel + sect + f'<div>{lines}</div>' + wx + ft


def bus_dialog_pick():
    h = dlg_head("公交", sub="周五 19:42 · 非查询时段")
    opts = [
        ("上班", "07:20", "测试站A · B1 / B22", False, "下一班次 周一"),
        ("去健身", "12:00", "测试站B① · B1 / B22 / 1路", False, None),
        ("健身回来", "13:20", "3 站 · 测试站C① / 测试站C② / 测试站D②", False, None),
        ("下班", "17:30", "测试站B① · B1 / B22", True, None),
    ]
    oh = ""
    for i, (n, t, s, on, b) in enumerate(opts):
        badge = f'<span class="badge gray">{b}</span>' if b else ""
        m = mk(1, 10, -8) if i == 0 else ""
        oh += (f'<div class="opt{" on" if on else ""}">{m}<div class="radio"></div><div style="flex:1"><div class="tt">{n}<span>{t}</span>{badge}</div>'
               f'<div class="ss">{s}</div></div></div>')
    box = f'<div class="optbox">{oh}</div>'
    rows = (tl_row("19:51", 9, "B1", "还有 4 站", first=True) + tl_row("20:06", 24, "B1", "还有 12 站"))
    res = (f'<div class="sect">{mk(2,-4,-24)}<span>下班 · 测试站B①</span><span class="sp"></span>'
           f'<span class="pill">19:42 查询</span></div><div>{rows}</div>')
    bad = bad_box([("B22", "暂无来车", "sec")])
    ft = '<div class="dft"><span>时段外不自动刷新；点 ⟳ 重查，或点别的行程</span></div>'
    return h + box + res + bad + ft


def bus_dialog_back():
    h = dlg_head("公交")
    sel = trip_card("健身回来 13:20", "3 站 · 13:20–14:00")
    data = [("13:30", 2, "B1", "测试站C①", "还有 1 站"), ("13:33", 5, "1路", "测试站D②", "还有 2 站"),
            ("13:41", 13, "B22", "测试站C②", "还有 6 站"), ("13:47", 19, "B1", "测试站C①", "还有 9 站"),
            ("13:55", 27, "1路", "测试站D②", "还有 12 站"), ("14:02", 34, "B22", "测试站C②", "")]
    rows = "".join(tl_row(a, m, l, t, first=(i == 0), station=s) for i, (a, m, l, s, t) in enumerate(data))
    sect = f'<div class="sect">{mk(1,-4,-24)}<span>全部来车 · 按到站时间</span>{seg("time")}</div>'
    ft = '<div class="dft"><span>13:28 查询</span><span>·</span><span>多站行程：每行写上车站</span></div>'
    return h + sel + sect + f'<div>{rows}</div>' + ft


def quota_card(name, win_txt, used, elapsed, reset, err=None, mark=None):
    m = mk(mark, -7, -7) if mark else ""
    if err:
        return (f'<div class="qc">{m}<div class="top"><span class="nm">{name}</span><span class="win">{win_txt}</span>'
                f'<span class="pct amber" style="font-size:16px">{err}</span></div>'
                f'<div class="bar"></div><div class="meta"><span>上次成功 06:10 · 48%</span><span class="sp"></span><span>需在电脑端更新 token</span></div></div>')
    t = quota_tone(used, elapsed)
    bt = "" if t == "pri" else t
    hint = f'<span class="amber">偏快 +{used-elapsed}%</span>' if (used - elapsed >= 15 and used < 90) else ""
    return (f'<div class="qc">{m}<div class="top"><span class="nm">{name}</span><span class="win">{win_txt}</span>'
            f'<span class="pct {t}">{used}%</span></div>'
            f'<div class="bar"><i class="{bt}" style="width:{used}%"></i><u style="left:{elapsed}%"></u></div>'
            f'<div class="meta"><span>时间已过 <b>{elapsed}%</b></span>{hint}<span class="sp"></span><span><b>{reset}</b></span></div></div>')


def quota_dialog(with_err=False):
    h = dlg_head("额度", sub="07:30 更新", mark=3)
    cards = (quota_card("GLM", "5 小时窗口", 48, 40, "今天 15:00 重置", mark=1) +
             quota_card("gpt-mfr", "1 周窗口", 81, 70, "11-10 周一 重置") +
             (quota_card("Claude", "1 周窗口", 30, 20, "", err="认证过期", mark=2) if with_err else
              quota_card("Claude", "1 周窗口", 30, 20, "11-12 周三 重置")))
    legend = ('<div class="dft"><span style="display:inline-block;width:2px;height:12px;background:var(--pri)"></span>'
              '<span>竖线 = 窗口时间进度；条 = 已用额度</span></div>')
    return h + cards + legend


# ---------------- boards ----------------
def b_rule(theme="dark"):
    # 06:00–19:00 axis, 13h -> 704px
    def x(h, m):
        return (h - 6 + m / 60) / 13 * 100
    segs = [((7, 20), (7, 40), "上班<br>07:20–07:40"), ((12, 0), (12, 20), "去健身<br>12:00–12:20"),
            ((13, 20), (14, 0), "健身回来<br>13:20–14:00"), ((17, 30), (17, 50), "下班<br>17:30–17:50")]
    sh = "".join(f'<div class="seg2" style="left:{x(*a)}%;width:{x(*b)-x(*a)}%"></div>' for a, b, _ in segs)
    labs = "".join(f'<div class="lab" style="left:{18 + (x(*a)+x(*b))/2*7.04}px"><b>公交</b><br>{t}</div>' for a, b, t in segs)
    ticks = "".join(f'<div class="lab" style="top:66px;left:{18 + x(h,0)*7.04}px">{h:02d}:00</div>' for h in range(6, 20, 2))
    tlb = (f'<div class="tlbar"><div style="font-size:13px;font-weight:700">工作日面板显示什么</div>'
           f'<div style="font-size:11.5px;color:var(--sec);margin-top:2px">高亮段 = 公交；其余时间（含周末、节假日整天）= 额度。没有手动切换，也没有持久化的模式。</div>'
           f'{ticks}<div class="axis">{sh}</div>{labs}</div>')
    mtx = ('<table class="mtx"><tr><th style="width:150px">点哪里</th><th>时段内（面板 = 公交）</th><th>时段外（面板 = 额度）</th></tr>'
           '<tr><th>① 内容区</th><td>打开 <b>公交弹窗</b>（当前行程，打开即刷新）</td><td>打开 <b>额度弹窗</b>（快照超过 5 分钟就刷新）</td></tr>'
           '<tr><th>② 公交图标</th><td>同 ①</td><td>打开 <b>公交弹窗</b>：行程列表展开，选一个就查；面板<b>不变</b></td></tr>'
           '<tr><th>③ 额度图标</th><td>打开 <b>额度弹窗</b>；面板<b>不变</b>，仍显示公交</td><td>同 ①</td></tr>'
           '<tr><th>高亮的图标</th><td colspan="2">= 面板当前显示的模式（只表示状态，不是开关）</td></tr></table>')
    st = cap("规则 1：模式只由时间决定") + tlb + cap("规则 2：所有点击都只打开弹窗（4×2 / 4×1 完全相同）") + mtx
    nt = notes([
        ("同屏单模式", [
            "面板同一时刻<b>只显示一种内容</b>：时段内公交，时段外额度。",
            "额度只在时段外出现在面板上；时段内想看额度，点额度图标，<b>在弹窗里看</b>。",
            "时段外的公交能力（选行程、查询、看结果）<b>全部在公交弹窗里</b>；面板上不再有时点列表、「点按立即查询」或手动查询结果。",
        ]),
        ("为什么不做「点图标切换面板」", [
            "切换后什么时候切回来？要么加一个有效期，要么一直停在用户选的模式上——都会让面板显示和时间对不上。",
            "现在的规则只有一句话：<b>面板看时间，详情看弹窗</b>。面板没有可切换的状态，4×2 与 4×1 也不会出现两种行为。",
            "备选（没画）：点非当前模式的图标 → 面板临时切过去 N 分钟。见文档待确认项。",
        ]),
        ("时段边界", [
            "时段开始：面板换成公交，并显示「查询中…」（现有时点闹钟负责拉取）。",
            "时段结束：面板换回额度；额度快照过期就顺带刷新（已确认的 E5 修复）。",
        ]),
    ])
    return board("00 · 模式规则总览", "面板看时间，详情看弹窗", st, nt, theme)


def b_4x2_bus(theme="dark"):
    a = (cap("A · 去健身 12:08，3 条线（按候车时间排列）") +
         w42("bus", bus42("去健身", "测试站B①", "12:08", [cell("B1", 2, "12:10 到"), cell("B22", 9, "12:17 到"), cell("1路", 14, "12:22 到")])) +
         cap("B · 有车进站 + 一条线失败（失败排到最后）") +
         w42("bus", bus42("去健身", "测试站B①", "12:11", [cell("B1", 0, "12:11 到"), cell("B22", 6, "12:17 到"), cell("1路", fail=True, sub="超时")]), marks=None))
    b = (cap("C · 时段刚开始（07:20），首次查询中") +
         w42("bus", bus42_starting("上班", "测试站A"), pane_cls="on", marks=None) +
         cap("D · 整体失败（网络异常）") +
         w42("bus", bus42_fail("上班", "测试站A", "网络异常", "07:31"), marks=None))
    st = cols(a, b)
    nt = notes([
        ("4×2 · 时段内 = 只显示公交", [
            "#1 点内容区 → 公交弹窗（打开即刷新当前行程）。",
            "#2 公交图标高亮，表示面板当前显示公交；点它也是打开公交弹窗。",
            "#3 点额度图标 → 额度弹窗，<b>面板不变</b>。",
        ]),
        ("面板摘要规则", [
            "<b>每条线只取最近一辆</b>：大数字 = 候车分钟（&lt;3 红、&gt;15 蓝、0 = 「进站」），下面一行写到站时刻。",
            "列按最近一辆的候车时间排序；无车、失败的线排在最后。",
            "同一条线的后续车次、失败原因、天气详情都在弹窗里。",
            "线路有几条显示几列，不假设固定 3 条（见下一张：1 条 / 2 条 / 5 条 / 8 条）。",
            "查询中：内容区底色变亮 + 转圈，旧数据保留；时段刚开始还没有数据时显示占位块。",
        ]),
    ])
    return board("01 · 4×2 · 时段内（公交）", "左侧图标栏 + 右侧内容区 · 暗色", st, nt, theme)


def b_4x2_n(theme="dark"):
    nb = lambda: None
    a = (cap("行程只配 1 条线（示意）：多出的空间写后续车次") +
         w42("bus", bus42_solo("上班", "测试站A", "07:31", "B1", 5, "07:36", "17分 · 29分", "还有 3 站"), marks=None) +
         cap("2 条线：每列下面写到站时刻") +
         w42("bus", bus42("上班", "测试站A", "07:31", [cell("B1", 5, "07:36 到"), cell("B22", 12, "07:43 到")]), marks=None))
    b = (cap("5 条线（示意线路）：两行紧凑排列，不写到站时刻") +
         w42("bus", bus42("去健身", "测试站B①", "12:08",
                          [cell(l, m, dense=True) for l, m in [("B1", 2), ("B22", 9), ("27路", 11), ("1路", 14), ("10路", 22)]],
                          ncols=3, dense=True), marks=None) +
         cap("8 条线（示意）：放 5 条，剩下的折成「+3 ›」，全部在弹窗里") +
         w42("bus", bus42("去健身", "测试站B①", "12:08",
                          [cell(l, m, dense=True) for l, m in [("B1", 2), ("B22", 9), ("27路", 11), ("1路", 14), ("10路", 22)]],
                          ncols=3, dense=True, more="+3 条 ›"), marks=None))
    st = cols(a, b)
    nt = notes([
        ("线路条数由行程配置决定（1~N）", [
            "<b>1 条</b>：一个大数字，旁边写到站时刻、提示语和<b>后续两班</b>（空间富余时才写）。",
            "<b>2–3 条</b>：一行等宽列，每列 = 线路 / 分钟 / 到站时刻。",
            "<b>4–6 条</b>：每行 3 列、最多两行；只留「线路 分钟」，不写到站时刻。",
            "<b>7 条以上</b>：放最近的 5 条，第 6 格写「+K 条 ›」。",
            "所有档都按最近一辆的候车时间排序，所以留在面板上的总是最快到的那几条。",
            "小尺寸（COMPACT 250×110）：去掉天气行，每档最多放的条数减一。",
        ]),
        ("说明", [
            "27路、10路 等只是为了演示条数，实际线路以行程配置为准。",
        ]),
    ])
    return board("02 · 4×2 · 线路条数自适应", "1 / 2 / 5 / 8 条线 · 暗色", st, nt, theme)


def b_4x2_quota(theme="dark"):
    a = (cap("A · 时段外 20:05 · 额度正常") +
         w42("quota", quota42(Q_NORMAL)) +
         cap("B · 告警：GLM 93% 红；mfr 81% 琥珀") +
         w42("quota", quota42(Q_WARN), marks=None))
    b = (cap("C · Claude 认证过期；额度刷新中") +
         w42("quota", quota42(Q_NORMAL, errs={"Claude": "认证过期"}, loading=True), pane_cls="on", marks=None) +
         cap("D · 12:20 去健身时段结束 → 自动换回额度") +
         w42("quota", quota42(Q_NORMAL, utime="12:20"), marks=None))
    st = cols(a, b)
    nt = notes([
        ("4×2 · 时段外 = 只显示额度", [
            "#1 点内容区 → 额度弹窗（快照超过 5 分钟就刷新）。",
            "#2 点公交图标 → 公交弹窗：行程列表展开，在弹窗里选行程、查询、看结果；<b>面板保持显示额度</b>。",
            "#3 额度图标高亮 = 面板当前显示额度。",
        ]),
        ("额度内容", [
            "三行：名称 / 窗口 / 用量条（竖线 = 时间进度）/ 百分比 / 重置时刻。",
            "颜色沿用 4x2 阈值：≥90 红；≥75 或比时间进度快 15% 琥珀。",
            "单项失败：琥珀色原因短语 + 空条；完整说明在弹窗里。",
            "时段外面板<b>没有任何公交信息</b>（不显示下一班次，也不显示手动查询结果）。",
        ]),
    ])
    return board("03 · 4×2 · 时段外（额度）", "暗色", st, nt, theme)


def b_4x1_bus(theme="dark"):
    st = (cap("A · 上班 07:31，2 条线") +
          w41("bus", bus41([r1("B1", 5), r1("B22", 12)], "上班 · 测试站A · 07:31 查询")) +
          cap("B · 去健身，3 条线，1路 失败（排在最后）") +
          w41("bus", bus41([r1("B1", 2), r1("B22", 9), r1("1路", fail=True)], '去健身 · 12:08 查询 · <span class="amber">1路 超时</span>'), marks=None) +
          cap("C · 6 条线（示意）：放不下的折成「+K」") +
          w41("bus", bus41([r1("B1", 2), r1("B22", 9), r1("27路", 11), r1("1路", 14)], "去健身 · 12:08 查询", more="+2"), marks=None) +
          cap("D · 时段刚开始，查询中 / E · 整体失败") +
          w41("bus", bus41([r1("B1", None, nocar=False) if False else '<span class="ln">B1</span><span class="skel" style="height:14px;width:30px;margin-right:8px"></span><span class="ln">B22</span><span class="skel" style="height:14px;width:30px"></span>'], "上班 · 测试站A · 查询中…", spin=True), pane_cls="on", marks=None) +
          w41("bus", bus41(['<span class="mn amber" style="font-size:14px">⚠ 查询失败</span>'], "网络异常 · 07:31 · 点开查看"), marks=None) +
          cap("F · HyperOS 只给约 48dp（SLIM）：只留第一行，图标横排") +
          w41("bus", bus41([r1("B1", 5), r1("B22", 12)]), slim=True, marks=None))
    nt = notes([
        ("4×1 · 时段内 = 只显示公交", [
            "#1 点内容区 → 公交弹窗（与 4×2 同一个）。",
            "#2 #3 左侧两个小图标：公交图标高亮 = 当前显示公交；点额度图标 → 额度弹窗，面板不变。",
        ]),
        ("压缩规则", [
            "第一行：「线路 N分」，每条线只取最近一辆，按候车时间排序；放不下的折成「+K」；失败显示「!」并排在最后。",
            "第二行：「行程 · 站 · HH:mm 查询」，有失败时在末尾追加「1路 超时」；空间不够先省略站名。",
            "和 4×2 同一套数据、同一套规则，只是排成一行。",
        ]),
    ])
    return board("04 · 4×1 · 时段内（公交）", "单行：左侧小图标 + 内容区 · 暗色", st, nt, theme)


def b_4x1_quota(theme="dark"):
    st = (cap("A · 时段外 · 额度正常") +
          w41("quota", quota41(Q_NORMAL)) +
          cap("B · 告警 + Claude 认证过期") +
          w41("quota", quota41(Q_WARN, errs={"Claude": "认证过期"}), marks=None) +
          cap("C · 额度刷新中") +
          w41("quota", quota41(Q_NORMAL, spin=True, show_win=False), pane_cls="on", marks=None) +
          cap("D · SLIM 48dp：图标横排") +
          w41("quota", quota41(Q_NORMAL, show_win=False), slim=True, marks=None))
    nt = notes([
        ("4×1 · 时段外 = 只显示额度", [
            "#1 点内容区 → 额度弹窗。",
            "#2 点公交图标 → 公交弹窗（行程列表展开，选行程即查）；面板仍显示额度。",
            "#3 额度图标高亮 = 当前显示额度。",
        ]),
        ("压缩规则", [
            "三格「名称 百分比 + 细条（带时间进度竖线）」；窗口（5h / 1W）和重置时刻只在弹窗里显示——4×1 宽度放不下「Claude·1W 30%」。",
            "单项失败：原因短语替换百分比，细条留空。",
        ]),
    ])
    return board("05 · 4×1 · 时段外（额度）", "暗色", st, nt, theme)


def b_switch(theme="dark"):
    w_in = (w42("bus", bus42("去健身", "测试站B①", "12:08", [cell("B1", 2, "12:10 到"), cell("B22", 9, "12:17 到"), cell("1路", fail=True)]), marks={"quota": 1}) +
            w41("bus", bus41([r1("B1", 2), r1("B22", 9), r1("1路", fail=True)], "去健身 · 测试站B① · 12:08 查询"), marks={"quota": 1}))
    w_off = (w42("quota", quota42(Q_NORMAL, utime="19:30"), marks={"bus": 2}) +
             w41("quota", quota41(Q_NORMAL), marks={"bus": 2}))
    ph1 = phone(theme, quota_dialog(), top=150, home=home_default("bus"))
    ph2 = phone(theme, bus_dialog_pick(), top=56, home=home_default("quota"))
    st = (f'<div class="cols"><div class="col">{cap("时段内 12:08 · 点额度图标")}{w_in}</div><div class="arrow">→</div>{ph1}</div>'
          f'<div class="cols"><div class="col">{cap("时段外 19:42 · 点公交图标")}{w_off}</div><div class="arrow">→</div>{ph2}</div>')
    nt = notes([
        ("「手动切换」= 打开另一种模式的弹窗", [
            "#1 时段内想看额度：点额度图标 → 额度弹窗浮在桌面上；关掉后面板仍是公交。",
            "#2 时段外想查公交：点公交图标 → 公交弹窗，行程列表默认展开；点一个行程就立即查询，结果显示在弹窗里，带「19:42 查询」标签。",
            "关掉弹窗后面板<b>仍显示额度</b>：手动查询结果只在弹窗里，下次打开公交弹窗还能看到（不设有效期，始终标注查询时刻）。",
        ]),
        ("和 4×2 / 4×1 的关系", [
            "两种 widget 的图标、点击结果、弹窗完全相同；差别只在面板怎么排版。",
        ]),
    ])
    return board("06 · 手动切换态", "点另一个图标 → 对应弹窗；面板不跟着切换 · 暗色", st, nt, theme)


def b_dlg_bus(theme="dark"):
    st = f'<div class="cols">{phone(theme, bus_dialog_time(), top=56)}{phone(theme, bus_dialog_line(), top=56)}</div>'
    nt = notes([
        ("公交弹窗 · 时段内打开（4×2 / 4×1 共用）", [
            "#1 行程卡：当前行程 +「时段中」；「换行程 ▾」展开 4 个行程（见下一张）。",
            "#2 <b>全部来车按到站时间排成一列</b>（左图，默认）：到站时刻 / 候车分钟 / 线路 / 提示语。<b>同一条线有几辆就列几辆</b>，不同线路交错排列；第一行加大。",
            "#3 失败或暂无来车的线放在列表下方，写具体原因（超时 / 认证过期 / 网络异常 / 接口异常）。",
            "#4 ⟳ 立即刷新；✕ 或点弹窗外关闭。",
            "右图「按线路」：每条线一行，后面依次排它的全部来车；线路顺序 = 谁的最近一班先到谁在前。用右上角分段按钮切换，<b>记住上次的选择</b>。",
            "弹窗是普通 Activity，分钟数按 arrivalTime 每 30 秒重算；面板上的分钟数只在刷新时更新。",
            "车次本身不可点；所有交互（换行程、刷新、切视图）都在弹窗顶部。",
        ]),
    ])
    return board("07 · 公交弹窗 · 时段内", "左：按时间（默认）· 右：按线路 · 暗色", st, nt, theme)


def b_dlg_pick(theme="dark"):
    st = f'<div class="cols">{phone(theme, bus_dialog_pick(), top=56, home=home_default("quota"))}{phone(theme, bus_dialog_back(), top=56)}</div>'
    nt = notes([
        ("左：时段外打开 = 选行程", [
            "#1 4 个行程单选，每项写上车站和线路（线路条数按配置，不限 3 条）。",
            "<b>点一项就立即查询</b>（沿用现有 FetchPeriod 语义：记住所选行程后拉取）；结果显示在列表下方。",
            "#2 结果标题带「19:42 查询」琥珀色标签：手动结果不设有效期，再打开弹窗也能看到，并且知道是什么时候查的。",
            "再次打开时：选中上次的行程，并自动重查一次；从没查过就只展开列表，不发请求。",
        ]),
        ("右：多站行程（健身回来）", [
            "#1 3 条线在 3 个不同站上车：时间列表里每一行写上车站。",
            "时段 40 分钟，所以同一条线常有 2 辆以上来车，都按时间排进列表。",
        ]),
    ])
    return board("08 · 公交弹窗 · 选行程 / 多站", "暗色", st, nt, theme)


def b_dlg_quota(theme="dark"):
    st = f'<div class="cols">{phone(theme, quota_dialog(), top=150, home=home_default("quota"))}{phone(theme, quota_dialog(with_err=True), top=150, home=home_default("quota"))}</div>'
    nt = notes([
        ("额度弹窗（沿用上一版）", [
            "打开时额度快照超过 5 分钟就自动刷新；#3 ⟳ 强制刷新。",
            "#1 每个订阅一张卡：名称、窗口（5 小时 / 1 周）、已用 %、进度条、时间进度竖线、重置时刻（当天写 HH:mm，否则写 MM-dd + 星期）。",
            "比时间进度快 ≥15% 时琥珀色提示「偏快 +N%」。",
            "#2 单项失败（右图）：写原因，附上次成功的值和时刻，以及处理提示。",
        ]),
    ])
    return board("09 · 额度弹窗", "左：正常 · 右：Claude 认证过期 · 暗色", st, nt, theme)


def b_light(theme="light"):
    left = (cap("4×2 · 时段内 · 亮色") +
            w42("bus", bus42("去健身", "测试站B①", "12:08", [cell("B1", 2, "12:10 到"), cell("B22", 9, "12:17 到"), cell("1路", fail=True)]), marks=None) +
            cap("4×2 · 时段外 · 亮色") + w42("quota", quota42(Q_WARN), marks=None) +
            cap("4×1 · 时段内 / 时段外 · 亮色") +
            w41("bus", bus41([r1("B1", 5), r1("B22", 12)], "上班 · 测试站A · 07:31 查询"), marks=None) +
            w41("quota", quota41(Q_NORMAL), marks=None))
    st = f'<div class="cols"><div class="col">{left}</div>{phone(theme, bus_dialog_time(), top=56)}</div>'
    nt = notes([
        ("亮色", [
            "调色板沿用 4x2 §5 的亮色值；图标按钮沿用 btnBg / btnBgOn。",
            "新增：内容区半透明底、加载亮态、琥珀色标签底。",
            "弹窗跟随系统深浅色。",
        ]),
    ])
    return board("10 · 亮色对照", "widget + 公交弹窗", st, nt, "light")


SPECS = [
    ("00-模式规则总览", b_rule, 1300, 560),
    ("01-4x2-时段内-公交", b_4x2_bus, 1300, 520),
    ("02-4x2-线路条数自适应", b_4x2_n, 1300, 520),
    ("03-4x2-时段外-额度", b_4x2_quota, 1300, 520),
    ("04-4x1-时段内-公交", b_4x1_bus, 1000, 700),
    ("05-4x1-时段外-额度", b_4x1_quota, 1000, 520),
    ("06-手动切换态", b_switch, 1400, 1700),
    ("07-弹窗-公交-时段内", b_dlg_bus, 1400, 930),
    ("08-弹窗-公交-选行程与多站", b_dlg_pick, 1400, 930),
    ("09-弹窗-额度", b_dlg_quota, 1400, 930),
    ("10-亮色对照", b_light, 1400, 930),
]


def main():
    os.makedirs(OUT_HTML, exist_ok=True)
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
                            f"--screenshot={png}", "file://" + hp], capture_output=True, text=True, timeout=90)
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

"""Draws GameCourier screen mockups as HTML from the app's own texts (i18n/strings.txt) and layout, with demo
data, then renders them with headless Chrome (Playwright). The real app draws the same widgets in the phone's
system theme, so a phone shows the same screens with its own colours and fonts.

usage: make_mockups.py <out_dir> [langs=ru,en] [scale=2]
  CHROME     path to Chrome/Chromium (default /usr/bin/google-chrome)
  FONT_DIR   folder with @fontsource/roboto woff2 files (npm pack @fontsource/roboto); without it the
             system Roboto is used
"""
import html, re, sys, os, asyncio

STRINGS = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'i18n', 'strings.txt')
OUT = sys.argv[1] if len(sys.argv) > 1 else 'mockups'
os.makedirs(OUT, exist_ok=True)


def load():
    tab, cur = {}, None
    for line in open(STRINGS, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line or line.startswith('#'):
            continue
        m = re.match(r'^\[(\w+)\]$', line)
        if m:
            cur = m.group(1); tab[cur] = {}; continue
        m = re.match(r'^(en|ru|uk|pl) = (.*)$', line)
        v = m.group(2)
        v = re.sub(r'\\(.)', lambda x: {'n': '\n', '\\': '\\', '"': '"'}[x.group(1)], v)
        tab[cur][m.group(1)] = v
    return tab


TAB = load()
L = 'ru'


def t(k):
    return TAB[k.lower()][L]


def size(b):
    if b >= 1 << 30: return t('ui_001') % (b / float(1 << 30))
    if b >= 1 << 20: return t('ui_002') % (b / float(1 << 20))
    if b >= 1 << 10: return t('ui_003') % (b / 1024.0)
    return str(b) + t('ui_004')


GB = 1 << 30
MB = 1 << 20
E = html.escape

FONT_DIR = os.environ.get('FONT_DIR')
FACES = '''@font-face{font-family:R;src:url(file://@FONTS@/roboto-cyrillic-400-normal.woff2);font-weight:400;unicode-range:U+0400-045F,U+0490-0491,U+04B0-04B1,U+2116}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-latin-400-normal.woff2);font-weight:400}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-latin-ext-400-normal.woff2);font-weight:400;unicode-range:U+0100-024F}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-cyrillic-500-normal.woff2);font-weight:500;unicode-range:U+0400-045F,U+0490-0491,U+04B0-04B1,U+2116}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-latin-500-normal.woff2);font-weight:500}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-latin-ext-500-normal.woff2);font-weight:500;unicode-range:U+0100-024F}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-cyrillic-700-normal.woff2);font-weight:700;unicode-range:U+0400-045F,U+0490-0491,U+04B0-04B1,U+2116}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-latin-700-normal.woff2);font-weight:700}
@font-face{font-family:R;src:url(file://@FONTS@/roboto-latin-ext-700-normal.woff2);font-weight:700;unicode-range:U+0100-024F}
'''.replace('@FONTS@', os.path.abspath(FONT_DIR)) if FONT_DIR else ''

CSS = FACES + '''
*{box-sizing:border-box}
html,body{margin:0;padding:0}
body{width:412px;height:915px;overflow:hidden;background:#151a1d;color:#808589;font-family:R,Roboto,'DejaVu Sans','Noto Color Emoji',sans-serif;font-size:14px;display:flex;flex-direction:column;-webkit-font-smoothing:antialiased}
.sb{height:34px;flex:none;display:flex;align-items:center;justify-content:space-between;padding:0 22px 0 26px;font-size:14px;font-weight:500;color:#f4f8fc;background:#1b1c20}
.ab{height:56px;flex:none;display:flex;align-items:center;padding:0 16px;font-size:20px;color:#f4f8fc;background:#1b1c20}
.sb .ic{display:flex;gap:7px;align-items:center}
.nav{height:20px;flex:none;display:flex;align-items:center;justify-content:center;background:#000}
.nav i{display:block;width:144px;height:3px;border-radius:2px;background:#505050}
.main{flex:1;min-height:0;overflow:hidden;position:relative}
.col{padding:12px 16px 16px;display:flex;flex-direction:column}
.fill{height:100%}
.t{padding:4px 0;white-space:pre-wrap;line-height:1.2;overflow-wrap:anywhere}
.b{font-weight:700}
.dim{opacity:.7}
.btn{margin:6px 4px;min-height:36px;border-radius:3px;background:#5a595e;color:#f3f4f8;font-weight:400;font-size:14px;line-height:1.25;
     display:flex;align-items:center;justify-content:center;text-align:center;padding:8px 16px;white-space:pre-wrap}
.btn.left{justify-content:flex-start;text-align:left}
.btn.off{opacity:.38}
.btn.sm{padding:8px 6px;min-width:40px}
.row{display:flex;align-items:center}
.w1{flex:1;min-width:0}
.edit{margin:4px 4px 6px;height:44px;border-bottom:1px solid #6f7478;display:flex;align-items:flex-end;padding:0 4px 9px;font-size:18px;color:#6f7478}
.edit.val{color:#e3e4e8}
.list{flex:1;min-height:0;overflow:hidden}
.li{min-height:48px;display:flex;align-items:center;padding:0 16px;font-size:16px;color:#e3e4e8;border-bottom:1px solid rgba(255,255,255,.08)}
.foot{display:flex;justify-content:center;align-items:center;padding-top:10px;font-size:13px}
.foot span{padding:8px}
.spin{display:flex;align-items:center;justify-content:space-between;min-height:48px;padding:0 8px 0 16px;font-size:16px;gap:14px;color:#e3e4e8}
.spin::after{content:'';border:6px solid transparent;border-top:6px solid #c8c5ca;margin-top:6px;margin-right:6px}
.cb{display:flex;align-items:center;min-height:48px;font-size:14px;color:#e3e4e8}
.cb i{flex:none;width:18px;height:18px;border-radius:2px;border:2px solid #c8c5ca;margin:0 14px 0 7px;position:relative}
.cb.on i{background:#7dd5cf;border-color:#7dd5cf}
.cb.on i::after{content:'';position:absolute;left:4px;top:0px;width:5px;height:10px;border:solid #003735;border-width:0 2.5px 2.5px 0;transform:rotate(45deg)}
.bar{height:4px;margin:10px 0 6px;background:rgba(125,213,207,.25);border-radius:2px;overflow:hidden}
.bar i{display:block;height:100%;background:#7dd5cf}
.scrim{position:absolute;inset:0;background:rgba(0,0,0,.55);display:flex;align-items:center;justify-content:center}
.dlg{width:344px;max-height:800px;background:#2a2b2f;border-radius:28px;display:flex;flex-direction:column;overflow:hidden}
.dlg h2{margin:0;padding:24px 24px 4px;font-size:22px;font-weight:400;line-height:1.25;color:#f4f8fc}
.dlg .body{overflow:hidden;flex:1;min-height:0}
.dlg .acts{display:flex;align-items:center;padding:12px 14px 20px;color:#7dd5cf;font-weight:500;font-size:14px;flex-wrap:nowrap;white-space:nowrap}
.dlg .acts span{padding:10px 6px}
'''

STATUS = '''<div class="sb"><span>12:30</span><span class="ic">
<svg width="17" height="13" viewBox="0 0 17 13"><path d="M8.5 13 0 3.6A12.6 12.6 0 0 1 17 3.6z" fill="#f4f8fc"/></svg>
<svg width="15" height="14" viewBox="0 0 15 14"><path d="M15 0v14H0z" fill="#f4f8fc"/></svg>
<svg width="24" height="13" viewBox="0 0 24 13"><rect x=".5" y=".5" width="20" height="12" rx="3" fill="none" stroke="#f4f8fc"/><rect x="2" y="2" width="14" height="9" rx="1.5" fill="#f4f8fc"/><rect x="21.5" y="4" width="2" height="5" rx="1" fill="#f4f8fc"/></svg>
</span></div>'''


def page(content):
    return '<!DOCTYPE html><html><head><meta charset="utf-8"><style>%s</style></head><body>%s<div class="ab">GameCourier</div><div class="main">%s</div><div class="nav"><i></i></div></body></html>' % (CSS, STATUS, content)


def text(s, sp, bold=False, dim=False, extra=''):
    cls = 't' + (' b' if bold else '') + (' dim' if dim else '')
    return '<div class="%s" style="font-size:%spx;%s">%s</div>' % (cls, sp, extra, E(s))


def button(s, off=False, left=False, cls='', style=''):
    c = 'btn' + (' off' if off else '') + (' left' if left else '') + (' ' + cls if cls else '')
    return '<div class="%s" style="%s">%s</div>' % (c, style, E(s))


def row(*items):
    return '<div class="row">%s</div>' % ''.join(items)


def w1(x):
    return '<div class="w1">%s</div>' % x


def edit(hint, value=None):
    return '<div class="edit%s">%s</div>' % (' val' if value else '', E(value or hint))


def footer():
    return '<div class="foot"><span style="opacity:.75">Made for 4PDA by H_IDE ↗</span><span class="b" style="opacity:.85;padding-left:4px">%s</span></div>' % E(t('ui_237'))


def store_switch(epic=False):
    return row(w1(button('Steam' if epic else '● Steam', off=not epic)), w1(button('● Epic Games' if epic else 'Epic Games', off=epic)))


def check(label, on):
    return '<div class="cb%s"><i></i><span>%s</span></div>' % (' on' if on else '', E(label))


def spinner(s):
    return '<div class="spin"><span>%s</span></div>' % E(s)


def network_switch(cur=0):
    labels = [t('ui_263'), t('ui_264'), t('ui_265')]
    return row(*[w1(button(('● ' if i == cur else '') + l, off=(i == cur), style='padding:8px 4px')) for i, l in enumerate(labels)])


def col(inner, fill=False):
    return '<div class="col%s">%s</div>' % (' fill' if fill else '', inner)


LANG_SELF = {'en': 'English', 'ru': 'Русский', 'uk': 'Українська', 'pl': 'Polski'}
NET_LABEL = {'wifi': 'net_003'}

GAMES = ["Baldur's Gate 3", 'Celeste', 'Counter-Strike 2', 'Cyberpunk 2077', 'Disco Elysium', 'DOOM Eternal', 'Hades',
         'Half-Life 2', 'Hollow Knight', 'Kingdom Come: Deliverance II', 'Portal 2', 'Red Dead Redemption 2',
         'Stardew Valley', 'Terraria', 'The Witcher 3: Wild Hunt']
ACTIVE = 'Kingdom Come: Deliverance II'


def banner():
    return button(t('ui_011') + ACTIVE + t('ui_013') + '2' + ' →')


def scr_login():
    c = store_switch()
    c += text('GameCourier', 28, True)
    c += text(t('ui_014'), 15)
    c += edit(t('ui_015'))
    c += edit(t('ui_016'))
    c += button(t('ui_017'))
    c += text('', 14)
    c += text(t('ui_021') + t('ui_022'), 12, dim=True)
    c += footer()
    return col(c)


def scr_library():
    c = store_switch()
    c += row(w1(text(t('ui_039') + '48)', 22, True)), button(t('ui_034')), button('⚙', cls='sm'), button(t('ui_035')))
    c += banner()
    c += button(t('ui_037'))
    c += edit(t('ui_038'))
    c += text('', 14, extra='padding:0')
    c += '<div class="list">%s</div>' % ''.join('<div class="li">%s</div>' % E(g) for g in GAMES)
    c += footer()
    return col(c, fill=True)


def scr_game():
    c = button(t('ui_061'))
    c += text('Hollow Knight', 22, True)
    c += text('AppID 367520' + t('ui_101') + 'Hollow Knight' + t('ui_102') + '19471235', 13)
    c += text(t('ui_103'), 14, True)
    c += spinner(LANG_SELF[L])
    c += text(t('ui_106'), 12, dim=True)
    size_, dl, free, ahead = int(9.12 * GB), int(5.86 * GB), int(187.4 * GB), int(66.4 * GB)
    net = t('ui_114') + t('net_003') + t('ui_115')
    summary = (t('ui_109') + size(size_) + t('ui_067') + size(dl) + t('ui_068') + size(free)
               + t('ui_117') + size(ahead) + net + t('ui_110') + 'Hollow Knight')
    c += text(summary, 14)
    c += button(t('ui_111') + '2' + t('ui_112') + '10)')
    c += text(t('ui_107') + '• 367521 — ' + size(size_) + '\n', 12, dim=True)
    return col(c)


def scr_downloads():
    c = button(t('ui_166'))
    c += text(t('ui_167'), 22, True)
    c += text(t('ui_168'), 14, True)
    c += network_switch(0)
    c += text(t('ui_203') + t('ui_198') + '20%, ' + t('ui_199'), 12, dim=True)
    c += row(w1(button(t('ui_169'))), w1(button(t('ui_170'))))
    done, total, speed = int(39.71 * GB), int(106.12 * GB), int(41.3 * MB)
    sec = (total - done) // speed
    eta = (t('ui_186') % (sec // 3600, (sec % 3600) // 60)) if sec >= 3600 else (t('ui_187') % max(1, sec // 60))
    pm = done * 1000 // total
    c += text(ACTIVE, 18, True)
    c += '<div class="bar"><i style="width:%.1f%%"></i></div>' % (pm / 10.0)
    c += text('%.1f%%' % (pm / 10.0) + ' · ' + size(done) + t('ui_112') + size(total), 16, True)
    c += text(t('ui_188') + size(speed) + t('ui_189') + eta, 14)
    c += text(t('dl_016') + t('ui_190') + '41208 / 110512', 14)
    c += row(w1(button(t('ui_171'))), w1(button(t('ui_172'))))
    c += text(t('ui_191') + t('ui_192'), 14)
    c += text(t('ui_177') + '2' + t('ui_112') + '10', 16, True, extra='padding-top:16px')
    c += row(w1(text('1. Hollow Knight\nSteam · ≈ ' + size(int(9.12 * GB)), 14)), button('▲', cls='sm'), button('▼', cls='sm'), button('✕', cls='sm'))
    c += row(w1(text('2. Counter-Strike 2' + t('ui_165') + '\n' + t('ui_268'), 14)), button('▲', cls='sm'), button('▼', cls='sm'), button('✕', cls='sm'))
    c += row(w1(text(t('ui_174'), 16, True)), button(t('ui_175')))
    c += button('✓ Stardew Valley\n' + t('ui_179') + 'Steam', left=True)
    return col(c)


def scr_updates():
    c = button(t('ui_061'))
    c += text(t('ui_122'), 22, True)
    c += text(t('ui_123') + t('ui_124') + t('ui_125') + t('ui_126'), 14)
    c += text(t('ui_131') + '3' + t('ui_137') + '2', 14)
    c += button('Counter-Strike 2' + t('ui_133') + '20514120 · ' + t('ui_135') + '20733618', left=True)
    c += button('Hollow Knight' + t('ui_133') + '19471235 · ' + t('ui_134'), left=True)
    c += button('Baldur\'s Gate 3' + t('ui_133') + '20021407 · ' + t('ui_135') + '20588214', left=True)
    c += button(t('ui_127'))
    return col(c)


def scr_settings():
    c = button(t('ui_143'))
    c += text(t('ui_208'), 22, True)
    c += text(t('ui_209'), 17, True, extra='padding:18px 0 2px')
    c += network_switch(0)
    c += text(t('ui_210'), 17, True, extra='padding:18px 0 2px')
    c += check(t('ui_211'), False)
    c += check(t('ui_212'), True)
    c += row(text(t('ui_213'), 14), spinner('20%'))
    c += text(t('ui_214'), 12, dim=True)
    c += check(t('ui_215'), True)
    c += text(t('ui_216') + '43' + t('ui_217') + '39 °C.', 12, dim=True)
    c += text(t('ui_229') + t('ui_230') + '78%' + t('ui_232') + (t('ui_233') % 31.4), 12, dim=True)
    c += text(t('ui_218'), 17, True, extra='padding:18px 0 2px')
    c += check(t('ui_219'), True)
    c += text(t('ui_220'), 12, dim=True)
    c += check(t('ui_221'), False)
    c += text(t('ui_222') + t('ui_223'), 12, dim=True)
    return col(c)


def about_text():
    keys = ['ui_%03d' % i for i in range(240, 260)]
    return 'GameCourier 0.7.0\n' + ''.join(t(k) for k in keys)


def scr_about():
    under = scr_library()
    d = '<div class="dlg"><h2>%s</h2><div class="body"><div class="t" style="font-size:14px;padding:12px 20px 4px">%s</div></div>' % (E(t('ui_238')), E(about_text()))
    d += '<div class="acts"><span>%s</span><span style="flex:1"></span><span>%s</span><span>%s</span></div></div>' % (E(t('ui_260')), E(t('ui_261')), E(t('ui_262')))
    return under + '<div class="scrim">%s</div>' % d


SCREENS = [('1-login', scr_login), ('2-library', scr_library), ('3-game', scr_game), ('4-downloads', scr_downloads),
           ('5-updates', scr_updates), ('6-settings', scr_settings), ('7-about', scr_about)]


async def main(langs, scale):
    from playwright.async_api import async_playwright
    global L
    async with async_playwright() as p:
        b = await p.chromium.launch(executable_path=os.environ.get('CHROME', '/usr/bin/google-chrome'), args=['--allow-file-access-from-files'])
        ctx = await b.new_context(viewport={'width': 412, 'height': 915}, device_scale_factor=scale)
        pg = await ctx.new_page()
        for lang in langs:
            L = lang
            for name, f in SCREENS:
                path = '%s/%s-%s.html' % (OUT, lang, name)
                open(path, 'w', encoding='utf-8').write(page(f()))
                await pg.goto('file://' + path)
                await pg.evaluate('document.fonts.ready')
                await pg.wait_for_timeout(150)
                await pg.screenshot(path='%s/%s-%s.png' % (OUT, lang, name))
        await b.close()


if __name__ == '__main__':
    langs = sys.argv[2].split(',') if len(sys.argv) > 2 else ['ru', 'en']
    asyncio.run(main(langs, float(sys.argv[3]) if len(sys.argv) > 3 else 2.625))

#!/usr/bin/env python3
"""슬림 비디오 v1.1.0 주요 화면 미리보기 렌더러 (기기 없이 만드는 목업 이미지)."""
from PIL import Image, ImageDraw, ImageFont, ImageFilter
import os, math

W, H = 1080, 1920
FONT = "/usr/share/fonts/truetype/noto/NotoSansCJKkr-Regular.otf"
OUT = "/workspace/downloads"
RES = "/workspace/projects/slimvideo/app/src/main/res/drawable-nodpi"

BG = (6, 8, 14)
SURFACE = (11, 16, 26)
SURFACE_ALT = (17, 24, 39)
SURFACE_HIGH = (24, 33, 54)
OUTLINE = (34, 48, 74)
TEXT = (238, 242, 251)
TEXT2 = (148, 163, 190)
TEXT3 = (99, 114, 140)
ACCENT = (124, 92, 255)
ACCENT_DIM = (34, 26, 77)
EMERALD = (43, 224, 166)
EMERALD_DIM = (11, 58, 46)
DANGER = (255, 92, 114)

_font_cache = {}


def font(size, bold=False):
    key = (size, bold)
    if key not in _font_cache:
        _font_cache[key] = ImageFont.truetype(FONT, size)
    return _font_cache[key]


FONT_DEVANAGARI = "/usr/share/fonts/truetype/freefont/FreeSans.ttf"
FONT_ARABIC = "/usr/share/fonts/truetype/freefont/FreeSerif.ttf"
# raqm(문자 결합) 없이도 제대로 보이도록 아랍어를 표현형 글자로 미리 바꾼다 (العربية)
ARABIC = "\ufe94\ufef4\ufe91\ufece\ufecb\ufedf\ufe8d"


def text(d, xy, s, size=28, color=TEXT, bold=False, anchor="la", font_path=None):
    f = ImageFont.truetype(font_path, size) if font_path else font(size)
    if bold:
        d.text(xy, s, font=f, fill=color, anchor=anchor, stroke_width=max(1, size // 26), stroke_fill=color)
    else:
        d.text(xy, s, font=f, fill=color, anchor=anchor)


def bolt(d, cx, cy, h=44, color=(255, 255, 255)):
    d.polygon([
        (cx + 4, cy - h / 2), (cx - h * 0.42, cy + h * 0.08), (cx - 5, cy + h * 0.08),
        (cx - 3, cy + h / 2), (cx + h * 0.42, cy - h * 0.06), (cx + 5, cy - h * 0.06),
    ], fill=color)


def trash_icon(d, cx, cy, s=20, color=TEXT):
    d.rounded_rectangle([cx - s * 0.62, cy - s * 0.45, cx + s * 0.62, cy + s * 0.72], radius=5, outline=color, width=3)
    d.line([cx - s * 0.9, cy - s * 0.5, cx + s * 0.9, cy - s * 0.5], fill=color, width=3)
    d.line([cx - s * 0.25, cy - s * 0.78, cx + s * 0.25, cy - s * 0.78], fill=color, width=3)


def card(d, box, radius=40, fill=SURFACE_ALT, outline=OUTLINE, width=2):
    d.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)


def pill(d, xy, label, size=22, bg=SURFACE_HIGH, fg=TEXT2, pad_x=18, pad_y=8):
    w = d.textlength(label, font=font(size)) + pad_x * 2
    h = size + pad_y * 2
    x, y = xy
    d.rounded_rectangle([x, y, x + w, y + h], radius=h / 2, fill=bg)
    text(d, (x + pad_x, y + pad_y - size * 0.12), label, size, fg, bold=True)
    return w, h


def status_bar(d):
    text(d, (56, 34), "9:41", 30, TEXT, bold=True)
    # 신호·와이파이·배터리
    x = 900
    d.rounded_rectangle([x, 40, x + 10, 52], radius=3, fill=TEXT)
    d.rounded_rectangle([x + 13, 36, x + 23, 52], radius=3, fill=TEXT)
    d.rounded_rectangle([x + 26, 32, x + 36, 52], radius=3, fill=TEXT)
    # wifi
    for i, r in enumerate([10, 20, 30]):
        d.arc([x + 52 - r, 30 - r // 2, x + 52 + r, 30 + r], 210, 330, fill=TEXT, width=4)
    # battery
    d.rounded_rectangle([x + 88, 30, x + 124, 54], radius=7, outline=TEXT, width=3)
    d.rounded_rectangle([x + 92, 34, x + 116, 50], radius=4, fill=TEXT)


def bottom_bar(d, active="압축"):
    y = H - 210
    d.rectangle([0, y, W, y + 96], fill=(9, 13, 22))
    d.line([0, y, W, y], fill=(20, 28, 43), width=2)
    items = [("압축", "compress"), ("도구", "tools"), ("보관함", "library"), ("설정", "settings")]
    slot = W / 4
    for i, (name, _) in enumerate(items):
        cx = slot * i + slot / 2
        color = ACCENT if name == active else TEXT3
        if name == "압축":
            d.rounded_rectangle([cx - 22, y + 20, cx + 22, y + 52], radius=10, outline=color, width=3)
            d.polygon([(cx - 8, y + 28), (cx - 8, y + 44), (cx + 10, y + 36)], fill=color)
        elif name == "도구":
            d.line([cx - 18, y + 50, cx + 8, y + 24], fill=color, width=4)
            d.ellipse([cx + 2, y + 18, cx + 16, y + 32], outline=color, width=3)
        elif name == "보관함":
            d.rounded_rectangle([cx - 20, y + 22, cx + 20, y + 52], radius=7, outline=color, width=3)
            d.line([cx - 20, y + 32, cx + 20, y + 32], fill=color, width=3)
        else:
            d.ellipse([cx - 9, y + 22, cx + 9, y + 40], outline=color, width=3)
            d.arc([cx - 18, y + 40, cx + 18, y + 66], 200, 340, fill=color, width=3)
        text(d, (cx, y + 60), name, 20, color, bold=(name == active), anchor="ma")
    # 광고 배너 자리 (최하단)
    ad_y = H - 96
    d.rectangle([0, ad_y, W, H], fill=(10, 14, 22))
    d.rounded_rectangle([430, ad_y + 26, 650, ad_y + 60], radius=8, outline=TEXT3, width=2)
    text(d, (540, ad_y + 36), "AD", 20, TEXT3, anchor="mt")


def frame_image(seed, size, warm=False):
    """영상 프레임 대신 쓰는 그라데이션 그림"""
    w, h = size
    img = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(img)
    c1 = (255, 176, 92) if warm else (60, 120, 210)
    c2 = (120, 60, 140) if warm else (16, 40, 80)
    for y in range(h):
        t = y / max(1, h - 1)
        d.line([(0, y), (w, y)], fill=(
            int(c1[0] * (1 - t) + c2[0] * t),
            int(c1[1] * (1 - t) + c2[1] * t),
            int(c1[2] * (1 - t) + c2[2] * t),
        ))
    # 산 실루엣
    pts = [(0, h)]
    for x in range(0, w + 1, max(1, w // 24)):
        pts.append((x, int(h * (0.62 + 0.10 * math.sin(x / max(1, w) * 6 + seed)))))
    pts.append((w, h))
    d.polygon(pts, fill=(20, 24, 34))
    d.ellipse([w * 0.62, h * 0.16, w * 0.72, h * 0.16 + w * 0.10], fill=(250, 240, 200))
    return img


def rounded(img, radius):
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, img.size[0], img.size[1]], radius=radius, fill=255)
    img = img.convert("RGBA")
    img.putalpha(mask)
    return img


def screenshot_trim():
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    status_bar(d)

    # 헤더
    logo = Image.open(os.path.join(RES, "hero_logo.png")).convert("RGBA").resize((92, 92))
    img.paste(logo, (52, 96), logo)
    text(d, (162, 100), "동영상 용량 줄이기", 44, TEXT, bold=True)
    text(d, (162, 154), "화면은 그대로, 용량만 가볍게", 26, TEXT2)

    y = 220
    # 영상 카드
    card(d, [52, y, 1028, y + 168], 38)
    thumb = rounded(frame_image(1.2, (168, 168), warm=True), 28)
    img.paste(thumb, (72, y + 16), thumb)
    text(d, (262, y + 26), "여행_2026_11.mp4", 30, TEXT, bold=True)
    text(d, (262, y + 76), "1080 × 1920 · 0:32 · H.264", 24, TEXT2)
    text(d, (262, y + 116), "84.2 MB · AAC", 24, TEXT3)
    text(d, (1008, y + 62), "다른 영상 고르기", 22, ACCENT, bold=True, anchor="ra")

    y += 190
    # 구간 자르기 카드
    h = 300
    card(d, [52, y, 1028, y + h], 34, SURFACE_ALT)
    text(d, (82, y + 26), "구간 자르기", 28, TEXT, bold=True)
    pill(d, (790, y + 22), "전체 구간", 20, SURFACE_HIGH, TEXT2)
    text(d, (82, y + 70), "양쪽 손잡이를 끌어 남길 부분만 고르세요.", 22, TEXT3)
    text(d, (82, y + 112), "0:06", 26, ACCENT, bold=True)
    text(d, (998, y + 112), "0:24", 26, ACCENT, bold=True, anchor="ra")
    # 슬라이더
    sy = y + 168
    d.rounded_rectangle([100, sy, 980, sy + 8], radius=4, fill=SURFACE_HIGH)
    d.rounded_rectangle([204, sy, 830, sy + 8], radius=4, fill=ACCENT)
    for cx in (204, 830):
        d.ellipse([cx - 18, sy - 14, cx + 18, sy + 22], fill=(250, 250, 255), outline=ACCENT, width=4)
    text(d, (540, y + 200), "선택한 길이 0:18", 22, TEXT2, anchor="ma")
    text(d, (540, y + 240), "예상 46.8 MB · 44% 절감", 24, TEXT, bold=True, anchor="ma")

    y += h + 26
    text(d, (52, y), "압축 방식", 24, TEXT2, bold=True)
    y += 44
    modes = [
        ("화질 유지", "원본 해상도 그대로, H.265 고효율로 40~65% 절감", "추천", True),
        ("공유 균형", "1080p / 720p — 카톡·SNS 전송에 딱", None, False),
        ("초경량", "480p — 가장 가벼운 파일", None, False),
    ]
    for name, desc, badge, selected in modes:
        hh = 132 if selected else 108
        card(d, [52, y, 1028, y + hh], 30,
             ACCENT_DIM if selected else SURFACE,
             ACCENT if selected else OUTLINE, 4 if selected else 2)
        d.ellipse([80, y + 20, 116, y + 56], outline=ACCENT if selected else OUTLINE, width=3)
        if selected:
            d.ellipse([88, y + 28, 108, y + 48], fill=ACCENT)
        text(d, (140, y + 20), name, 30, TEXT, bold=True)
        if badge:
            pill(d, (250, y + 18), badge, 20, EMERALD_DIM, EMERALD)
        text(d, (140, y + (72 if selected else 66)), desc, 23, TEXT2)
        y += hh + 14

    # 코덱
    text(d, (52, y + 4), "출력 코덱", 24, TEXT)
    y += 44
    card(d, [52, y, 522, y + 88], 26, ACCENT_DIM, ACCENT, 4)
    text(d, (287, y + 26), "H.265 · 가장 작게", 26, TEXT, bold=True, anchor="ma")
    card(d, [552, y, 1028, y + 88], 26, SURFACE, OUTLINE)
    text(d, (790, y + 26), "H.264 · 어디서나 재생", 26, TEXT2, anchor="ma")

    # 시작 버튼
    y += 120
    d.rounded_rectangle([52, y, 1028, y + 110], radius=34, fill=ACCENT)
    bolt(d, 412, y + 55, 44)
    text(d, (540, y + 30), "압축 시작", 36, (255, 255, 255), bold=True, anchor="ma")

    bottom_bar(d, "압축")
    path = os.path.join(OUT, "slim-video-v110-1-trim.png")
    img.save(path)
    return path


def screenshot_batch():
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    status_bar(d)

    # 완료 헤더
    d.ellipse([52, 108, 120, 176], fill=EMERALD_DIM)
    d.line([70, 142, 84, 158], fill=EMERALD, width=6)
    d.line([84, 158, 106, 128], fill=EMERALD, width=6)
    text(d, (140, 112), "모두 완료", 46, TEXT, bold=True)
    text(d, (140, 176), "영상 3개 · 62.4 MB 절약", 26, TEXT2)

    y = 240
    # 전/후 용량
    card(d, [52, y, 1028, y + 170], 40, SURFACE_ALT)
    text(d, (88, y + 26), "압축 전", 22, TEXT3, bold=True)
    text(d, (88, y + 66), "118.7 MB", 36, TEXT2, bold=True)
    text(d, (740, y + 26), "압축 후", 22, EMERALD, bold=True)
    text(d, (740, y + 58), "56.3 MB", 52, TEXT, bold=True)
    d.line([478, y + 84, 530, y + 84], fill=TEXT3, width=4)
    d.polygon([(530, y + 70), (556, y + 84), (530, y + 98)], fill=TEXT3)

    y += 196
    pill(d, (52, y), "53% 감소", 24, EMERALD_DIM, EMERALD, 22, 10)
    pill(d, (240, y), "62.4 MB 절약", 22, SURFACE_HIGH, TEXT2, 22, 12)

    y += 84
    rows = [
        ("여행_2026_11.mp4", "84.2 MB → 38.4 MB · 54% 감소", 1.1, True),
        ("가족_생일.mp4", "21.3 MB → 11.6 MB · 47% 감소", 2.4, True),
        ("운동_기록.mp4", "13.2 MB → 6.3 MB · 52% 감소", 3.1, False),
    ]
    for name, meta, seed, warm in rows:
        card(d, [52, y, 1028, y + 150], 30, SURFACE_ALT)
        th = rounded(frame_image(seed, (110, 110), warm=warm), 22)
        img.paste(th, (72, y + 20), th)
        text(d, (204, y + 24), name, 27, TEXT, bold=True)
        text(d, (204, y + 70), meta, 23, EMERALD)
        text(d, (204, y + 106), "비교", 21, ACCENT, bold=True)
        text(d, (272, y + 106), "재생", 21, TEXT2)
        text(d, (340, y + 106), "공유", 21, TEXT2)
        y += 166

    y += 10
    # 원본 삭제 버튼
    card(d, [52, y, 1028, y + 104], 30, SURFACE_HIGH, OUTLINE)
    label = "원본 삭제 (용량 비우기)"
    tw = d.textlength(label, font=font(30))
    start = 540 - (tw + 66) / 2
    trash_icon(d, start + 18, y + 46, 19, TEXT)
    text(d, (start + 58, y + 26), label, 30, TEXT, bold=True)
    text(d, (540, y + 130), "고른 원본만 지우고 압축본은 그대로 남아요.", 22, TEXT3, anchor="ma")

    y += 200
    d.rounded_rectangle([52, y, 1028, y + 104], radius=30, fill=ACCENT)
    text(d, (540, y + 30), "다른 영상", 32, (255, 255, 255), bold=True, anchor="ma")

    bottom_bar(d, "압축")
    path = os.path.join(OUT, "slim-video-v110-2-batch.png")
    img.save(path)
    return path


def screenshot_compare():
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    status_bar(d)

    d.ellipse([52, 108, 120, 176], fill=EMERALD_DIM)
    d.line([70, 142, 84, 158], fill=EMERALD, width=6)
    d.line([84, 158, 106, 128], fill=EMERALD, width=6)
    text(d, (140, 112), "압축 완료", 46, TEXT, bold=True)
    text(d, (140, 176), "Movies/SlimVideo에 저장했습니다", 24, TEXT2)

    y = 236
    card(d, [52, y, 1028, y + 160], 38, SURFACE_ALT)
    text(d, (88, y + 24), "압축 전", 22, TEXT3, bold=True)
    text(d, (88, y + 62), "84.2 MB", 36, TEXT2, bold=True)
    text(d, (730, y + 24), "압축 후", 22, EMERALD, bold=True)
    text(d, (730, y + 54), "38.4 MB", 52, TEXT, bold=True)

    y += 186
    pill(d, (52, y), "54% 감소", 24, EMERALD_DIM, EMERALD, 22, 10)
    pill(d, (236, y), "45.8 MB 절약", 22, SURFACE_HIGH, TEXT2, 22, 12)

    y += 84
    # 비교 카드
    card(d, [52, y, 1028, y + 560], 40, SURFACE)
    text(d, (84, y + 22), "압축 전 / 후", 27, TEXT, bold=True)
    pill(d, (840, y + 18), "같은 시점", 20, SURFACE_HIGH, TEXT3)
    # 두 프레임
    fw, fh = 452, 300
    a = rounded(frame_image(0.7, (fw, fh), warm=True), 26)
    b = rounded(frame_image(0.7, (fw, fh), warm=True), 26)
    # 압축본은 살짝 부드럽게 (화질 차이 표현)
    b = b.filter(ImageFilter.GaussianBlur(1.1))
    img.paste(a, (84, y + 104), a)
    img.paste(b, (548, y + 104), b)
    text(d, (84, y + 72), "원본 · 84.2 MB", 21, TEXT3, bold=True)
    text(d, (548, y + 72), "압축본 · 38.4 MB", 21, EMERALD, bold=True)
    # 시간 라벨 + 슬라이더
    text(d, (540, y + 420), "0:12 / 0:32", 22, TEXT2, anchor="ma")
    sy = y + 470
    d.rounded_rectangle([110, sy, 970, sy + 7], radius=4, fill=SURFACE_HIGH)
    d.rounded_rectangle([110, sy, 520, sy + 7], radius=4, fill=ACCENT)
    d.ellipse([500, sy - 16, 540, sy + 24], fill=(250, 250, 255), outline=ACCENT, width=4)
    text(d, (540, y + 508), "슬라이더를 움직여 같은 순간을 비교하세요", 21, TEXT3, anchor="ma")

    y += 630
    text(d, (52, y), "1080 × 1920 · H.265 · 0:32 · 구간 자름", 23, TEXT2)

    y += 70
    card(d, [52, y, 522, y + 96], 28, SURFACE_HIGH)
    text(d, (287, y + 28), "공유", 28, TEXT, bold=True, anchor="ma")
    card(d, [552, y, 1028, y + 96], 28, SURFACE_HIGH)
    text(d, (790, y + 28), "재생", 28, TEXT, bold=True, anchor="ma")

    y += 120
    text(d, (540, y), "원본 영상 삭제", 22, TEXT3, anchor="ma")

    bottom_bar(d, "압축")
    path = os.path.join(OUT, "slim-video-v110-3-compare.png")
    img.save(path)
    return path


def screenshot_tools():
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    status_bar(d)

    text(d, (52, 100), "간편 도구", 42, TEXT, bold=True)
    text(d, (52, 156), "영상에서 움짤이나 소리만 뽑아요", 25, TEXT2)

    y = 216
    card(d, [52, y, 1028, y + 150], 34)
    th = rounded(frame_image(2.2, (120, 120), warm=False), 24)
    img.paste(th, (72, y + 15), th)
    text(d, (212, y + 22), "여행_2026_11.mp4", 28, TEXT, bold=True)
    text(d, (212, y + 70), "84.2 MB · 0:32", 23, TEXT2)
    text(d, (1008, y + 54), "다른 영상 고르기", 21, ACCENT, bold=True, anchor="ra")

    y += 176
    text(d, (52, y), "무엇을 만들까요?", 24, TEXT2, bold=True)
    y += 44
    # GIF 선택 카드
    card(d, [52, y, 1028, y + 122], 30, ACCENT_DIM, ACCENT, 4)
    d.ellipse([80, y + 34, 156, y + 110], fill=ACCENT)
    d.rounded_rectangle([100, y + 56, 136, y + 88], radius=6, outline=(255, 255, 255), width=3)
    d.line([136, y + 56, 136, y + 88], fill=(255, 255, 255), width=3)
    text(d, (180, y + 26), "영상 → GIF", 30, TEXT, bold=True)
    text(d, (180, y + 72), "고른 순간을 가벼운 움짤로", 23, TEXT2)
    y += 138
    card(d, [52, y, 1028, y + 122], 30, SURFACE, OUTLINE)
    d.ellipse([80, y + 34, 156, y + 110], fill=SURFACE_HIGH)
    d.ellipse([106, y + 62, 130, y + 86], fill=TEXT2)
    d.line([130, y + 62, 130, y + 48], fill=TEXT2, width=4)
    text(d, (180, y + 26), "오디오 추출", 30, TEXT, bold=True)
    text(d, (180, y + 72), "소리만 .m4a 파일로 저장", 23, TEXT2)

    y += 158
    # 구간 카드
    card(d, [52, y, 1028, y + 250], 32, SURFACE_ALT)
    text(d, (82, y + 22), "구간 자르기", 25, TEXT, bold=True)
    pill(d, (820, y + 18), "전체 구간", 19, SURFACE_HIGH, TEXT2)
    text(d, (82, y + 74), "0:04", 24, ACCENT, bold=True)
    text(d, (998, y + 74), "0:16", 24, ACCENT, bold=True, anchor="ra")
    sy = y + 124
    d.rounded_rectangle([110, sy, 970, sy + 8], radius=4, fill=SURFACE_HIGH)
    d.rounded_rectangle([220, sy, 820, sy + 8], radius=4, fill=ACCENT)
    for cx in (220, 820):
        d.ellipse([cx - 17, sy - 14, cx + 17, sy + 22], fill=(250, 250, 255), outline=ACCENT, width=4)
    text(d, (540, y + 160), "선택한 길이 0:12", 22, TEXT2, anchor="ma")
    text(d, (540, y + 200), "약 96 프레임 · 약 1.9 MB", 21, TEXT3, anchor="ma")

    y += 280
    text(d, (52, y), "크기", 23, TEXT2, bold=True)
    for i, (label, sel) in enumerate([("480 p", False), ("360 p", True), ("240 p", False)]):
        x = 52 + i * 320
        card(d, [x, y + 34, x + 304, y + 96], 24, ACCENT if sel else SURFACE_HIGH, ACCENT if sel else SURFACE_HIGH)
        text(d, (x + 152, y + 49), label, 25, (255, 255, 255) if sel else TEXT, bold=True, anchor="ma")
    text(d, (52, y + 118), "초당 프레임", 23, TEXT2, bold=True)
    for i, (label, sel) in enumerate([("15 fps", False), ("12 fps", True), ("8 fps", False)]):
        x = 52 + i * 320
        card(d, [x, y + 152, x + 304, y + 214], 24, ACCENT if sel else SURFACE_HIGH, ACCENT if sel else SURFACE_HIGH)
        text(d, (x + 152, y + 167), label, 25, (255, 255, 255) if sel else TEXT, bold=True, anchor="ma")

    y += 262
    d.rounded_rectangle([52, y, 1028, y + 108], radius=32, fill=ACCENT)
    text(d, (540, y + 30), "GIF 만들기", 34, (255, 255, 255), bold=True, anchor="ma")

    bottom_bar(d, "도구")
    path = os.path.join(OUT, "slim-video-v110-4-tools.png")
    img.save(path)
    return path


def screenshot_tools_empty():
    """v1.1.1 — 영상을 고르지 않은 도구 탭 (도구 카드 상시 노출) 목업"""
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    status_bar(d)

    text(d, (52, 100), "간편 도구", 42, TEXT, bold=True)
    text(d, (52, 156), "영상에서 움짤이나 소리만 뽑아요", 25, TEXT2)

    # 영상 선택 카드 (아직 고르지 않음)
    y = 216
    card(d, [52, y, 1028, y + 210], 40)
    d.ellipse([92, y + 45, 236, y + 189], fill=ACCENT_DIM)
    d.rounded_rectangle([140, y + 96, 188, y + 138], radius=8, outline=ACCENT, width=4)
    d.polygon([(154, y + 104), (154, y + 130), (176, y + 117)], fill=ACCENT)
    text(d, (266, y + 55), "동영상 선택", 34, TEXT, bold=True)
    text(d, (266, y + 112), "작업할 영상을 골라 주세요", 24, TEXT3)
    # 오른쪽 화살표
    d.line([962, y + 88, 994, y + 117], fill=TEXT3, width=5)
    d.line([994, y + 117, 962, y + 146], fill=TEXT3, width=5)

    # 도구 목록 — 영상이 없어도 늘 보인다
    y += 250
    text(d, (52, y), "무엇을 만들까요?", 24, TEXT2, bold=True)
    y += 44
    card(d, [52, y, 1028, y + 122], 30, SURFACE, OUTLINE)
    d.ellipse([80, y + 34, 156, y + 110], fill=SURFACE_HIGH)
    d.rounded_rectangle([100, y + 56, 136, y + 88], radius=6, outline=TEXT2, width=3)
    d.line([136, y + 56, 136, y + 88], fill=TEXT2, width=3)
    text(d, (180, y + 26), "영상 → GIF", 30, TEXT, bold=True)
    text(d, (180, y + 72), "고른 순간을 가벼운 움짤로", 23, TEXT2)
    y += 138
    card(d, [52, y, 1028, y + 122], 30, SURFACE, OUTLINE)
    d.ellipse([80, y + 34, 156, y + 110], fill=SURFACE_HIGH)
    d.ellipse([106, y + 62, 130, y + 86], fill=TEXT2)
    d.line([130, y + 62, 130, y + 48], fill=TEXT2, width=4)
    text(d, (180, y + 26), "오디오 추출", 30, TEXT, bold=True)
    text(d, (180, y + 72), "소리만 .m4a 파일로 저장", 23, TEXT2)

    # 카드를 누를 때의 동작은 README·보고서에서 설명한다(화면에는 선택 전 문구가 없다)

    bottom_bar(d, "도구")
    path = os.path.join(OUT, "slim-video-v111-1-tools-empty.png")
    img.save(path)
    return path


def screenshot_language():
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    status_bar(d)

    text(d, (52, 96), "언어를 선택하세요", 42, TEXT, bold=True)
    text(d, (52, 156), "설정에서 언제든 바꿀 수 있어요.", 25, TEXT2)

    langs = [
        ("", "기기 언어 따르기", ""),
        ("ko", "한국어", "Korean"),
        ("en", "English", "English"),
        ("ja", "日本語", "Japanese"),
        ("zh", "中文", "Chinese"),
        ("es", "Español", "Spanish"),
        ("pt", "Português", "Portuguese"),
        ("fr", "Français", "French"),
        ("de", "Deutsch", "German"),
        ("id", "Bahasa Indonesia", "Indonesian"),
        ("vi", "Tiếng Việt", "Vietnamese"),
        ("hi", "हिन्दी", "Hindi"),
        ("ar", "العربية", "Arabic"),
    ]
    y = 216
    row_h = 116
    for tag, native, english in langs:
        selected = tag == "ko"
        card(d, [52, y, 1028, y + row_h - 10], 28,
             ACCENT_DIM if selected else SURFACE_ALT,
             ACCENT if selected else OUTLINE, 3 if selected else 2)
        flag_path = os.path.join(RES, "flag_%s.png" % (tag if tag else "system"))
        flag = Image.open(flag_path).convert("RGBA").resize((64, 64))
        img.paste(flag, (80, y + 20), flag)
        if tag == "hi":
            text(d, (168, y + 14), native, 30, TEXT, font_path=FONT_DEVANAGARI)
        elif tag == "ar":
            text(d, (168, y + 14), ARABIC, 32, TEXT, font_path=FONT_ARABIC)
        else:
            text(d, (168, y + 14), native, 30, TEXT, bold=True)
        if english:
            text(d, (168, y + 56), english, 21, TEXT3)
        d.ellipse([944, y + 28, 986, y + 70], outline=ACCENT if selected else OUTLINE, width=3)
        if selected:
            d.ellipse([956, y + 40, 974, y + 58], fill=ACCENT)
        y += row_h

    text(d, (540, H - 170), "목록에서 하나를 누르면 바로 적용됩니다.", 22, TEXT3, anchor="ma")
    d.rectangle([0, H - 110, W, H], fill=BG)
    path = os.path.join(OUT, "slim-video-v110-5-language.png")
    img.save(path)
    return path


if __name__ == "__main__":
    for fn in (screenshot_trim, screenshot_batch, screenshot_compare, screenshot_tools, screenshot_tools_empty, screenshot_language):
        print(fn())

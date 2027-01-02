/* SPDX-License-Identifier: MPL-2.0 */
/* The tests' build (MIR_PLAY): the pixels, twice. mir_px[0]: what the pages draw, as the FM-1's own canvas makes it (to
 * compare with the FM-1's screen: are the values all here?); mir_px[1]: the list played back through the same canvas
 * (is everything in the list?). RGB565, high byte first */
#pragma once
__attribute__((visibility("default"))) uint16_t mir_px[2][240 * 240];

static void px_to(int k, uint32_t x, uint32_t y)
{
    for (uint32_t j = 0; j < cv_h; j++)
        for (uint32_t i = 0; i < cv_w; i++)
            if (x + i < 240u && y + j < 240u)
                mir_px[k][(y + j) * 240u + x + i] = cv_px[j * cv_w + i];
}
static void px_blit(uint32_t x, uint32_t y) { px_to(0, x, y); }
/* pages.c cv_round */
static void px_round(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r, uint16_t c)
{
    r = r > h / 2 ? h / 2 : r;
    r = r > w / 2 ? w / 2 : r;
    if (r < 1) {
        cv_rect(x, y, w, h, c);
        return;
    }
    cv_rect(x, y + r, w, h - 2 * r, c);
    cv_rect(x + r, y, w - 2 * r, r, c);
    cv_rect(x + r, y + h - r, w - 2 * r, r, c);
    for (int32_t j = 0; j < r; j++)
        for (int32_t i = 0; i < r; i++) {
            float dx = (float)r - ((float)i + 0.5f), dy = (float)r - ((float)j + 0.5f), d2 = dx * dx + dy * dy;
            float cov = (float)r + 0.5f - (d2 > 1.0f ? f_sqrt1(d2) : 1.0f);
            uint32_t a = cov >= 1.0f ? 256u : cov <= 0.0f ? 0u : (uint32_t)(cov * 256.0f);
            cv_blend(x + i, y + j, c, a);
            cv_blend(x + w - 1 - i, y + j, c, a);
            cv_blend(x + i, y + h - 1 - j, c, a);
            cv_blend(x + w - 1 - i, y + h - 1 - j, c, a);
        }
}
static void gl_play(const int16_t *v, int32_t n)
{
    static const loom_font_t *const F[] = {&LFONT_XS, &LFONT_S, &LFONT_B, &LFONT_M, &LFONT_L, &LFONT_L18, &LFONT_L20,
                                          &LFONT_XXS};
    const int16_t *end = v + n;
    uint32_t rx = 0, ry = 0;
    int open = 0, at = 0;
    struct { int16_t x, y, px, py, steep; uint16_t c; } pen[4] = {{0}};    /* (curves drawn a step each in turn: a line that starts
                                                                            * where one of these ended goes on from it) */
#define I(k) (v[k] / 64)
#define Fl(k) ((float)v[k] / 64.0f - 0.5f)
    while (v < end) {
        const uint16_t c = 0;
        (void)c;
        switch (v[0]) {
        case GL_REGION:
            if (open)
                px_to(1, rx, ry);
            rx = (uint32_t)v[2], ry = (uint32_t)v[3], open = 1;
            memset(pen, 0, sizeof pen);
            (cv_begin)((uint32_t)v[4], (uint32_t)v[5], (uint16_t)v[6]);
            v += 7;
            break;
        case GL_RECT: cv_rect(I(1), I(2), I(3), I(4), (uint16_t)v[5]); v += 6; break;
        case GL_ROUND: px_round(I(1), I(2), I(3), I(4), I(5), (uint16_t)v[6]); v += 7; break;
        case GL_FRAME:
            px_round(I(1), I(2), I(3), I(4), I(5), (uint16_t)v[6]);
            px_round(I(1) + 1, I(2) + 1, I(3) - 2, I(4) - 2, I(5) > 0 ? I(5) - 1 : 0, (uint16_t)v[7]);
            v += 8;
            break;
        case GL_LINE: cv_line_ex(Fl(1), Fl(2), Fl(3), Fl(4), (uint16_t)v[6], (float)v[5] / 64.0f, 0); v += 7; break;
        case GL_POLY: {
            const int16_t *z = v + 2 * v[1];         /* (its last two points) */
            int steep = -1, k = 0;
            while (k < 4 && !(pen[k].c && pen[k].c == (uint16_t)v[3] && pen[k].x == v[4] && pen[k].y == v[5]))
                k++;
            if (k < 4)
                steep = pen[k].steep;
            for (int i = 0; i + 1 < v[1]; i++) {
                const float x0 = Fl(4 + 2 * i), y0 = Fl(5 + 2 * i), x1 = Fl(6 + 2 * i), y1 = Fl(7 + 2 * i);
                const int st = f_abs(y1 - y0) > f_abs(x1 - x0);
                if (steep >= 0 && st != steep)
                    cv_line_ex(i ? Fl(2 + 2 * i) : (float)pen[k].px / 64.0f - 0.5f, i ? Fl(3 + 2 * i) : (float)pen[k].py / 64.0f - 0.5f, x0, y0,
                               (uint16_t)v[3], (float)v[2] / 64.0f, 1);
                steep = cv_line_ex(x0, y0, x1, y1, (uint16_t)v[3], (float)v[2] / 64.0f, 0);
            }
            if (k == 4)
                k = at++ & 3;
            pen[k].px = z[0], pen[k].py = z[1], pen[k].x = z[2], pen[k].y = z[3], pen[k].steep = (int16_t)steep, pen[k].c = (uint16_t)v[3];
            v += 4 + 2 * v[1];
            break;
        }
        case GL_DOT: cv_dotf(Fl(1), Fl(2), (float)v[3] / 64.0f, (uint16_t)v[4]); v += 5; break;
        case GL_TEXT: {
            const loom_font_t *f = F[v[1] & 7];
            char s[80];
            int32_t w0;
            int i = 0;
            for (; i < v[6] && i < 79; i++)
                s[i] = (char)(v[7 + i / 2] >> (i & 1) * 8);
            s[i] = 0;
            loom_track = 0;                          /* (letters closer: as the width says) */
            w0 = (loom_text_w)(f, s);
            if (i > 1 && w0 != I(4))
                loom_track = (w0 - I(4)) / (i - 1);
            (loom_text)(I(2), I(3) - f->base, f, s, (uint16_t)v[5]);
            if (v[1] & GL_BOLD)
                (loom_text)(I(2) + 1, I(3) - f->base, f, s, (uint16_t)v[5]);
            loom_track = 0;
            v += 7 + (v[6] + 1) / 2;
            break;
        }
        case GL_AREA:
            for (int i = 0; i < v[1]; i++)
                cv_rect(I(3) + i * (v[4] / 64), I(5 + 2 * i), 1, I(6 + 2 * i) - I(5 + 2 * i), (uint16_t)v[2]);
            v += 5 + 2 * v[1];
            break;
        case GL_WASH: cv_blend(I(1), I(2), (uint16_t)v[5], (uint32_t)v[6]); v += 7; break;
        case GL_CURT:
            for (int i = 0; i < v[1]; i++) {
                const int32_t x = I(3) + 2 * i, foot = I(6 + 4 * i) - 1, hgt = I(7 + 4 * i) - 1, a0 = v[8 + 4 * i];
                for (int32_t y = 0; y <= hgt; y++) {
                    const int32_t k = hgt - y, a = a0 * k / (hgt + 1) * k / (hgt + 1);
                    cv_blend(x, foot - y, (uint16_t)v[2], (uint32_t)a);
                    cv_blend(x + 1, foot - y, (uint16_t)v[2], (uint32_t)a);
                }
                cv_blend(x, foot, (uint16_t)v[5], (uint32_t)v[9 + 4 * i]);
                cv_blend(x + 1, foot, (uint16_t)v[5], (uint32_t)v[9 + 4 * i]);
            }
            v += 6 + 4 * v[1];
            break;
        default: return;
        }
    }
    if (open)
        px_to(1, rx, ry);
#undef I
#undef Fl
}

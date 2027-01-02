/* SPDX-License-Identifier: MPL-2.0 */
/* The canvas as a list of what is drawn on it, not its pixels: the pages' own calls (app/gfx_loom.c's and base's gfx.c's)
 * caught before any pixel is made, for the app to paint at whatever size it likes. Included at the end of gfx_loom.c in
 * the app's build of the pages (GFX_LIST); the pixel ones stay under their own names (the tests play a list back
 * through them: gl_play).
 *
 * The list is 16-bit words. A region (one cv_begin .. cv_blit: a band of the screen, or a pad) is
 *   GL_REGION, words after this one, x, y, w, h (pixels), background (RGB565)
 * then its drawing, in the region's own coordinates, in 1/64 pixel (a pixel is a square from its number to the next, so a
 * line through pixel 3's middle is at 3.5):
 *   GL_RECT   x y w h colour
 *   GL_ROUND  x y w h radius colour
 *   GL_FRAME  x y w h radius colour inside
 *   GL_LINE   x0 y0 x1 y1 width colour
 *   GL_POLY   points width colour (x y)...              a polyline; width 0: the shape it goes around, filled
 *   GL_DOT    x y radius colour
 *   GL_TEXT   face x y width colour letters (2 a word)... y: the baseline's; width: to where the pen ends; face: the
 *             size | GL_BOLD (drawn twice, a pixel apart)
 *   GL_AREA   columns colour x step (top bottom)...     a shape drawn as columns a pixel wide, step +-64 to the next
 *   GL_WASH   x y w h colour share (of 256)             see through
 *   GL_CURT   columns colour x step hem (foot height share share)... columns fading upward from their foot (the first
 *             share there, of 256) by the square of the way up, to nothing at their height; along the foot, a pixel
 *             high, the hem's colour (the other share)
 * The words after GL_POLY, GL_TEXT and GL_AREA are as many as their count says. */
#pragma once

enum { GL_REGION = 1, GL_RECT, GL_ROUND, GL_FRAME, GL_LINE, GL_POLY, GL_DOT, GL_TEXT, GL_AREA, GL_WASH, GL_CURT };
#define GL_BOLD 0x100
#define GL_MAX 24576                                 /* words (the fullest page: a kit's Steps, about 5000) */
static int16_t gl[GL_MAX];
static int32_t gl_n, gl_at;                          /* words; the open region's */
static int32_t gl_run, gl_runc;                      /* the run of columns at the list's end: its first word (0 none), its columns */
static int32_t gl_pen;                               /* the polyline at the list's end, its first word (0 none) */

static void gl_full(void);                           /* (api.c: the frame is left. A list cut short could not be read) */
static void gl_put(const int16_t *v, int32_t n)
{
    if (gl_n + n > GL_MAX)
        gl_full();
    memcpy(gl + gl_n, v, (uint32_t)n * 2u);
    gl_n += n;
}
#define GL(...) gl_put((const int16_t[]){__VA_ARGS__}, (int32_t)(sizeof((const int16_t[]){__VA_ARGS__}) / 2u))
static int16_t gl_i(int32_t v) { return (int16_t)(v > 511 ? 511 * 64 : v < -511 ? -511 * 64 : v * 64); }
static int16_t gl_f(float v) { return (int16_t)(v > 511.0f ? 511 * 64 : v < -511.0f ? -511 * 64 : f_floor(v * 64.0f + 0.5f)); }
static void gl_new(void) { gl_run = gl_pen = 0; }
#ifdef MIR_PLAY                                      /* (the tests' build draws the pixels too, as the FM-1 does) */
#include "gfx_play.h"
#define PX(draw) draw
#else
#define PX(draw) ((void)0)
#endif

static void gl_begin(uint32_t w, uint32_t h, uint16_t bg)
{
    PX((loom_begin)(w, h, bg));
    cv_w = w, cv_h = h;
    cv_oy = cv_y0 = 0, cv_y1 = (int32_t)h;
    gl_new();
    gl_at = gl_n;
    GL(GL_REGION, 0, 0, 0, (int16_t)w, (int16_t)h, (int16_t)bg);
}
static void gl_blit(uint32_t x, uint32_t y)
{
    PX(px_blit(x, y));
    gl_new();
    if (gl_at + 7 > gl_n)
        return;
    gl[gl_at + 1] = (int16_t)(gl_n - gl_at - 2);
    gl[gl_at + 2] = (int16_t)x, gl[gl_at + 3] = (int16_t)y;
}

/* columns a pixel wide beside one another, of one colour: a shape (a triangle, a wave): one area */
static void gl_rect(int32_t x, int32_t y, int32_t w, int32_t h, uint16_t c)
{
    if (w <= 0 || h <= 0)
        return;
    PX((cv_rect)(x, y, w, h, c));
    gl_pen = 0;
    if (w == 1 && gl_run) {
        int16_t *r = gl + gl_run;
        const int32_t col = gl_runc, step = gl_i(x) - r[3] - (col - 1) * r[4], t = gl_i(y), b = gl_i(y + h);
        if ((uint16_t)r[2] == c && (col == 1 ? step == 64 || step == -64 : step == r[4]) && t <= gl[gl_n - 1] && b >= gl[gl_n - 2]) {
            r[4] = (int16_t)step;
            GL((int16_t)t, (int16_t)b);
            r[1] = (int16_t)++gl_runc;
            return;
        }
    }
    gl_run = 0;
    if (w == 1) {
        gl_run = gl_n, gl_runc = 1;
        GL(GL_AREA, 1, (int16_t)c, gl_i(x), 64, gl_i(y), gl_i(y + h));
        return;
    }
    GL(GL_RECT, gl_i(x), gl_i(y), gl_i(w), gl_i(h), (int16_t)c);
}
static void cv_round(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r, uint16_t c)
{
    r = r > h / 2 ? h / 2 : r;
    r = r > w / 2 ? w / 2 : r;
    if (r < 1) {
        gl_rect(x, y, w, h, c);
        return;
    }
    PX(px_round(x, y, w, h, r, c));
    gl_new();
    GL(GL_ROUND, gl_i(x), gl_i(y), gl_i(w), gl_i(h), gl_i(r), (int16_t)c);
}
static void cv_frame(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r, uint16_t c, uint16_t in)
{
    PX(px_round(x, y, w, h, r, c));
    PX(px_round(x + 1, y + 1, w - 2, h - 2, r > 0 ? r - 1 : 0, in));
    gl_new();
    GL(GL_FRAME, gl_i(x), gl_i(y), gl_i(w), gl_i(h), gl_i(r), (int16_t)c, (int16_t)in);
}
static void gl_linef(float x0, float y0, float x1, float y1, uint16_t c, float w)
{
    PX((cv_linef)(x0, y0, x1, y1, c, w));
    gl_new();
    GL(GL_LINE, gl_f(x0 + 0.5f), gl_f(y0 + 0.5f), gl_f(x1 + 0.5f), gl_f(y1 + 0.5f), gl_f(w), (int16_t)c);
}
static void gl_line(int32_t x0, int32_t y0, int32_t x1, int32_t y1, uint16_t c)
{
    gl_linef((float)x0, (float)y0, (float)x1, (float)y1, c, 1.5f);
}
static void gl_dotf(float x, float y, float r, uint16_t c)
{
    PX((cv_dotf)(x, y, r, c));
    gl_new();
    GL(GL_DOT, gl_f(x + 0.5f), gl_f(y + 0.5f), gl_f(r), (int16_t)c);
}
static void gl_blend(int32_t x, int32_t y, uint16_t c, uint32_t a)
{
    if (!a)
        return;
    PX((cv_blend)(x, y, c, a));
    gl_new();
    GL(GL_WASH, gl_i(x), gl_i(y), 64, 64, (int16_t)c, (int16_t)(a > 256u ? 256u : a));
}
/* pages.c tt_curtain's column at x, 2 wide: the curtain's next (n: its columns so far) */
static void gl_curtain(int n, int32_t x, int32_t foot, int32_t hgt, uint16_t c, int32_t a, uint16_t hem, int32_t ha)
{
    static int32_t at;
    if (!n) {
        gl_new();
        at = gl_n;
        GL(GL_CURT, 0, (int16_t)c, gl_i(x), 128, (int16_t)hem);
    }
    GL(gl_i(foot + 1), gl_i(hgt + 1), (int16_t)a, (int16_t)ha);
    gl[at + 1]++;
}
/* a curve's next point (pages.c pen_to, which has the point before) */
static void gl_pen_to(int down, float x0, float y0, float x, float y, uint16_t c)
{
    if (!down)
        return;
    const int16_t ax = gl_f(x0 + 0.5f), ay = gl_f(y0 + 0.5f), bx = gl_f(x + 0.5f), by = gl_f(y + 0.5f);
    if (gl_pen && (uint16_t)gl[gl_pen + 3] == c && gl[gl_n - 2] == ax && gl[gl_n - 1] == ay) {
        if (bx == ax && by == ay)
            return;
        /* on along the same straight line, or level: the point before gives way */
        if (gl[gl_pen + 1] > 1) {
            const int32_t ux = ax - gl[gl_n - 4], uy = ay - gl[gl_n - 3], vx = bx - ax, vy = by - ay, k = ux * vy - uy * vx;
            if (k <= 16 && k >= -16 && ux * vx + uy * vy > 0) {
                gl[gl_n - 2] = bx, gl[gl_n - 1] = by;
                return;
            }
        }
        GL(bx, by);
        gl[gl_pen + 1]++;
        return;
    }
    gl_new();
    gl_pen = gl_n;
    GL(GL_POLY, 2, (int16_t)(1.7f * 64.0f), (int16_t)c, ax, ay, bx, by);
}

static int gl_face(const loom_font_t *f)
{
    static const loom_font_t *const F[] = {&LFONT_XS, &LFONT_S, &LFONT_B, &LFONT_M, &LFONT_L, &LFONT_L18, &LFONT_L20,
                                          &LFONT_XXS};
    int i = 0;
    while (i < 7 && F[i] != f)
        i++;
    return i;
}
static int32_t gl_text(int32_t x, int32_t y, const loom_font_t *f, const char *s, uint16_t c)
{
    static int32_t was, was_x, was_y;                /* the text before, for one drawn twice to look bold */
    char nm[TXT_MAX];
    int16_t w[TXT_MAX / 2 + 1];
    int32_t n = 0, ink = 0;                          /* (ink: the letters up to the last that shows) */
    const int32_t x1 = x + loom_text_w(f, s);
    PX((loom_text)(x, y, f, s, c));
    for (s = txt(s, nm); s[n] && n < TXT_MAX - 1; n++) {
        ink = s[n] != ' ' ? n + 1 : ink;
        if (n & 1)
            w[n / 2] = (int16_t)(w[n / 2] | (uint8_t)s[n] << 8);
        else
            w[n / 2] = (uint8_t)s[n];
    }
    gl_new();
    if (!ink || y + f->h <= cv_y0 || y >= cv_y1 || x >= (int32_t)cv_w || x1 <= 0)
        return x1;                                   /* (a list's rows out of sight: not said) */
    /* (spaces after it are only room for what follows, "KEYS play T3": the app fits the letters to the width) */
    const int32_t w1 = x1 - x - (n - ink) * (loom_adv(f, ' ') - loom_track);
    n = ink;
    if (was && was >= gl_at && was + 7 + (n + 1) / 2 == gl_n && x == was_x + 1 && y == was_y && gl[was + 6] == n &&
        !memcmp(gl + was + 7, w, (uint32_t)(n + 1) / 2u * 2u) && (uint16_t)gl[was + 5] == c) {
        gl[was + 1] |= GL_BOLD;
        return x1;
    }
    was = gl_n, was_x = x, was_y = y;
    GL(GL_TEXT, (int16_t)gl_face(f), gl_i(x), gl_i(y + f->base), gl_i(w1), (int16_t)c, (int16_t)n);
    gl_put(w, (n + 1) / 2);
    return x1;
}
#if !defined MIR_PLAY && !defined MIR_STEPS           /* (the tests compare pixels: the FM-1's own) */
#define GL_SHARP
/* a small sign that the FM-1 draws in steps, as the shape it means: its points from x, y in half pixels, w as GL_POLY's */
static void gl_shape(int32_t x, int32_t y, uint16_t c, float w, const int8_t *p, int n)
{
    gl_new();
    GL(GL_POLY, (int16_t)n, gl_f(w), (int16_t)c);
    for (int i = 0; i < n; i++)
        GL((int16_t)(gl_i(x) + p[2 * i] * 32), (int16_t)(gl_i(y) + p[2 * i + 1] * 32));
}
#define GL_SHAPE(x, y, c, w, ...) \
    gl_shape(x, y, c, w, (const int8_t[]){__VA_ARGS__}, (int)sizeof((const int8_t[]){__VA_ARGS__}) / 2)
#endif
/* from here on the pages draw into the list ((cv_blend)(...), in brackets: the pixels' own) */
#undef cv_begin
#undef cv_line
#undef cv_text
#define cv_begin(w, h, bg) gl_begin(w, h, bg)
#define cv_blit(x, y) gl_blit(x, y)
#define cv_rect(x, y, w, h, c) gl_rect(x, y, w, h, c)
#define cv_line(x0, y0, x1, y1, c) gl_line(x0, y0, x1, y1, c)
#define cv_linef(x0, y0, x1, y1, c, w) gl_linef(x0, y0, x1, y1, c, w)
#define cv_dotf(x, y, r, c) gl_dotf(x, y, r, c)
#define cv_blend(x, y, c, a) gl_blend(x, y, c, a)
#define cv_text(x, y, f, s, c) gl_text(x, y, f, s, c)

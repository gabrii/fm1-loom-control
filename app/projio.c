/* SPDX-License-Identifier: MPL-2.0 */
/* One project at a time over SysEx, USB's or Bluetooth's: listed and read while it plays, replaced whole or not at all,
 * with no SEL (command 42, PROJ). The messages, for whoever writes the other side: docs/PROJECT-TRANSFER.md. What the
 * FM-1 keeps to:
 *   - A slot's project stays until the new one is all here and checked. The standard build fills free sectors of the
 *     store's pool and commits them as a restore does (fm1-base plat_stage_*). The card build, whose pool has no room for
 *     two projects, fills a file on the card (PS_FILE), which its first sector, written last, makes the slot's; what it
 *     then changes is done again at the card's next start if it was cut short (ps_apply, lproj_mount).
 *   - Only while stopped, and only with the mark of the project that is there now: whoever replaces one has read it.
 *   - The person at the FM-1 goes first: SAVE, LOAD, DELETE work as ever meanwhile, and END sees what they did.
 *   - What is read while it plays is a part at a time, one a frame of the screen (16 ms; ps_tick).
 * Part of samples.c (its reply's bytes: rp_*), after ui.c. */
#define PS_D 192u                                    /* data bytes a frame: one Bluetooth write, packed */
#define PS_NP 8u                                     /* parts: the seven objects, then the card build's sample names */
#define PS_SHARED 126u                               /* the "slot" of the user presets and kits, to read */
#define PS_QUIET 3000u                               /* ms without a frame: another app may begin; autosave goes on */
enum { PS_HELLO, PS_STAT, PS_GET, PS_BEGIN, PS_DATA, PS_END, PS_DROP };
enum { PE_OK, PE_FRAME, PE_ARG, PE_NONE, PE_ORDER, PE_CRC, PE_BUSY, PE_PLAYING, PE_UNSAVED, PE_CHANGED, PE_ROOM, PE_CARD,
       PE_FORMAT, PE_BAD, PE_FLASH, PE_DENIED, PE_HALF };
typedef struct { uint32_t crc[PS_NP]; uint16_t len[PS_NP]; } ps_parts_t;
#if LOOM_CARD
#define PS_CR LOOM_CR                                /* (the SRAM is shorter in this build) */
#else
#define PS_CR
#endif
static struct {
    ps_parts_t w;                                    /* what comes */
    uint32_t old, at, crc;                           /* the slot's mark at BEGIN; the next offset; its part's CRC so far */
    uint32_t seen, mark, st_m;                       /* the last frame (plat_ms); END's answer; STAT's mark so far */
    uint8_t on, slot, n;                             /* the session open (0 none), its slot; the last one's number */
    uint8_t last, last_rc, last_slot;                /* the session END ended, its answer */
    uint8_t st_k, st_ble;                            /* STAT being answered: its next part + 1, where it came from */
#if !LOOM_CARD
    uint8_t copy[PROJ_NOBJ];                         /* each part's sector (plat_stage_open) */
#endif
} ps PS_CR;

/* May the frame being answered change a project? This is the one place that says so: 0 here makes BEGIN, DATA and END
 * answer DENIED and clears HELLO's flag (a switch in Setup for a read-only Bluetooth, say: && !plat_sysex_ble()) */
static int ps_may_write(void) { return 1; }

/* a session whose app is there: autosave waits for it (ui.c) */
static int ps_busy(void) { return ps.on && plat_ms() - ps.seen < PS_QUIET; }
static int ps_playing(void) { return seq.playing || seq.rec || seq.rec_wait; }
/* the open project is its slot's no more (the slot has another now, or will): SAVE asks where to */
static void ps_apart(void)
{
    proj_slot = PROJ_NOSLOT;
    ui.dirty = 1;
}

#if LOOM_CARD
#define PS_FILE LP_DIR "/PUT"                        /* what comes, behind its first 512 bytes */
#define PS_DATA_AT 512u
#define PS_MAGIC 0x31545550u                         /* "PUT1" */
typedef struct {                                     /* ... which are this once all of it is there, else zeros */
    uint32_t magic;
    uint16_t slot, parts;
    struct { uint32_t len, crc; } p[PS_NP];
    uint32_t was;                                    /* the mark of the project it replaces, its names left out */
    uint32_t crc;
} ps_put_t;
#define PS_NAMES_MAX (CS_NTAB * (10u + CLIB_PATH - 1u) + MS_NINST * (10u + MS_PATH - 1u))
static FIL ps_f PS_CR;
static const char *ps_table(int slot, uint32_t inst)   /* the slot's table: its samples' files, or its instruments' */
{
    return inst ? ms_tab(slot) : tab_path(proj_tab(slot));
}
/* part 7, made from the slot's two tables: a record a file named (its number, size, date, path). Bytes off .. off + n - 1
 * of it into io_buf; returns its length, and its CRC in *crc */
static uint32_t ps_names(int slot, uint32_t off, uint32_t n, uint32_t *crc)
{
    uint8_t *const r = io_buf + 512;                 /* (a record's head, then the table's own record) */
    uint32_t at = 0, c = 0;
    for (uint32_t inst = 0; inst < 2u && lp_card; inst++) {
        const uint32_t sz = inst ? MS_PATH : CLIB_REC, path = inst ? MS_PATH : CLIB_PATH, cnt = inst ? MS_NINST : CS_NTAB;
        FIL f;
        UINT got;
        if (lp_read(f_open(&f, ps_table(slot, inst), FA_READ)) != FR_OK)
            continue;
        for (uint32_t j = 0; j < cnt && lp_read(f_read(&f, r + 10, sz, &got)) == FR_OK && got == sz; j++) {
            uint32_t l = 0;
            while (l < path - 1u && r[10u + l])
                l++;
            if (!l)
                continue;
            r[0] = (uint8_t)(j | inst << 7);
            memset(r + 1, 0, 8);
            if (!inst)
                memcpy(r + 1, r + 10 + offsetof(clib_rec_t, size), 8);   /* (size, date) */
            r[9] = (uint8_t)l;
            l += 10u;
            c = crc32_on(c, r, l);
            for (uint32_t i = 0; i < l; i++, at++)
                if (at - off < n)
                    io_buf[at - off] = r[i];
        }
        f_close(&f);
    }
    *crc = c;
    return at;
}
#define PS_CARD() (lp_card && plat_sd_state() == 1)
#define PS_AWAY() (lp_err || !PS_CARD())             /* what was just read may not be all there is (after ps_take) */
#define PS_HALF(slot) (ps.last_rc == PE_HALF && ps.last_slot == (slot))   /* its files part old, part new (ps_apply) */
static int ps_card_busy(void) { return card_streaming(); }   /* (a card sample sounds: the card is its own until it ends) */
static uint32_t ps_failed(void) { return plat_sd_state() == 1 ? PE_FLASH : PE_CARD; }   /* (a write: no room, or pulled out) */
#else
#define PS_NAMES_MAX 0u
#define PS_CARD() 0
#define PS_AWAY() 0
#define PS_HALF(slot) 0                              /* (ps_frame answers for it) */
static int ps_card_busy(void) { return 0; }
#endif

/* part k (0..6) of slot as it is saved, its first max bytes at most, into io_buf: how many; 0 none */
static uint32_t ps_load(uint32_t slot, uint32_t k, uint32_t max)
{
    static const uint8_t shared[3] = {OBJ_PRESETS, OBJ_UP0, OBJ_UP1};
    int n = -1;
    if (slot == PS_SHARED) {
        if (k < sizeof shared)
            n = plat_store_load(shared[k], io_buf, max);
    } else if (k < PROJ_NOBJ) {
#if LOOM_CARD
        if (!lp_in_flash((int)slot))
            n = lp_file_load((int)slot, (int)k, io_buf, max, 0);
        else
#endif
            n = plat_store_load(OBJ_SLOT(slot, k), io_buf, max);
    }
    return n > 0 ? (uint32_t)n : 0u;
}
/* part k's length and CRC, and the slot's mark m taken on over it. The mark is the same for the same saved project: the
 * settings without what is this FM-1's own (its theme, lights, save count..), then each part's CRC. The settings stay in
 * io_buf */
static uint32_t ps_take(uint32_t slot, uint32_t k, uint32_t m, uint32_t *len, uint32_t *crc)
{
    static const uint8_t own[17] = {0, 0, 0, 255, 0, 255, 255, 15, 0, 3, 0x78, 0, 0, 0, 0, 255, 0};   /* (the bits that
                                                      * count of bytes 25..41) */
    uint8_t b[4];
    *crc = 0;
#if LOOM_CARD
    if (!k)
        lp_err = 0;
    if (k == PROJ_NOBJ && slot != PS_SHARED)
        *len = ps_names((int)slot, 0, 0, crc);
    else
#endif
    if ((*len = ps_load(slot, k, PLAT_STORE_MAX)) != 0)
        *crc = crc32_of(io_buf, *len);
    if (k) {
        put32(b, *crc);
        return crc32_on(m, b, sizeof b);
    }
    for (uint32_t i = 0; i < sizeof own; i++)
        io_buf[25u + i] &= own[i];
    return *len ? crc32_of(io_buf, *len) : 0u;
}
/* the slot's mark (np PS_NP; fewer: of its first parts), all in one go: only while stopped. 0: no project there */
static uint32_t ps_mark(uint32_t slot, uint32_t np)
{
    uint32_t m = 0, len, crc;
    for (uint32_t k = 0; k < np; k++) {
        m = ps_take(slot, k, m, &len, &crc);
        if (!k && !len)
            return 0;
    }
    return m ? m : 1u;
}
static uint32_t ps_total(void)
{
    uint32_t n = 0;
    for (uint32_t k = 0; k < PS_NP; k++)
        n += ps.w.len[k];
    return n;
}
static void ps_drop(void)                            /* the session over: the slot as it was */
{
    if (!ps.on)
        return;
    ps.on = 0;
#if LOOM_CARD
    f_close(&ps_f);
    f_unlink(PS_FILE);
#else
    plat_stage_drop(-1);
#endif
}

#if LOOM_CARD
/* both of the slot's tables made from part 7, at q .. end - 1 of f: whole files, zeros where it names none. A record that
 * makes no sense is left out */
static int ps_tables(FIL *f, int slot, uint32_t q, uint32_t end)
{
    uint8_t *const r = io_buf, *const t = io_buf + 512;
    int have = 0;
    for (uint32_t inst = 0; inst < 2u; inst++) {
        const uint32_t sz = inst ? MS_PATH : CLIB_REC, path = inst ? MS_PATH : CLIB_PATH, cnt = inst ? MS_NINST : CS_NTAB;
        FIL g;
        UINT got;
        int bad = 0;
        f_mkdir(inst ? MS_INST_DIR : CS_DIR "/TAB");
        if (f_open(&g, ps_table(slot, inst), FA_WRITE | FA_CREATE_ALWAYS) != FR_OK)
            return -1;
        for (uint32_t j = 0; j < cnt && !bad; j++) {
            const uint32_t me = j | inst << 7;
            memset(t, 0, CLIB_REC);
            while (have || q + 10u < end) {
                if (!have && (f_lseek(f, q) != FR_OK || f_read(f, r, 10u + CLIB_PATH, &got) != FR_OK || got <= 10u)) {
                    bad = 1;
                    break;
                }
                have = r[0] > me;                    /* (a later number's: kept for it) */
                if (have)
                    break;
                const uint32_t l = r[9];
                q += 10u + l;
                if (r[0] != me || !l || l >= path || q > end)
                    continue;
                memcpy(t, r + 10, l);
                if (!inst)
                    memcpy(t + offsetof(clib_rec_t, size), r + 1, 8);
                break;
            }
            bad |= f_write(&g, t, sz, &got) != FR_OK || got != sz;
        }
        if (f_close(&g) != FR_OK || bad)
            return -1;
    }
    return 0;
}
/* the project in PS_FILE, whole, made its slot's: every step may be done again, so a power cut or the card pulled out
 * anywhere ends here at the card's next start. The slot's settings' file goes first and comes last, so nobody finds half
 * of it. now: just received (END); else found on the card: if the slot has been saved since, or its project is the one
 * open and played or changed, that stays and the file goes. 1 + slot: done; 0: nothing to do; -1 - slot: not finished,
 * the file there still */
static int ps_apply(int now)
{
    ps_put_t h;
    FIL f;
    UINT got;
    if (f_open(&f, PS_FILE, FA_READ) != FR_OK)
        return 0;
    const int read = f_read(&f, &h, sizeof h, &got) == FR_OK;
    if (!read || got != sizeof h || h.magic != PS_MAGIC || h.slot >= NPROJ || h.crc != crc32_of((const uint8_t *)&h, sizeof h - 4u)) {
        f_close(&f);
        if (read)                                    /* (cut off before it was whole) */
            f_unlink(PS_FILE);
        return 0;
    }
    const int s = h.slot, in = lp_in_flash(s);
    uint32_t at = PS_DATA_AT;
    int rc = -1 - s;
    if (!now) {
        const uint32_t m = ps_mark((uint32_t)s, PROJ_NOBJ);
        if (lp_err)
            goto out;
        if (m && (m != h.was || (s == proj_slot && (seq.playing || ui.dirty)))) {
            if (in)
                lproj_saved(s);                      /* (its files, perhaps gone: written again) */
            rc = 0;
            goto out;
        }
    }
    if (lp_file_save(s, 0, 0, 0, 0))
        goto out;
    if (!lp_taken(s)) {                              /* (the flash's copy: the settings first, so none is half there) */
        lp_forget(s);
        for (int k = 0; k < PROJ_NOBJ; k++)
            if (loom_store_save(OBJ_SLOT(s, k), io_buf, 0))
                goto out;
    }
    if (lp_due == s + 1)
        lp_due = 0;
    slot_known = 0;
    for (int k = 0; k < PROJ_NOBJ; k++)
        at += h.p[k].len;
    if (ps_tables(&f, s, at, at + h.p[PROJ_NOBJ].len))
        goto out;
    for (int k = PROJ_NOBJ - 1; k >= 0; k--) {       /* (from the last) */
        const uint32_t n = h.p[k].len;
        at -= n;
        if (f_lseek(&f, at) != FR_OK || f_read(&f, io_buf, n, &got) != FR_OK || got != n || crc32_of(io_buf, n) != h.p[k].crc)
            goto out;
        if (!k && n) {
            io_buf[TAG_AT] = (uint8_t)((io_buf[TAG_AT] & 15u) | (uint32_t)s << 4);
            put32(io_buf + COUNT_AT, 1);             /* (not the slot used last) */
        }
        if (lp_file_save(s, k, io_buf, n, 0))
            goto out;
    }
    slot_known = 0;
    rc = 1 + s;
out:
    f_close(&f);
    if (rc >= 0) {
        f_unlink(PS_FILE);
        ps.last = ps.last_rc = 0;
    }
    return rc;
}
/* all of it here: read back whole, room made sure of, then the first sector, which decides */
static uint32_t ps_commit(void)
{
    ps_put_t h = {.magic = PS_MAGIC, .slot = ps.slot, .parts = PS_NP};
    const uint32_t end = PS_DATA_AT + ps_total();
    /* what its files will take (a cluster more each), taken and given back: a full card says so now, not half way */
    const uint32_t big = end + ps_total() + CS_NTAB * CLIB_REC + MS_NINST * MS_PATH + 9u * 512u * ps_f.obj.fs->csize;
    UINT got;
    uint32_t at = PS_DATA_AT;
    if (f_sync(&ps_f) != FR_OK || f_lseek(&ps_f, big) != FR_OK || f_tell(&ps_f) != big || f_lseek(&ps_f, end) != FR_OK ||
        f_truncate(&ps_f) != FR_OK || f_lseek(&ps_f, at) != FR_OK)
        return ps_failed();
    for (uint32_t k = 0; k < PS_NP; k++) {
        uint32_t c = 0, n;
        for (uint32_t q = 0; q < ps.w.len[k]; q += n) {
            n = ps.w.len[k] - q < 2048u ? ps.w.len[k] - q : 2048u;
            if (f_read(&ps_f, io_buf, n, &got) != FR_OK || got != n)
                return ps_failed();
            c = crc32_on(c, io_buf, n);
        }
        if (c != ps.w.crc[k])
            return PE_FLASH;
        h.p[k].len = ps.w.len[k], h.p[k].crc = c;
    }
    h.was = ps_mark(ps.slot, PROJ_NOBJ);
    if (lp_err)
        return PE_CARD;
    h.crc = crc32_of((const uint8_t *)&h, sizeof h - 4u);
    if (f_sync(&ps_f) != FR_OK || f_lseek(&ps_f, 0) != FR_OK)
        return ps_failed();
    const int bad = f_write(&ps_f, &h, sizeof h, &got) != FR_OK || got != sizeof h;
    if (f_close(&ps_f) != FR_OK || bad)
        return f_unlink(PS_FILE) == FR_OK ? PE_FLASH : PE_HALF;   /* (there or not: the next start says) */
    return ps_apply(1) > 0 ? PE_OK : PE_HALF;
}
#else
static uint32_t ps_commit(void)
{
    const int rc = plat_stage_commit(OBJ_SLOT(ps.slot, 0), ps.copy, ps.w.len, PROJ_NOBJ);
    for (uint32_t k = 0; k < PROJ_NOBJ; k++)
        stored_known[OBJ_SLOT(ps.slot, k)] = 0;
    slot_known = 0;
    return rc < 0 ? PE_FLASH : rc ? PE_HALF : PE_OK;
}
#endif

/* each operation: its answer's code. The order of the checks is the protocol's */
static uint32_t ps_begin(const uint8_t *a)
{
    const uint32_t slot = a[0], old = rp_arg(a + 1, 5);
    ps_parts_t w;
    uint32_t any = 0, objs = 0, gap = 0;
    for (uint32_t k = 0; k < PS_NP; k++) {
        const uint32_t n = rp_arg(a + 6u + 7u * k, 2);
        w.len[k] = (uint16_t)n;
        w.crc[k] = rp_arg(a + 8u + 7u * k, 5);
        any |= n;
        if (n > (k == PROJ_NOBJ ? PS_NAMES_MAX : PLAT_STORE_MAX) || (!n && w.crc[k]))
            return PE_ARG;
        if (k < PROJ_NOBJ && n) {
            gap |= k != objs;
            objs++;
        }
    }
    if (slot >= NPROJ)
        return PE_ARG;
    if (ps.on && ps.slot == slot && ps.old == old && !memcmp(&ps.w, &w, sizeof w))
        return PE_OK;                                /* (the app back after its link went: on from ps.at) */
    if (!ps_may_write())
        return PE_DENIED;
    if (any && (gap || w.len[0] < SET_HDR + 4u || w.len[1] < STREAM_HDR))
        return PE_BAD;
    if (ps_busy() || store_held || ui.ask || ps_card_busy())
        return PE_BUSY;
#if LOOM_CARD
    if (slot == proj_slot && lp_arriving((int)slot))
        return PE_BUSY;
#endif
    if (ps_playing())
        return PE_PLAYING;
    if (LOOM_CARD && !PS_CARD())
        return PE_CARD;
    if (!any && slot == proj_slot)
        return PE_ARG;                               /* (the open project: replaced, not only removed) */
#if LOOM_CARD
    if (!ps.on) {                                    /* (one that could not be finished: now, or this one in its place) */
        const int r = ps_apply(0);
        if (r < 0 && r != -1 - (int)slot)
            return PE_HALF;
        if (r == 1 + proj_slot)
            ps_apart();
    }
#endif
    const uint32_t m = ps_mark(slot, PS_NP);
    if (PS_AWAY())                                   /* (a slot that can't be read is not an empty one) */
        return PE_CARD;
    if (m != old)
        return PE_CHANGED;
    ps_drop();
#if LOOM_CARD
    UINT put;
    memset(io_buf, 0, PS_DATA_AT);
    if (f_open(&ps_f, PS_FILE, FA_READ | FA_WRITE | FA_CREATE_ALWAYS) != FR_OK)
        return ps_failed();
    if (f_write(&ps_f, io_buf, PS_DATA_AT, &put) != FR_OK || put != PS_DATA_AT) {
        f_close(&ps_f);
        f_unlink(PS_FILE);
        return ps_failed();
    }
#else
    const int room = plat_store_room();
    if (room >= 0 && room < (int)objs)
        return PE_ROOM;
#endif
    ps.w = w;
    ps.slot = (uint8_t)slot, ps.old = old, ps.at = 0;
    ps.on = ps.n = (uint8_t)(ps.n % 127u + 1u);
    return PE_OK;
}
/* a part's first bytes: a project this build loads? */
static uint32_t ps_looks(uint32_t k, const uint8_t *b)
{
    uint32_t n = 0;
    if (!k) {
        if (get32(b) != PROJ_MAGIC)
            return PE_BAD;
        return FORMAT_OK(get32(b + 4)) ? PE_OK : get32(b + 4) > PROJ_FORMAT ? PE_FORMAT : PE_BAD;
    }
    for (uint32_t i = 1; i < PROJ_NOBJ; i++)
        n += ps.w.len[i] ? ps.w.len[i] - 4u : 0u;
    return k != 1u || (get32(b) == PROJ_STREAM && get32(b + 12) == n - (STREAM_HDR - 4u)) ? PE_OK : PE_BAD;
}
static uint32_t ps_data(const uint8_t *a, uint32_t na)
{
    uint8_t *const b = rp.b + 128;                   /* (the flash is written from the main RAM only; the answer is short) */
    const uint32_t at = rp_arg(a + 1, 3);
    uint32_t k = 0, from = 0, n, rc;
    if (at < ps.at)
        return PE_OK;                                /* (had already: its answer was lost) */
    while (k < PS_NP && at >= from + ps.w.len[k])
        from += ps.w.len[k++];
    if (at != ps.at || k == PS_NP)
        return PE_ORDER;
    n = from + ps.w.len[k] - at;
    n = n < PS_D ? n : PS_D;
    if (na - 4u != n + (n + 6u) / 7u)
        return PE_FRAME;
    if (ps_playing())
        return PE_PLAYING;
    if (ps_card_busy())
        return PE_BUSY;
    rp_unpack(a + 4, na - 4u, b, n);
    rc = at == from ? ps_looks(k, b) : PE_OK;
    ps.crc = crc32_on(at == from ? 0u : ps.crc, b, n);
#if LOOM_CARD
    UINT put;
    if (!rc && (f_lseek(&ps_f, PS_DATA_AT + at) != FR_OK || f_write(&ps_f, b, n, &put) != FR_OK || put != n))
        rc = ps_failed();
#else
    if (!at)
        put32(b + COUNT_AT, 1);                      /* (not the slot used last) */
    if (!rc && at == from) {
        const int c = plat_stage_open(OBJ_SLOT(ps.slot, k));
        ps.copy[k] = (uint8_t)c;
        rc = c == -8 ? PE_ROOM : c < 0 ? PE_FLASH : PE_OK;
    }
    if (!rc && plat_stage_put(ps.copy[k], at - from, b, n))
        rc = PE_FLASH;
#endif
    if (rc) {
        ps_drop();
        return rc;
    }
    ps.at = at + n;
    if (ps.at == from + ps.w.len[k] && ps.crc != ps.w.crc[k]) {
        ps.at = from;                                /* (the whole part again) */
#if !LOOM_CARD
        plat_stage_drop(ps.copy[k]);
#endif
        return PE_CRC;
    }
    return PE_OK;
}
static uint32_t ps_end(uint32_t flags)
{
    const uint32_t slot = ps.slot, any = ps_total(), open = slot == proj_slot;
    char t[16];
    uint32_t rc;
    if (ps.at != any)
        return PE_ORDER;
    if (ps_playing())
        return PE_PLAYING;
    if (store_held || ui.ask || ps_card_busy())
        return PE_BUSY;
    if (open && ui.dirty && !(flags & 1u))
        return PE_UNSAVED;
    rc = ps_mark(slot, PS_NP);
    if (PS_AWAY())
        rc = PE_CARD;
    else if (rc != ps.old || (open && !any))         /* (opened since BEGIN: not taken away) */
        rc = PE_CHANGED;
    else
        rc = ps_commit();
    if (rc && rc != PE_HALF)
        ps_drop();
    ps.last = ps.n;
    ps.last_rc = (uint8_t)rc, ps.last_slot = (uint8_t)slot;
    ps.on = 0;
    s_num(t, T(slot_), slot + 1u);
    if (rc == PE_HALF) {
#if LOOM_CARD
        if (open)
            ps_apart();
        say_card_needed();
#else
        say_no_bb(S_REPLACED, S_AFTER_A_RESTART);
#endif
    }
    if (rc)
        return rc;
    if (open) {
        ui.ask_arg = (uint8_t)slot;
        do_load_proj();
        lst.open = 0;
    } else if (any)
        say_bs(S_REPLACED, t);
    else
        say_bs(S_DELETED, t);
    ps.mark = ps_mark(slot, PS_NP);
    return PE_OK;
}

/* the answer */
static void ps_head(uint32_t op, uint32_t tag, uint32_t rc)
{
    rp_start(SB_PROJ);
    rp_byte(op | 64u);
    rp_byte(tag);
    rp_byte(rc);
}
static void ps_send(void)
{
    uint32_t sum = 0;
    for (uint32_t i = 5; i < rp.n; i++)
        sum += rp.b[i];
    rp_byte(0u - sum);
    rp_end();
}
/* STAT: its answer waits in rp, and takes one part a frame (16 ms; a part: an object read from the flash or the card and
 * its CRC, or the two tables). Another frame meanwhile, and it goes unanswered: the app asks again */
#define PS_AT_FLAGS 9u
#define PS_AT_MARK 14u
#define PS_AT_PARTS 19u
static void ps_stat(uint32_t tag, uint32_t slot)
{
    ps_head(PS_STAT, tag, PE_OK);
    rp_byte(slot);
    if (slot == PS_SHARED)
        rp_byte(0);
    else
        rp_byte(slot == proj_slot ? 2u | (ui.dirty ? 4u : 0u) : 0u);
    memset(rp.b + rp.n, 0, PS_AT_PARTS + 7u * PS_NP - rp.n);
    ps.st_k = 1, ps.st_m = 0;
    ps.st_ble = (uint8_t)plat_sysex_ble();
}
static void ps_tick(void)                            /* every frame (app_frame) */
{
    if (!ps.st_k)
        return;
    const uint32_t slot = rp.b[8], np = slot == PS_SHARED ? 3u : PS_NP;
    uint32_t k = ps.st_k - 1u, len, crc;
    if (slot != PS_SHARED && ps_card_busy())
        ps_head(PS_STAT, rp.b[6], PE_BUSY);
    else {
        do {
            ps.st_m = ps_take(slot, k, ps.st_m, &len, &crc);
            rp.n = PS_AT_PARTS + 7u * k;
            rp_num(len, 2);
            rp_num(crc, 5);
            if (!k && slot != PS_SHARED) {
                if (!len)                            /* (an empty slot: all of it zeros) */
                    k = np;
                else {
                    rp.b[PS_AT_FLAGS] |= 1u;
                    rp.n = PS_AT_FLAGS + 1u;
                    rp_byte(io_buf[4]);              /* (the format; the tempo x 10; the scenes) */
                    rp_num((uint32_t)io_buf[20] | (uint32_t)io_buf[21] << 8, 2);
                    rp_byte(io_buf[40]);
                }
            }
        } while (++k < np && !LOOM_CARD && !len);    /* (no such object in the flash: as good as no time) */
        if (k < np) {
            ps.st_k = (uint8_t)(k + 1u);
            return;
        }
        if (k == np && slot != PS_SHARED) {
            rp.n = PS_AT_MARK;
            rp_num(ps.st_m ? ps.st_m : 1u, 5);
        }
        if (slot != PS_SHARED && (PS_AWAY() || PS_HALF(slot)))
            rp.b[PS_AT_FLAGS] |= 8u;                 /* (perhaps pulled out meanwhile: what is above is not all of it) */
        rp.n = PS_AT_PARTS + 7u * PS_NP;
    }
    ps.st_k = 0;
    plat_sysex_to_ble(ps.st_ble);
    ps_send();
    plat_sysex_to_ble(0);
}
static uint32_t ps_get(const uint8_t *a)             /* its bytes: at io_buf + (an object's) their offset */
{
    const uint32_t slot = a[0], k = a[1], off = rp_arg(a + 2, 2), n = rp_arg(a + 4, 2);
    uint32_t have;
    if ((slot >= NPROJ && slot != PS_SHARED) || k >= PS_NP || n - 1u >= PS_D)
        return PE_ARG;
#if LOOM_CARD
    if (slot != PS_SHARED) {
        if (project_away((int)slot) || (k == PROJ_NOBJ && !PS_CARD()))
            return PE_CARD;
        if (ps_card_busy())
            return PE_BUSY;
    }
    uint32_t crc;
    lp_err = 0;
    if (k == PROJ_NOBJ && slot != PS_SHARED)
        have = ps_names((int)slot, off, n, &crc);
    else
#endif
        have = ps_load(slot, k, off + n < PLAT_STORE_MAX ? off + n : PLAT_STORE_MAX);
#if LOOM_CARD
    if (lp_err)
        return PE_CARD;
#endif
    return !have ? PE_NONE : off + n > have ? PE_ARG : PE_OK;
}
/* a frame, from its operation on */
static void ps_frame(const uint8_t *p, uint32_t n)
{
    static const uint8_t len[7] = {0, 1, 6, 6 + 7 * PS_NP, 0, 2, 1};
    const uint32_t op = n ? p[0] : 0u, tag = n > 1u ? p[1] : 0u, na = n >= 3u ? n - 3u : 0u;
    const uint8_t *const a = p + 2;
    uint32_t sum = 0, rc = PE_OK, mine = 0;
    if (op & 64u)                                    /* (an answer, from an echo of ours: answered, it would never end) */
        return;
    for (uint32_t i = 0; i < n; i++)
        sum += p[i];
    if (n < 3u || sum & 127u || (op <= PS_DROP && (op == PS_DATA ? na < 6u : na != len[op])))
        rc = PE_FRAME;
    else if (op > PS_DROP)
        rc = PE_ARG;
    else if (op == PS_STAT && ps.st_k && rp.b[6] == tag && rp.b[8] == a[0])
        return;                                      /* (asked again: on its way) */
    ps.st_k = 0;
#if !LOOM_CARD
    if (!rc && ps.last_rc == PE_HALF && op >= PS_STAT && op <= PS_BEGIN)
        rc = PE_HALF;                                /* (the flash's objects part old, part new until the restart) */
#endif
    if (!rc)
        switch (op) {
        case PS_STAT:
            if (a[0] < NPROJ || a[0] == PS_SHARED) {
                ps_stat(tag, a[0]);
                return;
            }
            rc = PE_ARG;
            break;
        case PS_GET: rc = ps_get(a); break;
        case PS_BEGIN:
            rc = ps_begin(a);
            if (!rc)
                ps.seen = plat_ms();
            break;
        case PS_DATA: case PS_END: case PS_DROP:
            mine = a[0] && a[0] == ps.on;
            if (mine)
                ps.seen = plat_ms();
            if (op == PS_DROP) {
                if (mine)
                    ps_drop();
            } else if (!ps_may_write())
                rc = PE_DENIED;
            else if (mine)
                rc = op == PS_DATA ? ps_data(a, na) : ps_end(a[1]);
            else
                rc = op == PS_END && a[0] && a[0] == ps.last ? ps.last_rc : PE_NONE;
            break;
        default: break;
        }
    ps_head(op, tag, rc);
    if (rc == PE_ORDER || rc == PE_CRC || (op == PS_DATA && !rc))
        rp_num(ps.at, 3);
    else if (!rc)
        switch (op) {
        case PS_HELLO:
            rp_byte(1);                              /* (the protocol's version) */
            rp_byte(LOOM_CARD);
            rp_byte(NPROJ);
            rp_byte(proj_slot < NPROJ ? proj_slot : 127u);
            rp_byte((ps_playing() ? 1u : 0u) | (PS_CARD() ? 2u : 0u) | (ps_may_write() ? 4u : 0u) |
                    (store_held ? 8u : 0u));
            rp_num(PS_D, 2);
            rp_byte(PS_NP);
            rp_byte(10);                             /* (FORMAT_OK) */
            rp_byte(PROJ_FORMAT);
            break;
        case PS_GET:
            rp_pack(io_buf + (LOOM_CARD && a[1] == PROJ_NOBJ && a[0] != PS_SHARED ? 0u : rp_arg(a + 2, 2)), rp_arg(a + 4, 2));
            break;
        case PS_BEGIN:
            rp_byte(ps.on);
            rp_num(ps.at, 3);
            break;
        case PS_END:
            rp_byte(ps.last_slot);
            rp_num(ps.mark, 5);
            break;
        default: break;
        }
    ps_send();
}

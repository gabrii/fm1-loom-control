-- LOOM / CONTROL v0.8 (TouchOSC Lua 5.1 — restricted runtime, no pcall/bit32)
-- Hardware: Akai APC Key 25 MK2 <-> iPhone/TouchOSC <-> FM-1 (LOOM-8 v0.30 Controller Link)
-- Pure display companion mirroring FM-1's exact themes, Home track list & 2x4 knob layout.
-- MIDI connections:
--   1: APC Key 25 mk2 Control (Send & Receive)
--   2: FM-1 Bluetooth MIDI    (Send & Receive)
--   3: APC Key 25 mk2 Keys    (Receive)

local CFG = {
  ENCODER_FORMAT = "signed",  -- "signed" (1..63 / 127..65) or "offset" (64 +/- d)
  SENSITIVITY = 1,            -- 1 (fine) or 2 (fast)
  KIT_TRACK = 1,              -- drum pad target track (1..8; T1 by default)
  SHOW_STOPPED_METERS = true, -- show live audition audio meters while stopped
  PRESET_UP_DIR = -1,         -- APC Up arrow direction (-1 = previous, +1 = next)
  METER_MS = 67,              -- requested FM-1 meter cadence (~15 Hz)
  TRACE = false               -- log LCP frames to TouchOSC console
}

local PORT_APC  = {true, false, false}
local PORT_LOOM = {false, true, false}

-- LCP v1 wire constants (matches app/controller.h)
local LCP = {
  H0 = 0x7D, H1 = 0x4C, H2 = 0x43, VER = 0x01,
  CAP_STATE = 1, CAP_METERS = 2, CAP_DRUM_HITS = 4,
  CAP_AUTO_SNAP = 8, CAP_PATSONG = 16, CAP_SHIFT_PRM = 32,
  -- Commands (Controller -> Firmware)
  HELLO = 0x01, GET_STATE = 0x02, SELECT_TRACK = 0x03, PRESET_STEP = 0x04,
  PARAM_DELTA = 0x07, PARAM_SET = 0x08, SCENE_SELECT = 0x09, SCENE_CREATE = 0x0A,
  SCENE_PAGE = 0x0B, TRANSPORT_SET = 0x0C, RECORD_SET = 0x0D, PANIC = 0x0E,
  TEMPO_SET = 0x0F, MUTE_SET = 0x10, PATTERN_SELECT = 0x11, BYE = 0x13,
  DRUM_STEPS_GET = 0x14, DRUM_STEP_TOGGLE = 0x15,
  -- Replies & notifications (Firmware -> Controller)
  HELLO_REPLY = 0x40, ACK = 0x41, STATE_BOUNDARY = 0x42, TRACK_SELECTED = 0x43,
  TRACK_INFO = 0x44, PARAM_DESC = 0x45, PARAM_STATE = 0x46, SCENE_MASK = 0x47,
  SCENE_STATE = 0x48, TRANSPORT_STATE = 0x49, MUTE_STATE = 0x4A, TRACK_METERS = 0x4B,
  DRUM_HITS = 0x4C, PATTERN_STATE = 0x4E, SONG_STATE = 0x4F, DRUM_STEPS = 0x50,
  -- Param flags
  PF_AVAIL = 1, PF_REL_ONLY = 2, PF_BIPOLAR = 4, PF_LIVE = 8, PF_INACTIVE = 16,
  PK_EDITED = 8,
  NONE7 = 0x7F, NONE14 = 0x3FFF, EG_KIT = 8, EG_MIDI = 9
}

local ENG_NAMES = {
  [0] = "knit", [1] = "rayon", [2] = "jacquard", [3] = "bellows", [4] = "cane",
  [5] = "voile", [6] = "sample", [7] = "slice", [8] = "kit", [9] = "midi",
  [10] = "acid", [11] = "tulle", [12] = "lace", [13] = "tartan", [14] = "multi"
}

local AUX_NAMES = {
  [8] = "COND", [9] = "THROW", [10] = "FX I", [11] = "FX II", [12] = "WEAVE", [13] = "MOD"
}

-- Exact FM-1 page names matching app/pages.c PAGE_NAME[NPAGES]
local PAGE_NAMES = {
  [0] = "Arrange", [1] = "Song", [2] = "Steps", [3] = "Steps 2",
  [4] = "Engine", [5] = "Play", [6] = "Play 2", [7] = "Sub", [8] = "Osc 2", [9] = "Mod",
  [10] = "Envelope", [11] = "Filter", [12] = "All Sounds", [13] = "Kit Filter",
  [14] = "Mod Env 1", [15] = "Mod Env 2", [16] = "Insert 1", [17] = "Insert 2",
  [18] = "Sends", [19] = "FX I", [20] = "FX II", [21] = "Throws",
  [22] = "LFO", [23] = "LFO 2", [24] = "Players", [25] = "Players 2", [26] = "Hold",
  [27] = "Weave", [28] = "Mix", [29] = "Master EQ", [30] = "Master FX",
  [31] = "Master Filter", [32] = "Master Out", [33] = "Global LFO",
  [34] = "Setup", [35] = "Voices", [36] = "Debug", [37] = "MOD Lanes"
}

-- Exact FM-1 theme RGB codes copied verbatim from app/pages.c THEMES[0..2]
local function rgb255(r, g, b) return {r / 255, g / 255, b / 255} end

local FM_THEMES = {
  [0] = { -- tape deck
    bg = rgb255(24, 18, 14), panel = rgb255(44, 34, 26), panel2 = rgb255(70, 56, 42),
    line = rgb255(74, 60, 46), faint = rgb255(120, 100, 80), dim = rgb255(190, 170, 140),
    text = rgb255(244, 230, 200), rec = rgb255(230, 70, 40), aux = rgb255(240, 220, 180),
    ink = {
      rgb255(230, 180, 50), rgb255(214, 96, 48), rgb255(160, 170, 70), rgb255(70, 170, 160),
      rgb255(110, 150, 200), rgb255(180, 110, 150), rgb255(210, 170, 120), rgb255(150, 190, 150)
    },
    apc = {13, 9, 16, 36, 40, 56, 8, 20}
  },
  [1] = { -- blueprint
    bg = rgb255(16, 48, 104), panel = rgb255(24, 62, 128), panel2 = rgb255(40, 84, 156),
    line = rgb255(60, 100, 170), faint = rgb255(110, 140, 200), dim = rgb255(170, 195, 235),
    text = rgb255(240, 246, 255), rec = rgb255(255, 110, 90), aux = rgb255(255, 255, 255),
    ink = {
      rgb255(255, 150, 190), rgb255(120, 240, 230), rgb255(255, 200, 80), rgb255(180, 240, 120),
      rgb255(255, 170, 110), rgb255(210, 180, 255), rgb255(240, 120, 120), rgb255(200, 230, 200)
    },
    apc = {56, 32, 12, 16, 9, 48, 4, 28}
  },
  [2] = { -- b/w (default LOOM-8 theme)
    bg = rgb255(0, 0, 0), panel = rgb255(30, 30, 34), panel2 = rgb255(58, 58, 64),
    line = rgb255(60, 60, 66), faint = rgb255(96, 96, 102), dim = rgb255(150, 150, 156),
    text = rgb255(235, 235, 238), rec = rgb255(232, 44, 38), aux = rgb255(215, 215, 220),
    ink = {
      rgb255(255, 92, 170), rgb255(40, 204, 192), rgb255(244, 200, 60), rgb255(104, 152, 255),
      rgb255(255, 136, 64), rgb255(110, 216, 110), rgb255(178, 136, 255), rgb255(214, 176, 136)
    },
    -- Verified Akai APC Key 25 mk2 RGB velocity indices matching b/w T1..T8 accurately:
    -- T1 pink(56), T2 cyan-teal(36), T3 yellow(13), T4 blue(41), T5 orange(9), T6 green(21), T7 violet(48), T8 tan(8)
    apc = {56, 36, 13, 41, 9, 21, 48, 8}
  }
}

-- Verified vivid Akai APC Key 25 mk2 RGB velocities (for dynamic nearest-color fallback)
local APC_PAL = {
  {4, 255, 76, 76},   {5, 255, 0, 0},     {8, 255, 189, 108}, {9, 255, 84, 0},
  {12, 255, 255, 76}, {13, 255, 255, 0},  {16, 136, 255, 76}, {20, 76, 255, 76},
  {21, 0, 255, 0},    {28, 76, 255, 136}, {32, 76, 255, 183}, {36, 76, 195, 255},
  {37, 0, 169, 255},  {40, 76, 136, 255}, {41, 0, 85, 255},   {45, 0, 0, 255},
  {48, 135, 76, 255}, {49, 84, 0, 255},   {52, 255, 76, 255}, {56, 255, 76, 135}
}

-- Distinct vivid APC colors for the 11 drum pads (used for both drum pads and held-drum step cells)
local DRUM_COLORS = {5, 9, 13, 12, 56, 37, 41, 48, 52, 21, 28}
local DRUM_NAMES = {
  "Kick", "Snare", "Closed Hat", "Open Hat", "Clap",
  "Tom 1", "Tom 2", "Perc 1", "Perc 2", "Perc 3", "Perc 4"
}

local STATUS_COL = {
  ok = rgb255(64, 210, 145),
  warn = rgb255(244, 184, 52),
  err = rgb255(232, 44, 38)
}

-- Controller & synchronized FM-1 state
local S = {
  link = "linking",       -- "linking" | "syncing" | "linked" | "offline"
  fwMaj = 0, fwMin = 0,
  caps = 0,
  kitNote0 = 36,
  projGen = -1, projSlot = 127,
  rev = 0, reqId = 0,
  inSnap = false,
  themeIx = 2,            -- 0=tape deck, 1=blueprint, 2=b/w
  -- Timers
  lastRxMs = 0, lastHelloMs = -10000,
  pingSentMs = 0, pingCount = 0,
  rxCount = 0,
  playStartMs = 0, playBeatOn = false,
  susBlinkOn = true, susBlinkMs = 0,
  -- Track & page selection (1-based Lua indices 1..8)
  uiTrack = 1, instTrack = 1, dsound = 1,
  r2Page = 10,            -- FM-1 page ID currently mirrored by Row 2 (default 10 = Envelope)
  tracks = {},
  pats = {0, 0, 0, 0, 0, 0, 0, 0},
  patCued = {nil, nil, nil, nil, nil, nil, nil, nil},
  params = {},            -- [0..15]
  -- Scenes
  sceneMask = 0, sceneCount = 0,
  sceneActive = 0, sceneCued = nil,
  scenePolicy = 0, scenePage = 0,
  -- Transport & recording
  play = 0, rec = 0, rmode = 0, cin = 0, clk = 0, songOn = false, bpmX10 = 1200,
  -- Mutes
  noteMute = 0, soloMask = 0, mixMute = {}, kitNoteMute = 0, kitAudioMute = 0,
  -- Meters & drum hits
  meters = {0, 0, 0, 0, 0, 0, 0, 0},
  drumFlash = {},
  -- Held-drum 16-step sequencer state (Item 4)
  heldDrumStack = {},     -- ordered list of held {pad, d}
  drumPage = 0,           -- persists across drums; resets to 0 on pattern switch
  drumPatLen = 16,        -- active kit pattern length (1..256)
  drumStepMask = 0,       -- 16-bit mask for current held drum on current page
  drumStepSound = -1,     -- which drum (1..11) drumStepMask belongs to
  -- Local latching sustain state (Item 5: "off" | "armed" | "on")
  susState = "off",
  sustainedKeys = {},     -- array of {ch, pitch} held by Sustain
  -- Local APC state
  padMode = "scenes",     -- "scenes" | "drums"
  shift = false,
  heldPads = {},          -- [padNote] = {ch, pitch, d}
  heldKeys = {},          -- [keyNote] = {ch, pitch}
  -- Diff caches & dirty flags
  ledCache = {}, btnCache = {},
  rxBuf = nil,
  uiDirty = true, themeDirty = true, metersDirty = false, padsDirty = true,
  footer = "Linking with FM-1..."
}

local NODES = {}
local POW2 = {}
for i = 0, 32 do POW2[i] = 2 ^ i end

-- ---------------------------------------------------------------------------
-- Pure Lua 5.1 bit, math & color helpers (no bit32, no Lua 5.3 operators)
-- ---------------------------------------------------------------------------
local function bitTest(mask, bit)
  return math.floor(mask / POW2[bit]) % 2 == 1
end

local function flagHas(flags, bitVal)
  return math.floor(flags / bitVal) % 2 == 1
end

local function u14(lo, hi)
  return (lo or 0) + (hi or 0) * 128
end

local function s7(d)
  if d < 0 then return (128 + d) % 128 end
  return d % 128
end

local function readStr(msg, pos)
  local len = msg[pos] or 0
  local chars = {}
  for i = 1, len do
    local c = msg[pos + i]
    chars[i] = (c and c >= 32 and c <= 126) and string.char(c) or " "
  end
  return table.concat(chars), pos + 1 + len
end

local function curTheme()
  return FM_THEMES[S.themeIx] or FM_THEMES[2]
end

local function rgbToApc(r7, g7, b7, trkIdx)
  local th = curTheme()
  local r, g, b = r7 * 2, g7 * 2, b7 * 2
  local ti = th.ink[trkIdx]
  if ti then
    local dr, dg, db = r - ti[1] * 255, g - ti[2] * 255, b - ti[3] * 255
    if dr * dr + dg * dg + db * db < 1200 then
      return th.apc[trkIdx]
    end
  end
  local bestC, bestD = th.apc[trkIdx] or 3, 1e12
  for i = 1, #APC_PAL do
    local p = APC_PAL[i]
    local dr, dg, db = r - p[2], g - p[3], b - p[4]
    local dist = dr * dr * 2 + dg * dg * 4 + db * db * 3
    if dist < bestD then bestD, bestC = dist, p[1] end
  end
  return bestC
end

local function resetStateTables()
  local th = curTheme()
  for t = 1, 8 do
    S.tracks[t] = {
      ch = t, midiOut = 1, eng = (t == 1 and LCP.EG_KIT or 0),
      kslot = (t == 1 and 0 or 127),
      rgb = {th.ink[t][1], th.ink[t][2], th.ink[t][3]},
      apc = th.apc[t], pkind = 0, pid = LCP.NONE14,
      name = (t == 1 and "kit" or ("T" .. t))
    }
    S.mixMute[t] = 0
    S.meters[t] = 0
    S.pats[t] = 0
    S.patCued[t] = nil
  end
  for p = 0, 15 do
    S.params[p] = {
      trk = 0, avail = false, relOnly = false, bipolar = false,
      live = false, inactive = false, lo = 0, hi = 127,
      val = 0, liveVal = LCP.NONE14, name = "—", txt = "—"
    }
  end
end

-- ---------------------------------------------------------------------------
-- TouchOSC UI helpers
-- ---------------------------------------------------------------------------
local function el(name)
  local n = NODES[name]
  if n == nil then
    n = self:findByName(name)
    NODES[name] = n or false
  end
  return n or nil
end

local function setText(name, value)
  local n = el(name)
  if n and n.values.text ~= value then n.values.text = value end
end

local function setColor(name, rgb, scale)
  local n = el(name)
  if n then
    local sc = scale or 1
    n.color = Color(rgb[1] * sc, rgb[2] * sc, rgb[3] * sc, 1)
  end
end

local function setTextColor(name, rgb, scale)
  local n = el(name)
  if n then
    local sc = scale or 1
    n.textColor = Color(rgb[1] * sc, rgb[2] * sc, rgb[3] * sc, 1)
  end
end

local function setVisible(name, vis)
  local n = el(name)
  if n and n.visible ~= vis then n.visible = vis end
end

-- ---------------------------------------------------------------------------
-- MIDI & LCP v1 transport helpers
-- ---------------------------------------------------------------------------
local function nextReq()
  S.reqId = (S.reqId % 127) + 1
  return S.reqId
end

local function sendLCP(cmd, ...)
  local msg = {0xF0, LCP.H0, LCP.H1, LCP.H2, LCP.VER, cmd, nextReq()}
  local n = select("#", ...)
  for i = 1, n do
    msg[#msg + 1] = math.floor(select(i, ...)) % 128
  end
  msg[#msg + 1] = 0xF7
  sendMIDI(msg, PORT_LOOM)
  return msg[7]
end

local function sendHello(autoSnap)
  local caps = LCP.CAP_STATE + LCP.CAP_METERS + LCP.CAP_DRUM_HITS + LCP.CAP_SHIFT_PRM + LCP.CAP_PATSONG
  if autoSnap then caps = caps + LCP.CAP_AUTO_SNAP end
  S.lastHelloMs = getMillis()
  sendLCP(LCP.HELLO, caps % 128, math.floor(caps / 128) % 128, CFG.METER_MS)
end

local function noteOn(ch, pitch, vel)
  sendMIDI({0x90 + (ch - 1) % 16, pitch % 128, vel % 128}, PORT_LOOM)
end

local function noteOff(ch, pitch)
  sendMIDI({0x80 + (ch - 1) % 16, pitch % 128, 0}, PORT_LOOM)
end

-- ---------------------------------------------------------------------------
-- Local Latching Sustain helpers (Item 5)
-- ---------------------------------------------------------------------------
local function clearSustainedNotes()
  for i = 1, #S.sustainedKeys do
    local sk = S.sustainedKeys[i]
    noteOff(sk.ch, sk.pitch)
  end
  S.sustainedKeys = {}
end

local function removeSustainedMatch(ch, pitch)
  for i = #S.sustainedKeys, 1, -1 do
    local sk = S.sustainedKeys[i]
    if sk.ch == ch and sk.pitch == pitch then
      noteOff(sk.ch, sk.pitch)
      table.remove(S.sustainedKeys, i)
    end
  end
end

local function handleSustainClick()
  if S.susState == "off" then
    if next(S.heldKeys) ~= nil then
      S.susState = "on"
      S.footer = "Sustain ON (holding notes)"
    else
      S.susState = "armed"
      S.susBlinkOn = true
      S.susBlinkMs = getMillis()
      S.footer = "Sustain ARMED (play to hold, tap Sustain again to disable)"
    end
  elseif S.susState == "armed" then
    clearSustainedNotes()
    S.susState = "off"
    S.footer = "Sustain OFF"
  else
    -- "on": first click clears sustained notes and returns to armed (blinking); click again disables
    clearSustainedNotes()
    S.susState = "armed"
    S.susBlinkOn = true
    S.susBlinkMs = getMillis()
    S.footer = "Sustain cleared — ARMED (tap Sustain again to disable)"
  end
  S.uiDirty = true
end

local function releaseAllHeld(alsoSustain)
  for _, k in pairs(S.heldKeys) do noteOff(k.ch, k.pitch) end
  S.heldKeys = {}
  for _, h in pairs(S.heldPads) do noteOff(h.ch, h.pitch) end
  S.heldPads = {}
  S.heldDrumStack = {}
  if alsoSustain then
    clearSustainedNotes()
    S.susState = "off"
  end
end

local function releaseDrumPads()
  for _, h in pairs(S.heldPads) do noteOff(h.ch, h.pitch) end
  S.heldPads = {}
  S.heldDrumStack = {}
end

-- ---------------------------------------------------------------------------
-- APC Key 25 MK2 Geometry, Held-Drum Sequencer & Incremental LED Renderer
-- ---------------------------------------------------------------------------
local function padIndex(p) return (4 - math.floor(p / 8)) * 8 + (p % 8) end
local function indexToPad(i) return (4 - math.floor(i / 8)) * 8 + (i % 8) end

local function drumIndex(i)
  local r, c = math.floor(i / 8), i % 8
  local d = r * 6 + c + 1
  if r < 2 and c < 6 and d <= 11 then return d end
  return nil
end

local function setPadLED(p, color, mode)
  local c = color or 0
  local m = (c == 0) and 0 or (mode or 6)
  local packed = m * 256 + c
  if S.ledCache[p] ~= packed then
    S.ledCache[p] = packed
    sendMIDI({0x90 + m, p, c}, PORT_APC)
  end
end

local function setBtnLED(note, val)
  local v = val or 0
  if S.btnCache[note] ~= v then
    S.btnCache[note] = v
    sendMIDI({0x90, note, v}, PORT_APC)
  end
end

local function invalidateLEDs()
  S.ledCache = {}
  S.btnCache = {}
  S.padsDirty = true
end

local function isKitReady()
  local kt = S.tracks[CFG.KIT_TRACK]
  return kt ~= nil and kt.eng == LCP.EG_KIT
end

local function activeHeldDrum()
  if S.padMode ~= "drums" or #S.heldDrumStack == 0 then return nil end
  return S.heldDrumStack[#S.heldDrumStack].d
end

local function drumMaxPage()
  local len = S.drumPatLen
  if len < 1 then len = 16 end
  return math.floor((len - 1) / 16)
end

local function isNoteMuted(t) return bitTest(S.noteMute, t - 1) end
local function isSoloed(t) return bitTest(S.soloMask, t - 1) end
local function isAudioMuted(t) return (S.mixMute[t] or 0) == 1 end

local function drawTrackSelectorPad(t)
  local pLow = indexToPad(32 + t - 1)
  local tr = S.tracks[t]
  local col = tr and tr.apc or curTheme().apc[t]
  local isSel = (S.instTrack == t)
  local muted = isNoteMuted(t) or isAudioMuted(t)
  local m = S.meters[t] or 0
  if S.link ~= "linked" and S.link ~= "syncing" then m = 0
  elseif not CFG.SHOW_STOPPED_METERS and S.play == 0 then m = 0 end

  if m <= 0 or activeHeldDrum() ~= nil then
    local idleMode = isSel and (muted and 4 or 6) or (muted and 0 or 2)
    setPadLED(pLow, col, idleMode)
  else
    local lowMode = (m < 14) and (isSel and 5 or 2) or ((m < 28) and (isSel and 6 or 4) or 6)
    setPadLED(pLow, col, lowMode)
  end
end

local function drawTrackColumn(t)
  -- When holding a drum pad in Drums mode, Rows 3-4 show the 16-step drum sequencer instead of meters!
  if activeHeldDrum() ~= nil then
    drawTrackSelectorPad(t)
    return
  end
  local c = t - 1
  local pHi  = indexToPad(16 + c)
  local pMid = indexToPad(24 + c)
  local tr = S.tracks[t]
  local col = tr and tr.apc or curTheme().apc[t]
  local m = S.meters[t] or 0
  if S.link ~= "linked" and S.link ~= "syncing" then m = 0
  elseif not CFG.SHOW_STOPPED_METERS and S.play == 0 then m = 0 end

  drawTrackSelectorPad(t)
  if m <= 0 then
    setPadLED(pHi, 0, 0)
    setPadLED(pMid, 0, 0)
    return
  end

  if m < 46 then setPadLED(pMid, 0, 0)
  elseif m < 58 then setPadLED(pMid, col, 1)
  elseif m < 70 then setPadLED(pMid, col, 3)
  elseif m < 82 then setPadLED(pMid, col, 5)
  else setPadLED(pMid, col, 6) end

  if m < 89 then setPadLED(pHi, 0, 0)
  elseif m < 100 then setPadLED(pHi, col, 2)
  elseif m < 112 then setPadLED(pHi, col, 4)
  else setPadLED(pHi, col, 6) end
end

local function drawDrumSeqRows(d)
  local col = DRUM_COLORS[d] or 5
  local base = S.drumPage * 16
  local patLen = S.drumPatLen
  local mask = (S.drumStepSound == d) and S.drumStepMask or 0
  for stepOfs = 0, 15 do
    local p = indexToPad(16 + stepOfs)
    if base + stepOfs >= patLen then
      setPadLED(p, 0, 0)
    elseif bitTest(mask, stepOfs) then
      setPadLED(p, col, 6) -- active step: same color as the drum
    else
      setPadLED(p, 3, 1)   -- empty step: dim white
    end
  end
end

local function drawUpperPads(nowMs)
  if S.padMode == "scenes" then
    local base = S.scenePage * 16
    for i = 0, 15 do
      local p = indexToPad(i)
      local sc = base + i
      if S.link ~= "linked" and S.link ~= "syncing" then
        setPadLED(p, 0, 0)
      elseif not bitTest(S.sceneMask, sc) then
        setPadLED(p, 0, 0)
      elseif S.sceneCued ~= nil and sc == S.sceneCued and sc ~= S.sceneActive then
        setPadLED(p, 3, 9) -- pulsing white
      elseif sc == S.sceneActive then
        setPadLED(p, 3, 6) -- steady bright white
      else
        setPadLED(p, 3, 1) -- existing inactive: dim white
      end
    end
  else
    local kitOk = isKitReady()
    local hd = activeHeldDrum()
    for i = 0, 15 do
      local p = indexToPad(i)
      local d = drumIndex(i)
      if d and kitOk then
        local flash = (S.heldPads[p] ~= nil) or (S.drumFlash[d] ~= nil and S.drumFlash[d] > nowMs)
        local dMuted = bitTest(S.kitNoteMute, d - 1) or bitTest(S.kitAudioMute, d - 1)
        if flash then
          setPadLED(p, 3, 6)
        else
          setPadLED(p, DRUM_COLORS[d], dMuted and 1 or 5)
        end
      else
        setPadLED(p, 0, 0)
      end
    end
    if hd then
      drawDrumSeqRows(hd)
    end
  end
end

local function drawHardwareButtons()
  -- Side 1 (82): Scenes (solid Page A, blink Page B); Side 2 (83): Drums; Side 3 (84): unused
  setBtnLED(82, S.padMode == "scenes" and (S.scenePage == 1 and 2 or 1) or 0)
  setBtnLED(83, S.padMode == "drums" and 1 or 0)
  setBtnLED(84, 0)
  for n = 68, 71 do setBtnLED(n, 0) end

  -- Arrows Left (66) / Right (67): blink when holding a drum & more pages exist in that direction
  local hd = activeHeldDrum()
  if hd then
    local mp = drumMaxPage()
    setBtnLED(66, S.drumPage > 0 and 2 or 0)
    setBtnLED(67, S.drumPage < mp and 2 or 0)
  else
    setBtnLED(66, 0)
    setBtnLED(67, 0)
  end

  -- Side 4 / REC ARM (85): recording indicator (solid when armed/count-in, blinking while actively recording)
  local recLed = 0
  if S.rec == 1 or S.rec == 2 then recLed = 1
  elseif S.rec == 3 or S.rec == 4 then recLed = 2 end
  setBtnLED(85, recLed)
  setBtnLED(93, recLed)

  -- Bottom right backlit button (Side 5, 86) + Stop All Clips (81): blink on every beat at the BPM when playing
  local playLed = 0
  if S.play == 2 then playLed = 2
  elseif S.play == 1 then playLed = S.playBeatOn and 1 or 0 end
  setBtnLED(86, playLed)
  setBtnLED(81, playLed)
  setBtnLED(91, playLed)
end

local function drawAllHardware(nowMs)
  drawUpperPads(nowMs)
  local hd = activeHeldDrum()
  for t = 1, 8 do drawTrackColumn(t) end
  if hd then drawDrumSeqRows(hd) end
  drawHardwareButtons()
end

-- ---------------------------------------------------------------------------
-- Disconnect / stale cleanup
-- ---------------------------------------------------------------------------
local function markDisconnected(reason)
  local wasLinked = (S.link == "linked" or S.link == "syncing")
  S.link = "offline"
  S.inSnap = false
  S.sceneCued = nil
  S.play = 0
  S.rec = 0
  for t = 1, 8 do S.meters[t] = 0 end
  S.drumFlash = {}
  if wasLinked then releaseAllHeld(false) end
  for p = 0, 15 do S.params[p].txt = "—" end
  S.footer = reason or "FM-1 offline — reconnecting..."
  S.padsDirty = true
  S.uiDirty = true
end

-- ---------------------------------------------------------------------------
-- LCP v1 Inbound Message Decoder
-- ---------------------------------------------------------------------------
local function handleLCP(msg)
  local len = #msg
  if len < 8 or msg[1] ~= 0xF0 or msg[2] ~= LCP.H0 or msg[3] ~= LCP.H1 or msg[4] ~= LCP.H2 then return end
  if msg[5] ~= LCP.VER then return end
  local mtype = msg[6]
  local nowMs = getMillis()
  S.lastRxMs = nowMs
  S.pingSentMs = 0
  S.pingCount = 0
  S.rxCount = S.rxCount + 1

  if mtype == LCP.HELLO_REPLY then
    if len < 19 then return end
    S.fwMaj, S.fwMin = msg[9], msg[10]
    S.caps = u14(msg[11], msg[12])
    S.kitNote0 = msg[15]
    local gen, slot, rev = msg[16], msg[17], msg[18]
    if S.link ~= "linked" then
      S.projGen, S.projSlot, S.rev = gen, slot, rev
      S.link = "syncing"
      S.footer = "Syncing with FM-1 v" .. S.fwMaj .. "." .. S.fwMin .. "..."
      S.uiDirty = true
    elseif gen ~= S.projGen or slot ~= S.projSlot or rev ~= S.rev then
      S.projGen, S.projSlot = gen, slot
      S.link = "syncing"
      sendLCP(LCP.GET_STATE, 0x7F)
      S.uiDirty = true
    end
    return
  end

  if mtype == LCP.ACK then
    if len < 11 then return end
    local cmd, st, rev = msg[8], msg[9], msg[10]
    S.rev = rev
    if st ~= 0 then
      if cmd == LCP.SCENE_SELECT and st == 4 then
        S.footer = "Empty scene — hold Shift + pad to create"
      elseif cmd == LCP.PRESET_STEP and st == 2 then
        S.footer = "Preset step unavailable on MIDI track"
      end
      S.uiDirty = true
    end
    return
  end

  if mtype == LCP.STATE_BOUNDARY then
    if len < 12 then return end
    local kind, gen, slot, rev = msg[7], msg[9], msg[10], msg[11]
    S.projGen, S.projSlot, S.rev = gen, slot, rev
    if kind == 0 then
      S.inSnap = true
      S.link = "syncing"
    else
      S.inSnap = false
      S.link = "linked"
      S.footer = ""
      S.themeDirty = true
      invalidateLEDs()
      S.uiDirty = true
    end
    return
  end

  if mtype == LCP.TRACK_METERS then
    if len < 16 then return end
    for t = 1, 8 do
      S.meters[t] = msg[7 + t] or 0
      drawTrackColumn(t)
    end
    S.metersDirty = true
    return
  end

  if mtype == LCP.DRUM_HITS then
    if len < 10 then return end
    local trk1 = (msg[7] or 0) + 1
    if trk1 == CFG.KIT_TRACK then
      local mask = u14(msg[8], msg[9])
      for d = 1, 11 do
        if bitTest(mask, d - 1) then S.drumFlash[d] = nowMs + 95 end
      end
      if S.padMode == "drums" then drawUpperPads(nowMs) end
    end
    return
  end

  -- Remaining notifications carry `rev` at msg[7]
  S.rev = msg[7]

  -- TRACK_SELECTED: rev, ui_trk, inst_trk, dsound, [r2_page]
  if mtype == LCP.TRACK_SELECTED then
    if len < 11 then return end
    S.uiTrack = msg[8] + 1
    local ni = msg[9] + 1
    if ni >= 1 and ni <= 8 then S.instTrack = ni end
    S.dsound = msg[10] + 1
    if len >= 12 then S.r2Page = msg[11] end
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- TRACK_INFO: rev, trk, ch, out, eng, kslot, r7, g7, b7, pkind, pid_lo, pid_hi, name_str
  if mtype == LCP.TRACK_INFO then
    if len < 20 then return end
    local t = msg[8] + 1
    if t < 1 or t > 8 then return end
    local r7, g7, b7 = msg[13], msg[14], msg[15]
    local nm = readStr(msg, 19)
    S.tracks[t] = {
      ch = msg[9] + 1, midiOut = msg[10], eng = msg[11], kslot = msg[12],
      rgb = {r7 / 127, g7 / 127, b7 / 127},
      apc = rgbToApc(r7, g7, b7, t),
      pkind = msg[16], pid = u14(msg[17], msg[18]),
      name = (nm ~= "" and nm or (ENG_NAMES[msg[11]] or ("T" .. t)))
    }
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  if mtype == LCP.PARAM_DESC then
    if len < 18 then return end
    local trk1, pid = msg[8] + 1, msg[9]
    if pid < 0 or pid > 15 then return end
    if trk1 ~= S.instTrack and not S.inSnap then return end
    local fl = msg[10]
    local lo, hi, val = u14(msg[11], msg[12]), u14(msg[13], msg[14]), u14(msg[15], msg[16])
    local name, pos = readStr(msg, 17)
    local txt = readStr(msg, pos)
    S.params[pid] = {
      trk = trk1,
      avail = flagHas(fl, LCP.PF_AVAIL), relOnly = flagHas(fl, LCP.PF_REL_ONLY),
      bipolar = flagHas(fl, LCP.PF_BIPOLAR), live = flagHas(fl, LCP.PF_LIVE),
      inactive = flagHas(fl, LCP.PF_INACTIVE),
      lo = lo, hi = hi, val = val, liveVal = LCP.NONE14, name = name, txt = txt
    }
    if not S.inSnap then S.uiDirty = true end
    return
  end

  if mtype == LCP.PARAM_STATE then
    if len < 16 then return end
    local trk1, pid = msg[8] + 1, msg[9]
    if pid < 0 or pid > 15 or trk1 ~= S.instTrack then return end
    local fl = msg[10]
    local val, liveVal = u14(msg[11], msg[12]), u14(msg[13], msg[14])
    local txt = readStr(msg, 15)
    local pr = S.params[pid]
    pr.trk = trk1
    pr.avail = flagHas(fl, LCP.PF_AVAIL)
    pr.relOnly = flagHas(fl, LCP.PF_REL_ONLY)
    pr.bipolar = flagHas(fl, LCP.PF_BIPOLAR)
    pr.live = flagHas(fl, LCP.PF_LIVE)
    pr.inactive = flagHas(fl, LCP.PF_INACTIVE)
    pr.val, pr.liveVal, pr.txt = val, liveVal, txt
    if not S.inSnap then S.uiDirty = true end
    return
  end

  if mtype == LCP.SCENE_MASK then
    if len < 13 then return end
    local m = msg[8] + msg[9] * POW2[7] + msg[10] * POW2[14] + msg[11] * POW2[21] + (msg[12] % 16) * POW2[28]
    S.sceneMask = m
    local cnt = 0
    for s = 0, 31 do if bitTest(m, s) then cnt = cnt + 1 end end
    S.sceneCount = cnt
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- SCENE_STATE: rev, active, cued, policy, page, [theme_ix]
  if mtype == LCP.SCENE_STATE then
    if len < 12 then return end
    S.sceneActive = msg[8]
    S.sceneCued = (msg[9] < 32) and msg[9] or nil
    S.scenePolicy = msg[10]
    S.scenePage = msg[11] % 2
    if len >= 13 and msg[12] ~= S.themeIx then
      S.themeIx = msg[12] % 3
      S.themeDirty = true
      local th = curTheme()
      for t = 1, 8 do
        if S.tracks[t] then
          local c = S.tracks[t].rgb
          S.tracks[t].apc = rgbToApc(math.floor(c[1] * 127 + 0.5), math.floor(c[2] * 127 + 0.5), math.floor(c[3] * 127 + 0.5), t)
        end
      end
    end
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  if mtype == LCP.TRANSPORT_STATE then
    if len < 16 then return end
    local wasPlay = S.play
    S.play, S.rec, S.rmode, S.cin, S.clk = msg[8], msg[9], msg[10], msg[11], msg[12]
    S.songOn = (msg[13] ~= 0)
    S.bpmX10 = u14(msg[14], msg[15])
    if wasPlay == 0 and S.play == 1 then
      S.playStartMs = nowMs
      S.playBeatOn = true
    elseif wasPlay ~= 0 and S.play == 0 then
      S.playBeatOn = false
      if not CFG.SHOW_STOPPED_METERS then
        for t = 1, 8 do S.meters[t] = 0 end
        S.metersDirty = true
      end
    end
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  if mtype == LCP.MUTE_STATE then
    if len < 19 then return end
    S.noteMute = u14(msg[8], msg[9])
    S.soloMask = u14(msg[10], msg[11])
    local mx0, mx1, mx2 = msg[12], msg[13], msg[14]
    S.mixMute[1], S.mixMute[2], S.mixMute[3] = mx0 % 4, math.floor(mx0 / 4) % 4, math.floor(mx0 / 16) % 4
    S.mixMute[4], S.mixMute[5], S.mixMute[6] = mx1 % 4, math.floor(mx1 / 4) % 4, math.floor(mx1 / 16) % 4
    S.mixMute[7], S.mixMute[8] = mx2 % 4, math.floor(mx2 / 4) % 4
    S.kitNoteMute = u14(msg[15], msg[16])
    S.kitAudioMute = u14(msg[17], msg[18])
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- PATTERN_STATE: rev, p0..p7, c0..c7
  if mtype == LCP.PATTERN_STATE then
    if len < 24 then return end
    for t = 1, 8 do
      S.pats[t] = msg[7 + t] or 0
      local c = msg[15 + t] or 0x7F
      S.patCued[t] = (c < 8) and c or nil
    end
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- DRUM_STEPS: rev, trk, sound, page, len_lo, len_hi, b0, b1, b2
  if mtype == LCP.DRUM_STEPS then
    if len < 16 then return end
    local trk1, snd1, pg = msg[8] + 1, msg[9] + 1, msg[10]
    if trk1 == CFG.KIT_TRACK then
      S.drumPatLen = u14(msg[11], msg[12])
      if S.drumPatLen < 1 then S.drumPatLen = 16 end
      S.drumPage = pg
      S.drumStepSound = snd1
      S.drumStepMask = msg[13] + msg[14] * POW2[7] + (msg[15] % 4) * POW2[14]
      S.padsDirty = true
      S.uiDirty = true
    end
    return
  end
end

-- ---------------------------------------------------------------------------
-- Hardware Action Dispatchers
-- ---------------------------------------------------------------------------
local function decodeDelta(v)
  local d
  if CFG.ENCODER_FORMAT == "offset" then
    d = v - 64
  else
    if v == 64 then return 0 end
    d = (v < 64) and v or (v - 128)
  end
  d = math.max(-8, math.min(8, d)) * CFG.SENSITIVITY
  return math.max(-16, math.min(16, d))
end

local function actionSelectTrack(t)
  t = ((t - 1) % 8) + 1
  sendLCP(LCP.SELECT_TRACK, t - 1)
end

local function actionPatternStep(dir)
  local cur = S.patCued[S.instTrack] or S.pats[S.instTrack] or 0
  local nxt = math.max(0, math.min(7, cur + dir))
  -- Switching patterns resets drum sequencer page to page 1 (Item 4)
  S.drumPage = 0
  if nxt ~= cur then
    sendLCP(LCP.PATTERN_SELECT, LCP.NONE7, nxt)
    S.footer = "T" .. S.instTrack .. " · Pattern P" .. (nxt + 1)
    S.uiDirty = true
  end
end

local function actionPresetStep(dir)
  sendLCP(LCP.PRESET_STEP, LCP.NONE7, s7(dir))
end

local function actionSetMode(m)
  if m == S.padMode then return end
  releaseDrumPads()
  S.padMode = m
  if m == "drums" and not isKitReady() then
    S.footer = "Drums disabled: T" .. CFG.KIT_TRACK .. " is not a kit"
  else
    S.footer = ""
  end
  S.padsDirty = true
  S.uiDirty = true
end

local function actionToggleScenePage()
  sendLCP(LCP.SCENE_PAGE, LCP.NONE7)
  S.scenePage = 1 - S.scenePage
  S.padsDirty = true
  S.uiDirty = true
end

local function actionScenePad(sc, withShift)
  local exists = bitTest(S.sceneMask, sc)
  if exists then
    if withShift then
      S.footer = "S" .. (sc + 1) .. " exists (Shift + empty pad creates)"
    else
      sendLCP(LCP.SCENE_SELECT, sc, 0)
      S.footer = ""
    end
  else
    if withShift then
      sendLCP(LCP.SCENE_CREATE, sc, 1)
      S.footer = "Created Scene S" .. (sc + 1)
    else
      S.footer = "S" .. (sc + 1) .. " empty — hold Shift + pad to create"
    end
  end
  S.uiDirty = true
end

local function actionEncoder(k, d)
  if d == 0 then return end
  local pid = (S.shift and flagHas(S.caps, LCP.CAP_SHIFT_PRM)) and (k + 7) or (k - 1)
  local pr = S.params[pid]
  if S.link == "linked" and pr and not pr.avail then return end
  sendLCP(LCP.PARAM_DELTA, LCP.NONE7, pid, s7(d))
end

local function requestDrumSteps(d)
  sendLCP(LCP.DRUM_STEPS_GET, CFG.KIT_TRACK - 1, d - 1, S.drumPage)
end

local function actionDrumSeqPage(dir)
  local hd = activeHeldDrum()
  if not hd then return end
  local mp = drumMaxPage()
  local np = math.max(0, math.min(mp, S.drumPage + dir))
  if np ~= S.drumPage then
    S.drumPage = np
    requestDrumSteps(hd)
    S.padsDirty = true
    S.uiDirty = true
  end
end

local function actionDrumStepToggle(stepOfs)
  local hd = activeHeldDrum()
  if not hd then return end
  local step = S.drumPage * 16 + stepOfs
  if step >= S.drumPatLen then return end
  -- Optimistic flip for instant LED feedback; firmware confirms with DRUM_STEPS
  if S.drumStepSound == hd then
    if bitTest(S.drumStepMask, stepOfs) then
      S.drumStepMask = S.drumStepMask - POW2[stepOfs]
    else
      S.drumStepMask = S.drumStepMask + POW2[stepOfs]
    end
  end
  sendLCP(LCP.DRUM_STEP_TOGGLE, CFG.KIT_TRACK - 1, hd - 1, step % 128, math.floor(step / 128) % 128)
  S.padsDirty = true
end

-- ---------------------------------------------------------------------------
-- FM-1-Mimetic Pure Display Dashboard Refresh (Items 1, 6, 7, 8, 9)
-- ---------------------------------------------------------------------------
local function applyThemeChrome()
  local th = curTheme()
  self.color = Color(th.bg[1], th.bg[2], th.bg[3], 1)
  setColor("hdr_page_box", th.panel)
  setColor("trk_panel", th.panel)
  setColor("r1_panel", th.panel)
  setColor("r2_panel", th.panel)
  for i = 1, 3 do
    setColor("r1_div" .. i, th.line)
    setColor("r2_div" .. i, th.line)
  end
  for t = 1, 8 do
    setColor("trk_mbg" .. t, th.panel2)
  end
  for k = 1, 8 do
    setColor("p_barbg" .. k, th.panel2)
    setColor("p_live" .. k, th.rec)
  end
  setTextColor("r1_crumb", th.faint)
  setTextColor("r2_crumb", th.faint)
  setTextColor("hdr_bpm", th.text)
  setTextColor("footer_status", th.dim)
end

local function refreshMetersOnly()
  local showLive = (S.link == "linked" or S.link == "syncing") and (CFG.SHOW_STOPPED_METERS or S.play ~= 0)
  for t = 1, 8 do
    local m = showLive and (S.meters[t] or 0) or 0
    local fill = el("trk_mfill" .. t)
    local vbar = el("trk_mbar" .. t)
    if fill then
      if m > 0 then
        local w = math.max(3, math.floor(104 * m / 127 + 0.5))
        if not fill.visible then fill.visible = true end
        if fill.frame.w ~= w then fill.frame.w = w end
      else
        if fill.visible then fill.visible = false end
      end
    end
    if vbar then
      local on = (m > 0)
      if vbar.visible ~= on then vbar.visible = on end
    end
  end
end

local function refreshUI()
  if S.themeDirty then
    S.themeDirty = false
    applyThemeChrome()
  end
  local th = curTheme()
  local tr = S.tracks[S.instTrack]
  local tRgb = tr.rgb
  local engName = ENG_NAMES[tr.eng] or ""
  local edited = flagHas(tr.pkind, LCP.PK_EDITED) and " *" or ""
  local shiftOn = S.shift and flagHas(S.caps, LCP.CAP_SHIFT_PRM)
  local hd = activeHeldDrum()

  -- 1. Top Header (mirrors FM-1 header bar)
  if S.uiTrack > 8 then
    setColor("hdr_trk_pill", th.aux)
    setText("hdr_trk_txt", AUX_NAMES[S.uiTrack - 1] or "AUX")
  else
    setColor("hdr_trk_pill", tRgb)
    setText("hdr_trk_txt", "T" .. S.instTrack)
  end
  setTextColor("hdr_trk_txt", th.bg)

  local pgTitle
  if hd then
    pgTitle = "Drum: " .. (DRUM_NAMES[hd] or ("#" .. hd))
  elseif shiftOn then
    pgTitle = (tr.eng == LCP.EG_KIT) and "Kit Filter" or "Filter"
  else
    pgTitle = PAGE_NAMES[S.r2Page] or "Envelope"
  end
  setText("hdr_page_txt", pgTitle)
  setTextColor("hdr_page_txt", th.text)

  setText("hdr_sound", tr.name .. edited)
  setTextColor("hdr_sound", th.text)
  setText("hdr_eng", engName)
  setTextColor("hdr_eng", th.dim)

  -- Status pills (Mode, Sustain, Rec, Play) — display only
  if S.padMode == "drums" then
    setText("hdr_mode_txt", "DRMS")
    setColor("hdr_mode", th.panel2)
    setTextColor("hdr_mode_txt", isKitReady() and th.text or th.rec)
  else
    setText("hdr_mode_txt", S.scenePage == 0 and "SCNS A" or "SCNS B")
    setColor("hdr_mode", th.panel)
    setTextColor("hdr_mode_txt", th.dim)
  end

  if S.susState == "on" then
    setColor("hdr_sus", th.text)
    setTextColor("hdr_sus_txt", th.bg)
    setText("hdr_sus_txt", "SUS")
  elseif S.susState == "armed" then
    setColor("hdr_sus", S.susBlinkOn and th.panel2 or th.panel)
    setTextColor("hdr_sus_txt", S.susBlinkOn and th.text or th.faint)
    setText("hdr_sus_txt", "SUS")
  else
    setColor("hdr_sus", th.panel)
    setTextColor("hdr_sus_txt", th.faint)
    setText("hdr_sus_txt", "SUS")
  end

  if S.rec == 3 or S.rec == 4 then
    setColor("hdr_rec", th.rec)
    setTextColor("hdr_rec_txt", th.text)
    setText("hdr_rec_txt", "REC")
  elseif S.rec == 1 or S.rec == 2 then
    setColor("hdr_rec", th.panel2)
    setTextColor("hdr_rec_txt", th.rec)
    setText("hdr_rec_txt", S.rec == 1 and "ARM" or "CNT")
  else
    setColor("hdr_rec", th.panel)
    setTextColor("hdr_rec_txt", th.faint)
    setText("hdr_rec_txt", "REC")
  end

  setColor("hdr_play", S.play == 1 and th.panel2 or th.panel)
  setTextColor("hdr_play_txt", S.play == 1 and th.text or (S.play == 2 and STATUS_COL.warn or th.faint))
  setText("hdr_play_txt", S.play == 2 and "CLK" or "▶")

  -- Scene & BPM & Link dot
  if S.link ~= "linked" and S.link ~= "syncing" then
    setText("hdr_scene", "S—")
    setTextColor("hdr_scene", th.faint)
  elseif S.sceneCued ~= nil and S.sceneCued ~= S.sceneActive then
    setText("hdr_scene", "S" .. (S.sceneActive + 1) .. "→" .. (S.sceneCued + 1))
    setTextColor("hdr_scene", th.text)
  else
    setText("hdr_scene", "S" .. (S.sceneActive + 1))
    setTextColor("hdr_scene", th.dim)
  end
  setText("hdr_bpm", string.format("%.1f", S.bpmX10 / 10))
  setColor("hdr_link", S.link == "linked" and STATUS_COL.ok or ((S.link == "linking" or S.link == "syncing") and STATUS_COL.warn or STATUS_COL.err))

  -- 2. Left Track Column (mirrors FM-1 Home / Arrange)
  for t = 1, 8 do
    local tt = S.tracks[t]
    local isSel = (t == S.instTrack)
    local nMute, aMute, solo = isNoteMuted(t), isAudioMuted(t), isSoloed(t)
    local wet = (S.mixMute[t] == 2)
    local muted = nMute or aMute
    local ink = muted and th.faint or tt.rgb

    setColor("trk_row" .. t, isSel and th.panel2 or th.panel)
    setColor("trk_mbg" .. t, isSel and th.bg or th.panel2)
    setColor("trk_mbar" .. t, ink)
    setColor("trk_mfill" .. t, ink)
    setTextColor("trk_num" .. t, isSel and th.text or (muted and th.faint or th.dim))

    local patStr = "P" .. ((S.pats[t] or 0) + 1)
    if S.patCued[t] ~= nil and S.patCued[t] ~= S.pats[t] then
      patStr = patStr .. "→" .. (S.patCued[t] + 1)
    end
    setText("trk_pat" .. t, patStr)
    setTextColor("trk_pat" .. t, ink)

    setText("trk_name" .. t, string.sub(tt.name, 1, 12))
    setTextColor("trk_name" .. t, isSel and th.text or (muted and th.faint or th.dim))

    if solo then
      setText("trk_st" .. t, "SOLO")
      setTextColor("trk_st" .. t, th.text)
    elseif aMute then
      setText("trk_st" .. t, "MIX")
      setTextColor("trk_st" .. t, th.rec)
    elseif nMute then
      setText("trk_st" .. t, "mute")
      setTextColor("trk_st" .. t, th.dim)
    elseif wet then
      setText("trk_st" .. t, "wet")
      setTextColor("trk_st" .. t, th.dim)
    else
      setText("trk_st" .. t, "")
    end
  end
  refreshMetersOnly()

  -- 3. Right 2x4 Knob Panels (mimetic to APC K1-K4 / K5-K8 & FM-1 knob strips)
  if shiftOn then
    setText("r1_title", tr.eng == LCP.EG_MIDI and "MIDI" or "LFO")
    setText("r2_title", tr.eng == LCP.EG_MIDI and "MIDI" or (tr.eng == LCP.EG_KIT and "Kit Filter" or "ENV > Filter"))
    setText("r1_crumb", "SHIFT · K1–K4")
    setText("r2_crumb", "SHIFT · K5–K8")
  else
    setText("r1_title", tr.eng == LCP.EG_MIDI and "MIDI > CC 1–4" or "FX > Sends")
    local r2nm = PAGE_NAMES[S.r2Page] or "Envelope"
    setText("r2_title", (S.r2Page == 10 or S.r2Page == 12) and ("ENV > " .. r2nm) or ("FM-1 > " .. r2nm))
    setText("r1_crumb", "K1–K4")
    setText("r2_crumb", "K5–K8")
  end
  setTextColor("r1_title", shiftOn and th.text or th.dim)
  setTextColor("r2_title", shiftOn and th.text or th.dim)

  local linked = (S.link == "linked")
  for k = 1, 8 do
    local pid = shiftOn and (k + 7) or (k - 1)
    local pr = S.params[pid]
    local colIdx = (k <= 4) and (k - 1) or (k - 5)
    local baseX = 282 + colIdx * 165 + 18
    local barMax = 129

    if not linked then
      setText("p_name" .. k, (pr and pr.avail) and pr.name or "")
      setText("p_val" .. k, S.link == "syncing" and "…" or "—")
      setTextColor("p_name" .. k, th.dim)
      setTextColor("p_val" .. k, th.faint)
      setVisible("p_bar" .. k, false)
      setVisible("p_live" .. k, false)
    elseif not pr or not pr.avail then
      setText("p_name" .. k, "—")
      setText("p_val" .. k, "")
      setTextColor("p_name" .. k, th.faint)
      setVisible("p_bar" .. k, false)
      setVisible("p_live" .. k, false)
    else
      -- Exact FM-1 knob design: light gray name, crisp bold white value (red if locked), track-ink bar
      setText("p_name" .. k, pr.name)
      setText("p_val" .. k, pr.txt)
      setTextColor("p_name" .. k, th.dim)
      setTextColor("p_val" .. k, pr.live and th.rec or th.text)

      local bar = el("p_bar" .. k)
      if bar then
        if pr.hi > pr.lo then
          local norm = math.max(0, math.min(1, (pr.val - pr.lo) / (pr.hi - pr.lo)))
          bar.visible = true
          if pr.bipolar then
            local mid = baseX + math.floor(barMax / 2)
            local ofs = math.floor((norm - 0.5) * barMax + 0.5)
            if ofs >= 0 then
              bar.frame.x = mid
              bar.frame.w = math.max(4, ofs)
            else
              bar.frame.x = mid + ofs
              bar.frame.w = math.max(4, -ofs)
            end
          else
            bar.frame.x = baseX
            bar.frame.w = math.max(4, math.floor(norm * barMax + 0.5))
          end
          bar.color = Color(tRgb[1], tRgb[2], tRgb[3], 1)
        else
          bar.visible = false
        end
      end

      local ldot = el("p_live" .. k)
      if ldot then
        if pr.live and pr.liveVal < LCP.NONE14 and pr.hi > pr.lo then
          local ln = math.max(0, math.min(1, (pr.liveVal - pr.lo) / (pr.hi - pr.lo)))
          ldot.visible = true
          ldot.frame.x = baseX + math.floor(ln * (barMax - 8) + 0.5)
        else
          ldot.visible = false
        end
      end
    end
  end

  -- 4. Quiet Footer Context Line
  if hd then
    local s0 = S.drumPage * 16 + 1
    local s1 = math.min(S.drumPatLen, s0 + 15)
    local mp = drumMaxPage() + 1
    setText("footer_status", string.format("DRUM SEQ  ·  %s  ·  Steps %d–%d (Pg %d/%d)%s",
      DRUM_NAMES[hd] or ("#" .. hd), s0, s1, S.drumPage + 1, mp,
      mp > 1 and "  ·  ◀ ▶ page" or ""))
  elseif S.footer ~= "" then
    setText("footer_status", S.footer)
  elseif S.link == "linked" then
    setText("footer_status", string.format("T%d %s  >  P%d  >  S%d",
      S.instTrack, engName, (S.pats[S.instTrack] or 0) + 1, S.sceneActive + 1))
  else
    setText("footer_status", S.link == "offline" and "FM-1 offline — reconnecting..." or "Linking with FM-1...")
  end
end

-- ---------------------------------------------------------------------------
-- TouchOSC Lifecycle Callbacks
-- ---------------------------------------------------------------------------
function init()
  resetStateTables()
  invalidateLEDs()
  S.link = "linking"
  sendHello(true)
  drawAllHardware(getMillis())
  S.padsDirty = false
  S.themeDirty = true
  S.uiDirty = true
  print("LOOM / CONTROL v0.8 initialized")
end

function update()
  local nowMs = getMillis()

  -- Expire remote drum hit flashes
  if next(S.drumFlash) ~= nil then
    local expired = false
    for d, exp in pairs(S.drumFlash) do
      if nowMs >= exp then S.drumFlash[d] = nil; expired = true end
    end
    if expired and S.padMode == "drums" then drawUpperPads(nowMs) end
  end

  -- BPM beat blink on bottom-right button (86/81): flashes ON crisply on every quarter-note beat while playing
  if S.play == 1 and S.bpmX10 >= 400 then
    local beatMs = math.floor(600000 / S.bpmX10)
    local onMs = math.min(140, math.floor(beatMs / 3))
    local phase = (nowMs - S.playStartMs) % beatMs
    local on = (phase < onMs)
    if on ~= S.playBeatOn then
      S.playBeatOn = on
      drawHardwareButtons()
    end
  end

  -- Armed Sustain blink in dashboard header (2 Hz)
  if S.susState == "armed" and (nowMs - S.susBlinkMs >= 260) then
    S.susBlinkMs = nowMs
    S.susBlinkOn = not S.susBlinkOn
    S.uiDirty = true
  end

  -- Connection handshake & keepalive watchdog
  if S.link == "linking" or S.link == "offline" then
    if nowMs - S.lastHelloMs >= 2500 then sendHello(true) end
  elseif S.link == "syncing" then
    if nowMs - S.lastRxMs >= 3000 and nowMs - S.lastHelloMs >= 3000 then sendHello(true) end
  elseif S.link == "linked" then
    if nowMs - S.lastRxMs >= 6000 then
      if S.pingSentMs == 0 then
        S.pingSentMs = nowMs
        S.pingCount = S.pingCount + 1
        sendHello(false)
      elseif nowMs - S.pingSentMs >= 2500 then
        if S.pingCount >= 2 then
          markDisconnected("FM-1 offline — reconnecting...")
        else
          S.pingSentMs = nowMs
          S.pingCount = S.pingCount + 1
          sendHello(false)
        end
      end
    end
  end

  if S.padsDirty then
    S.padsDirty = false
    drawAllHardware(nowMs)
  end
  if S.uiDirty then
    S.uiDirty = false
    S.metersDirty = false
    refreshUI()
  elseif S.metersDirty then
    S.metersDirty = false
    refreshMetersOnly()
  end
end

function onReceiveMIDI(msg, connections)
  local s = msg[1]
  if not s then return false end

  -- 1. FM-1 Inbound (Connection 2): LCP v1 SysEx (single or fragmented)
  if connections[2] then
    if s == 0xF0 then
      if msg[#msg] == 0xF7 then
        S.rxBuf = nil
        handleLCP(msg)
      else
        local buf = {}
        for i = 1, #msg do buf[i] = msg[i] end
        S.rxBuf = buf
      end
      return true
    elseif S.rxBuf ~= nil then
      if s < 0x80 or s == 0xF7 then
        local buf = S.rxBuf
        for i = 1, #msg do
          local b = msg[i]
          if #buf < 96 then buf[#buf + 1] = b end
          if b == 0xF7 then S.rxBuf = nil; handleLCP(buf); return true end
        end
        if #buf >= 96 then S.rxBuf = nil end
        return true
      elseif s < 0xF8 then
        S.rxBuf = nil
      end
    end
    return true
  end

  if s >= 0xF0 or msg[2] == nil then return false end
  local n, v = msg[2], msg[3] or 0
  local kind = s - (s % 16)
  local down = (kind == 0x90 and v > 0)
  local up   = (kind == 0x80) or (kind == 0x90 and v == 0)

  -- Local APC Sustain button (CC 64 on Keys port or Control port — Item 5)
  if kind == 0xB0 and n == 64 and (connections[3] or connections[1]) then
    if v >= 64 then handleSustainClick() end
    return true
  end

  -- 2. APC Piano Keyboard (Connection 3)
  if connections[3] then
    local tr = S.tracks[S.instTrack]
    local targetCh = tr and tr.ch or S.instTrack
    if down then
      local pitch = n
      if tr and tr.eng == LCP.EG_KIT then
        local d = n % 12
        if d == 11 then return true end
        pitch = S.kitNote0 + d
      end
      -- If Sustain was armed, first note latches Sustain ON (Item 5)
      if S.susState == "armed" then
        S.susState = "on"
        S.footer = "Sustain ON"
        S.uiDirty = true
      end
      removeSustainedMatch(targetCh, pitch)
      local prev = S.heldKeys[n]
      if prev then noteOff(prev.ch, prev.pitch) end
      S.heldKeys[n] = {ch = targetCh, pitch = pitch}
      noteOn(targetCh, pitch, v)
    elseif up then
      local prev = S.heldKeys[n]
      if prev then
        S.heldKeys[n] = nil
        if S.susState == "on" then
          S.sustainedKeys[#S.sustainedKeys + 1] = prev
        else
          noteOff(prev.ch, prev.pitch)
        end
      end
    elseif kind == 0xB0 or kind == 0xE0 or kind == 0xD0 then
      sendMIDI({kind + (targetCh - 1) % 16, n, v}, PORT_LOOM)
    end
    return true
  end

  -- 3. APC Control Surface (Connection 1)
  if not connections[1] then return false end

  -- Eight relative encoders (CC 48..55: K1-K4 top = FX > Sends, K5-K8 bottom = mirrored/ENV, Shift = LFO/Filter)
  if kind == 0xB0 and n >= 48 and n <= 55 then
    actionEncoder(n - 47, decodeDelta(v))
    return true
  end

  -- Momentary Shift modifier (Note 98)
  if n == 98 and (down or up) then
    if S.shift ~= down then
      S.shift = down
      S.uiDirty = true
    end
    return true
  end

  if down then
    -- RGB Pad Grid (Notes 0..39)
    if n >= 0 and n < 40 then
      local i = padIndex(n)
      if i >= 32 then
        local t = i - 31
        if S.shift then
          sendLCP(LCP.MUTE_SET, 0, t - 1, 0, 2) -- toggle note mute
        else
          actionSelectTrack(t)
        end
      elseif i >= 16 and i < 32 then
        -- Rows 3-4: when holding a drum pad, toggle step in 16-step sequencer (Item 4)
        if activeHeldDrum() ~= nil then
          actionDrumStepToggle(i - 16)
        end
      elseif i < 16 then
        if S.padMode == "scenes" then
          actionScenePad(S.scenePage * 16 + i, S.shift)
        else
          local d = drumIndex(i)
          if d then
            if isKitReady() then
              local kch = S.tracks[CFG.KIT_TRACK].ch
              local pitch = S.kitNote0 + d - 1
              local prev = S.heldPads[n]
              if prev then noteOff(prev.ch, prev.pitch) end
              S.heldPads[n] = {ch = kch, pitch = pitch, d = d}
              -- Push onto held-drum stack (keeps last used S.drumPage!)
              S.heldDrumStack[#S.heldDrumStack + 1] = {pad = n, d = d}
              noteOn(kch, pitch, 100)
              requestDrumSteps(d)
              S.padsDirty = true
              S.uiDirty = true
            else
              S.footer = "Drums disabled: T" .. CFG.KIT_TRACK .. " is not a kit"
              S.uiDirty = true
            end
          end
        end
      end

    -- Left (66) / Right (67): paginate drum seq if holding drum, else switch patterns (Items 2 & 4)
    elseif n == 66 then
      if activeHeldDrum() ~= nil then actionDrumSeqPage(-1) else actionPatternStep(-1) end
    elseif n == 67 then
      if activeHeldDrum() ~= nil then actionDrumSeqPage(1) else actionPatternStep(1) end

    -- Up (64) / Down (65): preset / kit step
    elseif n == 64 then
      actionPresetStep(CFG.PRESET_UP_DIR)
    elseif n == 65 then
      actionPresetStep(-CFG.PRESET_UP_DIR)

    -- Side 1 (82): Scenes / Page A-B toggle; Side 2 (83): Drums; Side 4 / REC ARM (85): arm/disarm recording
    elseif n == 82 then
      if S.padMode ~= "scenes" then actionSetMode("scenes") else actionToggleScenePage() end
    elseif n == 83 then
      actionSetMode("drums")
    elseif n == 85 then
      if S.play == 1 then
        sendLCP(LCP.RECORD_SET, 3) -- toggle live recording while playing
      else
        sendLCP(LCP.RECORD_SET, S.rec ~= 0 and 0 or 2) -- arm / disarm recording while stopped
      end

    -- Transport: Play (91), Stop All Clips (81), REC (93 = REC + PLAY shortcut!)
    elseif n == 91 then
      sendLCP(LCP.TRANSPORT_SET, S.shift and (S.play == 0 and 2 or 1) or 4)
    elseif n == 81 then
      -- Stop All Clips also clears local Sustain (Item 5)
      clearSustainedNotes()
      S.susState = "off"
      if S.shift then
        releaseAllHeld(true)
        S.drumFlash = {}
        sendLCP(LCP.PANIC)
        S.footer = "Panic"
      else
        sendLCP(LCP.TRANSPORT_SET, 0)
      end
      S.padsDirty = true
      S.uiDirty = true
    elseif n == 93 then
      -- REC shortcut: when stopped starts playing + live recording immediately; while playing punches in/out
      if S.play == 1 and S.rec ~= 0 then
        sendLCP(LCP.RECORD_SET, 0)
      else
        sendLCP(LCP.RECORD_SET, 1)
      end
    end

  elseif up and S.heldPads[n] then
    local h = S.heldPads[n]
    noteOff(h.ch, h.pitch)
    S.heldPads[n] = nil
    for idx = #S.heldDrumStack, 1, -1 do
      if S.heldDrumStack[idx].pad == n then table.remove(S.heldDrumStack, idx) end
    end
    local rem = activeHeldDrum()
    if rem then
      requestDrumSteps(rem)
    end
    S.padsDirty = true
    S.uiDirty = true
  end

  return true
end

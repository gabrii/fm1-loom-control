-- LOOM / CONTROL v0.9 (TouchOSC Lua 5.1 — restricted runtime, no pcall/bit32)
-- Hardware: Akai APC Key 25 MK2 <-> iPhone/TouchOSC <-> FM-1 (LOOM-8 v0.33 Controller Link)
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
  DELETE_HOLD_MS = 3000,      -- hold duration (ms) to arm red delete confirmation
  TRACE = false               -- log LCP frames to TouchOSC console
}

local PORT_APC  = {true, false, false}
local PORT_LOOM = {false, true, false}

-- APC soft-key LED velocities (per Akai spec 0x03..0x7F = solid ON for single-color LEDs;
-- 3 = white and 5 = red in APC RGB palette — never green!)
local BTN_OFF   = 0
local BTN_BLINK = 2
local BTN_WHITE = 3
local BTN_RED   = 5

-- APC RGB pad semantic colors
local PAD_WHITE = 3
local PAD_RED   = 5
local PAD_GREEN = 21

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
  SCENE_CLEAR = 0x16, PATTERN_CLEAR = 0x17, UI_NAV = 0x18,
  -- Replies & notifications (Firmware -> Controller)
  HELLO_REPLY = 0x40, ACK = 0x41, STATE_BOUNDARY = 0x42, TRACK_SELECTED = 0x43,
  TRACK_INFO = 0x44, PARAM_DESC = 0x45, PARAM_STATE = 0x46, SCENE_MASK = 0x47,
  SCENE_STATE = 0x48, TRANSPORT_STATE = 0x49, MUTE_STATE = 0x4A, TRACK_METERS = 0x4B,
  DRUM_HITS = 0x4C, PATTERN_STATE = 0x4E, SONG_STATE = 0x4F, DRUM_STEPS = 0x50,
  PLAYHEAD = 0x51,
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

-- Exact FM-1 page names matching app/pages.c PAGE_NAME[NPAGES] (v0.33)
local PAGE_NAMES = {
  [0] = "Arrange", [1] = "Song", [2] = "Steps", [3] = "Feel",
  [4] = "Engine", [5] = "Notes", [6] = "Output", [7] = "Sub", [8] = "Osc 2", [9] = "Mod",
  [10] = "Envelope", [11] = "Filter", [12] = "Filter env", [13] = "Kit filter",
  [14] = "Mod env 1", [15] = "Mod env 2", [16] = "Insert 1", [17] = "Insert 2",
  [18] = "Sends", [19] = "FX I", [20] = "FX II", [21] = "Throws",
  [22] = "LFO", [23] = "LFO 2", [24] = "Players", [25] = "Players 2", [26] = "Hold",
  [27] = "Weave", [28] = "Mix", [29] = "Master EQ", [30] = "Master FX",
  [31] = "Master filter", [32] = "Master out", [33] = "LFO",
  [34] = "Setup", [35] = "Voices", [36] = "Debug", [37] = "Lanes"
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

-- Verified vivid Akai APC Key 25 mk2 RGB palette (used for nearest-color matching & drum color averaging)
local APC_PAL = {
  {3, 255, 255, 255}, {4, 255, 76, 76},   {5, 255, 0, 0},     {7, 255, 135, 76},
  {8, 255, 189, 108}, {9, 255, 84, 0},    {12, 255, 255, 76}, {13, 255, 255, 0},
  {16, 136, 255, 76}, {17, 84, 255, 0},   {20, 76, 255, 76},  {21, 0, 255, 0},
  {28, 76, 255, 136}, {32, 76, 255, 183}, {33, 0, 255, 153},  {36, 76, 195, 255},
  {37, 0, 169, 255},  {40, 76, 136, 255}, {41, 0, 85, 255},   {45, 0, 0, 255},
  {48, 135, 76, 255}, {49, 84, 0, 255},   {52, 255, 76, 255}, {53, 255, 0, 255},
  {56, 255, 76, 135}, {57, 255, 0, 84},   {60, 255, 21, 0},   {96, 255, 127, 0}
}

-- Distinct vivid APC colors & RGBs for the 11 drum pads (used for drum pads & averaged multi-drum cells)
local DRUM_COLORS = {5, 9, 13, 12, 56, 37, 41, 48, 52, 21, 28}
local DRUM_RGB = {
  {255, 0, 0},     -- 1 Kick (5)
  {255, 84, 0},    -- 2 Snare (9)
  {255, 255, 0},   -- 3 Closed Hat (13)
  {255, 255, 76},  -- 4 Open Hat (12)
  {255, 76, 135},  -- 5 Clap (56)
  {0, 169, 255},   -- 6 Tom 1 (37)
  {0, 85, 255},    -- 7 Tom 2 (41)
  {135, 76, 255},  -- 8 Perc 1 (48)
  {255, 76, 255},  -- 9 Perc 2 (52)
  {0, 255, 0},     -- 10 Perc 3 (21)
  {76, 255, 136}   -- 11 Perc 4 (28)
}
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
  patUsed = {},           -- [1..8] -> 8-bit mask (bit p = pattern p filled)
  params = {},            -- [0..15]
  -- Scenes
  sceneMask = 0, sceneCount = 0,
  sceneActive = 0, sceneCued = nil,
  scenePolicy = 0, scenePage = 0,
  -- Transport & recording
  play = 0, rec = 0, rmode = 0, cin = 0, clk = 0, songOn = false, bpmX10 = 1200,
  -- Mutes
  noteMute = 0, soloMask = 0, mixMute = {}, kitNoteMute = 0, kitAudioMute = 0,
  -- Meters & drum hits (60 fps local 24 dB/s decay offloaded from FM-1)
  meters = {0, 0, 0, 0, 0, 0, 0, 0},
  meterFloor = {0, 0, 0, 0, 0, 0, 0, 0},
  meterLastMs = 0,
  drumFlash = {},
  -- Drum 16-step sequencer state (persists after release with color averaging; playhead tracks live step)
  heldDrumStack = {},     -- ordered list of held {pad, d}
  drumSeqOpen = false,    -- stays true after releasing drum pad until user clicks a track pad or leaves Drums
  drumPage = 0,           -- persists across drums; resets to 0 on pattern switch
  drumPatLen = 16,        -- active kit pattern length (1..256)
  drumMasks = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}, -- 16-bit step mask per drum sound (1..11) on S.drumPage
  drumPlayStep = -1,      -- live playing kit step (0..255), -1 when stopped
  drumFollowPlayhead = true,
  -- Pattern selector mode (toggled by SELECT button 86, rendered on Row 4)
  patMode = false,
  -- Create (green) & 3s-hold Delete (red) confirmation guard for Scenes & Patterns
  confirmAction = nil,    -- {kind="create_scene"|"delete_scene"|"create_pat"|"delete_pat", idx=0..31, trk=1..8}
  longHold = nil,         -- {pad=note, kind="scene"|"pat", idx=.., trk=.., downMs=ms, armed=bool}
  -- Hold-SOLO / Hold-MUTE modifiers
  soloHeld = false, soloUsed = false,
  muteHeld = false,
  -- Quantized discrete-option knob accumulators (1..8)
  knobAccum = {}, knobKey = {},
  -- Local latching sustain state ("off" | "armed" | "on")
  susState = "off",
  sustainedKeys = {},     -- array of {ch, pitch} held by Sustain
  -- Local APC state
  padMode = "scenes",     -- "scenes" | "drums" | "free"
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
  return math.floor((mask or 0) / POW2[bit]) % 2 == 1
end

local function flagHas(flags, bitVal)
  return math.floor((flags or 0) / bitVal) % 2 == 1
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

local function nearestApcColor(r, g, b)
  local bestC, bestD = PAD_WHITE, 1e12
  for i = 1, #APC_PAL do
    local p = APC_PAL[i]
    local dr, dg, db = r - p[2], g - p[3], b - p[4]
    local dist = dr * dr * 2 + dg * dg * 4 + db * db * 3
    if dist < bestD then bestD, bestC = dist, p[1] end
  end
  return bestC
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
  return nearestApcColor(r, g, b)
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
    S.meterFloor[t] = 0
    S.pats[t] = 0
    S.patCued[t] = nil
    S.patUsed[t] = 0
  end
  for p = 0, 15 do
    S.params[p] = {
      trk = 0, avail = false, relOnly = false, bipolar = false,
      live = false, inactive = false, lo = 0, hi = 127,
      val = 0, liveVal = LCP.NONE14, name = "—", txt = "—"
    }
  end
  for d = 1, 11 do S.drumMasks[d] = 0 end
  for k = 1, 8 do S.knobAccum[k] = 0; S.knobKey[k] = "" end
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
-- Confirmation guard helper (Create green / Delete red)
-- ---------------------------------------------------------------------------
local function disarmConfirm(silent)
  local changed = (S.confirmAction ~= nil or S.longHold ~= nil)
  S.confirmAction = nil
  S.longHold = nil
  if changed and not silent then
    S.footer = ""
    S.padsDirty = true
    S.uiDirty = true
  end
end

-- ---------------------------------------------------------------------------
-- Local Latching Sustain helpers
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
  disarmConfirm(true)
  if S.susState == "off" then
    if next(S.heldKeys) ~= nil then
      S.susState = "on"
      S.footer = "Sustain ON"
    else
      S.susState = "armed"
      S.susBlinkOn = true
      S.susBlinkMs = getMillis()
      S.footer = "Sustain ARMED"
    end
  else
    -- 1 click while armed OR sustaining immediately releases held notes and disarms
    clearSustainedNotes()
    S.susState = "off"
    S.footer = "Sustain OFF"
  end
  S.padsDirty = true
  S.uiDirty = true
end

local function releaseAllHeld(alsoSustain)
  for _, k in pairs(S.heldKeys) do noteOff(k.ch, k.pitch) end
  S.heldKeys = {}
  for _, h in pairs(S.heldPads) do noteOff(h.ch, h.pitch) end
  S.heldPads = {}
  S.heldDrumStack = {}
  S.longHold = nil
  S.soloHeld = false
  S.soloUsed = false
  S.muteHeld = false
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
-- APC Key 25 MK2 Geometry, Sequencer, Pattern Selector & Incremental LEDs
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

local function isDrumSeqVisible()
  return S.padMode == "drums" and (activeHeldDrum() ~= nil or S.drumSeqOpen)
end

local function drumMaxPage()
  local len = S.drumPatLen
  if len < 1 then len = 16 end
  return math.floor((len - 1) / 16)
end

local function isPatUsed(t, p)
  return bitTest(S.patUsed[t] or 0, p)
end

local function isNoteMuted(t) return bitTest(S.noteMute, t - 1) end
local function isSoloed(t) return bitTest(S.soloMask, t - 1) end
local function isAudioMuted(t) return (S.mixMute[t] or 0) == 1 end

local function isEffectivelyMuted(t)
  if S.soloMask ~= 0 then
    return not isSoloed(t)
  end
  return isNoteMuted(t) or isAudioMuted(t)
end

-- Determine current Left (66) / Right (67) arrow ownership
local function arrowMode()
  if S.padMode == "drums" and (activeHeldDrum() ~= nil or (S.drumSeqOpen and drumMaxPage() > 0)) then
    return "drum_page"
  elseif S.padMode == "scenes" then
    return "scene_page"
  end
  return "nav"
end

-- Compute averaged APC color across all drums sounding on stepOfs (0..15)
local function avgStepDrumColor(stepOfs)
  local count, single = 0, 0
  local sr, sg, sb = 0, 0, 0
  for d = 1, 11 do
    if bitTest(S.drumMasks[d] or 0, stepOfs) then
      count = count + 1
      single = d
      local rgb = DRUM_RGB[d]
      sr = sr + rgb[1]
      sg = sg + rgb[2]
      sb = sb + rgb[3]
    end
  end
  if count == 0 then return nil end
  if count == 1 then return DRUM_COLORS[single] end
  return nearestApcColor(sr / count, sg / count, sb / count)
end

local function drawTrackSelectorPad(t)
  local pLow = indexToPad(32 + t - 1)
  local tr = S.tracks[t]
  local col = tr and tr.apc or curTheme().apc[t]
  local isSel = (S.instTrack == t)
  local muted = isEffectivelyMuted(t)
  local m = S.meters[t] or 0
  if S.link ~= "linked" and S.link ~= "syncing" then m = 0
  elseif not CFG.SHOW_STOPPED_METERS and S.play == 0 then m = 0 end

  if muted or m <= 0 or isDrumSeqVisible() then
    local idleMode = isSel and (muted and 2 or 6) or (muted and 0 or 2)
    setPadLED(pLow, col, idleMode)
  else
    local lowMode = (m < 14) and (isSel and 5 or 2) or ((m < 28) and (isSel and 6 or 4) or 6)
    setPadLED(pLow, col, lowMode)
  end
end

local function drawPatternSelectorRow()
  local t = S.instTrack
  local tr = S.tracks[t]
  local col = tr and tr.apc or curTheme().apc[t]
  local curP = S.pats[t] or 0
  local cuedP = S.patCued[t]
  local ca = S.confirmAction
  for p = 0, 7 do
    local pad = indexToPad(24 + p)
    if S.link ~= "linked" and S.link ~= "syncing" then
      setPadLED(pad, 0, 0)
    elseif ca and ca.kind == "delete_pat" and ca.trk == t and ca.idx == p then
      setPadLED(pad, PAD_RED, 6)    -- armed delete confirmation: solid full-bright red
    elseif ca and ca.kind == "create_pat" and ca.trk == t and ca.idx == p then
      setPadLED(pad, PAD_GREEN, 6)  -- armed create confirmation: solid full-bright green
    elseif cuedP ~= nil and cuedP == p and p ~= curP then
      setPadLED(pad, col, 9)        -- queued pattern: blinking full-bright instrument color
    elseif p == curP then
      setPadLED(pad, col, 6)        -- active pattern: full-bright instrument color
    elseif isPatUsed(t, p) then
      setPadLED(pad, col, 1)        -- filled inactive: light color of current instrument
    else
      setPadLED(pad, PAD_WHITE, 0)  -- empty/unused: lightest brightness (10% dim white)
    end
  end
end

local function drawTrackColumn(t)
  if isDrumSeqVisible() then
    drawTrackSelectorPad(t)
    return
  end
  local c = t - 1
  local pHi  = indexToPad(16 + c)
  local pMid = indexToPad(24 + c)
  local tr = S.tracks[t]
  local col = tr and tr.apc or curTheme().apc[t]
  local muted = isEffectivelyMuted(t)
  local m = S.meters[t] or 0
  if S.link ~= "linked" and S.link ~= "syncing" then m = 0
  elseif not CFG.SHOW_STOPPED_METERS and S.play == 0 then m = 0 end

  drawTrackSelectorPad(t)

  -- Muted or solo-silenced tracks display solid red pads in their level meters
  if muted then
    setPadLED(pHi, PAD_RED, 2)
    if not S.patMode then setPadLED(pMid, PAD_RED, 2) end
    return
  end

  if m <= 0 then
    setPadLED(pHi, 0, 0)
    if not S.patMode then setPadLED(pMid, 0, 0) end
    return
  end

  if not S.patMode then
    if m < 46 then setPadLED(pMid, 0, 0)
    elseif m < 58 then setPadLED(pMid, col, 1)
    elseif m < 70 then setPadLED(pMid, col, 3)
    elseif m < 82 then setPadLED(pMid, col, 5)
    else setPadLED(pMid, col, 6) end
  end

  if m < 89 then setPadLED(pHi, 0, 0)
  elseif m < 100 then setPadLED(pHi, col, 2)
  elseif m < 112 then setPadLED(pHi, col, 4)
  else setPadLED(pHi, col, 6) end
end

local function drawDrumSeqRows(hd)
  local base = S.drumPage * 16
  local patLen = S.drumPatLen
  local playing = (S.play == 1 and S.drumPlayStep >= 0)
  local activeMode = playing and 2 or 6 -- 50% while playing so playhead pops at 100% (mode 6)
  for stepOfs = 0, 15 do
    local p = indexToPad(16 + stepOfs)
    local absStep = base + stepOfs
    if absStep >= patLen then
      setPadLED(p, 0, 0)
    else
      local isPH = (playing and S.drumPlayStep == absStep)
      local cellCol = nil
      if hd then
        if bitTest(S.drumMasks[hd] or 0, stepOfs) then cellCol = DRUM_COLORS[hd] or PAD_RED end
      else
        cellCol = avgStepDrumColor(stepOfs)
      end
      if cellCol then
        setPadLED(p, cellCol, isPH and 6 or activeMode)
      else
        setPadLED(p, PAD_WHITE, isPH and 6 or 0) -- dimmest white empty, full-bright white on playhead
      end
    end
  end
end

local function drawUpperPads(nowMs)
  if S.padMode == "scenes" then
    local base = S.scenePage * 16
    local ca = S.confirmAction
    for i = 0, 15 do
      local p = indexToPad(i)
      local sc = base + i
      if S.link ~= "linked" and S.link ~= "syncing" then
        setPadLED(p, 0, 0)
      elseif ca and ca.kind == "delete_scene" and ca.idx == sc then
        setPadLED(p, PAD_RED, 6)    -- armed delete confirmation: solid full-bright red
      elseif ca and ca.kind == "create_scene" and ca.idx == sc then
        setPadLED(p, PAD_GREEN, 6)  -- armed create confirmation: solid full-bright green
      elseif not bitTest(S.sceneMask, sc) then
        setPadLED(p, PAD_WHITE, 0)  -- empty/unused: lightest brightness (10% dim white)
      elseif S.sceneCued ~= nil and sc == S.sceneCued and sc ~= S.sceneActive then
        setPadLED(p, PAD_WHITE, 9)  -- queued scene: blinking full-bright white
      elseif sc == S.sceneActive then
        setPadLED(p, PAD_WHITE, 6)  -- active scene: steady full-bright white
      else
        setPadLED(p, PAD_WHITE, 2)  -- existing inactive: dim/medium white (50%)
      end
    end
  elseif S.padMode == "drums" then
    local kitOk = isKitReady()
    local hd = activeHeldDrum()
    for i = 0, 15 do
      local p = indexToPad(i)
      local d = drumIndex(i)
      if d and kitOk then
        local flash = (S.heldPads[p] ~= nil) or (S.drumFlash[d] ~= nil and S.drumFlash[d] > nowMs)
        local dMuted = bitTest(S.kitNoteMute, d - 1) or bitTest(S.kitAudioMute, d - 1)
        if flash then
          setPadLED(p, PAD_WHITE, 6)
        else
          setPadLED(p, DRUM_COLORS[d], dMuted and 1 or 5)
        end
      else
        setPadLED(p, 0, 0)
      end
    end
    if isDrumSeqVisible() then
      drawDrumSeqRows(hd)
    end
  else
    -- "free" mode: upper two rows off
    for i = 0, 15 do setPadLED(indexToPad(i), 0, 0) end
  end
end

local function drawHardwareButtons()
  -- Side soft keys (always WHITE = 3, never green — except REC ARM 85 = RED 5):
  --   82 CLIP STOP = Scenes mode
  --   83 SOLO      = Drums mode (or held for Solo)
  --   84 MUTE      = held for Mute
  --   85 REC ARM   = solid RED when armed; blinks RED in unison with STOP ALL CLIPS when playing+recording
  --   86 SELECT    = Pattern Selector mode
  setBtnLED(82, S.padMode == "scenes" and BTN_WHITE or BTN_OFF)
  setBtnLED(83, (S.padMode == "drums" or S.soloHeld) and BTN_WHITE or BTN_OFF)
  setBtnLED(84, S.muteHeld and BTN_WHITE or BTN_OFF)
  setBtnLED(86, S.patMode and BTN_WHITE or BTN_OFF)
  for n = 64, 65 do setBtnLED(n, BTN_OFF) end
  for n = 68, 71 do setBtnLED(n, BTN_OFF) end

  -- Arrows Left (66) / Right (67): blink when paginating Drum Seq or Scenes; off when free (SELECT / View)
  local am = arrowMode()
  if am == "drum_page" then
    local mp = drumMaxPage()
    setBtnLED(66, S.drumPage > 0 and BTN_BLINK or BTN_OFF)
    setBtnLED(67, S.drumPage < mp and BTN_BLINK or BTN_OFF)
  elseif am == "scene_page" then
    setBtnLED(66, S.scenePage > 0 and BTN_BLINK or BTN_OFF)
    setBtnLED(67, S.scenePage < 1 and BTN_BLINK or BTN_OFF)
  else
    setBtnLED(66, BTN_OFF)
    setBtnLED(67, BTN_OFF)
  end

  -- Play beat indicator on STOP ALL CLIPS (81) (white) & REC ARM (85) (red, blinking in unison!)
  local playLed = BTN_OFF
  if S.play == 2 then playLed = BTN_BLINK
  elseif S.play == 1 then playLed = S.playBeatOn and BTN_WHITE or BTN_OFF end
  setBtnLED(81, playLed)
  setBtnLED(91, playLed)

  local recLed = BTN_OFF
  if S.play == 1 and S.rec >= 2 then
    -- Playing + count-in/live recording: blink RED in exact unison with STOP ALL CLIPS!
    recLed = S.playBeatOn and BTN_RED or BTN_OFF
  elseif S.rec == 1 or S.rec == 2 then
    -- Armed while stopped (or waiting ext clock): solid RED
    recLed = BTN_RED
  elseif S.rec >= 3 then
    recLed = BTN_BLINK
  end
  setBtnLED(85, recLed)
  setBtnLED(93, recLed)
end

local function drawAllHardware(nowMs)
  drawUpperPads(nowMs)
  if isDrumSeqVisible() then
    for t = 1, 8 do drawTrackSelectorPad(t) end
    drawDrumSeqRows(activeHeldDrum())
  else
    for t = 1, 8 do drawTrackColumn(t) end
    if S.patMode then drawPatternSelectorRow() end
  end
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
  S.drumPlayStep = -1
  S.confirmAction = nil
  S.longHold = nil
  for t = 1, 8 do S.meters[t] = 0; S.meterFloor[t] = 0 end
  S.drumFlash = {}
  if wasLinked then releaseAllHeld(false) end
  for p = 0, 15 do S.params[p].txt = "—" end
  S.footer = reason or "FM-1 offline — reconnecting..."
  S.padsDirty = true
  S.uiDirty = true
end

-- ---------------------------------------------------------------------------
-- Drum steps fetch helper
-- ---------------------------------------------------------------------------
local function requestAllDrumSteps()
  if isKitReady() then
    sendLCP(LCP.DRUM_STEPS_GET, CFG.KIT_TRACK - 1, LCP.NONE7, S.drumPage)
  end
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
      if cmd == LCP.PRESET_STEP and st == 2 then
        S.footer = "Preset step unavailable on MIDI track"
        S.uiDirty = true
      end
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
      local pk = msg[7 + t] or 0
      S.meterFloor[t] = pk
      if pk >= (S.meters[t] or 0) then
        S.meters[t] = pk
        drawTrackColumn(t)
        S.metersDirty = true
      end
    end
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

  -- PLAYHEAD (no rev): trk, step_lo, step_hi (0x7F, 0x7F = stopped)
  if mtype == LCP.PLAYHEAD then
    if len < 10 then return end
    local trk1 = (msg[7] or 0) + 1
    if trk1 == CFG.KIT_TRACK then
      local lo, hi = msg[8] or 0x7F, msg[9] or 0x7F
      if lo == 0x7F and hi == 0x7F then
        S.drumPlayStep = -1
      else
        S.drumPlayStep = u14(lo, hi)
      end
      if isDrumSeqVisible() then
        if S.play == 1 and S.drumFollowPlayhead and S.drumPlayStep >= 0 and S.drumPatLen > 16 then
          local phPg = math.floor(S.drumPlayStep / 16)
          if phPg ~= S.drumPage and phPg <= drumMaxPage() then
            S.drumPage = phPg
            requestAllDrumSteps()
            drawHardwareButtons()
            S.uiDirty = true
          end
        end
        drawDrumSeqRows(activeHeldDrum())
      end
    end
    return
  end

  -- Remaining notifications carry `rev` at msg[7]
  S.rev = msg[7]

  -- TRACK_SELECTED: rev, ui_trk, inst_trk, dsound, [r2_page]
  if mtype == LCP.TRACK_SELECTED then
    if len < 11 then return end
    local prevInst = S.instTrack
    S.uiTrack = msg[8] + 1
    local ni = msg[9] + 1
    if ni >= 1 and ni <= 8 then S.instTrack = ni end
    S.dsound = msg[10] + 1
    if len >= 12 then S.r2Page = msg[11] end
    if S.instTrack ~= prevInst and S.confirmAction and (S.confirmAction.kind == "create_pat" or S.confirmAction.kind == "delete_pat") then
      S.confirmAction = nil
      S.longHold = nil
    end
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
      S.drumFollowPlayhead = true
    elseif wasPlay ~= 0 and S.play == 0 then
      S.playBeatOn = false
      S.drumPlayStep = -1
      if not CFG.SHOW_STOPPED_METERS then
        for t = 1, 8 do S.meters[t] = 0; S.meterFloor[t] = 0 end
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

  -- PATTERN_STATE: rev, p0..p7, c0..c7, [u0..u9 (64-bit pat-used mask)]
  if mtype == LCP.PATTERN_STATE then
    if len < 24 then return end
    local prevKitPat = S.pats[CFG.KIT_TRACK]
    for t = 1, 8 do
      S.pats[t] = msg[7 + t] or 0
      local c = msg[15 + t] or 0x7F
      S.patCued[t] = (c < 8) and c or nil
    end
    if len >= 34 then
      for t = 1, 8 do
        local m = 0
        for p = 0, 7 do
          local bit = (t - 1) * 8 + p
          local bVal = msg[24 + math.floor(bit / 7)] or 0
          if bitTest(bVal, bit % 7) then m = m + POW2[p] end
        end
        S.patUsed[t] = m
      end
    end
    if S.pats[CFG.KIT_TRACK] ~= prevKitPat then
      S.drumPage = 0
      S.drumFollowPlayhead = true
      if isDrumSeqVisible() then requestAllDrumSteps() end
    end
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- DRUM_STEPS: rev, trk, sound (0..10 or 0x7F=all 11x3B), page, len2, mask...
  if mtype == LCP.DRUM_STEPS then
    if len < 16 then return end
    local trk1, sndRaw, pg = msg[8] + 1, msg[9], msg[10]
    if trk1 == CFG.KIT_TRACK then
      S.drumPatLen = u14(msg[11], msg[12])
      if S.drumPatLen < 1 then S.drumPatLen = 16 end
      S.drumPage = pg
      if sndRaw == LCP.NONE7 then
        if len >= 46 then
          for s = 0, 10 do
            local base = 13 + s * 3
            S.drumMasks[s + 1] = (msg[base] or 0) + (msg[base + 1] or 0) * POW2[7] + ((msg[base + 2] or 0) % 4) * POW2[14]
          end
        end
      elseif sndRaw < 11 then
        S.drumMasks[sndRaw + 1] = (msg[13] or 0) + (msg[14] or 0) * POW2[7] + ((msg[15] or 0) % 4) * POW2[14]
      end
      S.padsDirty = true
      S.uiDirty = true
    end
    return
  end
end

-- ---------------------------------------------------------------------------
-- Hardware Action Dispatchers (with discrete-option knob quantization)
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

local function isNumericText(txt)
  if not txt or txt == "" then return false end
  local b = string.byte(txt, 1)
  return (b >= 48 and b <= 57) or b == 43 or b == 45 or b == 46 -- '0'..'9', '+', '-', '.'
end

local function knobTicksPerStep(pr)
  if not pr or not pr.avail then return 1 end
  local span = (pr.hi or 127) - (pr.lo or 0)
  if span <= 0 then return 4 end
  if span <= 1 then return 6 end
  if span <= 4 then return 5 end
  if span <= 10 then return 4 end
  if span <= 20 then return 3 end
  if span <= 36 and not isNumericText(pr.txt) then return 2 end
  return 1
end

local function actionSelectTrack(t)
  t = ((t - 1) % 8) + 1
  sendLCP(LCP.SELECT_TRACK, t - 1)
end

local function actionPresetStep(dir)
  disarmConfirm()
  sendLCP(LCP.PRESET_STEP, LCP.NONE7, s7(dir))
end

local function actionSetMode(m)
  disarmConfirm(true)
  if m == S.padMode then return end
  releaseDrumPads()
  S.padMode = m
  if m ~= "drums" then S.drumSeqOpen = false end
  if m == "drums" and not isKitReady() then
    S.footer = "Drums disabled: T" .. CFG.KIT_TRACK .. " is not a kit"
  else
    S.footer = ""
  end
  S.padsDirty = true
  S.uiDirty = true
end

local function actionEncoder(k, d)
  if d == 0 then return end
  disarmConfirm()
  local pid = (S.shift and flagHas(S.caps, LCP.CAP_SHIFT_PRM)) and (k + 7) or (k - 1)
  local pr = S.params[pid]
  if S.link == "linked" and pr and not pr.avail then return end

  local key = tostring(S.instTrack) .. ":" .. tostring(S.r2Page) .. ":" .. tostring(pid) .. ":" .. (pr and pr.name or "")
  if S.knobKey[k] ~= key then
    S.knobKey[k] = key
    S.knobAccum[k] = 0
  end

  local tps = knobTicksPerStep(pr)
  if tps <= 1 then
    sendLCP(LCP.PARAM_DELTA, LCP.NONE7, pid, s7(d))
    return
  end

  -- Quantize discrete / low-option parameters so turning doesn't overshoot options
  local acc = S.knobAccum[k] or 0
  if acc * d < 0 then acc = 0 end -- immediate crisp response on direction reversal
  acc = acc + d
  local steps = 0
  while acc >= tps do
    steps = steps + 1
    acc = acc - tps
  end
  while acc <= -tps do
    steps = steps - 1
    acc = acc + tps
  end
  S.knobAccum[k] = acc
  if steps ~= 0 then
    sendLCP(LCP.PARAM_DELTA, LCP.NONE7, pid, s7(steps))
  end
end

local function actionDrumSeqPage(dir)
  disarmConfirm(true)
  if not isDrumSeqVisible() then return end
  local mp = drumMaxPage()
  local np = math.max(0, math.min(mp, S.drumPage + dir))
  if np ~= S.drumPage then
    S.drumPage = np
    if S.play == 1 and S.drumPlayStep >= 0 then
      S.drumFollowPlayhead = (np == math.floor(S.drumPlayStep / 16))
    end
    requestAllDrumSteps()
    S.padsDirty = true
    S.uiDirty = true
  end
end

local function actionScenePage(dir)
  disarmConfirm(true)
  local np = math.max(0, math.min(1, S.scenePage + dir))
  if np ~= S.scenePage then
    S.scenePage = np
    sendLCP(LCP.SCENE_PAGE, np)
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
  if bitTest(S.drumMasks[hd] or 0, stepOfs) then
    S.drumMasks[hd] = S.drumMasks[hd] - POW2[stepOfs]
  else
    S.drumMasks[hd] = (S.drumMasks[hd] or 0) + POW2[stepOfs]
  end
  sendLCP(LCP.DRUM_STEP_TOGGLE, CFG.KIT_TRACK - 1, hd - 1, step % 128, math.floor(step / 128) % 128)
  S.padsDirty = true
end

local function handleScenePadDown(padNote, sc, nowMs)
  local ca = S.confirmAction
  -- 1. Confirmed CREATE on armed green empty scene
  if ca and ca.kind == "create_scene" and ca.idx == sc then
    S.confirmAction = nil
    S.longHold = nil
    sendLCP(LCP.SCENE_CREATE, sc, 1)
    S.footer = "Created Scene S" .. (sc + 1)
    S.padsDirty = true
    S.uiDirty = true
    return
  end
  -- 2. Confirmed DELETE on armed red scene
  if ca and ca.kind == "delete_scene" and ca.idx == sc then
    S.confirmAction = nil
    S.longHold = nil
    sendLCP(LCP.SCENE_CLEAR, sc)
    S.footer = "Deleted Scene S" .. (sc + 1)
    S.padsDirty = true
    S.uiDirty = true
    return
  end
  -- Any other press disarms previous confirmation
  S.confirmAction = nil
  S.longHold = nil

  local exists = bitTest(S.sceneMask, sc)
  if not exists then
    -- Empty scene: arm solid bright green confirmation
    S.confirmAction = {kind = "create_scene", idx = sc}
    S.footer = "Tap S" .. (sc + 1) .. " again to CREATE"
  else
    -- Existing scene: track hold (short release = select/cue, 3s hold = arm red delete)
    S.longHold = {pad = padNote, kind = "scene", idx = sc, downMs = nowMs, armed = false}
  end
  S.padsDirty = true
  S.uiDirty = true
end

local function handlePatternPadDown(padNote, p, nowMs)
  local t = S.instTrack
  local ca = S.confirmAction
  -- 1. Confirmed CREATE on armed green empty pattern
  if ca and ca.kind == "create_pat" and ca.trk == t and ca.idx == p then
    S.confirmAction = nil
    S.longHold = nil
    S.drumPage = 0
    S.drumFollowPlayhead = true
    sendLCP(LCP.PATTERN_SELECT, t - 1, p)
    S.footer = "Created T" .. t .. " P" .. (p + 1)
    S.padsDirty = true
    S.uiDirty = true
    return
  end
  -- 2. Confirmed DELETE on armed red pattern
  if ca and ca.kind == "delete_pat" and ca.trk == t and ca.idx == p then
    S.confirmAction = nil
    S.longHold = nil
    sendLCP(LCP.PATTERN_CLEAR, t - 1, p)
    S.footer = "Deleted T" .. t .. " P" .. (p + 1)
    S.padsDirty = true
    S.uiDirty = true
    return
  end
  -- Any other press disarms previous confirmation
  S.confirmAction = nil
  S.longHold = nil

  local filled = isPatUsed(t, p)
  local isCur = (p == (S.pats[t] or 0))
  if not filled and not isCur then
    -- Empty non-active pattern: arm solid bright green confirmation
    S.confirmAction = {kind = "create_pat", trk = t, idx = p}
    S.footer = "Tap P" .. (p + 1) .. " again to CREATE"
  else
    -- Filled (or active) pattern: track hold (short release = select/cue, 3s hold = arm red delete if filled)
    S.longHold = {pad = padNote, kind = "pat", trk = t, idx = p, downMs = nowMs, armed = false, canDelete = filled}
  end
  S.padsDirty = true
  S.uiDirty = true
end

-- ---------------------------------------------------------------------------
-- FM-1-Mimetic Pure Display Dashboard Refresh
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
    local m = (showLive and not isEffectivelyMuted(t)) and (S.meters[t] or 0) or 0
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
  elseif isDrumSeqVisible() then
    pgTitle = "Drum Seq"
  elseif S.patMode then
    pgTitle = "Patterns"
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
  if S.patMode then
    setText("hdr_mode_txt", "PAT")
    setColor("hdr_mode", th.panel2)
    setTextColor("hdr_mode_txt", th.text)
  elseif S.padMode == "drums" then
    setText("hdr_mode_txt", "DRMS")
    setColor("hdr_mode", th.panel2)
    setTextColor("hdr_mode_txt", isKitReady() and th.text or th.rec)
  elseif S.padMode == "scenes" then
    setText("hdr_mode_txt", S.scenePage == 0 and "SCNS 1" or "SCNS 2")
    setColor("hdr_mode", th.panel)
    setTextColor("hdr_mode_txt", th.dim)
  else
    setText("hdr_mode_txt", "NAV")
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
    local effMuted = isEffectivelyMuted(t)
    local ink = effMuted and th.faint or tt.rgb

    setColor("trk_row" .. t, isSel and th.panel2 or th.panel)
    setColor("trk_mbg" .. t, isSel and th.bg or th.panel2)
    setColor("trk_mbar" .. t, ink)
    setColor("trk_mfill" .. t, ink)
    setTextColor("trk_num" .. t, isSel and th.text or (effMuted and th.faint or th.dim))

    local patStr = "P" .. ((S.pats[t] or 0) + 1)
    if S.patCued[t] ~= nil and S.patCued[t] ~= S.pats[t] then
      patStr = patStr .. "→" .. (S.patCued[t] + 1)
    end
    setText("trk_pat" .. t, patStr)
    setTextColor("trk_pat" .. t, ink)

    setText("trk_name" .. t, string.sub(tt.name, 1, 12))
    setTextColor("trk_name" .. t, isSel and th.text or (effMuted and th.faint or th.dim))

    if solo then
      setText("trk_st" .. t, "SOLO")
      setTextColor("trk_st" .. t, th.text)
    elseif aMute or (S.soloMask ~= 0 and not solo) then
      setText("trk_st" .. t, "MUTE")
      setTextColor("trk_st" .. t, th.rec)
    elseif nMute then
      setText("trk_st" .. t, "mute")
      setTextColor("trk_st" .. t, th.rec)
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
    local r2nm = (S.r2Page == 12 and tr.eng == LCP.EG_KIT) and "All Sounds" or (PAGE_NAMES[S.r2Page] or "Envelope")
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
  if S.confirmAction ~= nil and S.footer ~= "" then
    setText("footer_status", S.footer)
  elseif isDrumSeqVisible() then
    local s0 = S.drumPage * 16 + 1
    local s1 = math.min(S.drumPatLen, s0 + 15)
    local mp = drumMaxPage() + 1
    local label = hd and (DRUM_NAMES[hd] or ("#" .. hd)) or "ALL DRUMS"
    setText("footer_status", string.format("DRUM SEQ  ·  %s  ·  Steps %d–%d (Pg %d/%d)%s",
      label, s0, s1, S.drumPage + 1, mp, mp > 1 and "  ·  ◀ ▶ page" or ""))
  elseif S.footer ~= "" then
    setText("footer_status", S.footer)
  elseif S.patMode then
    setText("footer_status", string.format("PATTERNS  ·  T%d P%d  ·  Hold 3s delete  ·  Tap empty create",
      S.instTrack, (S.pats[S.instTrack] or 0) + 1))
  elseif S.link == "linked" then
    local navHint = (arrowMode() == "nav") and "  ·  ◀ SEL  ▶ VIEW" or ""
    setText("footer_status", string.format("T%d %s  >  P%d  >  S%d%s",
      S.instTrack, engName, (S.pats[S.instTrack] or 0) + 1, S.sceneActive + 1, navHint))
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
  print("LOOM / CONTROL v0.9 initialized")
end

function update()
  local nowMs = getMillis()

  -- Smooth 60 fps 24 dB/s meter ballistic decay (56 scale units/s over 54 dB -> 126 steps)
  if S.meterLastMs > 0 then
    local dt = nowMs - S.meterLastMs
    if dt > 0 then
      if dt > 250 then dt = 250 end
      local dec = dt * 0.056
      for t = 1, 8 do
        local cur = S.meters[t] or 0
        local flr = S.meterFloor[t] or 0
        if cur > flr then
          local nxt = cur - dec
          if nxt <= flr then nxt = flr end
          S.meters[t] = nxt
          drawTrackColumn(t)
          S.metersDirty = true
        end
      end
    end
  end
  S.meterLastMs = nowMs

  -- Expire remote drum hit flashes
  if next(S.drumFlash) ~= nil then
    local expired = false
    for d, exp in pairs(S.drumFlash) do
      if nowMs >= exp then S.drumFlash[d] = nil; expired = true end
    end
    if expired and S.padMode == "drums" then drawUpperPads(nowMs) end
  end

  -- 3-second long hold -> arm solid RED delete confirmation for scene or pattern
  if S.longHold ~= nil and not S.longHold.armed then
    if nowMs - S.longHold.downMs >= CFG.DELETE_HOLD_MS then
      local lh = S.longHold
      lh.armed = true
      if lh.kind == "scene" then
        S.confirmAction = {kind = "delete_scene", idx = lh.idx}
        S.footer = "Tap S" .. (lh.idx + 1) .. " again to DELETE"
        S.padsDirty = true
        S.uiDirty = true
      elseif lh.kind == "pat" and lh.canDelete then
        S.confirmAction = {kind = "delete_pat", trk = lh.trk, idx = lh.idx}
        S.footer = "Tap P" .. (lh.idx + 1) .. " again to DELETE"
        S.padsDirty = true
        S.uiDirty = true
      end
    end
  end

  -- BPM beat blink: STOP ALL CLIPS (81, white) & REC ARM (85, red) blink in unison at BPM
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
          if #buf < 128 then buf[#buf + 1] = b end
          if b == 0xF7 then S.rxBuf = nil; handleLCP(buf); return true end
        end
        if #buf >= 128 then S.rxBuf = nil end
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
  local nowMs = getMillis()

  -- Local APC Sustain button (CC 64 on Keys port or Control port)
  if kind == 0xB0 and n == 64 and (connections[3] or connections[1]) then
    if v >= 64 then handleSustainClick() end
    return true
  end

  -- 2. APC Piano Keyboard (Connection 3)
  if connections[3] then
    local tr = S.tracks[S.instTrack]
    local targetCh = tr and tr.ch or S.instTrack
    if down then
      disarmConfirm()
      local pitch = n
      if tr and tr.eng == LCP.EG_KIT then
        local d = n % 12
        if d == 11 then return true end
        pitch = S.kitNote0 + d
      end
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

  -- Side 2 / SOLO (83): hold + track pad = solo track; short tap release (no track touched) = Drums mode
  if n == 83 and (down or up) then
    if down then
      disarmConfirm()
      S.soloHeld = true
      S.soloUsed = false
      S.padsDirty = true
    else
      local used = S.soloUsed
      S.soloHeld = false
      S.soloUsed = false
      if not used then
        actionSetMode(S.padMode == "drums" and "free" or "drums")
      end
      S.padsDirty = true
      S.uiDirty = true
    end
    return true
  end

  -- Side 3 / MUTE (84): hold + track pad = mute/unmute track
  if n == 84 and (down or up) then
    if down then disarmConfirm() end
    S.muteHeld = down
    S.padsDirty = true
    return true
  end

  if down then
    -- RGB Pad Grid (Notes 0..39)
    if n >= 0 and n < 40 then
      local i = padIndex(n)
      if i >= 32 then
        -- Row 5: Track selector / Hold-SOLO / Hold-MUTE
        disarmConfirm()
        local t = i - 31
        if S.soloHeld then
          S.soloUsed = true
          sendLCP(LCP.MUTE_SET, 2, t - 1, 1, 2) -- additive multi-track solo toggle
          S.footer = "Solo T" .. t
          S.uiDirty = true
        elseif S.muteHeld then
          sendLCP(LCP.MUTE_SET, 1, t - 1, 0, 3) -- Mix audio mute toggle
          S.footer = "Mute T" .. t
          S.uiDirty = true
        elseif S.shift then
          sendLCP(LCP.MUTE_SET, 0, t - 1, 0, 2) -- Note/Arrange mute toggle
        else
          -- Clicking any instrument pad switches back from Drum Sequencer to Level Meters!
          if S.drumSeqOpen then
            S.drumSeqOpen = false
            S.padsDirty = true
            S.uiDirty = true
          end
          actionSelectTrack(t)
        end
      elseif i >= 24 and i < 32 and S.patMode and not isDrumSeqVisible() then
        -- Row 4 in Pattern Selector mode: P1..P8 for active instrument
        handlePatternPadDown(n, i - 24, nowMs)
      elseif i >= 16 and i < 32 then
        -- Rows 3-4: when holding a drum pad, toggle step in 16-step sequencer
        disarmConfirm()
        if activeHeldDrum() ~= nil then
          actionDrumStepToggle(i - 16)
        end
      elseif i < 16 then
        if S.padMode == "scenes" then
          handleScenePadDown(n, S.scenePage * 16 + i, nowMs)
        elseif S.padMode == "drums" then
          disarmConfirm()
          local d = drumIndex(i)
          if d then
            if isKitReady() then
              local kch = S.tracks[CFG.KIT_TRACK].ch
              local pitch = S.kitNote0 + d - 1
              local prev = S.heldPads[n]
              if prev then noteOff(prev.ch, prev.pitch) end
              S.heldPads[n] = {ch = kch, pitch = pitch, d = d}
              S.heldDrumStack[#S.heldDrumStack + 1] = {pad = n, d = d}
              S.patMode = false
              S.drumSeqOpen = true
              noteOn(kch, pitch, 100)
              requestAllDrumSteps()
              S.padsDirty = true
              S.uiDirty = true
            else
              S.footer = "Drums disabled: T" .. CFG.KIT_TRACK .. " is not a kit"
              S.uiDirty = true
            end
          end
        else
          disarmConfirm()
        end
      end

    -- Left (66) / Right (67): paginate Drum Seq or Scenes; when free (or Shift), SELECT & Switch View!
    elseif n == 66 then
      disarmConfirm()
      local am = arrowMode()
      if S.shift then
        sendLCP(LCP.UI_NAV, am == "nav" and 3 or 0) -- Shift+Left: Home/Back when free, SELECT when paginating
      elseif am == "drum_page" then
        actionDrumSeqPage(-1)
      elseif am == "scene_page" then
        actionScenePage(-1)
      else
        sendLCP(LCP.UI_NAV, 0) -- FM-1 SELECT button
      end
    elseif n == 67 then
      disarmConfirm()
      local am = arrowMode()
      if S.shift then
        sendLCP(LCP.UI_NAV, am == "nav" and 2 or 1) -- Shift+Right: prev view when free, next view when paginating
      elseif am == "drum_page" then
        actionDrumSeqPage(1)
      elseif am == "scene_page" then
        actionScenePage(1)
      else
        sendLCP(LCP.UI_NAV, 1) -- FM-1 switch view / next item in current page
      end

    -- Up (64) / Down (65): preset / kit step
    elseif n == 64 then
      actionPresetStep(CFG.PRESET_UP_DIR)
    elseif n == 65 then
      actionPresetStep(-CFG.PRESET_UP_DIR)

    -- Side 1 / CLIP STOP (82): Scenes mode toggle (pagination is now on Left/Right arrows, NOT double-tap!)
    elseif n == 82 then
      actionSetMode(S.padMode == "scenes" and "free" or "scenes")

    -- Side 4 / REC ARM (85): arm / disarm recording
    elseif n == 85 then
      disarmConfirm()
      if S.play == 1 then
        sendLCP(LCP.RECORD_SET, 3)
      else
        sendLCP(LCP.RECORD_SET, S.rec ~= 0 and 0 or 2)
      end

    -- Side 5 / SELECT (86): toggle Pattern Selector on Row 4
    elseif n == 86 then
      disarmConfirm(true)
      S.patMode = not S.patMode
      if S.patMode then S.drumSeqOpen = false end
      S.footer = ""
      S.padsDirty = true
      S.uiDirty = true

    -- Transport: Play (91), Stop All Clips (81), REC (93 = REC + PLAY shortcut!)
    elseif n == 91 then
      disarmConfirm()
      sendLCP(LCP.TRANSPORT_SET, S.shift and (S.play == 0 and 2 or 1) or 4)
    elseif n == 81 then
      disarmConfirm()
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
      disarmConfirm()
      if S.play == 1 and S.rec ~= 0 then
        sendLCP(LCP.RECORD_SET, 0)
      else
        sendLCP(LCP.RECORD_SET, 1)
      end
    end

  elseif up then
    -- Release of a held Scene or Pattern pad (short tap selects/cues; 3s hold stays armed red for delete!)
    if S.longHold ~= nil and S.longHold.pad == n then
      local lh = S.longHold
      S.longHold = nil
      if not lh.armed then
        if lh.kind == "scene" then
          sendLCP(LCP.SCENE_SELECT, lh.idx, 0)
          S.footer = ""
        elseif lh.kind == "pat" then
          S.drumPage = 0
          S.drumFollowPlayhead = true
          sendLCP(LCP.PATTERN_SELECT, lh.trk - 1, lh.idx)
          S.footer = "T" .. lh.trk .. " · Pattern P" .. (lh.idx + 1)
        end
        S.padsDirty = true
        S.uiDirty = true
      end
    end

    -- Release of a held Drum pad: sequencer REMAINS open showing averaged all-drums view!
    if S.heldPads[n] then
      local h = S.heldPads[n]
      noteOff(h.ch, h.pitch)
      S.heldPads[n] = nil
      for idx = #S.heldDrumStack, 1, -1 do
        if S.heldDrumStack[idx].pad == n then table.remove(S.heldDrumStack, idx) end
      end
      S.padsDirty = true
      S.uiDirty = true
    end
  end

  return true
end

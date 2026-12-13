-- LOOM / CONTROL v0.7 (TouchOSC Lua 5.1 — restricted runtime, no pcall/bit32)
-- Hardware: Akai APC Key 25 MK2 <-> iPhone/TouchOSC <-> FM-1 (LOOM-8 v0.30 Controller Link)
-- MIDI connections:
--   1: APC Key 25 mk2 Control (Send & Receive)
--   2: FM-1 Bluetooth MIDI    (Send & Receive)
--   3: APC Key 25 mk2 Keys    (Receive)

local CFG = {
  COMPAT_MODE = "linked",     -- "linked" (LCP v1 SysEx) or "stock" (ordinary MIDI v0.30)
  ENCODER_FORMAT = "signed",  -- "signed" (1..63 / 127..65) or "offset" (64 +/- d)
  SENSITIVITY = 1,            -- 1 (fine) or 2 (fast)
  KIT_TRACK = 1,              -- default drum pad target track (1..8; T1 by default)
  SHOW_STOPPED_METERS = true, -- show live audition audio meters even while stopped
  METER_CLIP_RED = false,     -- false: pure track hue; true: red top segment near clip
  PRESET_UP_DIR = -1,         -- APC Up arrow direction (-1 = previous, +1 = next)
  METER_MS = 67,              -- requested FM-1 meter cadence (~15 Hz)
  TRACE = false               -- log LCP frames & actions to TouchOSC console
}

local PORT_APC  = {true, false, false}
local PORT_LOOM = {false, true, false}

-- LCP v1 wire constants (must match app/controller.h & docs/LCP-v1.md)
local LCP = {
  H0 = 0x7D, H1 = 0x4C, H2 = 0x43, VER = 0x01,
  CAP_STATE = 1, CAP_METERS = 2, CAP_DRUM_HITS = 4,
  CAP_AUTO_SNAP = 8, CAP_PATSONG = 16, CAP_SHIFT_PRM = 32,
  -- Commands (Controller -> Firmware)
  HELLO = 0x01, GET_STATE = 0x02, SELECT_TRACK = 0x03, PRESET_STEP = 0x04,
  PARAM_DELTA = 0x07, PARAM_SET = 0x08, SCENE_SELECT = 0x09, SCENE_CREATE = 0x0A,
  SCENE_PAGE = 0x0B, TRANSPORT_SET = 0x0C, RECORD_SET = 0x0D, PANIC = 0x0E,
  TEMPO_SET = 0x0F, MUTE_SET = 0x10, BYE = 0x13,
  -- Replies & notifications (Firmware -> Controller)
  HELLO_REPLY = 0x40, ACK = 0x41, STATE_BOUNDARY = 0x42, TRACK_SELECTED = 0x43,
  TRACK_INFO = 0x44, PARAM_DESC = 0x45, PARAM_STATE = 0x46, SCENE_MASK = 0x47,
  SCENE_STATE = 0x48, TRANSPORT_STATE = 0x49, MUTE_STATE = 0x4A, TRACK_METERS = 0x4B,
  DRUM_HITS = 0x4C, PATTERN_STATE = 0x4E, SONG_STATE = 0x4F,
  -- Param flags
  PF_AVAIL = 1, PF_REL_ONLY = 2, PF_BIPOLAR = 4, PF_LIVE = 8, PF_INACTIVE = 16,
  -- Preset kinds
  PK_FACTORY = 1, PK_USER = 2, PK_FKIT = 3, PK_UKIT = 4, PK_EDITED = 8,
  -- Sentinels & engines
  NONE7 = 0x7F, NONE14 = 0x3FFF, EG_KIT = 8, EG_MIDI = 9
}

local ENG_NAMES = {
  [0] = "KNIT", [1] = "RAYON", [2] = "JACQUARD", [3] = "BELLOWS", [4] = "CANE",
  [5] = "VOILE", [6] = "SAMPLE", [7] = "SLICE", [8] = "KIT", [9] = "MIDI",
  [10] = "ACID", [11] = "TULLE", [12] = "LACE", [13] = "TARTAN", [14] = "MULTI"
}

local AUX_NAMES = {
  [8] = "COND", [9] = "THROW", [10] = "FX I", [11] = "FX II", [12] = "WEAVE", [13] = "MOD"
}

local ERR_NAMES = {
  [0] = "OK", [1] = "RANGE", [2] = "UNSUP", [3] = "STATE", [4] = "EMPTY", [5] = "FORMAT"
}

local REC_LABELS = {
  [0] = "REC", [1] = "ARM", [2] = "CNT", [3] = "LIVE", [4] = "REC"
}

local RMODE_NAMES = { [0] = "AUTO", [1] = "REPL", [2] = "EXTD", [3] = "OVDB" }

-- Verified APC Key 25 MK2 colors for default FM-1 b/w theme (from v0.6.1 hardware testing)
local BW_APC = {52, 90, 109, 91, 96, 89, 116, 8}
local BW_RGB = {
  {1.00, 0.36, 0.67}, {0.16, 0.80, 0.75}, {0.96, 0.78, 0.24}, {0.41, 0.60, 1.00},
  {1.00, 0.53, 0.25}, {0.43, 0.85, 0.43}, {0.70, 0.53, 1.00}, {0.84, 0.69, 0.53}
}

-- Curated APC Key 25 MK2 RGB velocity palette for non-default FM-1 themes (tape deck / blueprint)
local APC_PAL = {
  {5,  255, 0,   0},   {8,  214, 176, 136}, {9,  255, 84,  0},   {13, 255, 255, 0},
  {21, 0,   255, 0},   {33, 0,   255, 160}, {37, 0,   169, 255}, {45, 0,   0,   255},
  {49, 120, 0,   255}, {52, 255, 64,  170}, {53, 255, 0,   255}, {57, 255, 0,   90},
  {89, 110, 220, 110}, {90, 40,  210, 195}, {91, 104, 152, 255}, {96, 255, 136, 64},
  {109,244, 200, 60},  {116,178, 136, 255}
}

local DRUM_COLORS = {5, 9, 13, 13, 9, 41, 41, 49, 49, 53, 53}
local DRUM_NAMES = {
  "Kick", "Snare", "Closed Hat", "Open Hat", "Clap",
  "Tom 1", "Tom 2", "Perc 1", "Perc 2", "Perc 3", "Perc 4"
}

-- Stock v0.30 fallback encoder mapping (active track: level, fx1, fx2, pan, A, D, S=N/A, R)
local STOCK_CC = {7, 91, 93, 10, 73, 75, nil, 72}
local STOCK_NAMES = {"LEVEL", "FX I", "FX II", "PAN", "ATTACK", "DECAY", "SUSTAIN", "RELEASE"}

-- UI theme palette (matches LOOM-Control-v061 dark slate aesthetic)
local COL = {
  bg       = {0.067, 0.090, 0.110},
  card     = {0.102, 0.133, 0.161},
  cardSel  = {0.145, 0.192, 0.235},
  btn      = {0.149, 0.184, 0.220},
  btnOff   = {0.090, 0.110, 0.130},
  trough   = {0.055, 0.075, 0.094},
  teal     = {0.240, 0.720, 0.650},
  green    = {0.230, 0.720, 0.420},
  amber    = {0.930, 0.670, 0.220},
  coral    = {0.920, 0.340, 0.320},
  cyan     = {0.280, 0.740, 0.880},
  yellow   = {0.930, 0.800, 0.260},
  text     = {0.930, 0.955, 0.970},
  muted    = {0.580, 0.640, 0.700},
  dim      = {0.360, 0.410, 0.460}
}

-- Controller & synchronized FM-1 state (single table keeps Lua 5.1 local count tiny)
local S = {
  link = "linking",       -- "linking" | "syncing" | "linked" | "offline" | "stock"
  fwMaj = 0, fwMin = 0,
  caps = 0,
  kitNote0 = 36,
  projGen = -1, projSlot = 127,
  rev = 0,
  reqId = 0,
  inSnap = false,
  -- Timers (ms)
  lastRxMs = 0,
  lastHelloMs = -10000,
  pingSentMs = 0,
  pingCount = 0,
  rxCount = 0,
  errCount = 0,
  lastErr = "",
  -- Track & instrument state (1-based Lua indices 1..8)
  uiTrack = 1,            -- 1..8 instruments, 9..14 aux (wire 0..13 + 1)
  instTrack = 1,          -- 1..8 confirmed playable instrument
  dsound = 1,
  tracks = {},            -- [1..8] = {ch, midiOut, eng, kslot, rgb, apc, pkind, pid, name}
  -- Active instrument parameters (0-based PID 0..15)
  params = {},            -- [0..15] = {trk, avail, relOnly, bipolar, live, inactive, lo, hi, val, liveVal, name, txt, turn}
  -- Scenes
  sceneMask = 0,          -- 32-bit unsigned integer in Lua double (exact up to 2^53)
  sceneCount = 0,
  sceneActive = 0,        -- 0..31
  sceneCued = nil,        -- 0..31 or nil
  scenePolicy = 0,        -- 0=bar, 1=T1 end
  scenePage = 0,          -- 0 (1-16) or 1 (17-32)
  -- Transport & recording
  play = 0,               -- 0=stop, 1=play, 2=wait_clk
  rec = 0,                -- 0=off, 1=step_arm, 2=countin/wait, 3=live, 4=latched
  rmode = 0,
  cin = 0,
  clk = 0,
  songOn = false,
  bpmX10 = 1200,
  -- Mutes
  noteMute = 0,           -- bit (t-1)
  soloMask = 0,           -- bit (t-1)
  mixMute = {},           -- [1..8] = 0(on), 1(mute), 2(wet)
  kitNoteMute = 0,        -- 11-bit
  kitAudioMute = 0,       -- 11-bit
  -- Meters & drum hits
  meters = {0, 0, 0, 0, 0, 0, 0, 0},
  meterSeq = 0,
  drumFlash = {},         -- [1..11] = expireMs
  -- Local APC & UI state
  padMode = "scenes",     -- "scenes" | "drums"
  shift = false,          -- physical APC Shift held
  uiShift = false,        -- touch Shift layer toggle
  cfgOpen = false,        -- Settings & Diagnostics overlay
  heldPads = {},          -- [padNote] = {ch, pitch, d}
  heldKeys = {},          -- [keyNote] = {ch, pitch}
  stockVals = {},         -- [ch*128+cc] = val (stock mode only)
  -- Incremental LED & UI dirty tracking
  ledCache = {},          -- [0..39] = mode*256 + color
  btnCache = {},          -- [note] = val
  rxBuf = nil,            -- optional multi-chunk SysEx reassembly buffer
  uiDirty = true,
  metersDirty = false,
  padsDirty = true,
  lastAction = "Linking with FM-1 (LCP v1)..."
}

local NODES = {}
local CFG_NODES = {
  "cfg_bg", "cfg_title", "cfg_close", "cfg_close_cap",
  "cfg_mode", "cfg_mode_cap", "cfg_enc", "cfg_enc_cap",
  "cfg_sens", "cfg_sens_cap", "cfg_kit", "cfg_kit_cap",
  "cfg_smet", "cfg_smet_cap", "cfg_trace", "cfg_trace_cap",
  "cfg_ports", "cfg_diag"
}

-- ---------------------------------------------------------------------------
-- Pure Lua 5.1 bit & encoding helpers (no bit32, no Lua 5.3 operators)
-- ---------------------------------------------------------------------------
local POW2 = {}
for i = 0, 32 do POW2[i] = 2 ^ i end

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
    if c and c >= 32 and c <= 126 then
      chars[i] = string.char(c)
    else
      chars[i] = " "
    end
  end
  return table.concat(chars), pos + 1 + len
end

local function logMsg(s)
  if CFG.TRACE then print("[LOOM] " .. s) end
end

local function rgbToApc(r7, g7, b7, trkIdx)
  local r, g, b = r7 * 2, g7 * 2, b7 * 2
  -- Preserve user-tested b/w theme APC colors when reported color matches default b/w palette
  local br = BW_RGB[trkIdx]
  if br then
    local dr = r - br[1] * 255
    local dg = g - br[2] * 255
    local db = b - br[3] * 255
    if dr * dr + dg * dg + db * db < 900 then
      return BW_APC[trkIdx]
    end
  end
  local bestC, bestD = BW_APC[trkIdx] or 3, 1e12
  for i = 1, #APC_PAL do
    local p = APC_PAL[i]
    local dr, dg, db = r - p[2], g - p[3], b - p[4]
    local dist = dr * dr + dg * dg + db * db
    if dist < bestD then
      bestD = dist
      bestC = p[1]
    end
  end
  return bestC
end

-- ---------------------------------------------------------------------------
-- Initialization of default state tables
-- ---------------------------------------------------------------------------
local function resetStateTables()
  for t = 1, 8 do
    S.tracks[t] = {
      ch = t, midiOut = 1, eng = (t == 1 and LCP.EG_KIT or 0),
      kslot = (t == 1 and 0 or 127),
      rgb = {BW_RGB[t][1], BW_RGB[t][2], BW_RGB[t][3]},
      apc = BW_APC[t],
      pkind = 0, pid = LCP.NONE14,
      name = (t == 1 and "kit" or ("T" .. t))
    }
    S.mixMute[t] = 0
    S.meters[t] = 0
  end
  for p = 0, 15 do
    S.params[p] = {
      trk = 0, avail = false, relOnly = false, bipolar = false,
      live = false, inactive = false, lo = 0, hi = 127,
      val = 0, liveVal = LCP.NONE14, name = "—", txt = "—", turn = nil
    }
  end
end

-- ---------------------------------------------------------------------------
-- TouchOSC UI node helpers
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
  if n and n.values.text ~= value then
    n.values.text = value
  end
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
  if n and n.visible ~= vis then
    n.visible = vis
  end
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
    local b = select(i, ...)
    msg[#msg + 1] = math.floor(b) % 128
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
  logMsg("TX HELLO autoSnap=" .. tostring(autoSnap))
end

local function noteOn(ch, pitch, vel)
  sendMIDI({0x90 + (ch - 1) % 16, pitch % 128, vel % 128}, PORT_LOOM)
end

local function noteOff(ch, pitch)
  sendMIDI({0x80 + (ch - 1) % 16, pitch % 128, 0}, PORT_LOOM)
end

local function sendCC(ch, ccNum, val)
  sendMIDI({0xB0 + (ch - 1) % 16, ccNum % 128, val % 128}, PORT_LOOM)
end

local function releaseAllHeld()
  for _, k in pairs(S.heldKeys) do
    noteOff(k.ch, k.pitch)
  end
  S.heldKeys = {}
  for _, h in pairs(S.heldPads) do
    noteOff(h.ch, h.pitch)
  end
  S.heldPads = {}
end

local function releaseDrumPads()
  for _, h in pairs(S.heldPads) do
    noteOff(h.ch, h.pitch)
  end
  S.heldPads = {}
end

-- ---------------------------------------------------------------------------
-- APC Key 25 MK2 Geometry & Incremental LED Renderer
-- ---------------------------------------------------------------------------
local function padIndex(p)
  return (4 - math.floor(p / 8)) * 8 + (p % 8)
end

local function indexToPad(i)
  return (4 - math.floor(i / 8)) * 8 + (i % 8)
end

local function drumIndex(i)
  local r, c = math.floor(i / 8), i % 8
  local d = r * 6 + c + 1
  if r < 2 and c < 6 and d <= 11 then return d end
  return nil
end

local function drumPad(d)
  return 32 - math.floor((d - 1) / 6) * 8 + ((d - 1) % 6)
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
  if S.link == "stock" then return true end
  local kt = S.tracks[CFG.KIT_TRACK]
  return kt ~= nil and kt.eng == LCP.EG_KIT
end

local function isNoteMuted(t)
  return bitTest(S.noteMute, t - 1)
end

local function isSoloed(t)
  return bitTest(S.soloMask, t - 1)
end

local function isAudioMuted(t)
  return (S.mixMute[t] or 0) == 1
end

local function drawTrackColumn(t)
  local c = t - 1
  local pHi  = indexToPad(16 + c)
  local pMid = indexToPad(24 + c)
  local pLow = indexToPad(32 + c)
  local tr = S.tracks[t]
  local col = tr and tr.apc or BW_APC[t]
  local isSel = (S.instTrack == t)
  local muted = isNoteMuted(t) or isAudioMuted(t)
  local m = S.meters[t] or 0
  if S.link ~= "linked" and S.link ~= "syncing" then
    m = 0
  elseif not CFG.SHOW_STOPPED_METERS and S.play == 0 then
    m = 0
  end

  if m <= 0 then
    -- Idle selector state: upper two meter pads off, bottom pad shows track color + selection/mute
    setPadLED(pHi, 0, 0)
    setPadLED(pMid, 0, 0)
    local idleMode = isSel and (muted and 4 or 6) or (muted and 0 or 2)
    setPadLED(pLow, col, idleMode)
    return
  end

  -- Active 3-segment post-fader audio meter (logarithmic 1..127 = -48..+6 dB)
  local lowMode
  if m < 14 then lowMode = isSel and 5 or 2
  elseif m < 28 then lowMode = isSel and 6 or 4
  else lowMode = 6 end
  setPadLED(pLow, col, lowMode)

  if m < 46 then
    setPadLED(pMid, 0, 0)
  elseif m < 58 then
    setPadLED(pMid, col, 1)
  elseif m < 70 then
    setPadLED(pMid, col, 3)
  elseif m < 82 then
    setPadLED(pMid, col, 5)
  else
    setPadLED(pMid, col, 6)
  end

  if m < 89 then
    setPadLED(pHi, 0, 0)
  elseif m < 100 then
    setPadLED(pHi, col, 2)
  elseif m < 112 then
    setPadLED(pHi, col, 4)
  elseif m >= 120 and CFG.METER_CLIP_RED then
    setPadLED(pHi, 5, 6)
  else
    setPadLED(pHi, col, 6)
  end
end

local function drawUpperPads(nowMs)
  if S.padMode == "scenes" then
    local base = S.scenePage * 16
    for i = 0, 15 do
      local p = indexToPad(i)
      local sc = base + i
      if S.link == "stock" then
        setPadLED(p, 3, (sc == S.sceneActive) and 6 or 1)
      elseif S.link ~= "linked" and S.link ~= "syncing" then
        setPadLED(p, 0, 0)
      else
        local exists = bitTest(S.sceneMask, sc)
        if not exists then
          setPadLED(p, 0, 0)
        elseif S.sceneCued ~= nil and sc == S.sceneCued and sc ~= S.sceneActive then
          -- Pulsing white (APC hardware 1/4-note LFO channel 0x99)
          setPadLED(p, 3, 9)
        elseif sc == S.sceneActive then
          -- Steady bright white
          setPadLED(p, 3, 6)
        else
          -- Existing inactive: dim neutral gray/white
          setPadLED(p, 3, 1)
        end
      end
    end
  else
    -- Drum mode: 11 pads across 6 columns targeting KIT_TRACK
    local kitOk = isKitReady()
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
  end
end

local function drawHardwareButtons()
  -- Side button 1 (82): Scenes (solid = Page A, blink = Page B)
  if S.padMode == "scenes" then
    setBtnLED(82, S.scenePage == 1 and 2 or 1)
  else
    setBtnLED(82, 0)
  end
  -- Side button 2 (83): Drums
  setBtnLED(83, S.padMode == "drums" and 1 or 0)
  -- Side buttons 3..5 (84..86) & freed bank buttons (68..71): off in linked mode
  for n = 84, 86 do setBtnLED(n, 0) end
  for n = 68, 71 do setBtnLED(n, 0) end
  -- Play (91): solid green playing, blink waiting for ext clock, off stopped
  setBtnLED(91, S.play == 1 and 1 or (S.play == 2 and 2 or 0))
  -- Record (93): solid red live/latched, blink step-armed or count-in/wait, off idle
  local recLed = 0
  if S.rec == 3 or S.rec == 4 then recLed = 1
  elseif S.rec == 1 or S.rec == 2 then recLed = 2 end
  setBtnLED(93, recLed)
end

local function drawAllHardware(nowMs)
  drawUpperPads(nowMs)
  for t = 1, 8 do drawTrackColumn(t) end
  drawHardwareButtons()
end

-- ---------------------------------------------------------------------------
-- Disconnect / stale state cleanup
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
  if wasLinked then
    releaseAllHeld()
  end
  for p = 0, 15 do
    S.params[p].txt = "—"
    S.params[p].turn = nil
  end
  S.lastAction = reason or "FM-1 offline — waiting to reconnect..."
  S.padsDirty = true
  S.uiDirty = true
end

-- ---------------------------------------------------------------------------
-- LCP v1 Inbound Message Decoder (Firmware -> Controller)
-- ---------------------------------------------------------------------------
local function handleLCP(msg)
  local len = #msg
  if len < 8 then return end
  if msg[1] ~= 0xF0 or msg[2] ~= LCP.H0 or msg[3] ~= LCP.H1 or msg[4] ~= LCP.H2 then
    return
  end
  if msg[5] ~= LCP.VER then return end
  local mtype = msg[6]
  local nowMs = getMillis()
  S.lastRxMs = nowMs
  S.pingSentMs = 0
  S.pingCount = 0
  S.rxCount = S.rxCount + 1

  -- HELLO_REPLY: req, ver, fw_maj, fw_min, caps_lo, caps_hi, ntrk, nscene, kit0, gen, slot, rev
  if mtype == LCP.HELLO_REPLY then
    if len < 19 then return end
    S.fwMaj = msg[9]
    S.fwMin = msg[10]
    S.caps = u14(msg[11], msg[12])
    S.kitNote0 = msg[15]
    local gen, slot, rev = msg[16], msg[17], msg[18]
    logMsg("RX HELLO_REPLY fw=" .. S.fwMaj .. "." .. S.fwMin .. " caps=" .. S.caps .. " gen=" .. gen .. " rev=" .. rev)
    if S.link ~= "linked" then
      S.projGen = gen
      S.projSlot = slot
      S.rev = rev
      S.link = "syncing"
      S.lastAction = "Connected to FM-1 v" .. S.fwMaj .. "." .. S.fwMin .. " — syncing..."
      S.uiDirty = true
    elseif gen ~= S.projGen or slot ~= S.projSlot or rev ~= S.rev then
      -- Missed state deltas or project changed while quiet: request fresh snapshot
      S.projGen = gen
      S.projSlot = slot
      S.link = "syncing"
      sendLCP(LCP.GET_STATE, 0x7F)
      S.lastAction = "State revision changed — resyncing..."
      S.uiDirty = true
    end
    return
  end

  -- ACK: req, cmd, status, rev
  if mtype == LCP.ACK then
    if len < 11 then return end
    local cmd, st, rev = msg[8], msg[9], msg[10]
    S.rev = rev
    if st ~= 0 then
      S.errCount = S.errCount + 1
      local ename = ERR_NAMES[st] or tostring(st)
      S.lastErr = "CMD " .. cmd .. " -> " .. ename
      if cmd == LCP.SCENE_SELECT and st == 4 then
        S.lastAction = "Empty scene (hold Shift + pad to create)"
      elseif cmd == LCP.PRESET_STEP and st == 2 then
        S.lastAction = "Preset step unavailable on MIDI track"
      elseif cmd == LCP.PARAM_DELTA and st == 2 then
        S.lastAction = "Parameter unavailable on this engine"
      else
        S.lastAction = "FM-1: " .. ename
      end
      S.uiDirty = true
    end
    return
  end

  -- STATE_BOUNDARY: kind(0=begin,1=end), req, gen, slot, rev
  if mtype == LCP.STATE_BOUNDARY then
    if len < 12 then return end
    local kind, gen, slot, rev = msg[7], msg[9], msg[10], msg[11]
    S.projGen = gen
    S.projSlot = slot
    S.rev = rev
    if kind == 0 then
      S.inSnap = true
      S.link = "syncing"
      for p = 0, 15 do S.params[p].turn = nil end
    else
      S.inSnap = false
      S.link = "linked"
      S.lastAction = "Linked  ·  FM-1 v" .. S.fwMaj .. "." .. S.fwMin .. "  ·  Project synced"
      invalidateLEDs()
      S.uiDirty = true
    end
    return
  end

  -- TRACK_METERS (no rev): seq7, p0..p7
  if mtype == LCP.TRACK_METERS then
    if len < 16 then return end
    S.meterSeq = msg[7]
    for t = 1, 8 do
      S.meters[t] = msg[7 + t] or 0
      drawTrackColumn(t)
    end
    S.metersDirty = true
    return
  end

  -- DRUM_HITS (no rev): trk, mask_lo, mask_hi
  if mtype == LCP.DRUM_HITS then
    if len < 10 then return end
    local trk1 = (msg[7] or 0) + 1
    if trk1 == CFG.KIT_TRACK then
      local mask = u14(msg[8], msg[9])
      for d = 1, 11 do
        if bitTest(mask, d - 1) then
          S.drumFlash[d] = nowMs + 95
        end
      end
      if S.padMode == "drums" then
        drawUpperPads(nowMs)
      end
    end
    return
  end

  -- All remaining notifications begin with `rev` at msg[7]
  S.rev = msg[7]

  -- TRACK_SELECTED: rev, ui_trk, inst_trk, dsound
  if mtype == LCP.TRACK_SELECTED then
    if len < 11 then return end
    local newUi = msg[8] + 1
    local newInst = msg[9] + 1
    if newInst < 1 or newInst > 8 then newInst = 1 end
    local changedInst = (newInst ~= S.instTrack)
    S.uiTrack = newUi
    S.instTrack = newInst
    S.dsound = msg[10] + 1
    if changedInst then
      for p = 0, 15 do S.params[p].turn = nil end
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
      ch = msg[9] + 1,
      midiOut = msg[10],
      eng = msg[11],
      kslot = msg[12],
      rgb = {r7 / 127, g7 / 127, b7 / 127},
      apc = rgbToApc(r7, g7, b7, t),
      pkind = msg[16],
      pid = u14(msg[17], msg[18]),
      name = (nm ~= "" and nm or (ENG_NAMES[msg[11]] or ("T" .. t)))
    }
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- PARAM_DESC: rev, trk, pid, pflags, lo2, hi2, val2, name_str, txt_str
  if mtype == LCP.PARAM_DESC then
    if len < 18 then return end
    local trk1 = msg[8] + 1
    local pid = msg[9]
    if pid < 0 or pid > 15 then return end
    if trk1 ~= S.instTrack and not S.inSnap then return end
    local fl = msg[10]
    local lo = u14(msg[11], msg[12])
    local hi = u14(msg[13], msg[14])
    local val = u14(msg[15], msg[16])
    local name, pos = readStr(msg, 17)
    local txt = readStr(msg, pos)
    S.params[pid] = {
      trk = trk1,
      avail = flagHas(fl, LCP.PF_AVAIL),
      relOnly = flagHas(fl, LCP.PF_REL_ONLY),
      bipolar = flagHas(fl, LCP.PF_BIPOLAR),
      live = flagHas(fl, LCP.PF_LIVE),
      inactive = flagHas(fl, LCP.PF_INACTIVE),
      lo = lo, hi = hi, val = val, liveVal = LCP.NONE14,
      name = name, txt = txt, turn = nil
    }
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- PARAM_STATE: rev, trk, pid, pflags, val2, live2, txt_str
  if mtype == LCP.PARAM_STATE then
    if len < 16 then return end
    local trk1 = msg[8] + 1
    local pid = msg[9]
    if pid < 0 or pid > 15 then return end
    if trk1 ~= S.instTrack then return end
    local fl = msg[10]
    local val = u14(msg[11], msg[12])
    local liveVal = u14(msg[13], msg[14])
    local txt = readStr(msg, 15)
    local pr = S.params[pid]
    pr.trk = trk1
    pr.avail = flagHas(fl, LCP.PF_AVAIL)
    pr.relOnly = flagHas(fl, LCP.PF_REL_ONLY)
    pr.bipolar = flagHas(fl, LCP.PF_BIPOLAR)
    pr.live = flagHas(fl, LCP.PF_LIVE)
    pr.inactive = flagHas(fl, LCP.PF_INACTIVE)
    pr.val = val
    pr.liveVal = liveVal
    pr.txt = txt
    pr.turn = nil
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- SCENE_MASK: rev, m0..m4 (5x7-bit LSB first)
  if mtype == LCP.SCENE_MASK then
    if len < 13 then return end
    local m = msg[8]
      + msg[9] * POW2[7]
      + msg[10] * POW2[14]
      + msg[11] * POW2[21]
      + (msg[12] % 16) * POW2[28]
    S.sceneMask = m
    local cnt = 0
    for s = 0, 31 do
      if bitTest(m, s) then cnt = cnt + 1 end
    end
    S.sceneCount = cnt
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- SCENE_STATE: rev, active, cued(0x7F=none), policy, page
  if mtype == LCP.SCENE_STATE then
    if len < 12 then return end
    S.sceneActive = msg[8]
    S.sceneCued = (msg[9] < 32) and msg[9] or nil
    S.scenePolicy = msg[10]
    S.scenePage = msg[11] % 2
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- TRANSPORT_STATE: rev, play, rec, rmode, cin, clk, song_on, bpm_lo, bpm_hi
  if mtype == LCP.TRANSPORT_STATE then
    if len < 16 then return end
    local wasPlay = S.play
    S.play = msg[8]
    S.rec = msg[9]
    S.rmode = msg[10]
    S.cin = msg[11]
    S.clk = msg[12]
    S.songOn = (msg[13] ~= 0)
    S.bpmX10 = u14(msg[14], msg[15])
    if wasPlay ~= 0 and S.play == 0 and not CFG.SHOW_STOPPED_METERS then
      for t = 1, 8 do S.meters[t] = 0 end
      S.metersDirty = true
    end
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end

  -- MUTE_STATE: rev, nlo, nhi, slo, shi, mx0, mx1, mx2, kmlo, kmhi, kxlo, kxhi
  if mtype == LCP.MUTE_STATE then
    if len < 19 then return end
    S.noteMute = u14(msg[8], msg[9])
    S.soloMask = u14(msg[10], msg[11])
    local mx0, mx1, mx2 = msg[12], msg[13], msg[14]
    S.mixMute[1] = mx0 % 4
    S.mixMute[2] = math.floor(mx0 / 4) % 4
    S.mixMute[3] = math.floor(mx0 / 16) % 4
    S.mixMute[4] = mx1 % 4
    S.mixMute[5] = math.floor(mx1 / 4) % 4
    S.mixMute[6] = math.floor(mx1 / 16) % 4
    S.mixMute[7] = mx2 % 4
    S.mixMute[8] = math.floor(mx2 / 4) % 4
    S.kitNoteMute = u14(msg[15], msg[16])
    S.kitAudioMute = u14(msg[17], msg[18])
    S.padsDirty = true
    if not S.inSnap then S.uiDirty = true end
    return
  end
end

-- ---------------------------------------------------------------------------
-- Action dispatchers (shared by APC hardware & iPhone touch UI)
-- ---------------------------------------------------------------------------
local function isShiftActive()
  return S.shift or S.uiShift
end

local function isLinked()
  return CFG.COMPAT_MODE == "linked" and (S.link == "linked" or S.link == "syncing")
end

local function actionSelectTrack(t)
  t = ((t - 1) % 8) + 1
  if CFG.COMPAT_MODE == "linked" then
    sendLCP(LCP.SELECT_TRACK, t - 1)
    S.lastAction = "Selecting T" .. t .. "..."
  else
    S.instTrack = t
    S.uiTrack = t
    S.lastAction = "Stock mode: manual track T" .. t
    S.padsDirty = true
  end
  S.uiDirty = true
end

local function actionPresetStep(dir)
  if CFG.COMPAT_MODE == "linked" then
    sendLCP(LCP.PRESET_STEP, LCP.NONE7, s7(dir))
    S.lastAction = (dir > 0 and "Next preset on T" or "Previous preset on T") .. S.instTrack
  else
    S.lastAction = "Preset browsing requires Linked LCP v1 firmware"
  end
  S.uiDirty = true
end

local function actionSetMode(m)
  if m == S.padMode then return end
  releaseDrumPads()
  S.padMode = m
  if m == "drums" and not isKitReady() then
    S.lastAction = "DRUMS DISABLED: T" .. CFG.KIT_TRACK .. " is not a kit"
  else
    S.lastAction = (m == "scenes") and ("Pads: Scenes Page " .. (S.scenePage == 0 and "A (1-16)" or "B (17-32)"))
      or ("Pads: Drums -> T" .. CFG.KIT_TRACK .. " (ch " .. S.tracks[CFG.KIT_TRACK].ch .. ")")
  end
  S.padsDirty = true
  S.uiDirty = true
end

local function actionToggleScenePage()
  local nextPg = 1 - S.scenePage
  if CFG.COMPAT_MODE == "linked" then
    sendLCP(LCP.SCENE_PAGE, LCP.NONE7)
    S.scenePage = nextPg
  else
    S.scenePage = nextPg
  end
  S.lastAction = "Scenes Page " .. (S.scenePage == 0 and "A (S1-S16)" or "B (S17-S32)")
  S.padsDirty = true
  S.uiDirty = true
end

local function actionScenePad(sc, withShift)
  if CFG.COMPAT_MODE == "stock" then
    S.sceneActive = sc
    sendMIDI({0xCA, sc}, PORT_LOOM)
    S.lastAction = "Stock PC: Scene " .. (sc + 1)
    S.padsDirty = true
    S.uiDirty = true
    return
  end
  local exists = bitTest(S.sceneMask, sc)
  if exists then
    if withShift then
      S.lastAction = "S" .. (sc + 1) .. " exists (Shift+empty pad creates a scene)"
    else
      sendLCP(LCP.SCENE_SELECT, sc, 0)
      S.lastAction = "Scene S" .. (sc + 1) .. (S.play == 1 and " queued" or " selected")
    end
  else
    if withShift then
      sendLCP(LCP.SCENE_CREATE, sc, 1)
      S.lastAction = "Creating Scene S" .. (sc + 1) .. " (copy of S" .. (S.sceneActive + 1) .. ")"
    else
      S.lastAction = "S" .. (sc + 1) .. " empty — hold Shift + pad to create"
    end
  end
  S.uiDirty = true
end

local function actionParamStep(k, d)
  if d == 0 then return end
  if CFG.COMPAT_MODE == "stock" then
    local ccNum = STOCK_CC[k]
    if not ccNum then
      S.lastAction = "Sustain is unavailable on stock v0.30 MIDI"
      S.uiDirty = true
      return
    end
    local ch = S.tracks[S.instTrack].ch
    sendCC(ch, ccNum, s7(d))
    S.lastAction = "Stock T" .. S.instTrack .. " " .. STOCK_NAMES[k] .. string.format(" %+d", d)
    S.uiDirty = true
    return
  end
  local shiftLayer = isShiftActive() and flagHas(S.caps, LCP.CAP_SHIFT_PRM)
  local pid = shiftLayer and (k + 7) or (k - 1)
  local pr = S.params[pid]
  if S.link == "linked" and pr and not pr.avail then
    local eng = ENG_NAMES[S.tracks[S.instTrack].eng] or "track"
    S.lastAction = "E" .. k .. " unavailable on " .. eng
    S.uiDirty = true
    return
  end
  sendLCP(LCP.PARAM_DELTA, LCP.NONE7, pid, s7(d))
  if pr then pr.turn = d end
  local nm = (pr and pr.name ~= "-" and pr.name ~= "—") and string.upper(pr.name) or ("E" .. k)
  S.lastAction = "T" .. S.instTrack .. " · " .. nm .. string.format(" %+d", d)
  S.uiDirty = true
end

local function actionTransport(mode)
  if CFG.COMPAT_MODE == "stock" then
    if mode == 0 then
      sendMIDI({0xFC}, PORT_LOOM)
      S.play = 0
      S.lastAction = "Stock MIDI Stop sent"
    else
      sendMIDI({0xFA}, PORT_LOOM)
      S.play = 1
      S.lastAction = "Stock MIDI Start sent (needs Receive Clock)"
    end
    S.padsDirty = true
    S.uiDirty = true
    return
  end
  sendLCP(LCP.TRANSPORT_SET, mode)
  local lbl = (mode == 0 and "Stop") or (mode == 2 and "Continue") or (mode == 4 and (S.play == 1 and "Stop" or "Play")) or "Play"
  S.lastAction = "Transport: " .. lbl
  S.uiDirty = true
end

local function actionRecord(mode)
  if CFG.COMPAT_MODE == "stock" then
    S.lastAction = "Remote Record requires Linked LCP v1 firmware"
    S.uiDirty = true
    return
  end
  sendLCP(LCP.RECORD_SET, mode)
  S.lastAction = (mode == 1 and "Record: Live take") or (mode == 2 and "Record: Step armed")
    or (mode == 0 and "Record: Off") or "Record: Toggle"
  S.uiDirty = true
end

local function actionPanic()
  releaseAllHeld()
  S.drumFlash = {}
  if CFG.COMPAT_MODE == "linked" then
    sendLCP(LCP.PANIC)
    S.lastAction = "Panic sent + local notes released"
  else
    S.lastAction = "Released held APC notes and drum pads"
  end
  S.padsDirty = true
  S.uiDirty = true
end

local function actionTempoDelta(tenths)
  if CFG.COMPAT_MODE ~= "linked" then
    S.lastAction = "Tempo control requires Linked LCP v1 firmware"
    S.uiDirty = true
    return
  end
  local target = math.max(400, math.min(2200, S.bpmX10 + tenths))
  sendLCP(LCP.TEMPO_SET, target % 128, math.floor(target / 128) % 128)
  S.lastAction = string.format("Tempo -> %.1f BPM", target / 10)
  S.uiDirty = true
end

local function actionMute(kind, trk1)
  if CFG.COMPAT_MODE ~= "linked" then
    S.lastAction = "Mute sync requires Linked LCP v1 firmware"
    S.uiDirty = true
    return
  end
  local val = (kind == 1) and 3 or 2 -- 3 = toggle Mix ON/MUTE, 2 = toggle note mute / solo
  sendLCP(LCP.MUTE_SET, kind, trk1 - 1, 0, val)
  local label = (kind == 0 and "Note mute") or (kind == 1 and "Mix audio mute") or "Solo"
  S.lastAction = "T" .. trk1 .. " " .. label .. " toggled"
  S.uiDirty = true
end

local function actionToggleCompat()
  if CFG.COMPAT_MODE == "linked" then
    sendLCP(LCP.BYE)
    CFG.COMPAT_MODE = "stock"
    S.link = "stock"
    S.inSnap = false
    S.sceneCued = nil
    for t = 1, 8 do S.meters[t] = 0 end
    S.lastAction = "Stock v0.30 MIDI fallback (limited feedback)"
  else
    CFG.COMPAT_MODE = "linked"
    S.link = "linking"
    S.pingCount = 0
    sendHello(true)
    S.lastAction = "Linking with FM-1 (LCP v1)..."
  end
  invalidateLEDs()
  S.uiDirty = true
end

-- ---------------------------------------------------------------------------
-- Relative Encoder Decoder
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

-- ---------------------------------------------------------------------------
-- Dashboard Refresh (Landscape 960 x 432)
-- ---------------------------------------------------------------------------
local function refreshMetersOnly()
  local showLive = (S.link == "linked" or S.link == "syncing") and (CFG.SHOW_STOPPED_METERS or S.play ~= 0)
  for t = 1, 8 do
    local m = showLive and (S.meters[t] or 0) or 0
    local fill = el("trk_mfill" .. t)
    if fill then
      if m > 0 then
        local w = math.max(2, math.floor(97 * m / 127 + 0.5))
        if not fill.visible then fill.visible = true end
        if fill.frame.w ~= w then fill.frame.w = w end
      else
        if fill.visible then fill.visible = false end
      end
    end
  end
end

local function refreshConfigOverlay()
  local open = S.cfgOpen
  for i = 1, #CFG_NODES do
    setVisible(CFG_NODES[i], open)
  end
  if not open then return end
  setText("cfg_mode_cap", CFG.COMPAT_MODE == "linked" and "MODE: LINKED (LCP v1)" or "MODE: STOCK v0.30")
  setColor("cfg_mode", CFG.COMPAT_MODE == "linked" and COL.teal or COL.amber)
  setText("cfg_enc_cap", "ENC: " .. string.upper(CFG.ENCODER_FORMAT))
  setText("cfg_sens_cap", CFG.SENSITIVITY == 1 and "STEP: 1x FINE" or "STEP: 2x FAST")
  setText("cfg_kit_cap", "KIT TRACK: T" .. CFG.KIT_TRACK)
  setText("cfg_smet_cap", CFG.SHOW_STOPPED_METERS and "STOP METERS: ON" or "STOP METERS: PLAY ONLY")
  setText("cfg_trace_cap", CFG.TRACE and "TRACE LOG: ON" or "TRACE LOG: OFF")
  setColor("cfg_trace", CFG.TRACE and COL.amber or COL.btn)
  setText("cfg_diag", string.format(
    "STATE %s  ·  FW %d.%d  ·  CAPS 0x%02X  ·  KIT0 %d  ·  PROJ %s (G%d)  ·  RX %d  ·  ERR %d %s",
    string.upper(S.link), S.fwMaj, S.fwMin, S.caps, S.kitNote0,
    S.projSlot < 127 and ("#" .. (S.projSlot + 1)) or "—",
    S.projGen >= 0 and S.projGen or 0,
    S.rxCount, S.errCount, S.lastErr ~= "" and ("(" .. S.lastErr .. ")") or ""
  ))
end

local function refreshUI()
  -- 1. Link status pill
  if S.link == "linked" then
    setText("link_status", string.format("● LINKED · LCP v1 · v%d.%d", S.fwMaj, S.fwMin))
    setTextColor("link_status", COL.teal)
  elseif S.link == "syncing" then
    setText("link_status", "◐ SYNCING SNAPSHOT...")
    setTextColor("link_status", COL.amber)
  elseif S.link == "linking" then
    setText("link_status", "○ LINKING WITH FM-1...")
    setTextColor("link_status", COL.amber)
  elseif S.link == "stock" then
    setText("link_status", "◆ STOCK v0.30 FALLBACK")
    setTextColor("link_status", COL.yellow)
  else
    setText("link_status", "● OFFLINE · TAP SYNC")
    setTextColor("link_status", COL.coral)
  end

  -- 2. Active track / instrument / aux header
  local tr = S.tracks[S.instTrack]
  local tRgb = tr.rgb
  local engName = ENG_NAMES[tr.eng] or "?"
  local edited = flagHas(tr.pkind, LCP.PK_EDITED) and " *" or ""
  setColor("active_accent", tRgb)
  if S.uiTrack > 8 then
    local aux = AUX_NAMES[S.uiTrack - 1] or "AUX"
    setText("inst_title", "AUX: " .. aux .. "   (KEYS → T" .. S.instTrack .. ")")
    setTextColor("inst_title", COL.amber)
  else
    setText("inst_title", "T" .. S.instTrack .. "  ·  " .. string.upper(tr.name) .. edited)
    setTextColor("inst_title", tRgb)
  end

  local pkBase = tr.pkind % 8
  local pkTxt = "CUSTOM"
  if S.link == "stock" then pkTxt = "STOCK MIDI"
  elseif tr.eng == LCP.EG_MIDI then pkTxt = "MIDI OUT"
  elseif pkBase == LCP.PK_FACTORY then pkTxt = "FACTORY #" .. (tr.pid + 1)
  elseif pkBase == LCP.PK_USER then pkTxt = "USER #" .. (tr.pid + 1)
  elseif pkBase == LCP.PK_FKIT then pkTxt = "KIT #" .. (tr.pid + 1)
  elseif pkBase == LCP.PK_UKIT then pkTxt = "UKIT #" .. (tr.pid + 1) end
  setText("inst_meta", string.format("%s  ·  %s  ·  CH %d", engName, pkTxt, tr.ch))

  -- 3. Scene & Pad mode pill
  local pgBase = S.scenePage * 16
  local activeOff = (S.sceneActive < pgBase or S.sceneActive >= pgBase + 16)
  local cuedOff = (S.sceneCued ~= nil and (S.sceneCued < pgBase or S.sceneCued >= pgBase + 16))
  if S.link == "offline" or S.link == "linking" then
    setText("scene_now", "SCENE  —")
    setTextColor("scene_now", COL.muted)
  elseif S.sceneCued ~= nil and S.sceneCued ~= S.sceneActive then
    setText("scene_now", string.format("S%02d → S%02d", S.sceneActive + 1, S.sceneCued + 1))
    setTextColor("scene_now", COL.amber)
  else
    setText("scene_now", string.format("SCENE  S%02d", S.sceneActive + 1))
    setTextColor("scene_now", COL.text)
  end
  local polTxt = (S.scenePolicy == 1) and "T1" or "BAR"
  local pgTag = (S.scenePage == 0) and "PG A" or "PG B"
  local offTag = (activeOff or cuedOff) and " · OFF" or ""
  if S.padMode == "drums" then
    setText("scene_meta", isKitReady() and ("DRUMS → T" .. CFG.KIT_TRACK .. " · 36-46") or ("T" .. CFG.KIT_TRACK .. " NOT A KIT"))
    setTextColor("scene_meta", isKitReady() and COL.teal or COL.coral)
  else
    setText("scene_meta", string.format("%s · %d SC · %s%s", pgTag, S.sceneCount, polTxt, offTag))
    setTextColor("scene_meta", (activeOff or cuedOff) and COL.amber or COL.muted)
  end
  setText("btn_pad_mode_cap", S.padMode == "scenes" and "SCNS" or "DRMS")
  setColor("btn_pad_mode", S.padMode == "drums" and COL.teal or COL.btn)
  setText("btn_scene_pg_cap", S.scenePage == 0 and "PG A" or "PG B")
  setColor("btn_scene_pg", S.scenePage == 1 and COL.amber or COL.btn)

  -- 4. 8 Track Strips + Meter Fill Colors
  for t = 1, 8 do
    local tt = S.tracks[t]
    local isSel = (t == S.instTrack)
    local nMute = isNoteMuted(t)
    local aMute = isAudioMuted(t)
    local wet = (S.mixMute[t] == 2)
    local solo = isSoloed(t)
    setColor("trk_bg" .. t, isSel and COL.cardSel or COL.card)
    setColor("trk_sel" .. t, tt.rgb, isSel and 1.0 or ((nMute or aMute) and 0.18 or 0.40))
    setTextColor("trk_id" .. t, isSel and tt.rgb or ((nMute or aMute) and COL.dim or COL.text))
    setText("trk_name" .. t, string.sub(tt.name, 1, 12))
    setTextColor("trk_name" .. t, (nMute or aMute) and COL.dim or COL.muted)
    setColor("trk_mfill" .. t, tt.rgb, (nMute or aMute) and 0.45 or 1.0)
    if solo then
      setText("trk_badge" .. t, "SOLO")
      setTextColor("trk_badge" .. t, COL.yellow)
    elseif aMute then
      setText("trk_badge" .. t, "MIX M")
      setTextColor("trk_badge" .. t, COL.coral)
    elseif nMute then
      setText("trk_badge" .. t, "MUTE")
      setTextColor("trk_badge" .. t, COL.amber)
    elseif wet then
      setText("trk_badge" .. t, "WET")
      setTextColor("trk_badge" .. t, COL.cyan)
    elseif tt.eng == LCP.EG_KIT then
      setText("trk_badge" .. t, "KIT")
      setTextColor("trk_badge" .. t, COL.muted)
    else
      setText("trk_badge" .. t, "CH " .. tt.ch)
      setTextColor("trk_badge" .. t, COL.dim)
    end
  end
  refreshMetersOnly()

  -- 5. Parameter Layer Header & 8 Parameter Cards
  local shiftOn = isShiftActive() and (S.link ~= "stock") and flagHas(S.caps, LCP.CAP_SHIFT_PRM)
  if S.link == "stock" then
    setText("layer_title", "STOCK v0.30 FALLBACK  ·  ACTIVE TRACK RELATIVE CCs (E1–E8)")
    setTextColor("layer_title", COL.yellow)
  elseif shiftOn then
    setText("layer_title", (S.shift and "SHIFT HELD" or "SHIFT LAYER") .. "  ·  CUTOFF / RES / INSERTS / LFO / GLIDE / LOW CUT")
    setTextColor("layer_title", COL.amber)
  else
    setText("layer_title", "ACTIVE INSTRUMENT  ·  PRIMARY ENCODERS (E1–E4 TOP · E5–E8 BOTTOM)")
    setTextColor("layer_title", COL.text)
  end
  setColor("btn_shift_ui", shiftOn and COL.amber or COL.btn)
  setText("btn_shift_ui_cap", shiftOn and "SHIFT ON" or "SHIFT")

  local linkedNow = (S.link == "linked")
  for k = 1, 8 do
    local pid = shiftOn and (k + 7) or (k - 1)
    local pr = S.params[pid]
    local cardCol = shiftOn and COL.amber or tRgb
    local baseX = 16 + (k - 1) * 117 + 8
    local barMax = 93
    setText("p_num" .. k, (shiftOn and "S" or "E") .. k)

    if S.link == "stock" then
      local ccNum = STOCK_CC[k]
      local ok = (ccNum ~= nil)
      local ch = S.tracks[S.instTrack].ch
      local sv = ok and S.stockVals[ch * 128 + ccNum] or nil
      setText("p_name" .. k, STOCK_NAMES[k])
      setText("p_val" .. k, ok and (sv ~= nil and string.format("%03d", sv) or "—") or "N/A")
      setText("p_badge" .. k, ok and ("CC " .. ccNum) or "—")
      setText("p_sub" .. k, ok and (sv ~= nil and "LAST CC" or "RELATIVE") or "LCP ONLY")
      setColor("accent" .. k, ok and cardCol or COL.btnOff)
      setTextColor("p_name" .. k, ok and COL.text or COL.dim)
      setTextColor("p_val" .. k, ok and cardCol or COL.dim)
      setVisible("p_bar" .. k, false)
      setVisible("p_livebar" .. k, false)
      for _, pre in ipairs({"minus", "plus"}) do
        local b = el(pre .. k)
        if b then b.interactive = ok end
        setColor(pre .. k, ok and COL.btn or COL.btnOff)
      end
    elseif not linkedNow then
      setText("p_name" .. k, pr and pr.avail and string.upper(pr.name) or "—")
      setText("p_val" .. k, S.link == "syncing" and "..." or "—")
      setText("p_badge" .. k, "")
      setText("p_sub" .. k, S.link == "syncing" and "SYNCING" or "OFFLINE")
      setColor("accent" .. k, COL.btnOff)
      setTextColor("p_name" .. k, COL.muted)
      setTextColor("p_val" .. k, COL.dim)
      setVisible("p_bar" .. k, false)
      setVisible("p_livebar" .. k, false)
      for _, pre in ipairs({"minus", "plus"}) do
        local b = el(pre .. k)
        if b then b.interactive = false end
        setColor(pre .. k, COL.btnOff)
      end
    else
      local avail = pr.avail
      local dimmed = (not avail) or pr.inactive
      setText("p_name" .. k, avail and string.upper(pr.name) or "—")
      setText("p_val" .. k, avail and pr.txt or "N/A")
      if not avail then
        setText("p_badge" .. k, "—")
        setTextColor("p_badge" .. k, COL.dim)
      elseif pr.live then
        setText("p_badge" .. k, "LOCK")
        setTextColor("p_badge" .. k, COL.coral)
      elseif pr.relOnly then
        setText("p_badge" .. k, "REL")
        setTextColor("p_badge" .. k, COL.cyan)
      elseif pr.inactive then
        setText("p_badge" .. k, "OFF")
        setTextColor("p_badge" .. k, COL.dim)
      else
        setText("p_badge" .. k, "")
      end

      if not avail then
        setText("p_sub" .. k, "UNAVAILABLE")
      elseif pr.turn then
        setText("p_sub" .. k, string.format("TURN %+d", pr.turn))
      elseif pr.relOnly then
        setText("p_sub" .. k, "ALL 11 DRUMS")
      else
        setText("p_sub" .. k, pr.val .. " / " .. pr.hi)
      end

      setColor("accent" .. k, dimmed and COL.btn or cardCol)
      setTextColor("p_name" .. k, dimmed and COL.muted or COL.text)
      setTextColor("p_val" .. k, dimmed and COL.dim or cardCol)

      -- Normalized or bipolar value bar
      local bar = el("p_bar" .. k)
      if bar then
        if avail and not pr.relOnly and pr.hi > pr.lo then
          local norm = math.max(0, math.min(1, (pr.val - pr.lo) / (pr.hi - pr.lo)))
          bar.visible = true
          if pr.bipolar then
            local mid = baseX + math.floor(barMax / 2)
            local ofs = math.floor((norm - 0.5) * barMax + 0.5)
            if ofs >= 0 then
              bar.frame.x = mid
              bar.frame.w = math.max(2, ofs)
            else
              bar.frame.x = mid + ofs
              bar.frame.w = math.max(2, -ofs)
            end
          else
            bar.frame.x = baseX
            bar.frame.w = math.max(2, math.floor(norm * barMax + 0.5))
          end
          bar.color = Color(cardCol[1] * (pr.inactive and 0.4 or 1), cardCol[2] * (pr.inactive and 0.4 or 1), cardCol[3] * (pr.inactive and 0.4 or 1), 1)
        else
          bar.visible = false
        end
      end

      -- Live automation / lock indicator bar
      local lbar = el("p_livebar" .. k)
      if lbar then
        if avail and pr.live and pr.liveVal < LCP.NONE14 and pr.hi > pr.lo then
          local lnorm = math.max(0, math.min(1, (pr.liveVal - pr.lo) / (pr.hi - pr.lo)))
          lbar.visible = true
          lbar.frame.x = baseX
          lbar.frame.w = math.max(3, math.floor(lnorm * barMax + 0.5))
        else
          lbar.visible = false
        end
      end

      for _, pre in ipairs({"minus", "plus"}) do
        local b = el(pre .. k)
        if b then b.interactive = avail end
        setColor(pre .. k, avail and COL.btn or COL.btnOff)
      end
    end
  end

  -- 6. Transport, Tempo & Active-Track Mute/Solo Row
  if S.play == 1 then
    setColor("btn_play", COL.green)
    setText("btn_play_cap", "▶ PLAY")
  elseif S.play == 2 then
    setColor("btn_play", COL.amber)
    setText("btn_play_cap", "CLK WAIT")
  else
    setColor("btn_play", COL.btn)
    setText("btn_play_cap", "▶ PLAY")
  end
  setColor("btn_stop", S.play == 0 and COL.btn or COL.btn)

  local recTxt = REC_LABELS[S.rec] or "REC"
  if S.rec == 3 or S.rec == 4 then
    setColor("btn_rec", COL.coral)
  elseif S.rec == 1 or S.rec == 2 then
    setColor("btn_rec", COL.amber)
  else
    setColor("btn_rec", COL.btn)
  end
  setText("btn_rec_cap", "● " .. recTxt)

  local extClk = flagHas(S.clk, 4)
  setText("bpm_val", string.format("%.1f%s", S.bpmX10 / 10, extClk and " E" or ""))

  -- Active track mutes
  local actT = S.instTrack
  setColor("btn_mute_note", isNoteMuted(actT) and COL.amber or COL.btn)
  local mixM = S.mixMute[actT] or 0
  setColor("btn_mute_audio", mixM == 1 and COL.coral or (mixM == 2 and COL.cyan or COL.btn))
  setText("btn_mute_audio_cap", mixM == 1 and "MIX M" or (mixM == 2 and "WET" or "MIX"))
  setColor("btn_solo", isSoloed(actT) and COL.yellow or COL.btn)

  setText("btn_compat_cap", CFG.COMPAT_MODE == "linked" and "LINK" or "STCK")
  setColor("btn_compat", CFG.COMPAT_MODE == "linked" and COL.teal or COL.amber)
  setColor("btn_cfg", S.cfgOpen and COL.teal or COL.btn)

  -- 7. Footer Status Strip
  setText("status_left", S.lastAction)
  setText("status_right", string.format("REV %03d  ·  RX %d  ·  %s", S.rev, S.rxCount, RMODE_NAMES[S.rmode] or "AUTO"))

  refreshConfigOverlay()
end

-- ---------------------------------------------------------------------------
-- TouchOSC Lifecycle Callbacks
-- ---------------------------------------------------------------------------
function init()
  resetStateTables()
  invalidateLEDs()
  if CFG.COMPAT_MODE == "linked" then
    S.link = "linking"
    sendHello(true)
  else
    S.link = "stock"
    S.lastAction = "Stock v0.30 MIDI fallback"
  end
  drawAllHardware(getMillis())
  S.padsDirty = false
  S.uiDirty = true
  print("LOOM / CONTROL v0.7 initialized (" .. CFG.COMPAT_MODE .. ")")
end

function update()
  local nowMs = getMillis()

  -- Expire remote drum hit flashes
  if next(S.drumFlash) ~= nil then
    local expired = false
    for d, exp in pairs(S.drumFlash) do
      if nowMs >= exp then
        S.drumFlash[d] = nil
        expired = true
      end
    end
    if expired and S.padMode == "drums" then
      drawUpperPads(nowMs)
    end
  end

  -- Connection handshake retries & idle keepalive/disconnect watchdog (Linked mode)
  if CFG.COMPAT_MODE == "linked" then
    if S.link == "linking" or S.link == "offline" then
      if nowMs - S.lastHelloMs >= 2500 then
        sendHello(true)
      end
    elseif S.link == "syncing" then
      if nowMs - S.lastRxMs >= 3000 and nowMs - S.lastHelloMs >= 3000 then
        sendHello(true)
      end
    elseif S.link == "linked" then
      if nowMs - S.lastRxMs >= 6000 then
        if S.pingSentMs == 0 then
          S.pingSentMs = nowMs
          S.pingCount = S.pingCount + 1
          sendHello(false) -- lightweight keepalive without snapshot spam
        elseif nowMs - S.pingSentMs >= 2500 then
          if S.pingCount >= 2 then
            markDisconnected("FM-1 disconnected — retrying link...")
          else
            S.pingSentMs = nowMs
            S.pingCount = S.pingCount + 1
            sendHello(false)
          end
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

  -- 1. FM-1 Inbound (Connection 2): LCP v1 SysEx (single or fragmented) + Stock fallback MIDI
  if connections[2] then
    if s == 0xF0 then
      if CFG.COMPAT_MODE == "linked" then
        if msg[#msg] == 0xF7 then
          S.rxBuf = nil
          handleLCP(msg)
        else
          local buf = {}
          for i = 1, #msg do buf[i] = msg[i] end
          S.rxBuf = buf
        end
      end
      return true
    elseif S.rxBuf ~= nil then
      if s < 0x80 or s == 0xF7 then
        local buf = S.rxBuf
        for i = 1, #msg do
          local b = msg[i]
          if #buf < 96 then buf[#buf + 1] = b end
          if b == 0xF7 then
            S.rxBuf = nil
            if CFG.COMPAT_MODE == "linked" then handleLCP(buf) end
            return true
          end
        end
        if #buf >= 96 then S.rxBuf = nil end
        return true
      elseif s < 0xF8 then
        S.rxBuf = nil
      end
    end
    -- Stock fallback feedback when not actively linked via LCP
    if S.link == "stock" and s < 0xF0 and msg[2] ~= nil then
      local kind, ch = s - (s % 16), (s % 16) + 1
      local n, v = msg[2], msg[3] or 0
      if kind == 0xC0 and ch == 11 and n < 32 then
        S.sceneActive = n
        S.padsDirty = true
        S.uiDirty = true
      elseif kind == 0xB0 then
        S.stockVals[ch * 128 + n] = v
        S.uiDirty = true
      elseif ch == S.tracks[CFG.KIT_TRACK].ch and (kind == 0x90 or kind == 0x80) then
        local d = n - S.kitNote0 + 1
        if d >= 1 and d <= 11 then
          if kind == 0x90 and v > 0 then
            S.drumFlash[d] = getMillis() + 95
            if S.padMode == "drums" then drawUpperPads(getMillis()) end
          end
        end
      end
    end
    return true -- never echo FM-1 traffic back out
  end

  if s >= 0xF0 or msg[2] == nil then return false end
  local n, v = msg[2], msg[3] or 0
  local kind = s - (s % 16)
  local down = (kind == 0x90 and v > 0)
  local up   = (kind == 0x80) or (kind == 0x90 and v == 0)

  -- 2. APC Piano Keyboard (Connection 3): routes to active instrument's confirmed channel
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
      local prev = S.heldKeys[n]
      if prev then noteOff(prev.ch, prev.pitch) end
      S.heldKeys[n] = {ch = targetCh, pitch = pitch}
      noteOn(targetCh, pitch, v)
    elseif up then
      local prev = S.heldKeys[n]
      if prev then
        noteOff(prev.ch, prev.pitch)
        S.heldKeys[n] = nil
      end
    elseif kind == 0xB0 or kind == 0xE0 or kind == 0xD0 then
      sendMIDI({kind + (targetCh - 1) % 16, n, v}, PORT_LOOM)
    end
    return true
  end

  -- 3. APC Control Surface (Connection 1)
  if not connections[1] then return false end

  -- Eight relative encoders (CC 48..55)
  if kind == 0xB0 and n >= 48 and n <= 55 then
    actionParamStep(n - 47, decodeDelta(v))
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
          actionMute(0, t)
        else
          actionSelectTrack(t)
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
              noteOn(kch, pitch, 100)
              drawUpperPads(getMillis())
              S.lastAction = "Drum T" .. CFG.KIT_TRACK .. " · " .. (DRUM_NAMES[d] or ("Pad " .. d))
              S.uiDirty = true
            else
              S.lastAction = "DRUMS DISABLED: T" .. CFG.KIT_TRACK .. " is not a kit"
              S.uiDirty = true
            end
          end
        end
      end
      -- Rows 3-4 (i = 16..31) are display-only meter rows (no destructive actions)

    -- Left / Right arrows (66 / 67): active instrument T1..T8
    elseif n == 66 then
      actionSelectTrack(S.instTrack - 1)
    elseif n == 67 then
      actionSelectTrack(S.instTrack + 1)

    -- Up / Down arrows (64 / 65): preset / kit previous / next
    elseif n == 64 then
      actionPresetStep(CFG.PRESET_UP_DIR)
    elseif n == 65 then
      actionPresetStep(-CFG.PRESET_UP_DIR)

    -- Side button 1 (82): Scenes; pressing again while in Scenes toggles Page A/B
    elseif n == 82 then
      if S.padMode ~= "scenes" then
        actionSetMode("scenes")
      else
        actionToggleScenePage()
      end

    -- Side button 2 (83): Drums
    elseif n == 83 then
      actionSetMode("drums")

    -- Transport: Play/Pause (91), Stop All Clips (81), Record (93)
    elseif n == 91 then
      if S.shift then
        actionTransport(S.play == 0 and 2 or 1)
      else
        actionTransport(4)
      end
    elseif n == 81 then
      if S.shift then
        actionPanic()
      else
        actionTransport(0)
      end
    elseif n == 93 then
      if S.shift then
        actionRecord(1) -- live take from stopped (with native count-in)
      elseif S.play == 1 then
        actionRecord(3) -- toggle native latched live overdub
      else
        actionRecord(S.rec == 1 and 0 or 2) -- safe step-record arm/disarm when stopped
      end
    end

  elseif up and S.heldPads[n] then
    local h = S.heldPads[n]
    noteOff(h.ch, h.pitch)
    S.heldPads[n] = nil
    drawUpperPads(getMillis())
  end

  return true
end

function onReceiveNotify(action, arg)
  if action == "track" then
    actionSelectTrack(arg)
  elseif action == "preset" then
    actionPresetStep(arg)
  elseif action == "mode" then
    actionSetMode(S.padMode == "scenes" and "drums" or "scenes")
  elseif action == "scene_page" then
    actionToggleScenePage()
  elseif action == "shift_ui" then
    S.uiShift = not S.uiShift
    S.uiDirty = true
  elseif action == "param" then
    local k = math.abs(arg)
    local d = (arg > 0 and 1 or -1) * CFG.SENSITIVITY
    if k >= 1 and k <= 8 then actionParamStep(k, d) end
  elseif action == "play" then
    actionTransport(4)
  elseif action == "stop" then
    actionTransport(0)
  elseif action == "rec" then
    if S.play == 1 then actionRecord(3)
    elseif S.uiShift then actionRecord(1)
    else actionRecord(S.rec == 1 and 0 or 2) end
  elseif action == "bpm" then
    actionTempoDelta(isShiftActive() and (arg > 0 and 1 or -1) or arg)
  elseif action == "mute_note" then
    actionMute(0, S.instTrack)
  elseif action == "mute_audio" then
    actionMute(1, S.instTrack)
  elseif action == "solo" then
    actionMute(2, S.instTrack)
  elseif action == "panic" then
    actionPanic()
  elseif action == "sync" then
    if CFG.COMPAT_MODE == "stock" then
      CFG.COMPAT_MODE = "linked"
    end
    S.link = "linking"
    S.pingCount = 0
    sendHello(true)
    S.lastAction = "Requesting full state from FM-1..."
    S.uiDirty = true
  elseif action == "compat" then
    actionToggleCompat()
  elseif action == "cfg" then
    S.cfgOpen = not S.cfgOpen
    S.uiDirty = true
  elseif action == "cfg_enc" then
    CFG.ENCODER_FORMAT = (CFG.ENCODER_FORMAT == "signed") and "offset" or "signed"
    S.lastAction = "Encoder format: " .. CFG.ENCODER_FORMAT
    S.uiDirty = true
  elseif action == "cfg_sens" then
    CFG.SENSITIVITY = (CFG.SENSITIVITY == 1) and 2 or 1
    S.lastAction = "Encoder step: " .. CFG.SENSITIVITY .. "x"
    S.uiDirty = true
  elseif action == "cfg_kit" then
    releaseDrumPads()
    CFG.KIT_TRACK = (CFG.KIT_TRACK % 8) + 1
    S.lastAction = "Drum pad kit target: T" .. CFG.KIT_TRACK
    S.padsDirty = true
    S.uiDirty = true
  elseif action == "cfg_smet" then
    CFG.SHOW_STOPPED_METERS = not CFG.SHOW_STOPPED_METERS
    if not CFG.SHOW_STOPPED_METERS and S.play == 0 then
      for t = 1, 8 do S.meters[t] = 0 end
    end
    S.padsDirty = true
    S.uiDirty = true
  elseif action == "cfg_trace" then
    CFG.TRACE = not CFG.TRACE
    S.lastAction = "Console trace: " .. (CFG.TRACE and "ON" or "OFF")
    S.uiDirty = true
  end
end

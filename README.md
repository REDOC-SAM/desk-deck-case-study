# Desk Deck: turning a retired phone into an always-on desk display

**A product case study.** In 15 days, an eight-year-old Android phone became a context-aware
display. It shows my laptop's vital signs, switches layouts when I game, plays my wallpaper when I
step away, and recovers by itself from Wi-Fi drops and power cuts.

I owned the product side: the problem, requirements, priorities, acceptance tests and every
trade-off call. The implementation was built with an AI coding agent (Claude Code), directed in
short sessions. That way of working is part of the story.

| Info layout (default) | Gaming layout (automatic) |
|---|---|
| ![Info layout: CPU, GPU, temperatures, RAM, Claude usage, audio sliders](docs/img/home.png) | ![Gaming layout: CPU and GPU temperature, RAM, FPS, volume, mute](docs/img/gaming.png) |
| **Launcher folders** | **Laptop idle** |
| ![Games folder: one-tap game launchers](docs/img/games.jpg) | ![The laptop's animated wallpaper mirrored on the phone](docs/img/idle.jpg) |

---

## 1. The problem

- **System stats are hidden while I work or play.** CPU and GPU temperatures, RAM and FPS sit in
  overlays or Task Manager, which means switching windows or covering the game.
- **My AI usage limits are invisible.** I check my Claude Code 5-hour and weekly usage many times
  a day, and every check interrupts what I'm doing.
- **Small actions take too many steps.** Changing audio output (monitor, laptop speakers,
  Bluetooth headphones), launching games and apps, setting volume.
- **A spare phone sat in a drawer.** A Moto E3 Power from 2017 on Android 6: 2 GB of RAM, an old
  WebView, no recent app support.

**Off-the-shelf option:** [Macro Deck](https://macro-deck.app) turns a phone browser into a
Stream Deck-style panel. It covered the buttons. The rest is where the product work was: it ran badly on old hardware, had no idea what the laptop was doing, and broke in the
unreliable conditions of a real desk.

## 2. User and principles

The user is me: a heavy laptop user who games, works with AI agents for hours, lives with regular
power cuts and will not babysit a gadget. One user, but a demanding one. Every rough edge got
reported within hours.

I set five principles early and used them to settle arguments later:

1. **Glanceable.** Readable from arm's length. Big numbers, no tiny gauges.
2. **Never wrong.** A stale number is worse than no number. If data is old, say so.
3. **Never in the way.** It follows what I'm doing: a game, idle, or the laptop turned off. I
   never manage it.
4. **Costs nothing to run.** No extra startup apps, little RAM, and **it must never spend my AI
   usage** to display my AI usage.
5. **Heals itself.** Power cuts, Wi-Fi drops and restarts must end with a working display and no
   human involved.

## 3. What shipped

| Capability | Behaviour |
|---|---|
| **Info layout** | Live CPU, GPU, temperature and RAM graphs. Claude 5-hour and weekly usage. Volume sliders per audio device. |
| **Headphone-aware layout** | A headphone battery tile appears when my Bluetooth headphones connect and disappears when they don't. The audio output switches with the slider I touch. |
| **Gaming mode** | 3 s after a game goes fullscreen, the phone switches to a large Temp / RAM / FPS / volume page. FPS updates 10 times a second. 10 s after the game closes, it switches back. |
| **Idle mode** | After 1 min with no input, no sound and nothing fullscreen, the phone plays the laptop's animated wallpaper. Any input brings the deck back within about 1 s. |
| **Follows the laptop** | Laptop off → phone screen off about 45 s later. Laptop on → phone wakes and reconnects about 20 s after the server starts. |
| **Auto-return timer** | 30 s without a touch on any folder → back to the info layout. During a game, back to the Gaming layout instead. |
| **Self-healing** | Recovers from Wi-Fi outages, power cuts, a frozen UI and half-loaded pages, and writes each event to a log I can read from the laptop. |

## 4. Key decisions and trade-offs

### 4.1 FPS update rate: measure the ceiling, then stay under it
I wanted FPS to change "instantly" and was happy to push the old phone to its limit. Instead of
guessing, we stress-tested the phone's CPU at each update rate:

| Update rate | Phone CPU (4 cores total) |
|---|---|
| Idle | 8% |
| 5 Hz | ~18% |
| **10 Hz** | **~28%** |
| 20 Hz | 35–49% (one core saturated: the WebView's main thread) |

**Decision:** 10 Hz. Above that, the phone stops getting faster and starts dropping frames.
Temperatures stay at 1 Hz, because they don't change faster than that. The FPS helper only runs
during games (about 33 MB of RAM), and it pushes values itself instead of being polled.

### 4.2 Usage tile: "never wrong" beat "always fresh"
The usage tile showed stale numbers. The cause: the plugin's refresh doesn't actually update the
data source. Only an active Claude Code session does, and not during long tasks. The fix options
traded freshness against my principle 4 (never spend usage):

- **Rejected:** refresh by sending a prompt. Accurate, but it costs usage every time.
- **Chosen:** a zero-cost `/usage` call, run only when the data is more than 150 s old, at most
  once a minute, and **never during a game** (my rule: don't spend laptop resources mid-game).
  Every run is verified to cost $0 and 0 tokens. If one ever reports a cost, the fallback turns
  itself off permanently.
- **Honesty layer:** if the data is over 170 s old, or the tile disagrees with the real number
  for 45 s, an amber warning appears on the tile. I would rather see "this is stale" than a
  confident wrong number.

### 4.3 Power cuts: use a signal the hardware already gives
After a router blip, the phone stayed offline for **about 10 hours**, until someone touched it.
Android 6 stops scanning for Wi-Fi when the screen is off. Digging in turned up a useful insight:
**the charger and the router share the same power.** If the phone is on battery, the router is
down too.

- On battery: don't waste battery retrying Wi-Fi. After 20 min, go into low-power mode.
- Power back: turn Wi-Fi on and scan every 10 s for 5 min while the router boots.
- On power but no Wi-Fi: reconnect every 30 s, and toggle Wi-Fi after 3 min.

The worst case went from about 10 hours offline to reconnecting as soon as the router is back up.
The phone also stops draining its battery on pointless retries during a cut.

### 4.4 Where the auto-return timer lives
Request: if I open a folder and walk away, go back to the info layout after 30 s. During a game,
go back to the Gaming page. The laptop knows whether a game is running; the phone knows about
touches and which folder is open. Macro Deck's API exposes neither.

**Decision:** the phone owns the timer, because touches are the signal that matters most. The
laptop sends a small "game running" heartbeat every 5 s that expires after 20 s, so a lost "game
ended" message can't leave the phone stuck. Navigation goes through the deck's own client state, so
Macro Deck's Back button and history keep working.

### 4.5 Saying no
- **Peripheral battery levels** (mouse, keyboard, controller). Investigated: the dongles don't
  expose standard battery data, and reading it would mean installing a USB sniffing driver.
  **Cut:** too invasive for a nice-to-have.
- **Weather tile.** Removed; it wasn't something I looked at.
- **Ring gauges.** Replaced with history graphs: the gauges' text was unreadable at desk distance,
  and the widget has no font-size setting.
- **Gaming page content.** First built with 12 metrics. I cut it to the four I actually watch
  (CPU Temp, GPU Temp, RAM, FPS) plus volume and mute, at twice the size.

## 5. How it evolved

About 13 short sessions over 15 days (29 Nov – 13 Dec 2026). The phone app went from v1.6 to v2.6.
Every step came from real use:

| When | Trigger (what happened in use) | Change |
|---|---|---|
| Day 1 | "I can't use Macro Deck well on this phone" | Full-screen launcher app, grid stretched to fill the screen, unreadable gauges replaced, headphone-aware layout |
| Day 1 | Games page took about 10 s to open | Icons cut from 128 px PNGs to 3–4 KB files: page weight 333 KB → a fraction of that |
| Day 2 | Headphone tile showed "101%" at every boot | Startup check rebuilt to run when the phone connects. Default layout = no headphones |
| Day 2 | "Does this use my Claude tokens?" | Verified $0 / 0 tokens. Made it a hard rule (principle 4) |
| Day 3 | Wanted my wallpaper on the phone when idle | Idle detection that understands "watching YouTube" ≠ idle. Automatic re-recording when the wallpaper changes |
| Day 3 | Usage tile "stale 2m" | The trade-off in 4.2 |
| Day 4 | Phone offline for 10 h after a router blip | The power-cut design in 4.3 |
| Day 6 | Gaming page didn't appear in Genshin Impact | Config parsing bug found and fixed. FPS moved to 10 Hz (4.1) |
| Day 7 | Wallpaper stuck on the phone and taps ignored | Retry until the phone confirms. Freeze watchdog. On-device event log |
| Day 11 | Usage tile showed raw plugin codes after a restart | Detect it and reload by itself, with loop protection (max 3 times per 10 min) |
| Day 15 | Folders left open forever, and Back during a game lost the Gaming page | The auto-return timer in 4.4 |

## 6. Results

- **Zero-touch operation.** The phone follows the laptop through boot, shutdown, games, idle
  periods and power cuts. Each failure found in use (frozen UI, stuck wallpaper, half-loaded page)
  now has an automatic recovery, so it doesn't happen twice.
- **Recovery time.** Wi-Fi outage: about 10 h offline → reconnects as soon as the router is back.
  Laptop restart → deck back in about 20 s.
- **Cost.** $0 of AI usage, verified on every fallback run. No new startup apps. The FPS helper
  only exists while a game runs.
- **Speed.** FPS at 10 Hz on 2017 hardware, at about 28% CPU. Layout switches within 3 s of a game
  starting.

## 7. What I'd do with real users

This was built for an audience of one. To turn it into a product, I would:

1. **Validate the problem, not the build.** Talk to 10–15 heavy PC users and streamers. Is
   "glanceable stats + context switching" valued, or is it a hobbyist itch? What do they use today?
2. **Find the wedge.** My bet: **automatic context switching** (gaming, idle, off) is the
   differentiator. Macro Deck and Stream Deck already offer static buttons.
3. **Instrument it.** Time to recover from outages, stale-data minutes per day, manual
   interventions per week. These were the real quality bar here, and I only tracked them through
   logs.
4. **Make setup a product.** Today it takes adb, a sideloaded app and hand-built folders. A real
   version needs a setup flow measured in minutes.

## 8. Working with an AI coding agent

- **I wrote the specs as constraints, not solutions:** "never spend usage", "no extra apps", "wait
  until the game ends". The agent found the implementations; the constraints kept them honest.
- **Every change had an acceptance test I could watch:** screenshots from the phone, faked
  signals (pretend game, pretend broken label), timestamps in the event log.
- **I kept a decision log** in the agent's notes, so each new session started with the history and
  past trade-offs, not from zero.

---

**Built with:** Macro Deck 3 · Android (Java, no Gradle) · PowerShell · C# · Python ·
Intel PresentMon · Wallpaper Engine · Claude Code.
Code and build notes are in [`code/`](code/).

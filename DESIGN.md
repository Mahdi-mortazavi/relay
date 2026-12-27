---
name: Relay
description: The Span. One solid ground, hairlines instead of cards, and the launcher icon's arc drawn live between phone and PC. Shared by an Android app and a Windows tray popover.
colors:
  ground: "#091111"
  panel: "#131D1C"
  well: "#050909"
  track: "#263332"
  ink: "#EAF0EF"
  ink-2: "#C0C9C9"
  muted: "#9BA8A6"
  rule: "#26302F"
  edge: "#6A7876"
  ready: "#C0C9C9"
  accent: "#4ADFBF"
  accent-ink: "#05201B"
  warn: "#EFB656"
  warn-soft: "#31240E"
  bad: "#F87D7C"
  code: "#F6F9F9"
  code-ink: "#091111"
  light-ground: "#EEF5F4"
  light-panel: "#FAFDFD"
  light-well: "#DFE8E8"
  light-track: "#C9D8D6"
  light-ink: "#101B1A"
  light-ink-2: "#313D3C"
  light-muted: "#4C5857"
  light-rule: "#CFDAD9"
  light-edge: "#768382"
  light-ready: "#313D3C"
  light-accent: "#0D7059"
  light-accent-ink: "#FAFDFD"
  light-warn: "#8A5600"
  light-warn-soft: "#F4E6CE"
  light-bad: "#AC3031"
  light-code: "#FAFDFD"
  light-code-ink: "#101B1A"
typography:
  code: { fontSize: "80sp", fontWeight: 600, lineHeight: "80sp" }
  code-blocked: { fontSize: "40sp", fontWeight: 600, lineHeight: "40sp" }
  figure: { fontSize: "40sp", fontWeight: 600, lineHeight: "46sp", fontFeature: "tnum" }
  title: { fontSize: "26sp", fontWeight: 600, lineHeight: "33sp" }
  heading: { fontSize: "19sp", fontWeight: 600, lineHeight: "24sp" }
  body: { fontSize: "16sp", fontWeight: 400, lineHeight: "24sp" }
  small: { fontSize: "14sp", fontWeight: 400, lineHeight: "21sp" }
  caption: { fontSize: "13sp", fontWeight: 400, lineHeight: "20sp" }
  win-figure: { fontSize: "32px", fontWeight: 600, lineHeight: "37px" }
  win-title: { fontSize: "20px", fontWeight: 600, lineHeight: "25px" }
  win-heading: { fontSize: "16px", fontWeight: 600, lineHeight: "20px" }
  win-body: { fontSize: "14px", fontWeight: 400, lineHeight: "21px" }
  win-small: { fontSize: "13px", fontWeight: 400, lineHeight: "20px" }
  win-caption: { fontSize: "12px", fontWeight: 400, lineHeight: "18px" }
rounded:
  segment: "9px"
  control: "14px"
  panel: "20px"
  win-control: "10px"
  win-panel: "14px"
  win-caption-button: "7px"
spacing:
  xxs: "4px"
  xs: "8px"
  sm: "12px"
  md: "16px"
  lg: "24px"
  xl: "32px"
  xxl: "48px"
---

# Design System: Relay

**Status, 2026-12-27: built on Android, not on Windows.** Android draws it from
`shared/design-tokens.json`. Windows still draws the earlier look, "Liquid Glass", from its own
`Styles/Tokens.xaml`, until phase U3. The section *Moving the tokens* says what changed. The
structure and the wording of every screen are in [`docs/design/2.14.md`](docs/design/2.14.md).

## Overview

Relay does one thing: it puts a PC online through a phone. The interface shows that one
thing as an object. The launcher icon is an arc that carries something from one side to the
other. The same arc stands on the main screen, with the phone under one foot and the PC under
the other, and it is drawn in the state the connection is really in. We call it **the Span**.

Everything around it is quiet: one solid ground, text, and hairlines. There are no cards to
hold ordinary content, no translucency, no shadow and no glow.

It was chosen with Hallmark, app scope, full redesign. The dealt theme was Console (a stepped
graphite ground, hairlines, figures that read as measurements). Relay's green takes the place
of its amber, the system faces take the place of its typeface, and its second signal colour is
not used.

What was wrong before, in the U2 pictures: every screen was one grey translucent card on
near-black; the main screen was a small button in an empty page; the connected screen, which
people look at most, showed two dashes; a paragraph had the same weight as the action.

## The Span

The path is the icon's own, `M29.5,67 C29.5,33 78.5,33 78.5,67`, scaled. In a box 320 wide it is
`M24,168 C24,-20 296,-20 296,168` with a band 28 wide and round ends. Phone and PC icons, 24 in
size, stand under the feet. The phone is always at the start side and the PC at the end, in
both apps, and the whole object mirrors in Persian.

The part that is not lit is an **empty channel**: an `edge` line, 2 wide, around the ground
itself. It is a way that is there and carries nothing. It clears 3:1, so the arc can be seen when
Relay is off.

| State | Drawn as | Used for |
|---|---|---|
| Off | the whole arc as an empty channel | not sharing; no phone found |
| Ready | the phone's half in `ready`, the rest empty | sharing and waiting; a phone found |
| Working | a piece of `accent`, a quarter of the arc, moves from phone to PC | starting, connecting |
| Live | the whole arc in `accent` | connected |
| Reconnecting | both sides in `warn`, the crown empty | reconnecting |
| Blocked | the phone's side in `ready`, a gap, and an upright bar in `warn` in the gap | a VPN in the way |
| Failed | the same with the bar in `bad` | an error where something stands between the two |
| Broken | both sides empty, a gap, no bar | an error with no network, or a connection that was lost |

- **Shape carries the state, colour repeats it.** All eight can be told apart in grey: whole or half,
  gap or no gap, bar or no bar. The two that differ by colour alone, Blocked and Failed, always
  stand beside their own words.
- **Full accent means connected** and nothing else. An arc that is only ready is never green.
- It says only what Relay knows. When Relay is not sure that a VPN is the cause, the Span stays
  Ready and only the words say "may".
- **What is inside the arc:** the two digits while waiting, the headline while connected, nothing
  otherwise. Never a speed: with a number in it the arc reads as a gauge, and a full arc would say
  "as fast as it gets".
- A small copy (26 wide, band 52 of 320) stands beside the state word in the header, where the
  coloured dot was, on every screen.
- For TalkBack and Narrator it is decoration. The state word next to it is what they read.

## Colors

All neutrals lean slightly to the brand's green. Every value below is opaque, so a contrast
number is true everywhere. The Windows popover becomes solid too: over a wallpaper nobody can
promise a ratio.

- **ground** is the screen. **panel** is a button's fill and a pressed row. **well** is what is
  cut in: a field, a switch that is off, the choice bar, the log.
- **ink**, **ink-2**, **muted**: what to read, what explains it, what can be skipped.
- **rule** separates rows. **edge** outlines a control and the empty channel, and clears 3:1.
- **track** fills the chosen choice in a choice bar and a row under the pointer.
- **accent**: Relay's green, unchanged (`#4ADFBF`, and `#0D7059` on light). It marks the one next
  step, a switch that is on, the focus ring, and the live Span.
- **warn** and **bad** are for state only. **warn-soft** fills the one notice.
- **code** and **code-ink** are the QR code's own ground and marks, light in both modes, because
  a camera has to read it.

**The One Next Step Rule.** At most one filled accent button on a screen. When a VPN blocks the
PC the next step is the fix, so *Show me how* takes it. While waiting or connected there is none.

### Contrast

Computed from the sRGB values above (WCAG 2). Text needs 4.5:1, shapes and edges 3:1.

| Pair | Dark | Light |
|---|---|---|
| ink on ground | 16.56 | 15.92 |
| ink on panel | 14.92 | 17.20 |
| ink on well | 17.35 | 14.11 |
| ink on track | 11.37 | 11.96 |
| ink on warn-soft | 13.11 | 14.29 |
| ink-2 on ground | 11.31 | 10.20 |
| ink-2 on panel | 10.19 | 11.02 |
| ink-2 on well | 11.85 | 9.04 |
| muted on ground | 7.77 | 6.69 |
| muted on panel | 7.00 | 7.23 |
| muted on well | 8.14 | 5.93 |
| accent on ground | 11.45 | 5.46 |
| accent on panel | 10.32 | 5.90 |
| accent-ink on accent | 10.25 | 5.90 |
| warn on ground | 10.45 | 5.57 |
| warn on panel | 9.42 | 6.02 |
| warn on warn-soft | 8.27 | 5.00 |
| bad on ground | 7.47 | 5.90 |
| bad on panel | 6.73 | 6.37 |
| code-ink on code | 18.04 | 17.20 |
| *shapes* edge on ground | 4.15 | 3.56 |
| edge on panel | 3.74 | 3.85 |
| edge on well | 4.35 | 3.16 |
| ready on ground | 11.31 | 10.20 |
| accent on warn-soft | 9.07 | 4.90 |
| focus ring on ground | 11.45 | 5.46 |
| focus ring on panel | 10.32 | 5.90 |

`track` is only a fill behind text. The chosen choice also has an `ink-2` line, which is what
carries the 3:1.

## Typography

English uses each platform's own face: the system face on Android, Segoe UI Variable on
Windows. Persian uses **Estedad 8.5** (OFL-1.1, variable), which Android ships since 2.14 as
`assets/fonts/Estedad[wght].ttf`. **Windows does not ship it yet**; it comes with U3. The font
travels only with its `OFL.txt`, unchanged and beside it, and CI fails if one is there without
the other. Notifications, the tile and the widget are drawn by the system, in its own face.

- Two weights: 400 and 600. A step's name in a list may be 500.
- Persian lines are taller: 1.7 for text and 1.45 for titles, against 1.5 and 1.25.
- Speeds and clocks use tabular figures in English, so they do not jump. In Persian they use the
  proportional ones: Estedad's tabular digits stand so far apart that a number falls into pieces.
- In Persian a measured value has Persian digits and `٫`. The pairing code, addresses, ports and
  versions stay Latin, because people compare or type them. Android does this;
  Windows formats in Latin until U3.
- A figure is large and its unit stands under it in body size. In Persian the unit is a phrase
  («مگابایت در ثانیه»), so it never shares the figure's line.
- Titles are sentence case and start-aligned. Only what stands inside the arc is centred.
- No tracked capitals, no small label above a title, no monospace except for the log and addresses.

## Layout

**Android.** The header, then the screen, then one bottom place for the action. *Start Sharing* and
*Stop* are always there, 56dp tall and full width, under the thumb, and never move with the content.
The Span and its words stand together above it, centred in the room that is left, with the words
right under the Span. The notice, when there is one, comes first, directly under the header, and the
digits become smaller so that they still fit under it. They are 56 instead of 80 where the arc is
narrower than 300. 24dp at the sides. What does not fit
scrolls under the action, with a hairline between.

**Windows.** A solid popover, 380dip wide and as tall as its content, 640dip at most, then it
scrolls. The Span is 216 wide, 260 when connected. The action follows the words, except
*Disconnect*, which stays at the bottom when the page scrolls.

**Connected, on both.** Download and upload are two equal columns under the arc. Before there are
two readings their places stay empty. Never a dash. A long phone name wraps inside the arc.

**A page of Settings** has the arrow and the state in the header and its name as a title under
it, on both apps, so a long Persian name has the whole width.

**Large text and narrow phones.** Below 15 text-heights of width what is inside the arc goes under
it, the arc becomes 200 wide, and the two speeds stack
and are left out until they are known. Below 19 the choices stack. A label is never
cut and never broken inside a word. When the header has no room, Android puts
the state word and its small Span under the name; Windows drops the name and the small Span and
keeps the state word. On Android the action then scrolls with
the content, because a fixed one would cover a third of the screen. On a phone on its side only the
header scrolls.

## Shapes and depth

Radius 14 on controls and 20 on the notice; 10 and 14 on Windows; 9 for a choice inside its bar.
Not pills: the arc is the only round thing. Depth is only the step from ground to panel or well. No
shadow, no blur, no gradient, no glow.

## Components

- **Buttons.** *Filled* (accent, one a screen), *outlined* (panel with an `edge` line: Stop, Try
  again, Disconnect), *quiet* (text only: Dismiss). 48dp on Android and 44 on Windows at least; the
  bottom action 56. Pressed: scale 0.98, 120 ms.
- **The notice.** The one card of 2.14 in `warn-soft`: a heading, a sentence, *Show me how* filled,
  Dismiss quiet. Cards that warn about nothing (battery, cable, update, no VPN) use `panel`, an
  outlined button and no accent.
- **Rows.** A name in 600 with one line under it in `muted`, a chevron, a `rule` between. No card
  around a list. Expert and Help stand apart from the rest by 32, not by a title.
- **Option.** Name and control on one line, the technical name, the explanation, the default, and
  *Reset* when it differs. The order is unchanged from `docs/design/2.14.md`.
- **Choice bar.** Two to five choices in a well. The chosen one is `track` with an `ink-2` line and 600
  weight, so it can be told without colour. It is not green: green says "do this" or "on".
- **Switch.** Off: well, `edge` line, thumb at the start. On: accent, thumb at the end.
- **Steps.** The live sentence first, in the notice's colour. Then the steps, numbered. **One is open
  at a time**, the first by default, and it can be closed. A button follows the paragraph it belongs
  to, not the end of the step. The others show only their name.
- **Facts.** Delay and time on Windows: name at the start, value at the end, a `rule` between.
- **Phone row on Windows.** A lone phone that can be reached is the filled button: its name and its
  two digits.
- **QR code.** Dark on light in both modes, with its own quiet zone, and never under 240dp on a phone
  that has the room.

## Motion

State, never decoration, and nothing on opening a screen.

- When the state changes, the Span draws the difference from where it is now, 420 ms, decelerating.
  In Compose that is `PathMeasure`, in WinUI a composition path with `TrimStart` and `TrimEnd`.
- *Working* is the only loop: the piece crosses in 1.6 s and starts again at the phone.
- Pages slide as `docs/design/2.14.md` says. Buttons dip when pressed.
- With reduced motion every change is instant, and *Working* stands still at the crown.

## Moving the tokens

`shared/design-tokens.json` stays the one source. D2 changed the file, `Theme.kt` and
`DesignTokensTest`, which holds the one to the other, in one commit. Windows copies the same values in U3, and adds the test it lacks today.

| New name | Replaces |
|---|---|
| `ground` | `backgroundBase`, `backgroundGradientTop`, `backgroundGradientBottom` |
| `panel` | `glassFill`, `glassFillRaised` |
| `well`, `track`, `ready`, `code`, `codeInk` | new |
| `rule`, `edge` | `glassStroke`, `glassStrokeHighlight` |
| `ink`, `ink2`, `muted` | `textPrimary`, `textSecondary`, `textTertiary` |
| `accent`, `accentInk` | `accent` (same value), and the `onAccent` that was only in the apps |
| `warn`, `warnSoft`, `bad` | `warning`, `error`, `errorSubtle` |
| removed | `accentPressed`, `accentSubtle`, `glassInnerGlow`, `blur` |

The test keeps its rule and has the pairs of the table above instead of one worst ground.

## Do and don't

- **Do** change `shared/design-tokens.json` first, then both apps.
- **Do** draw the Span from the real state, and let the word beside it say the same.
- **Do** keep the action in its place when the state changes.
- **Do** mirror everything in Persian except camera frames, the QR code and the gear.
- **Do** put the plain name first and the technical name second.
- **Don't** use green for anything but the next step, "on", focus and "connected".
- **Don't** put ordinary content in a card, or a card in a card.
- **Don't** show a dash or a zero for something that was not measured.
- **Don't** add a light theme to the Windows popover: it stays one dark object on any desktop.
- **Don't** explain an option only in a tooltip.
- **Don't** add anything that implies an account, a paid tier or an upgrade.

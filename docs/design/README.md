# Design

Relay's look is decided in [`DESIGN.md`](../../DESIGN.md): a solid ground, hairlines, and the Span, the
icon's arc drawn live between phone and PC. **It is not built yet.** Both apps still draw the earlier
look, "Liquid Glass", from the files below until phases D2 (Android) and U3 (Windows).

- **Cross-platform tokens:** [`/shared/design-tokens.json`](../../shared/design-tokens.json)
- **Windows implementation:** [`Styles/Tokens.xaml`](../../windows/Relay.App/Styles/Tokens.xaml) — the
  live source of truth for the Windows app, with [`Services/Motion.cs`](../../windows/Relay.App/Services/Motion.cs)
  for its motion vocabulary.
- **Windows redesign changelog:** [`windows-redesign.md`](windows-redesign.md) — what changed in the
  popover and why, with before → after reasoning, plus what is and is not verified.
- **2.14, structure and wording:** [`2.14.md`](2.14.md) — one next step on the main screen, a
  Settings place on both apps, and every string in English and Persian. Built on Android, not yet
  on Windows.
- **Mocks & screenshots:** added here from Phase 1 as the real UI lands.

## Principles

1. **State is the content.** The Span shows it, and a word beside it says it.
2. **One next step.** At most one filled button on a screen.
3. **Restraint.** One accent colour, two weights, no cards around ordinary content, no shadow, no blur.
4. **Legibility first.** Every colour is opaque and every pair is computed.
5. **True RTL** — Persian layouts are mirrored, not just translated; numerals and QR-screen copy are locale-correct.

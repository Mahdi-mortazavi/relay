# /shared — single source of truth

Contracts both apps consume. **Never** duplicate these values into platform code without referencing this directory as the origin; when a contract changes, it changes here first and both platforms follow in the same PR.

| File | What it pins | Consumed by |
|---|---|---|
| [`qr-payload.schema.json`](qr-payload.schema.json) | Versioned QR pairing payload (JSON Schema draft-07) | Both apps' payload validators |
| [`test-vectors.json`](test-vectors.json) | Valid/invalid payloads + encoded forms | Both apps' unit tests (round-trip + rejection) |
| [`connection-states.json`](connection-states.json) | Connection state machine: states, initial state, transitions | Both apps' state-machine tests |
| [`design-tokens.json`](design-tokens.json) | Relay's look: colors, radii, spacing, motion, type | Android's theme, held to it by a test; Windows from U3 |
| [`typed-code.md`](typed-code.md) | Typed-code fallback algorithm (base32 + CRC-5 check) | Both apps' typed-code codecs |
| [`reconnect.md`](reconnect.md) | Bounded auto-reconnect schedule + recovery bound | Both apps' `ReconnectPolicy` |

## Encoding contract (QR + typed code)

- **QR:** compact JSON → UTF-8 → base64url **without padding** → QR code.
- **Round-trip tests** assert semantic equality of decoded payloads (key order and whitespace are not significant).
- **Typed-code fallback**: 8- or 10-char base32 code (alphabet excludes `O/0/I/1`) carrying host+port with a 5-bit checksum — full contract in [`typed-code.md`](typed-code.md).
- **QR text prefix:** the phone renders the QR content as `relay://p/<base64url>`; decoders accept both the prefixed and bare forms.

## Versioning

`v` is the schema version. Clients MUST reject payloads with an unknown `v` and show the "made by a newer version of Relay" message. A new field within `v:1` must be optional, be added to the schema first, and leave a released client that ignores it with a tunnel that still works; `clientAddress` did not, which is what `addr` in [`pairing-beacon.md`](pairing-beacon.md) repairs. Any other wire change bumps `v`.

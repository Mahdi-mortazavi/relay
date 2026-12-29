# ADR-0023: "Check the connection", and asking the internet when the person says so

Status: accepted, 2026-12-29

## Context

In half of the open "Connection problem" reports Relay says "Connected" and the person has no
internet. The report tells a developer where to look (`docs/diagnostics.md`), and the person nothing.
A tester also asked to see which country and address sites see, and whether WebRTC gives him away.

## Decision

A page on both apps, "Check the connection". It looks at each part of the way in order, says in one
sentence what is wrong, and offers the one thing Relay can do about it.

Some of it can only be known by asking somebody outside. "Nothing leaves the device" needs an
exception for that, and this is all of it:

- **Only when the person presses the button.** Never when the page opens, never on a timer, never
  because something failed. The page says who is asked before it is pressed.
- **What is asked:** `https://1.1.1.1/cdn-cgi/trace` for the address and country; on Windows also
  whether `9.9.9.9` and `8.8.8.8` accept a connection on port 443, the address of
  `www.cloudflare.com` from the PC's own name server, and `stun.cloudflare.com` for the leak test.
- **What they learn** is what any site learns: the address the request came from. Nothing about Relay,
  the phone or the PC is in it.
- **The answers stay on the page.** They are not in the log and not in a report, because a report is
  posted in public and the address is the person's.

## The leak test

A web page can ask a browser over WebRTC for the addresses a STUN server sees. The browser asks by
every adapter it has. Relay asks the same question by each of the PC's own adapters. An answer is a
leak: it came around the tunnel. Leak protection refuses the question on its way out.

It also asks once by the way Windows takes, which is the phone, and holds the address against the one
the web request came from. A VPN app can carry the web and send UDP beside it, by the phone's own
address. Nothing on the PC is leaking then, and a site still learns that address: a tester saw it in
2.15.0 while this page said that all was well. Two addresses in one /24 count as one, because a VPN
can have several. A different one is said as a warning and not as a fault: which of the two is the
person's own, only they can tell. When Relay itself is outside the VPN both are the phone's own: then
nothing differs, and it is the country on the page that says it. IPv6 is not asked.

What Relay can do is not send UDP at all, except lookups and what the two apps say to each other
("Block what a VPN may let out", off by default). Refusing only the STUN question would be less than
that: a site can name a relay server of its own and learn the address there. Calls and some games
need UDP, so it is for the person to choose.

This tests the PC and not the browser: an extension or a browser's own proxy can behave differently.

## Not done

- **A verdict from Windows' or Android's own connectivity check.** Both ask one company's server, which
  some networks block while everything else works. It is shown on the phone as a hint, and with a PC
  connected the sentence on top says no more than that.
- **Changing what a site sees as the location.** Relay shows it and does not disguise it.

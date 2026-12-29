# Roadmap

**🌍 English · [فارسی below](#نقشهی-راه)**

This is what Relay is going to do next, and — more usefully — *why*, and what
would have to be true first. Nothing here is a promise with a date on it. It is
a public statement of priority, so you can tell whether the thing you need is
coming, is possible, or has been ruled out.

If something you want is missing, [open an issue](https://github.com/Mahdi-mortazavi/relay/issues/new/choose).
Requests move things up this list more often than you would think.

---

## ✅ Shipping now — 2.15

| | What it means for you |
|---|---|
| **WireGuard tunnel, TCP + UDP** | Every application on the PC goes through the phone. Games, calls, installers — not only the browser. |
| **Pair by QR or two digits** | A laptop with no camera can still connect. Phones already sharing appear on the first screen, so it is usually one click. |
| **Approval on the phone** | Keys are only handed out after the person holding the phone allows it, with the requesting computer's address shown. |
| **Live statistics** | Download and upload speed, totals, tunnel latency, connection duration — read from the adapter, so they cannot drift from reality. |
| **Honest connection state** | "Connected" means a real handshake completed. If the phone stops answering, Relay says so. |
| **Follows a moving phone** | When the phone's address changes, the tunnel is re-pointed instead of dying. |
| **Past strict VPNs** | Relay's own helper lets the PC in when the phone's VPN keeps it out, without Shizuku and, from Android 11, without a cable. |
| **Check the connection** | One button finds which step fails, and what can put it right. |
| **Installs from the phone** | A PC with no internet gets Relay for Windows from the phone itself. |
| **English + Persian** | Every user-facing string, enforced by tests. |

---

## 🔨 Next

### Signed Windows installer

**Why it matters:** Windows shows a scary warning on first run, and a fair
number of people stop there. It is the single biggest thing standing between
Relay and someone who has never heard of it.

**What has to happen:** a code-signing certificate, and the release pipeline
teaching to use it. This is a cost-and-paperwork problem, not a technical one.

### Split tunnelling / per-app routing

**Why it matters:** addresses can be excluded from the tunnel, apps cannot. If you want only
your browser on the phone's connection while everything else uses the laptop's
own, you cannot have it.

**What has to happen:** the Windows client has to install routes for a subset of
traffic, and the UI has to make "which apps" a question a person can answer
without reading documentation. Tracked in [`docs/backlog.md`](docs/backlog.md).

### Strict VPNs, on every phone

**What exists:** Relay's helper, started on the phone (ADR-0018) or over a cable (ADR-0017), Shizuku (ADR-0013),
the cable itself (ADR-0014), and the VPN app's own local proxy (ADR-0010, ADR-0011).

**What has to happen:** one tester has confirmed the phone-started helper and Shizuku on a Galaxy A73. More phones and
VPN apps have to be tried, and keeping the helper after the cable is pulled (ADR-0020) has to be seen on a real
phone. See [`docs/vpn-compat.md`](docs/vpn-compat.md).

---

## 💭 Wanted, not scheduled

### Linux client — [#74](https://github.com/Mahdi-mortazavi/relay/issues/74)

The phone side is already platform-agnostic: it speaks WireGuard and a small
documented pairing protocol, both written down in [`/shared`](shared/). A Linux
client is genuinely tractable — it is a matter of someone building the client
half, and of my having a Linux machine to test it on honestly. **This is the
single best place for a contributor to make a large difference.**

### macOS client

Same story as Linux, with the added cost of Apple's signing and notarisation.

### IPv6

The tunnel carries it when the phone's connection has it. It needs real hardware
to prove: a runner has no IPv6 route.

---

## 🚫 Ruled out, on purpose

These are not "not yet". They are decisions, and reversing one needs a written
argument that beats the reasoning that produced it.

| | Why not |
|---|---|
| **Accounts, servers, cloud sync** | Nothing leaves your two devices. Any change that adds a network call to anything but your own phone needs an ADR. |
| **Telemetry or analytics** | Same rule. I would rather read your issue than your data. |
| **A system-wide proxy mode** | This was Fast Mode, and it is removed. It carried TCP only, and a stranded proxy breaks every application on the machine. [ADR-0009](docs/adr/0009-full-mode-only-and-code-pairing.md). |
| **Requiring root on the phone** | A tool most people cannot run is not a tool. |

---

## 🧭 How this list is decided

In roughly this order:

1. **Anything that makes Relay lie.** A wrong state on screen outranks a missing
   feature, always.
2. **Anything that stops someone connecting at all.** The signing warning, the
   install failures, the VPN conflict.
3. **Anything hardware has not proved.** [`docs/testing.md`](docs/testing.md)
   is the list, and it is public for exactly this reason.
4. **New capability.**

---

<div dir="rtl">

# نقشه‌ی راه

این‌جا نوشته‌ام که رله بعداً چه کار می‌کند، و مهم‌تر از آن **چرا**، و چه چیزی باید
اول درست شود. هیچ‌کدام از این‌ها قولِ تاریخ‌دار نیست. این یک اعلام عمومی از
اولویت‌هاست تا بتوانی بفهمی چیزی که لازم داری در راه است، ممکن است، یا عمداً کنار
گذاشته شده.

اگر چیزی که می‌خواهی این‌جا نیست، [یک issue باز کن](https://github.com/Mahdi-mortazavi/relay/issues/new/choose).
درخواست‌ها بیشتر از چیزی که فکر کنی جایگاه چیزها را در این فهرست بالا می‌برند.

## ✅ همین حالا منتشر شده — نسخه‌ی ۲.۱۵

- **تونل WireGuard با TCP و UDP** — همه‌ی برنامه‌های کامپیوتر از گوشی رد می‌شوند، نه فقط مرورگر.
- **جفت‌شدن با QR یا دو رقم** — لپ‌تاپ بدون دوربین هم وصل می‌شود؛ معمولاً یک کلیک کافی است.
- **تأیید روی گوشی** — کلیدها فقط بعد از اجازه‌ی شخصِ پشت گوشی داده می‌شوند.
- **آمار زنده** — سرعت، مجموع مصرف، پینگ تونل و مدت اتصال.
- **وضعیت صادقانه** — «متصل» یعنی هند‌شیک واقعی انجام شده.
- **دنبال کردن گوشی** — با تغییر آدرس گوشی، تونل منتقل می‌شود.
- **رد شدن از VPN سخت‌گیر** — دستیار خود رله، بدون Shizuku و از اندروید ۱۱ به بعد بدون کابل.
- **بررسی اتصال** — با یک دکمه معلوم می‌شود کدام بخش مشکل دارد و راه حلش چیست.
- **نصب از روی گوشی** — کامپیوتری که اینترنت ندارد، رلهٔ ویندوز را از خود گوشی می‌گیرد.
- **فارسی و انگلیسی** — هر متنی که کاربر می‌بیند، با تست تضمین شده.

## 🔨 بعدی

**نصب‌کننده‌ی امضاشده‌ی ویندوز** — هشدار ترسناک ویندوز بزرگ‌ترین مانع بین رله و
کسی است که تا حالا اسمش را نشنیده. این مسئله‌ی هزینه و کاغذبازی است، نه فنی.

**Split tunnel** — نشانی‌ها را می‌شود از تونل بیرون گذاشت، برنامه‌ها را نه. اگر بخواهی فقط مرورگرت از گوشی رد شود،
نمی‌شود.

**VPN سخت‌گیر روی همه‌ی گوشی‌ها** — دستیار رله و Shizuku را یک نفر روی Galaxy A73 تأیید کرده. باید روی
گوشی‌ها و VPNهای بیشتری امتحان شود، و ماندن دستیار بعد از جداکردن کابل هنوز روی گوشی واقعی دیده نشده.

## 💭 خواسته شده، ولی زمان‌بندی ندارد

**کلاینت لینوکس** ([#74](https://github.com/Mahdi-mortazavi/relay/issues/74)) —
سمت گوشی از قبل مستقل از پلتفرم است و پروتکل در [`/shared`](shared/) مستند شده.
**این بهترین جا برای یک مشارکت‌کننده است که تفاوت بزرگی ایجاد کند.**

**کلاینت مک** — مثل لینوکس، به‌علاوه‌ی هزینه‌ی امضا و notarization اپل.

**IPv6** — وقتی اتصال گوشی IPv6 داشته باشد از تونل رد می‌شود؛ برای اثباتش سخت‌افزار واقعی لازم است.

## 🚫 عمداً کنار گذاشته شده

- **حساب کاربری، سرور، همگام‌سازی ابری** — هیچ چیزی از دو دستگاه تو بیرون نمی‌رود.
- **تله‌متری و آنالیتیکس** — ترجیح می‌دهم issue تو را بخوانم، نه داده‌ات را.
- **حالت پروکسی سراسری** — همان Fast Mode بود و حذف شد؛ فقط TCP را عبور می‌داد و یک پروکسی رهاشده کل سیستم را خراب می‌کند.
- **نیاز به روت** — ابزاری که اکثر مردم نتوانند اجرایش کنند، ابزار نیست.

</div>

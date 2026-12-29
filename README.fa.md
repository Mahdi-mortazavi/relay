<div align="center">

<picture>
  <source media="(max-width: 640px)" srcset="docs/assets/cover-mobile.svg">
  <img src="docs/assets/cover.svg" alt="رله — اینترنت گوشی اندرویدت را با کامپیوتر ویندوزی‌ات به اشتراک بگذار، از داخل یک تونل رمزنگاری‌شدهٔ WireGuard. Relay — share your phone's internet with your PC." width="100%">
</picture>

<br>

[<img src="docs/assets/btn-windows-fa.svg" alt="دانلود رله برای ویندوز" height="46">](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-Setup-x64.exe)
&nbsp;
[<img src="docs/assets/btn-android-fa.svg" alt="دانلود رله برای اندروید" height="46">](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-android-arm64-v8a.apk)
&nbsp;
[<img src="docs/assets/btn-english.svg" alt="Read in English" height="46">](README.md)

[![Latest release](https://img.shields.io/github/v/release/Mahdi-mortazavi/relay?sort=semver&color=4ADFBF&label=release)](https://github.com/Mahdi-mortazavi/relay/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Mahdi-mortazavi/relay/total?color=4ADFBF&label=downloads)](https://github.com/Mahdi-mortazavi/relay/releases)
[![Stars](https://img.shields.io/github/stars/Mahdi-mortazavi/relay?color=4ADFBF)](https://github.com/Mahdi-mortazavi/relay/stargazers)
[![Device lab](https://github.com/Mahdi-mortazavi/relay/actions/workflows/e2e.yml/badge.svg)](https://github.com/Mahdi-mortazavi/relay/actions/workflows/e2e.yml)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-4ADFBF)](LICENSE)

</div>

<div dir="rtl" align="center">

**لپ‌تاپت اینترنت ندارد، گوشی‌ات دارد. رله با سه لمس درستش می‌کند.**<br>
اینترنت همراه، وای‌فای یا وی‌پی‌ان و فیلترشکن گوشی، برای همهٔ برنامه‌های کامپیوتر، از یک تونل رمزنگاری‌شدهٔ WireGuard.<br>
رایگان و متن‌باز. بدون روت، بدون حساب کاربری، بدون سرور.

[**دانلود**](#download) · [**چطور کار می‌کند**](#how-it-works) · [**با وی‌پی‌ان**](#share-your-phones-vpn) · [**مقایسه**](#relay-vs-tethering-hotspot-and-proxy-apps) · [**پرسش‌های رایج**](#faq) · [**توسعه‌دهنده‌ها**](#for-developers)

</div>

<br>

<div dir="rtl">

<a name="get-online-in-three-steps"></a>
## در سه قدم آنلاین شو

</div>

<div align="center">

<img src="docs/assets/relay-demo-fa.gif" alt="رله در سه قدم: روی گوشی «شروع اشتراک‌گذاری»، روی کامپیوتر انتخاب گوشی، روی گوشی «اجازه دادن»، و بعد هر دو صفحه آنلاین بودن کامپیوتر را نشان می‌دهند" width="760">

| ۳. گوشی | ۲. کامپیوتر | ۱. گوشی |
|:---:|:---:|:---:|
| **اجازه دادن** را بزن | روی گوشی‌ات در فهرست کلیک کن<br>یا دو رقمش را بنویس | **شروع اشتراک‌گذاری** را بزن |

</div>

<div dir="rtl">

دو دستگاه فقط باید به هم برسند: **همان وای‌فای**، **هات‌اسپات گوشی** یا **کابل USB**. اگر کابل
وصل باشد، رله صفحهٔ روشن‌کردن اشتراک اینترنت با USB را برایت باز می‌کند.

<a name="how-it-works"></a>
## چطور کار می‌کند

</div>

<div align="center">
<img src="docs/assets/readme/how-it-works-fa.svg" alt="نمودار کارکرد رله: اینترنت گوشی، از جمله وی‌پی‌ان، از راه یک تونل رمزنگاری‌شدهٔ WireGuard روی وای‌فای، هات‌اسپات یا USB به همهٔ برنامه‌های کامپیوتر می‌رسد." width="100%">
</div>

<div dir="rtl">

روی گوشی یک نقطهٔ پایانی کوچک WireGuard اجرا می‌شود و روی کامپیوتر یک کلاینت WireGuard که
کل سیستم را از آن عبور می‌دهد. هر جفت‌شدن کلیدهای تازه می‌سازد، گوشی پیش از ورود هر کامپیوتری
از تو اجازه می‌گیرد، و با پایان اشتراک کلیدها نابود می‌شوند. هیچ سروری در میانه نیست — و
هیچ حساب کاربری‌ای که لازمش کند.

<a name="see-it-work"></a>
**می‌خواهی کار کردنش را ببینی؟** [راهنمای چهاردقیقه‌ای کسری مکس](https://raw.githubusercontent.com/Mahdi-mortazavi/relay/main/docs/assets/relay-demo-kasra.mp4)
از نصب تا وب‌گردی را نشان می‌دهد، با روایت فارسی و زیرنویس انگلیسی. این ویدیو با نسخه‌ای قدیمی‌تر ضبط شده و ظاهر برنامه
از آن موقع عوض شده است. ممنون کسری، هم برای ویدیو و هم برای باگ‌هایی که مدام پیدا می‌کنی.

<a name="features"></a>
## چه چیزهایی می‌گیری

<table dir="rtl">
<tr>
<td width="33%" valign="top"><img src="docs/assets/readme/icon-apps.svg" width="44" alt=""><br><b>همهٔ برنامه‌ها، نه فقط مرورگر</b><br>یک تونل هم TCP و هم UDP را می‌برد: بازی، تماس، نصب‌کننده و آپدیت‌ها.</td>
<td width="33%" valign="top"><img src="docs/assets/readme/icon-status.svg" width="44" alt=""><br><b>وضعیتی که می‌شود به آن اعتماد کرد</b><br>کمان فقط وقتی کامل می‌شود که اتصال واقعاً برقرار باشد. اگر یک طرف را متوقف کنی، طرف دیگر هم می‌گوید.</td>
<td width="33%" valign="top"><img src="docs/assets/readme/icon-roam.svg" width="44" alt=""><br><b>قطع نمی‌شود</b><br>اگر نشانی گوشی عوض شود دنبالش می‌رود و از افت بسته و رفتن از وای‌فای به LTE رد می‌شود.</td>
</tr>
<tr>
<td valign="top"><img src="docs/assets/readme/icon-shield.svg" width="44" alt=""><br><b>بدون نشت، با کلید قطع اضطراری</b><br>DNS و IPv6 نمی‌توانند از کنار تونل بیرون بروند. کلید قطع اضطراری اختیاری، اگر گوشی جواب ندهد اینترنت را می‌بندد.</td>
<td valign="top"><img src="docs/assets/readme/icon-tap.svg" width="44" alt=""><br><b>همیشه یک لمس فاصله</b><br>کاشی تنظیمات سریع، ویجت و میان‌بر روی اندروید؛ برنامه‌ای در سینی سیستم ویندوز که می‌تواند با ویندوز اجرا شود.</td>
<td valign="top"><img src="docs/assets/readme/icon-globe.svg" width="44" alt=""><br><b>فارسی و English</b><br>راست‌به‌چپ درست، با پشتیبانی از TalkBack و Narrator روی هر دو پلتفرم.</td>
</tr>
</table>

<a name="share-your-phones-vpn"></a>
## اشتراک وی‌پی‌ان و فیلترشکن گوشی با کامپیوتر

رله هر اتصالی که گوشی دارد را به اشتراک می‌گذارد — **از جمله وی‌پی‌ان یا فیلترشکنش** — و مسیر
را خودش انتخاب می‌کند و هر ده ثانیه دوباره بررسی می‌کند:

| برنامهٔ وی‌پی‌انت… | چه کنی |
|---|---|
| ترافیک محلی را رد می‌کند (بیشترشان) | هیچ کاری. کار می‌کند. |
| گزینهٔ **«دسترسی شبکهٔ محلی»** / **LAN access** دارد | روشنش کن. |
| **فهرست برنامه‌ها** یا **حالت فقط-پروکسی** دارد | رله را مستثنا کن یا روی فقط-پروکسی بگذار، بعد وی‌پی‌ان را یک بار خاموش و روشن کن. رله پروکسی محلی وی‌پی‌ان را خودش پیدا می‌کند و کامپیوتر همچنان وی‌پی‌ان را می‌گیرد. |
| هیچ‌کدام را ندارد، یا «مسدود کردن اتصال‌های بدون VPN» اندروید روشن است | از **دستیار رله** استفاده کن که پایین توضیح داده شده. |

### دستیار رله، برای وی‌پی‌ان‌های سخت‌گیر

تازهٔ نسخهٔ ۲٫۱۴. دستیار بخش کوچکی از رله است که فقط اتصال کامپیوتر را از وی‌پی‌ان رد می‌کند. وی‌پی‌ان را تغییر نمی‌دهد و
اینترنت کامپیوتر همچنان از خود وی‌پی‌ان می‌گذرد. **تنظیمات ← رفع مشکل VPN** قدم‌به‌قدم کمکت می‌کند:

- **فقط با خود گوشی** (اندروید ۱۱ به بالا): یک بار با *اشکال‌زدایی بی‌سیم* اندروید جفتش کن. از آن به بعد، وقتی وی‌پی‌ان
  سخت‌گیر روشن باشد، رله دستیار را خودش روشن می‌کند. بعد از هر بار روشن شدن دوبارهٔ گوشی، باید اشکال‌زدایی بی‌سیم را یک بار روشن کنی.
- **با کابل USB** (اندروید ۱۰ به بالا): اشکال‌زدایی USB روی گوشی و `adb` روی کامپیوتر لازم دارد. **اتصال با کابل USB**
  بدون دستیار هم کار می‌کند، تا وقتی کابل وصل باشد.
- **با Shizuku یا Shevery**، اگر از قبل داری.

**چه چیزی ثابت شده:** یک آزمایش‌کننده روی Samsung Galaxy A73 کامپیوتر را از وی‌پی‌ان‌های سخت‌گیر رد کرد، هم با دستیاری که روی
گوشی روشن می‌شود و هم با Shizuku. بقیه روی شبیه‌ساز اندروید با وی‌پی‌ان آزمایشی کار کرده‌اند. اگر دستیار با کابل روشن شده
باشد، جداکردن کابل هنوز می‌تواند اتصال را قطع کند؛ گزینهٔ **دستیار تا خاموش‌شدن گوشی آماده بماند** برای همین است و هنوز روی گوشی واقعی
تأیید نشده. [جزئیات کامل سازگاری ←](docs/vpn-compat.md)

<a name="relay-vs-tethering-hotspot-and-proxy-apps"></a>
## رله در مقایسه با تترینگ، هات‌اسپات و برنامه‌های پروکسی

| | **رله** | اشتراک با USB | هات‌اسپات گوشی | برنامهٔ پروکسی |
|---|:---:|:---:|:---:|:---:|
| روی همان وای‌فای که داری کار می‌کند | ✅ | — | — | ✅ |
| روی هات‌اسپات یا کابل USB هم کار می‌کند | ✅ | فقط USB | فقط هات‌اسپات | ✅ |
| وی‌پی‌ان گوشی را هم به اشتراک می‌گذارد | ✅ بیشتر وی‌پی‌ان‌ها | ❌ معمولاً نه | ❌ معمولاً نه | ✅ |
| همهٔ برنامه‌های کامپیوتر، TCP **و** UDP | ✅ | ✅ | ✅ | ❌ فقط برنامه‌هایی که تنظیم کنی |
| رمزنگاری بین گوشی و کامپیوتر | ✅ WireGuard | — کابل | ✅ وای‌فای | ❌ معمولاً نه |
| نصب روی کامپیوتر | رله | هیچ | هیچ | تنظیم پروکسی |

<a name="download"></a>
## دانلود

| | فایل | برای |
|---|---|---|
| **ویندوز** | [**Relay-Setup-x64.exe**](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-Setup-x64.exe) | ویندوز ۱۰ و ۱۱ · فقط برای کاربر خودت نصب می‌شود، بدون نیاز به ادمین |
| **اندروید** | [**Relay-android-arm64-v8a.apk**](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-android-arm64-v8a.apk) | اندروید ۸ به بالا · تقریباً همهٔ گوشی‌های بعد از ۲۰۱۷ |
| اندروید، همهٔ پردازنده‌ها | [Relay-android-universal.apk](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-android-universal.apk) | اگر فایل بالا گفت «برنامه نصب نشد» |
| ویندوز ۳۲ بیتی | [Relay-Setup-x86.exe](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-Setup-x86.exe) | فقط اگر مطمئنی لازمش داری |

- **کامپیوترت هنوز اینترنت ندارد؟** در رلهٔ گوشی، **تنظیمات ← اتصال ← نصب رله روی رایانه** فایل نصب را می‌گیرد و نشانی‌ای می‌دهد که کامپیوتر آن را از همان‌جا باز کند.
- **به‌روزرسانی:** ویندوز وقتی وصل نیستی خودش آپدیت می‌شود. اندروید هر نسخهٔ جدید را پیشنهاد می‌دهد (اندروید نصب بی‌صدا را اجازه نمی‌دهد)، یا با [**Obtainium**](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Mahdi-mortazavi/relay) خودکارش کن.
- **بررسی فایل دانلودشده:** هر نسخه فایل [`SHA256SUMS.txt`](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/SHA256SUMS.txt) دارد.

<a name="faq"></a>
## پرسش‌های رایج

<details>
<summary><b>چطور اینترنت گوشی را بدون هات‌اسپات به کامپیوتر بدهم؟</b></summary>
<br>
هر دو را به یک وای‌فای وصل کن (یا کابل USB بزن)، در رلهٔ گوشی <b>شروع اشتراک‌گذاری</b> را بزن، در رلهٔ کامپیوتر گوشی‌ات را انتخاب کن و روی گوشی <b>اجازه دادن</b> را بزن. از این به بعد اینترنت کامپیوتر از اتصال خود گوشی بیرون می‌رود.
</details>

<details>
<summary><b>می‌توانم وی‌پی‌ان یا فیلترشکن گوشی را با کامپیوتر به اشتراک بگذارم؟</b></summary>
<br>
بله. بیشتر وی‌پی‌ان‌ها کاری لازم ندارند و سخت‌گیرها به دستیار رله نیاز دارند. بخش <a href="#share-your-phones-vpn">اشتراک وی‌پی‌ان و فیلترشکن گوشی</a> را ببین. اشتراک معمولی با USB و هات‌اسپات معمولاً وی‌پی‌ان گوشی را دور می‌زنند؛ رله ساخته شده که از داخل آن عبور کند.
</details>

<details>
<summary><b>روت، حساب کاربری یا سرور لازم دارد؟</b></summary>
<br>
نه. رله روی هر دستگاه یک برنامهٔ معمولی است. ثبت‌نام و سرور واسطی در کار نیست: ترافیک از کامپیوتر به گوشی و از آنجا بیرون می‌رود، و جای دیگری نمی‌رود.
</details>

<details>
<summary><b>رایگان است؟</b></summary>
<br>
بله. رله متن‌باز است با مجوز GPL-3.0، بدون تبلیغ، بدون اشتراک پولی و بدون ردیابی.
</details>

<details>
<summary><b>روی چه گوشی‌ها و کامپیوترهایی کار می‌کند؟</b></summary>
<br>
اندروید ۸ به بالا، و ویندوز ۱۰ و ۱۱ (۶۴ و ۳۲ بیتی). نسخهٔ لینوکس و مک در <a href="ROADMAP.md">نقشهٔ راه</a> است — کلاینت لینوکس بهترین جا برای مشارکت است.
</details>

<details>
<summary><b>ویندوز موقع نصب هشدار می‌دهد. امن است؟</b></summary>
<br>
نصب‌کننده هنوز امضای دیجیتال ندارد و SmartScreen برای هر فایل بدون امضا هشدار می‌دهد: <b>More info ← Run anyway</b> را بزن. می‌توانی اول فایل را با <code>SHA256SUMS.txt</code> همان نسخه مقایسه کنی.
</details>

<details>
<summary><b>وصل نمی‌شود. حالا چه کنم؟</b></summary>
<br>
صفحه‌های خطای رله می‌گویند چه چیزهایی را امتحان کرده و قدم بعدی چیست — <a href="docs/errors.md">توضیح همهٔ خطاها اینجاست</a>. مشکل نصب اندروید در <a href="docs/install-troubleshooting.md">راهنمای نصب</a> آمده. <b>بررسی اتصال</b> در تنظیمات هر دو برنامه همهٔ مسیر را نگاه می‌کند و می‌گوید کجا مشکل دارد. باز هم حل نشد؟ با فایل لاگ <a href="https://github.com/Mahdi-mortazavi/relay/issues/new/choose">یک issue باز کن</a> (<a href="docs/diagnostics.md">روش گرفتن لاگ</a>).
</details>

<a name="privacy"></a>
## حریم خصوصی

- **بدون حساب کاربری، سرور، تله‌متری یا آنالیتیکس.** جایی برای رفتن داده‌هایت وجود ندارد.
- **رله فقط وقتی خودت بخواهی از سروری می‌پرسد.** برای به‌روزرسانی گیت‌هاب را نگاه می‌کند. «بررسی کن» و «نشانی و کشور را نشان بده» یک بار از کلودفلر (روی کامپیوتر از کواد۹ و گوگل هم) می‌پرسند؛ مثل باز کردن یک سایت. جواب فقط در همان صفحه می‌ماند.
- **کلیدها برای هر جفت‌شدن ساخته و با پایان اشتراک‌گذاری نابود می‌شوند.** هیچ‌وقت پخش نمی‌شوند. کامپیوتری که با کد وصل می‌شود تا روی گوشی **اجازه دادن** را نزنی چیزی نمی‌گیرد، و گوشی نامش را نشان می‌دهد.
- **هیچ‌چیز بعد از بسته شدن برنامه نمی‌ماند**، مگر خودت بخواهی. یک کرش کامپیوترت را خراب نمی‌کند. دو استثنا هست که هر دو پیش‌فرض خاموش‌اند: **ماندگاری قطع اضطراری هنگام کرش** تا وقتی قطع اتصال را بزنی یا رله را دوباره باز کنی اینترنت را بسته نگه می‌دارد، و **فقط یک بار اجازه بگیر** یک سرویس کوچک ویندوز می‌گذارد که تا رله روشنش نکند کاری نمی‌کند.
- **DNS روی HTTPS پیش‌فرض خاموش است.** اگر روشنش کنی، گوشی پرسش‌های DNS کامپیوتر را به سرویسی که انتخاب کرده‌ای می‌فرستد.

## محدودیت‌های فعلی

- چند کامپیوتر می‌توانند با کد جفت شوند و هم‌زمان وصل باشند. دو کامپیوتری که *یک QR* را اسکن کنند تونل را از هم می‌گیرند.
- بعضی VPNها فقط ترافیک وب را می‌برند و UDP را با اینترنت خود گوشی بیرون می‌فرستند، و WebRTC می‌تواند نشانی واقعی شما را نشان دهد. **بررسی اتصال** روی کامپیوتر این را پیدا می‌کند و گزینهٔ **بستن چیزی که شاید از VPN رد نشود** در حریم خصوصی جلویش را می‌گیرد. تماس‌ها و بعضی بازی‌ها به UDP نیاز دارند.
- سایت‌های IPv6 فقط وقتی از تونل باز می‌شوند که اتصال خود گوشی IPv6 داشته باشد.
- تا وقتی وصلی، ویندوز فقط به تونل، شبکه‌های خصوصی (`10.x`، `172.16–31.x`، `192.168.x`) و نشانی‌هایی که استثنا کرده‌ای می‌رسد. وی‌پی‌ان دیگری روی کامپیوتر، مثل Tailscale، باید بازه‌اش استثنا شود یا گزینهٔ بستن مسیرهای دور تونل خاموش باشد.
- نصب‌کنندهٔ ویندوز فعلاً امضا ندارد؛ امضا کار بعدی [نقشهٔ راه](ROADMAP.md) است.
- آنچه هنوز روی سخت‌افزار واقعی ثابت نشده در [`docs/testing.md`](docs/testing.md) نوشته شده، نه پنهان.

<a name="contribute"></a>
## کمک کن رله بهتر شود

- **ستاره بده** و برای دوستی بفرست که لپ‌تاپش همیشه بی‌اینترنت است.
- **از وی‌پی‌انت بگو.** کدام برنامه، روی کدام گوشی، کار کرد یا نه؟ [یک issue باز کن](https://github.com/Mahdi-mortazavi/relay/issues/new/choose)؛ آزمایشگاه ما گوشی واقعی ندارد.
- **[نسخهٔ لینوکس](https://github.com/Mahdi-mortazavi/relay/issues/74) را بساز.** سمت گوشی آماده است و پروتکلش نوشته شده.
- **ترجمه کن**، یا در [Discussions](https://github.com/Mahdi-mortazavi/relay/discussions) بپرس.

<a name="for-developers"></a>
## برای توسعه‌دهنده‌ها

</div>

```text
android/   Kotlin + Jetpack Compose        windows/   .NET 8 + WinUI 3
wg/        WireGuard endpoint and client   shared/    the contract both apps are tested against
           (Go, wireguard-go + gVisor)
```

<div dir="rtl">

**مرحلهٔ بیلد محلی وجود ندارد** — CI خودش سیستم بیلد است ([ADR-0004](docs/adr/0004-github-only-build-and-release.md)).
یک برنچ push کن تا بیلد شود، روی ایمیج‌های واقعی اندروید و یک رانر واقعی ویندوز تست شود و
آمادهٔ انتشار باشد. پیش از اولین PR: اول `/shared` را تغییر بده، هر متن را به فارسی و انگلیسی
بنویس، و [`CONTRIBUTING.md`](CONTRIBUTING.md) را بخوان.

| از اینجا شروع کن | |
|---|---|
| [معماری](docs/architecture.md) · [سوابق تصمیم‌ها](docs/adr/) | اجزا چطور کنار هم قرار می‌گیرند، و چرا |
| [`shared/`](shared/) | قالب داده، قواعد جفت‌شدن، ماشین حالت، توکن‌های طراحی |
| [خطاها](docs/errors.md) · [عیب‌یابی](docs/diagnostics.md) | معنی هر خطا؛ روش خواندن لاگ کاربر |
| [تست](docs/testing.md) · [انتشار](docs/release.md) | CI چه چیزی را ثابت می‌کند و سخت‌افزار چه چیزی را |
| [`AGENTS.md`](AGENTS.md) · [`llms.txt`](llms.txt) | برای ایجنت‌ها و دستیارهای هوش مصنوعی |

</div>

<div align="center">


<br>

<img src="https://avatars.githubusercontent.com/u/127998145?v=4" width="88" alt="مهدی مرتضوی">

<div dir="rtl">

**مهدی مرتضوی** · ساختمش چون لپ‌تاپم مدام اینترنت نداشت و گوشی‌ام داشت.<br>
اگر رله کامپیوترت را آنلاین کرد، با یک ⭐ کمک کن نفر بعدی هم پیدایش کند. اگر خراب شد، [بگو](https://github.com/Mahdi-mortazavi/relay/issues/new/choose). همه‌چیز را می‌خوانم.

</div>

[![Telegram](https://img.shields.io/badge/Telegram-@Mahdi__mortazavi1-26A5E4?style=flat-square&logo=telegram&logoColor=white)](https://t.me/Mahdi_mortazavi1)
[![Community](https://img.shields.io/badge/Community-Startup_Legend-26A5E4?style=flat-square&logo=telegram&logoColor=white)](https://t.me/Startup_legend)
[![Email](https://img.shields.io/badge/Email-Get_in_touch-EA4335?style=flat-square&logo=gmail&logoColor=white)](mailto:Mahdi.mortazavi.135@gmail.com)
[![Website](https://img.shields.io/badge/Website-mahdi--mortazavi.github.io-4ADFBF?style=flat-square&logo=googlechrome&logoColor=white)](https://mahdi-mortazavi.github.io)

<div dir="rtl">

ساخت ایران · [GPL-3.0](LICENSE) · «WireGuard» علامت تجاری ثبت‌شدهٔ Jason A. Donenfeld است.

</div>

</div>

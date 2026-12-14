<div align="center">

<h1><img src="docs/media/logo.png" alt="Headlink" width="520"></h1>

**تطبيقات هاتفك على شاشة سيارتك الصينية. بدون Android Auto، وبدون CarPlay، وبدون أي محوّل.**

[![CI](https://img.shields.io/github/actions/workflow/status/headlink-app/headlink/ci.yml?branch=main&label=CI)](https://github.com/headlink-app/headlink/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/headlink-app/headlink?include_prereleases)](https://github.com/headlink-app/headlink/releases)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

[English](README.md) · [Español](README.es.md) · [Русский](README.ru.md) · العربية · [简体中文](README.zh-CN.md)

<!-- TODO(launch): interim GIF recorded with fake-car (demo data, debug build); replace with a recording on the real car showing native apps -->
<img src="docs/media/demo.gif" alt="لوحة Headlink في السيارة: تغيير السمة وشريط الملاحة خطوة بخطوة، مسجّلة من الفيديو الذي يرسله الهاتف إلى السيارة" width="720">

</div>

<div dir="rtl">

تأتي كثير من السيارات الصينية بشاشات (وحدات رئيسية) لا تدعم إلا **CarbitLink / EasyConn**، وهو بروتوكول عرض مغلق، بدلًا من Android Auto أو CarPlay. Headlink تطبيق Android مفتوح المصدر يتحدث هذا البروتوكول من جهة الهاتف، فتعرض شاشة السيارة **لوحة تحكم مصممة للسيارة والتطبيقات الحقيقية الموجودة على هاتفك**: Google Maps وWaze وYouTube وSpotify وأي تطبيق مثبّت لديك. يعمل عبر **USB أو Wi‑Fi**، بينما تبقى شاشة هاتفك مطفأة.

> **الحالة:** في مرحلة مبكرة، لكنه يُستخدم يوميًا على سيارة **Jetour X70 Plus (2023)**. من المرجّح أن تعمل شاشات أخرى تدعم CarbitLink/EasyConn، لكنها تحتاج إلى اختبار. [ساعدنا في إضافة شاشتك](#help-support-more-head-units).

## المزايا

- **التطبيقات الأصلية على شاشة السيارة** (عبر [Shizuku](https://shizuku.rikka.app/)): YouTube وMaps وWaze وSpotify… مع اللمس والتكبير بإصبعين ولوحة مفاتيح على الشاشة.
- **تقسيم الشاشة**: تطبيقان جنبًا إلى جنب (ملاحة + موسيقى)؛ اسحب الفاصل إلى ⅓ · ½ · ⅔، أو إلى الحافة لإبقاء تطبيق واحد بملء الشاشة.
- **طريقتان للتنقل بين التطبيقات**، تختارها من الهاتف: فقاعة عائمة، أو **شريط جانبي** ثابت مثل Android Auto يضم الساعة والمنعطف التالي وتطبيقاتك وزر تقسيم / ملء الشاشة والصوت والرئيسية. اسحب زر الرئيسية عبر الشاشة لنقل الشريط إلى الجانب الآخر.
- **لوحة تحكم السيارة**: ما يُشغَّل الآن مع صورة الألبوم وأزرار التحكم، وبطاقة إرشادات الاتجاهات خطوة بخطوة من Maps/Waze، وشريط تطبيقات، وسمات.
- **التحكم الصوتي من السيارة**: «انتقل إلى…»، «افتح Spotify»، «اقرأ رسائلي»، «اتصل بآنا» (يسأل قبل الاتصال)؛ تُقرأ الرسائل بصوت عالٍ مع إمكانية الرد صوتيًا.
- **شاشة الهاتف مطفأة**: كل شيء يُتحكَّم فيه من شاشة السيارة؛ لا حاجة للمس الهاتف أثناء القيادة.
- **USB أو Wi‑Fi**: يستخدم الاتصال عبر Wi‑Fi شبكة Wi‑Fi Direct مخصصة، فيحتفظ هاتفك باتصاله الخاص بالإنترنت. ترميز H.264 بمعدل 30 إطارًا في الثانية وبتأخير شبه معدوم.
- **رسوم متحركة عند البدء** مع لحن سينث قصير عند اتصال السيارة (يمكن إيقاف الموسيقى).
- **الوضع الأساسي بدون Shizuku**: لوحة التحكم، والموسيقى، وبطاقة الملاحة، والرسائل، والصوت.
- **مناسب للمطورين**: محاكي `fake-car` يتيح لك التطوير والاختبار دون سيارة.

<img src="docs/media/split-screen.jpg" alt="شاشة مقسومة في السيارة: Spotify على اليسار ومعاينة مسار Google Maps على اليمين" width="720">

## كيف يعمل

</div>

```
 Phone                                                       Head unit (CarbitLink / EasyConn)
┌──────────────────────────────────────────┐                ┌─────────────────────────────┐
│ Dashboard + native apps                  │                │                             │
│ (virtual display sized to the car screen)│── H.264 ──────▶│ shows the video stream      │
│                                          │                │                             │
│ Headlink: protocol + encoder + Shizuku   │◀─ touch/keys ──│ sends touches and buttons   │
└──────────────────────────────────────────┘  USB or Wi‑Fi  └─────────────────────────────┘
```

<div dir="rtl">

تعرف شاشة السيارة أصلًا كيف تستقبل الفيديو وترسل أحداث اللمس عبر بروتوكول CarbitLink. يعيد Headlink تنفيذ جهة الهاتف من هذا البروتوكول (موثّق في [`docs/protocol`](docs/protocol/README.md))، ويعرض لوحة التحكم الخاصة به وتطبيقاتك على شاشة افتراضية بحجم شاشة السيارة.

## المتطلبات

- هاتف Android يعمل بنظام **Android 10 أو أحدث** (12 أو أحدث للتشغيل التلقائي مع بلوتوث السيارة).
- شاشة سيارة تدعم **CarbitLink / EasyConn** (غالبًا ما تظهر على الشاشة باسم "Carbit" أو "EasyConnection").
- **[Shizuku](https://shizuku.rikka.app/)** لفتح التطبيقات الأصلية على شاشة السيارة (اختياري: الوضع الأساسي يعمل بدونه).

## التثبيت

1. نزّل أحدث ملف APK من صفحة [Releases](https://github.com/headlink-app/headlink/releases) وثبّته.
2. افتح Headlink واقبل الأذونات. يمكنك اختياريًا إعداد Shizuku باستخدام الدليل داخل التطبيق.
3. **USB:** صِل الهاتف بالسيارة. **Wi‑Fi:** من إعدادات Wi‑Fi في شاشة السيارة، انضم مرة واحدة إلى شبكة `DIRECT-hl-Headlink-XXXX` (الاسم وكلمة المرور في **شبكة Wi‑Fi للسيارة**)، ثم افتح تطبيق Carbit على شاشة السيارة.
4. اختياري ومتوقف افتراضيًا: اربط **التشغيل التلقائي** ببلوتوث سيارتك ليفتح Headlink من تلقاء نفسه (مفيد إذا ظلت شاشة السيارة تبحث عن Wi‑Fi بعد تشغيلها).

> [!TIP]
> **Wi‑Fi: افتح Headlink قبل تشغيل السيارة.** تبحث شاشات السيارات عن الشبكات المعروفة فور الإقلاع مباشرة، ثم مرة واحدة فقط كل بضع دقائق. إذا كانت الشبكة تعمل مسبقًا، تتصل السيارة خلال نحو 6 ثوانٍ. وإذا تأخر الاتصال، افتح إعدادات Wi‑Fi في شاشة السيارة وابقَ فيها حتى تنضم إلى الشبكة.

> [!NOTE]
> التطبيق (الهاتف وشاشة السيارة) متوفر بالإنجليزية والإسبانية والروسية والعربية والصينية المبسطة: يتبع لغة الهاتف أو اللغة التي تختارها في **اللغة**. الأوامر الصوتية بالإسبانية فقط حاليًا ([نرحّب بالمساعدة](CONTRIBUTING.md)).

<a id="help-support-more-head-units"></a>

## ساعدنا في دعم المزيد من شاشات السيارات

تُعلن شاشات السيارات عن أحجام شاشات وبرامج ترميز ومزايا مختلفة. إذا لم تكن شاشتك من سيارة Jetour X70 Plus:

1. في Headlink، ضمن **ساعدنا في دعم شاشات أخرى** (*Ayúdanos con otros radios*)، فعّل **تقرير التوافق** (*Informe de compatibilidad*).
2. اتصل بسيارتك مرة واحدة (USB أو Wi‑Fi)، حتى لو لم يعمل كل شيء بالكامل.
3. اضغط **إرسال التقرير** (*Enviar informe*) وراجع النص. يحتوي على طراز هاتفك والأسطر التقنية من جلساتك (البروتوكول، الشبكة، الفيديو). تُحذف عناوين MAC ومعرّفات شاشة السيارة والمفاتيح واللمسات والرسائل والوجهات. لا يُرسَل أي شيء تلقائيًا.
4. الصقه في [تقرير شاشة السيارة](https://github.com/headlink-app/headlink/issues/new?template=head_unit_report.yml).

اطّلع على [قائمة التوافق](docs/compatibility.md).

## البناء من الشيفرة المصدرية

</div>

```bash
cd app
./gradlew test                       # JVM tests: protocol, transport, app logic
./gradlew :app:installDebug          # install on a connected phone
./gradlew :tools:fake-car:installDist
# simulated head unit: see app/README.md for all options
```

<div dir="ltr">

| المسار | المحتوى |
|---|---|
| `app/app` | تطبيق Android: الواجهة، المُرمِّز، جسر Shizuku، لوحة تحكم السيارة |
| `app/core/protocol` | بروتوكول CarbitLink/EasyConn (JVM خالص، مع اختبارات) |
| `app/core/transport` | وسائل النقل عبر USB (AOA + نفق ADB) وWi‑Fi |
| `app/tools/fake-car` | محاكي شاشة السيارة للتطوير |
| `docs/protocol` | مواصفات البروتوكول |
| `docs/adr` | سجلات قرارات البنية |

</div>

<div dir="rtl">

## الأسئلة الشائعة

**هل هذا Android Auto؟** لا. Android Auto لا يعرض إلا على شاشات السيارات المعتمدة من Google. يستخدم Headlink بروتوكول CarbitLink/EasyConn الموجود أصلًا في شاشة السيارة.

**CarPlay / iPhone؟** لا. يتطلب CarPlay شريحة المصادقة MFi من Apple.

**هل أحتاج إلى صلاحيات الروت (root)؟** لا. يستخدم Shizuku صلاحيات المطوّر المدمجة في Android (تصحيح الأخطاء اللاسلكي أو أمر ADB واحد).

**هل المشروع تابع لـ Carbit أو EasyConn أو Jetour؟** لا. إنه مشروع مستقل لتحقيق التشغيل البيني.

## المساهمة

نرحّب بالاكتشافات المتعلقة بالبروتوكول، وتقارير شاشات السيارات، والترجمات، والشيفرة. اقرأ [CONTRIBUTING.md](CONTRIBUTING.md) أولًا. لمشكلات الأمان، راجع [SECURITY.md](SECURITY.md).

## الجوانب القانونية والسلامة

Headlink مشروع مستقل لتحقيق **التشغيل البيني** مع أجهزة تملكها. لا يحتوي على أي شيفرة أو ملفات ثنائية من CarbitLink/EasyConn. إن CarbitLink وEasyConn وJetour وAndroid Auto وCarPlay وأسماء التطبيقات المذكورة أعلاه علامات تجارية لأصحابها. لا تستخدم هاتفك أثناء القيادة، والتزم بالقوانين المحلية. راجع [docs/legal.md](docs/legal.md).

الأيقونات: [Material Symbols](https://github.com/google/material-design-icons) من Google (Apache 2.0). خط سمة Headlink: [Audiowide](https://fonts.google.com/specimen/Audiowide) من Astigmatic (SIL OFL 1.1).

## الترخيص

[Apache License 2.0](LICENSE)

</div>

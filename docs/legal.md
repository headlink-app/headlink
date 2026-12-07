# Legal and safety notes

- **Interoperability.** Headlink exists so that hardware you own (your car's head unit) works with independent
  software. The protocol was studied through reverse engineering for interoperability purposes only. The head unit
  is not modified, and no authentication, DRM or copy protection is circumvented.
- **No third-party code or binaries.** This repository does not contain the CarbitLink/EasyConn APK, decompiled code,
  extracted native libraries or raw captures. Documentation cites only minimal references (class names, constants,
  message layouts) needed to describe the protocol. Do not submit such material in issues or pull requests.
- **Third-party apps** are shown exactly as the user has them installed. They are not modified or patched, and no
  third-party keys, certificates or credentials are used.
- **Not affiliated.** Headlink is not affiliated with, endorsed by or sponsored by Carbit, EasyConn, Jetour, Google,
  Apple, Samsung or any other company mentioned. CarbitLink, EasyConn, Jetour, Android, Android Auto, CarPlay and all
  other trademarks belong to their respective owners and are used only to describe compatibility.
- **CarPlay** requires Apple's MFi authentication chip; it is out of scope.
- **Driver safety.** Do not operate the phone or watch video while driving. Headlink is designed so that everything is
  controlled from the head unit, but you are responsible for using it safely and in accordance with local law.
- **Privacy of logs.** Session logs (`Android/data/app.headlink/files/logs/`) and any network/USB captures may contain
  locations, contacts, notification text or device identifiers. Review and redact them before sharing; the in-app
  compatibility report already strips identifiers (see [compatibility](compatibility.md)).
- **No warranty.** The software is provided under the Apache License 2.0, "as is", without warranty of any kind.

> This is not legal advice.

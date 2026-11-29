# Game to APK
Android app: pick an HTML5 game (.zip with index.html, or a single .html), set app name + package,
build a signed APK on the device, install it.
Build: upload to GitHub -> Actions -> "Build Game to APK" -> download artifact `GameToAPK`.
(Or build with Codemagic / Termux / Android Studio: `gradle :player:assembleDebug`, copy player apk to
editor/src/main/assets/player.apk, create sign.p12 as in the workflow, then `gradle :editor:assembleDebug`.)

# متجري (Matgari)

تطبيق Android لإدارة المتاجر والمبيعات والمخزون والحسابات والمزامنة الطرفية المشفّرة عبر Google Drive (`appDataFolder`) بدون Firebase.

## المتطلبات
- **JDK 21** (مطلوب لنسخة Gradle المضمّنة `gradle-9.3.1`).
- **Android SDK** (compileSdk 36 / minSdk 24).
- ملف `debug.keystore` محلي (مُستبعد من Git) — يُولّد تلقائياً من `debug.keystore.base64` أو عبر `keytool`:
  ```bash
  base64 -d debug.keystore.base64 > debug.keystore
  ```
- للربط مع Google Sign-In/Drive محلياً، ضع `GOOGLE_WEB_CLIENT_ID` في ملف `.env` (أو في **Secrets** داخل AI Studio). للبناء والاختبار بدون حساب جوجل يكفي نسخ `.env.example` أو ترك القيمة الافتراضية الوهمية.

## بناء التطبيق وتشغيل الاختبارات

```bash
# 1) بناء نسخة التطوير (Debug APK)
./gradlew assembleDebug

# 2) تشغيل جميع الاختبارات (Unit & Robolectric)
./gradlew testDebugUnitTest

# 3) بناء نسخة ReleaseLocal المصغّرة بـ R8 وموقّعة بمفتاح debug
./gradlew assembleReleaseLocal
```

تُحفظ تقارير الاختبارات في:
`app/build/reports/tests/testDebugUnitTest/index.html`

## رفع رقم الإصدار (Versioning)
مصدر الإصدار الوحيد موجود في ملف `gradle.properties`:

```properties
MATGARI_VERSION_CODE=2
MATGARI_VERSION_NAME=1.1.0
```

عند تجهيز إصدار جديد:
1. ارفع `MATGARI_VERSION_CODE` بمقدار `+1` (عدد صحيح متزايد دائماً).
2. حدّث `MATGARI_VERSION_NAME` وفق الترقيم الدلالي (`MAJOR.MINOR.PATCH`).
3. يمكن أيضاً تمريرهما مؤقتاً من سطر الأوامر:
   ```bash
   ./gradlew assembleDebug -PMATGARI_VERSION_CODE=3 -PMATGARI_VERSION_NAME=1.2.0
   ```

> **ملاحظة لبيئة Google AI Studio**: داخل بيئة AI Studio يُولّد ملف `debug.keystore` تلقائياً قبل البناء، ويُستخدم `.env` المُدار من لوحة **Secrets** لـ `GOOGLE_WEB_CLIENT_ID`.

# Unicode Lab — آزمایشگاه کُد

یک ابزار آموزشی سمت مرورگر برای بررسی Unicode، ASCII، UTF-8، UTF-16 و نمایش بایت/بیت.

## امکانات
- تحلیل متن، اعداد، حروف و ایموجی بر اساس Code pointهای Unicode.
- شمارش خوشه‌های نوشتاری با `Intl.Segmenter` در مرورگرهای پشتیبان.
- تبدیل استاندارد UTF-8 با `TextEncoder` و نمایش HEX، Decimal و Binary.
- نمایش آموزشی UTF-16 به صورت Big Endian؛ این فقط یک شیوه نمایش بایت است و جایگزین تشخیص BOM/ترتیب بایت در فایل واقعی نیست.
- نمایش UTF-32 (Big Endian) در کنار UTF-8 و UTF-16، همراه با هشدار برای surrogate تنها (UTF-16 نامعتبر).
- **شبیه‌ساز سخت‌افزار** (تب «شبیه‌ساز سخت‌افزار»): مسیر واقعی هر بایت UTF-8 از ALU (شیفت/AND/OR) تا ثبات‌های PC/MAR/MDR/R0، گذرگاه‌های آدرس/داده/کنترل (RAS#، CAS#، WE#، CLK)، نمودار زمانی، و ماژول DRAM با ۸ تراشه که هر بیت در خازن سلول ۱T1C یک تراشه ذخیره می‌شود. این یک مدل آموزشی ۸ بیتی است؛ سخت‌افزار واقعی گذرگاه ۶۴ بیتی، burst، bank و cache هم دارد.
- **بازگردانی ۰ و ۱ به متن**: رشته‌ی بیت‌ها (UTF-8/16/32) قدم‌به‌قدم به بایت، کدپوینت و نویسه برمی‌گردد؛ ورودی نامعتبر یا overlong با پیام خطا گزارش می‌شود.
- **پرینتر سوزنی ۹ سوزنی** (تب «پرینتر سوزنی»): متن یا تصویر (با halftone Floyd–Steinberg) نقطه‌به‌نقطه چاپ می‌شود؛ چاپ روی برگه‌ی سفید مربع با تراز راست/وسط/چپ و اندازه‌ی خودکار، مراحل ۹گانه‌ی آموزشی با توضیح زنده و قطعه‌ی فعال مشخص، ذره‌بین نقطه‌ها، نمودار زمان‌بندی شلیک، نمای جلو (کاریج، ریل، تسمه، ریبون، غلتک، تراکتور)، برش جانبی سر چاپ با ۹ سوزن و سلونوئید، برد کنترل (Centronics، انکودر، موتور پله‌ای، دمای سر)، چاپ دوطرفه و فهرست قطعات.
- جدول کامل ASCII اصلی از 0 تا 127، شامل کنترل‌کدها.
- رمزگشایی UTF-8 سخت‌گیرانه با `TextDecoder`.
- بدون کتابخانه خارجی، tracker، تحلیل‌گر یا ارسال متن به سرور.

## دقت استانداردی
- Unicode فضای کد U+0000 تا U+10FFFF را تعریف می‌کند. مقادیر U+D800 تا U+DFFF surrogate هستند و Unicode scalar value نیستند.
- UTF-8 برای هر Unicode scalar value از 1 تا 4 بایت استفاده می‌کند.
- UTF-16 از یک یا دو واحد 16 بیتی استفاده می‌کند.
- ASCII اصلی 7 بیتی و شامل 128 کد است. اصطلاح «Extended ASCII» نام یک استاندارد واحد نیست.
- یک نویسه قابل مشاهده ممکن است از چند code point ساخته شده باشد؛ برای همین تعداد grapheme و code point جداگانه گزارش می‌شوند.

## منابع رسمی
- Unicode Standard: https://www.unicode.org/standard/standard.html
- Unicode Code Charts: https://www.unicode.org/charts/
- Unicode Character Database: https://www.unicode.org/ucd/
- Unicode UTF FAQ: https://www.unicode.org/faq/utf_bom.html
- RFC 3629 — UTF-8: https://www.rfc-editor.org/rfc/rfc3629
- WHATWG Encoding Standard: https://encoding.spec.whatwg.org/
- ECMA-262 — TextEncoder/TextDecoder-related platform language context: https://tc39.es/ecma262/

## اجرا
فایل `index.html` را در مرورگر باز کنید. برنامه پردازش را به صورت محلی در مرورگر انجام می‌دهد.
GitHub Actions workflow در `.github/workflows/pages.yml` برای انتشار GitHub Pages در نظر گرفته شده است. در تنظیمات مخزن، بخش **Settings → Pages → Build and deployment → Source** باید روی **GitHub Actions** باشد.


## اپ اندروید
پوشه `android/` یک پوشش WebView ساده است که همین `index.html` را به‌صورت asset بارگذاری می‌کند (Gradle فایل را هنگام build کپی می‌کند). با Android Studio پوشه `android` را باز و Sync کنید. این پوشه در محیط توسعه‌ی این تغییر build نشده است.

# eBook Lite

A lightweight, ad-free, offline-first **Android e-book reader** supporting **EPUB, MOBI, PRC, PDF, and TXT** — featuring smooth pagination, smart Text-to-Speech (TTS), intuitive reading gestures, bilingual UI (**English / Tiếng Việt**), and optional Google Drive sync.

---

## Download (`ebook-lite.apk`)

1. Open the **[Latest Release](../../releases/tag/latest)**.
2. Download **`ebook-lite.apk`** and install it on Android 8.0+ (API 26+).

> Built automatically via GitHub Actions on every push to `main` / `master`.

---

## Features

- **5 Formats, 100% Offline:** `.epub`, `.mobi`, `.prc`, `.pdf` (native `PdfRenderer` + `LruCache` + pinch-to-zoom + night invert mode), and `.txt` (auto UTF-8 / UTF-16 / Windows-1252 detection & chapter splitting).
- **Smooth Reading Experience:**
  - **Horizontal Paged mode** (zero-drift CSS multi-column layout with live finger-drag & smooth `220ms` slide), **Scroll mode**, and **Vertical Page step**.
  - 4 themes (**Light / Sepia / Gray / Dark**), 3 font families (**Serif / Sans / Mono**), customizable font size, line spacing, margins, and justification.
  - True **immersive fullscreen** with a toggle for **display cutout (punch-hole camera)** vs safe cropped top area.
  - **Screen rotation lock** and **keep screen on**.
  - **O(1) TOC indexing** for huge EPUBs (2,000+ chapters), quick chapter search, non-dismissing scrollable TOC sheet, and clickable in-book HTML links.
  - Exact **sentence/snippet position restore** & **atomic JSON writes** (`library.json`, `bookmarks_*.json`).
- **Smart Gestures:**
  - **Left-edge swipe up/down** or **hold center**: adjust reading brightness (`☀ %` HUD).
  - **2-finger pinch in/out**: decrease / increase font size (`Aa px` HUD).
  - **Swipe left/right**: turn pages in all reading modes.
  - **Volume keys**: turn pages when TTS is off; adjust speech volume when TTS is playing.
  - **Edge hold**: enable text selection / Copy only when needed (normal reading never triggers Copy popups).
- **Smart Text-to-Speech (TTS):**
  - Reads **starting from the exact visible sentence on your current screen**, highlights each sentence in warm yellow, and **auto-flips pages** (including sentences spanning 2 pages!).
  - Background playback via `Foreground Service` with lock-screen **Prev / Stop / Next** controls.
  - Language picker (`vi-VN`, `en-US`, `zh-CN`, `ja-JP`, `ko-KR`, system default), **installed voice picker**, persistent speed (`0.8x–2.0x`), and **sleep timer** (`15 / 30 / 45 / 60 min`).
  - Auto-pauses on manual swipe, headphone unplug (`ACTION_AUDIO_BECOMING_NOISY`), Bluetooth disconnect, or calls (`AudioFocus`).
- **Library & Shelves Management:**
  - Featured **Recently Read** card, **Grid / List** toggle, search & sort.
  - Smart shelves (**Reading / Unread / Read books / EPUB / MOBI / PRC / PDF / TXT**) + **custom shelves**.
  - Option to hide read books from the main list, reset progress to 0%, edit title/author, export bookmarks as Markdown.
- **Multi-Account Sync & Backup:**
  - Isolated local profiles per Google account (`AccountStore`).
  - Direct sync to a visible **`My Drive / eBook Lite`** folder (`drive.file` scope) — just tap the cloud icon and sign in with Google.
  - Instant **ZIP backup & restore** (progress-only or full with book files) — works immediately without any Google Cloud configuration.
- **Full Bilingual UI:** Complete **English** (default) and **Tiếng Việt** (`values-vi/strings.xml`) with an in-app language switcher (`🌐 Language / Ngôn ngữ`).

---

## Build from Source

Requires **JDK 17** and **Gradle 8.7** (or Android Studio):

```bash
cd android
gradle assembleDebug --no-daemon
```

Output: `android/app/build/outputs/apk/debug/app-debug.apk` (published as `ebook-lite.apk` by GitHub Actions).

## Tiếng Việt

**eBook Lite** là ứng dụng đọc sách Android gọn nhẹ, không quảng cáo, hỗ trợ offline 100% các định dạng **EPUB, MOBI, PRC, PDF, TXT**:
- **Tải APK:** Vào mục **[Releases → latest](../../releases/tag/latest)** tải **`ebook-lite.apk`**.
- **Cử chỉ nhanh:** Vuốt cạnh trái / giữ giữa để chỉnh độ sáng; kéo/thu 2 ngón đổi cỡ chữ; vuốt trái/phải lật trang; giữ mép màn hình để chọn/copy chữ; nút âm lượng lật trang khi tắt TTS (và chỉnh âm lượng khi đang nghe TTS).
- **Nghe sách TTS thông minh:** Bắt đầu từ đúng câu đang hiển thị, tô vàng chạy theo từng câu, tự lật trang khi câu vắt qua 2 trang, chạy nền có nút Trước/Dừng/Sau, chọn ngôn ngữ & giọng đọc, hẹn giờ tắt, tự dừng khi vuốt tay / rút tai nghe / có cuộc gọi.
- **Đa ngôn ngữ:** Hỗ trợ đầy đủ **Tiếng Việt** và **English** (đổi ngay trong menu **`🌐 Language / Ngôn ngữ`**).
- **Đồng bộ Google Drive:** Bấm biểu tượng **☁** để đăng nhập Google và đồng bộ trực tiếp vào thư mục **`My Drive / eBook Lite`**, hoặc dùng nút **Sao lưu / Khôi phục `.zip`**.

## Disclaimer / Miễn trừ trách nhiệm

- **EN:** This app is solely a local e-book reader tool. It does not host, store, or distribute any books or copyrighted content; users are solely responsible for the files they import.
- **VI:** Ứng dụng chỉ là công cụ đọc file cục bộ, không lưu trữ hay phân phối sách; người dùng tự chịu trách nhiệm với các file họ nhập vào.

## License & Privacy

- Licensed under the [MIT License](LICENSE).
- Privacy Policy: [PRIVACY.md](PRIVACY.md).

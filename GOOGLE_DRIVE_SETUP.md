# Hướng dẫn cấu hình Google Drive (chỉ làm 1 lần)

Sau khi chủ app làm 5 bước dưới đây, **mọi người dùng khác chỉ cần cài `ebook-lite.apk` và bấm "Đăng nhập Google & Đồng bộ"** — mỗi người sẽ có:
- **1 hồ sơ riêng biệt trên máy** (`filesDir/profiles/<hash>/`, không lẫn sách khi đổi tài khoản).
- **1 thư mục riêng `My Drive / eBoox Lite`** trên chính Google Drive của họ.

## Bước 1 — Tạo project trên Google Cloud Console
1. Mở https://console.cloud.google.com/
2. Bấm **Select a project → New Project** → đặt tên `eBoox Lite` → **Create**.

## Bước 2 — Bật Google Drive API
1. Vào **APIs & Services → Library**.
2. Tìm **`Google Drive API`** → bấm **Enable**.

## Bước 3 — Cấu hình màn hình đồng ý (OAuth consent screen)
1. Vào **APIs & Services → OAuth consent screen**.
2. Chọn **External** → **Create**.
3. Điền **App name**: `eBoox Lite`, **User support email** và **Developer email** → **Save and Continue**.
4. Ở mục **Scopes**, bấm **Add or Remove Scopes** → thêm duy nhất quyền:
   - `https://www.googleapis.com/auth/drive.file` *(chỉ cho phép truy cập đúng thư mục `eBoox Lite` do app tạo)*.
5. **Save and Continue**.
6. Nếu chỉ dùng cho gia đình/bạn bè (<100 người): thêm Gmail của họ vào mục **Test users** (dùng được ngay, không cần Google xét duyệt!).
7. Nếu muốn mở cho **tất cả mọi người**: bấm **Publish App** để chuyển sang *Production*.

## Bước 4 — Tạo OAuth 2.0 Client ID (Android)
1. Vào **APIs & Services → Credentials → Create Credentials → OAuth client ID**.
2. **Application type**: chọn **`Android`**.
3. **Package name**: `com.example.ebookreader`
4. **SHA-1 certificate fingerprint**:
   - Với bản build trên GitHub Actions, lấy SHA-1 của file `ebook-lite.apk` bằng lệnh (chạy trên máy tính có JDK hoặc trong GitHub Actions):
     ```bash
     keytool -printcert -jarfile ebook-lite.apk
     ```
   - Copy dòng `SHA1: XX:XX:...` dán vào → bấm **Create**.

## Bước 5 — Hoàn tất!
Không cần chép file `google-services.json` hay sửa code gì thêm. Từ lúc đó người dùng chỉ cần:
1. Mở **eBoox Lite** → bấm biểu tượng **☁ Đám mây** trên góc phải.
2. Bấm **Đăng nhập Google & Đồng bộ** → chọn tài khoản Google của họ → bấm **Cho phép**.

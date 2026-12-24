# eBoox Lite — Ứng dụng đọc sách Android (.epub, .mobi, .prc)

Ứng dụng đọc sách điện tử gọn nhẹ, không quảng cáo, giao diện lấy cảm hứng từ **eBoox**, hỗ trợ đầy đủ **EPUB**, **MOBI**, **PRC** (offline 100%).

## Tính năng chính
- **Đọc EPUB, MOBI, PRC** (tự động đọc bìa sách, mục lục chương, hình ảnh minh họa, font tiếng Việt UTF-8 / Windows-1252).
- **Cử chỉ vuốt chỉnh độ sáng khi đọc:**
  - **Vuốt lên ở cạnh trái** màn hình → tăng độ sáng.
  - **Vuốt xuống ở cạnh trái** màn hình → giảm độ sáng.
  - **Nhấn giữ (~0.2s) rồi vuốt lên/xuống** ở bất kỳ đâu trên màn hình → tăng/giảm độ sáng mượt mà kèm thanh hiển thị `%`.
  - Ở chế độ **Lật trang ngang**, vuốt dọc ở bất kỳ đâu cũng chỉnh độ sáng ngay lập tức.
- **Quản lý sách & kệ sách:**
  - Thẻ **Đọc gần đây** với thanh tiến độ và nút `TIẾP TỤC ›`.
  - Kệ sách thông minh (`Đang đọc`, `Chưa đọc`, `Đã hoàn thành`, `EPUB`, `MOBI`, `PRC`).
  - **Tự tạo kệ sách riêng**, phân loại sách vào kệ, nhấn giữ kệ để xóa.
  - Tìm kiếm theo tên sách / tác giả, sắp xếp theo đọc gần đây / mới thêm / tên sách / tiến độ.
  - Sửa tên sách / tác giả, đánh dấu đã xong, xem thông tin dung lượng & số chương, xóa sách.
- **Mở trực tiếp file từ Zalo / Telegram / Trình quản lý file** hoặc thêm nhiều file cùng lúc bằng nút `+`.
- **Tùy chỉnh đọc sách:**
  - 4 màu nền: **Sáng**, **Sepia**, **Xám dịu**, **Tối**.
  - 3 phông chữ: **Serif**, **Sans-serif**, **Monospace**.
  - Cỡ chữ, giãn dòng, lề trang, căn đều hai bên.
  - Chuyển đổi **Cuộn dọc** / **Lật trang ngang**.
  - **Mục lục (TOC)**, **Đánh dấu trang (Bookmark)**, **Tìm kiếm trong sách**, nút âm lượng để lật trang.
  - Tự động lưu vị trí đọc chính xác theo từng chương và phần trăm.

## Build file APK bằng GitHub Actions
1. Push code lên nhánh `main` hoặc `master` trên GitHub.
2. Vào tab **Actions** → workflow **Build Android Debug APK** tự động build (~2 phút) và phát hành file `app-debug.apk` tại mục **Releases → latest**.

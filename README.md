# IPTV_bongda (Bóng Đá TV — Android TV & GitHub Remote Config)

Giải pháp **Bóng Đá & Thể Thao** độc lập hoàn toàn cho **Android TV** (đã loại bỏ kênh TV, không phụ thuộc `github.com/leeshin5757`, không kiểm tra chữ ký `vSig`, không tải `.dex` từ xa, không MQTT/chat).

## 1. Cập nhật domain & thêm nguồn qua 1 file GitHub (`sources.json`)

Đẩy file [sources.json](file:///C:/Users/hienh/IPTV_bongda/sources.json) lên repo GitHub `Bixem159/bongda_IPTV` của bạn, app TV đã được cấu hình sẵn link Raw mặc định:
`https://raw.githubusercontent.com/Bixem159/bongda_IPTV/main/sources.json`
(có thể kiểm tra hoặc đổi lại trong mục **Cài đặt -> URL sources.json (GitHub)** ngay trên TV).

- **`domains`**: thay đổi URL cho `socolive`, `xoilac`, `onplusApi`, `onplusWeb`, `highlight24` khi site đổi tên miền (hỗ trợ danh sách nhiều URL dự phòng).
- **`extraFeeds`**: thêm nguồn mới dạng **M3U** hoặc **JSON** (`enabled: true`) để hiện thêm hàng trận đấu/highlight mà không cần build lại APK.
- **`disabledProviders`**: tạm tắt nhanh nguồn đang bảo trì (`"SoCoLive"`, `"Xôi Lạc"`, `"ON Plus"`, `"HighLight 24h"`).

## 2. Ứng dụng Android TV (`android-tv/`, package `com.iptv.bongda.tv`, `v1.1.0`)

- **UI/UX Night Stadium cho màn hình TV lớn:**
  - Thanh **Spotlight** hiển thị lớn logo 2 đội `VS`, tên trận, giải đấu, BLV, giờ đá và nguồn khi di chuyển remote.
  - Đồng hồ giờ Việt Nam (`HH:mm`), card tối giản 3 điểm nhìn, viền focus xanh ngọc `3dp` + scale `1.05x`, tối ưu giải mã ảnh bằng Coil cho thiết bị RAM 1.7 GB (Android 9+).
  - **Custom Icon & Android TV Banner** nhúng trực tiếp trong APK.
- **Trình phát Media3 ExoPlayer + Cloudflare DoH (`1.1.1.1`):**
  - Hỗ trợ HLS, FLV, DASH, MP4 kèm custom `Referer` / `User-Agent`.
  - OSD hỗ trợ **TimeBar** tua cho Highlight VOD, đổi Server, đổi Tỉ lệ (`Vừa / Đầy màn hình / Zoom 16:9`), và bảng lỗi có nút **Thử lại / Quay về** điều khiển bằng D-pad.

## 3. Backend Aggregator tùy chọn (`backend/`)

Dùng khi bạn muốn chạy thêm server Node.js cục bộ / VPS:
```powershell
cd C:\Users\hienh\IPTV_bongda\backend
node --test test/aggregator.test.mjs
node server.mjs
```

## 4. Kiểm thử Android & Build APK

```powershell
cd C:\Users\hienh\IPTV_bongda\android-tv
gradle testReleaseUnitTest assembleRelease
```
APK đã ký nằm tại `dist/BongDaTV-v1.1.0-signed.apk` (ký bằng `android-tv/keystore/bongda-tv.jks`).

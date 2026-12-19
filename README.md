# RustPrint A4

Кроссплатформенное приложение (Android + Windows x64) для точной подгонки фотографий под реальные физические размеры на листе бумаги A4 и печати/экспорта без искажения масштаба.

## Возможности
- **Точные физические размеры:** `мм`, `см`, `дюймы`, `px + DPI`, блокировка пропорций, режимы `Fit` / `Stretch` / `Crop` (со смещением).
- **Единое ядро на Rust (`rust/`):**
  - Декодирование PNG/JPEG/WebP/BMP/TIFF с учётом EXIF-ориентации.
  - Ресайз `Lanczos3` (`fast_image_resize`).
  - Генерация PDF с точным `MediaBox` A4 в типографских пунктах (`pt`), метками реза и контрольной линейкой `50 mm`.
  - Компенсация аппаратных полей принтера в `MediaBox` для печати 1:1.
  - Генератор **`PWG-Raster v2`** (`image/pwg-raster`) для прямой IPP-печати.
  - Парсер кастомных драйверов **`.ppd` / `.ppd.gz`** (`*ImageableArea`, `*MediaType`, `*Resolution`).
- **Android (`app/`):** Kotlin, Jetpack Compose, Material 3, UniFFI, сворачиваемые секции настроек, drag-and-drop по долгому нажатию с магнитным прилипанием, вынос за край A4, прямая IPP-печать (Wi-Fi Direct) и системная печать через `PrintManager`.
- **Windows 10/11 x64 (`desktop/`):** нативное приложение на `eframe`/`egui` (один portable `.exe`), прямая 1:1 GDI-печать через драйверы Windows (`DocumentPropertiesW`), библиотека PPD и прямая IPP-печать.

## Структура проекта
- `rust/` — общее ядро `photo_engine` (`cdylib` + `rlib`).
- `app/` — Android-приложение (Jetpack Compose).
- `desktop/` — Windows x64 desktop-приложение (`eframe`/`egui`).
- `scripts/build-rust.ps1` — сборка Android `.so` (`arm64-v8a`, `armeabi-v7a`, `x86_64`) и генерация UniFFI Kotlin-биндингов.
- `scripts/build-windows.ps1` — сборка `RustPrintA4.exe` (Windows x64 release).

## Сборка

### Тесты Rust-ядра
```powershell
cd rust
cargo test
```

### Android (`.so` + UniFFI + debug APK)
```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-rust.ps1
.\gradlew.bat :app:assembleDebug
```

### Windows x64 (`RustPrintA4.exe`)
```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1
```

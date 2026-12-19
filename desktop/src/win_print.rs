use std::ffi::OsStr;
use std::os::windows::ffi::OsStrExt;
use std::ptr;

use photo_engine::geometry::{calculate_layout_internal, compute_crop_rect, FitMode, LayoutInput};
use photo_engine::image_ops::decode_oriented_rgb;
use photo_engine::PdfOptions;

const PRINTER_ENUM_LOCAL: u32 = 0x00000002;
const PRINTER_ENUM_CONNECTIONS: u32 = 0x00000004;
const DM_OUT_BUFFER: u32 = 2;
const DM_IN_BUFFER: u32 = 8;
const DM_IN_PROMPT: u32 = 4;
const IDOK: i32 = 1;

const LOGPIXELSX: i32 = 88;
const LOGPIXELSY: i32 = 90;
const PHYSICALOFFSETX: i32 = 112;
const PHYSICALOFFSETY: i32 = 113;
const PHYSICALWIDTH: i32 = 110;
const PHYSICALHEIGHT: i32 = 111;
const DIB_RGB_COLORS: u32 = 0;
const SRCCOPY: u32 = 0x00CC0020;
const BI_RGB: u32 = 0;
const PS_SOLID: i32 = 0;

#[repr(C)]
struct PrinterInfo4W {
    p_printer_name: *mut u16,
    p_server_name: *mut u16,
    attributes: u32,
}

#[repr(C)]
struct DocInfoW {
    cb_size: i32,
    lpsz_doc_name: *const u16,
    lpsz_output: *const u16,
    lpsz_datatype: *const u16,
    fw_type: u32,
}

#[repr(C)]
struct BitmapInfoHeader {
    bi_size: u32,
    bi_width: i32,
    bi_height: i32,
    bi_planes: u16,
    bi_bit_count: u16,
    bi_compression: u32,
    bi_size_image: u32,
    bi_x_pels_per_meter: i32,
    bi_y_pels_per_meter: i32,
    bi_clr_used: u32,
    bi_clr_important: u32,
}

#[link(name = "winspool")]
extern "system" {
    fn EnumPrintersW(
        flags: u32,
        name: *const u16,
        level: u32,
        p_printer_enum: *mut u8,
        cb_buf: u32,
        pcb_needed: *mut u32,
        pc_returned: *mut u32,
    ) -> i32;

    fn OpenPrinterW(
        p_printer_name: *const u16,
        ph_printer: *mut *mut std::ffi::c_void,
        p_default: *const std::ffi::c_void,
    ) -> i32;

    fn ClosePrinter(h_printer: *mut std::ffi::c_void) -> i32;

    fn DocumentPropertiesW(
        hwnd: *mut std::ffi::c_void,
        h_printer: *mut std::ffi::c_void,
        p_device_name: *const u16,
        p_dev_mode_output: *mut u8,
        p_dev_mode_input: *const u8,
        f_mode: u32,
    ) -> i32;
}

#[link(name = "gdi32")]
extern "system" {
    fn CreateDCW(
        pwsz_driver: *const u16,
        pwsz_device: *const u16,
        psz_port: *const u16,
        pdm: *const u8,
    ) -> *mut std::ffi::c_void;

    fn DeleteDC(hdc: *mut std::ffi::c_void) -> i32;
    fn GetDeviceCaps(hdc: *mut std::ffi::c_void, index: i32) -> i32;
    fn StartDocW(hdc: *mut std::ffi::c_void, lpdi: *const DocInfoW) -> i32;
    fn EndDoc(hdc: *mut std::ffi::c_void) -> i32;
    fn StartPage(hdc: *mut std::ffi::c_void) -> i32;
    fn EndPage(hdc: *mut std::ffi::c_void) -> i32;
    fn AbortDoc(hdc: *mut std::ffi::c_void) -> i32;

    fn StretchDIBits(
        hdc: *mut std::ffi::c_void,
        x_dest: i32,
        y_dest: i32,
        dest_width: i32,
        dest_height: i32,
        x_src: i32,
        y_src: i32,
        src_width: i32,
        src_height: i32,
        lp_bits: *const u8,
        lpbmi: *const BitmapInfoHeader,
        i_usage: u32,
        rop: u32,
    ) -> i32;

    fn CreatePen(i_style: i32, c_width: i32, color: u32) -> *mut std::ffi::c_void;
    fn SelectObject(hdc: *mut std::ffi::c_void, h: *mut std::ffi::c_void) -> *mut std::ffi::c_void;
    fn DeleteObject(ho: *mut std::ffi::c_void) -> i32;
    fn MoveToEx(hdc: *mut std::ffi::c_void, x: i32, y: i32, lppt: *mut std::ffi::c_void) -> i32;
    fn LineTo(hdc: *mut std::ffi::c_void, x: i32, y: i32) -> i32;
}

fn to_wide(s: &str) -> Vec<u16> {
    OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
}

unsafe fn from_wide_ptr(p: *const u16) -> String {
    if p.is_null() {
        return String::new();
    }
    let mut len = 0usize;
    while *p.add(len) != 0 {
        len += 1;
    }
    String::from_utf16_lossy(std::slice::from_raw_parts(p, len))
}

pub fn list_windows_printers() -> Vec<String> {
    let flags = PRINTER_ENUM_LOCAL | PRINTER_ENUM_CONNECTIONS;
    let mut needed: u32 = 0;
    let mut returned: u32 = 0;

    unsafe {
        EnumPrintersW(flags, ptr::null(), 4, ptr::null_mut(), 0, &mut needed, &mut returned);
        if needed == 0 {
            return Vec::new();
        }
        let mut buf = vec![0u8; needed as usize];
        let ok = EnumPrintersW(
            flags,
            ptr::null(),
            4,
            buf.as_mut_ptr(),
            needed,
            &mut needed,
            &mut returned,
        );
        if ok == 0 || returned == 0 {
            return Vec::new();
        }
        let infos = std::slice::from_raw_parts(buf.as_ptr() as *const PrinterInfo4W, returned as usize);
        let mut names: Vec<String> = infos
            .iter()
            .map(|info| from_wide_ptr(info.p_printer_name))
            .filter(|n| !n.is_empty())
            .collect();
        // Put Epson printers first
        names.sort_by(|a, b| {
            let ae = a.to_lowercase().contains("epson");
            let be = b.to_lowercase().contains("epson");
            be.cmp(&ae).then_with(|| a.cmp(b))
        });
        names
    }
}

/// Opens the native Windows printer driver properties dialog (e.g. Epson Premium Glossy / High Quality)
/// and returns the resulting DEVMODE buffer if the user clicks OK.
pub fn open_printer_properties(
    printer_name: &str,
    existing_devmode: Option<&[u8]>,
) -> Result<Vec<u8>, String> {
    let wide_name = to_wide(printer_name);
    let mut h_printer: *mut std::ffi::c_void = ptr::null_mut();

    unsafe {
        if OpenPrinterW(wide_name.as_ptr(), &mut h_printer, ptr::null()) == 0 || h_printer.is_null() {
            return Err(format!("Не удалось открыть принтер «{printer_name}»"));
        }

        let size = DocumentPropertiesW(
            ptr::null_mut(),
            h_printer,
            wide_name.as_ptr(),
            ptr::null_mut(),
            ptr::null(),
            0,
        );
        if size <= 0 {
            ClosePrinter(h_printer);
            return Err("Не удалось получить размер DEVMODE принтера".to_string());
        }

        let mut out_buf = vec![0u8; size as usize];
        let (in_ptr, flags) = if let Some(prev) = existing_devmode {
            if prev.len() == size as usize {
                out_buf.copy_from_slice(prev);
                (out_buf.as_ptr(), DM_IN_BUFFER | DM_IN_PROMPT | DM_OUT_BUFFER)
            } else {
                (ptr::null(), DM_IN_PROMPT | DM_OUT_BUFFER)
            }
        } else {
            (ptr::null(), DM_IN_PROMPT | DM_OUT_BUFFER)
        };

        let res = DocumentPropertiesW(
            ptr::null_mut(),
            h_printer,
            wide_name.as_ptr(),
            out_buf.as_mut_ptr(),
            in_ptr,
            flags,
        );
        ClosePrinter(h_printer);

        if res == IDOK {
            Ok(out_buf)
        } else {
            Err("Настройка драйвера отменена".to_string())
        }
    }
}

/// Prints directly to a Windows printer via GDI at exact 1:1 physical millimeters using
/// hardware LOGPIXELSX/Y and PHYSICALOFFSETX/Y (zero spooler scaling!).
pub fn print_a4_gdi(
    printer_name: &str,
    devmode: Option<&[u8]>,
    image_bytes: &[u8],
    input: &LayoutInput,
    options: &PdfOptions,
) -> Result<String, String> {
    let layout = calculate_layout_internal(input);
    if !layout.valid {
        return Err("Некорректный макет для печати".to_string());
    }

    // Prepare oriented & cropped RGB image
    let rgb = decode_oriented_rgb(image_bytes).map_err(|e| format!("Ошибка декодирования: {e}"))?;
    let (src_w, src_h) = rgb.dimensions();
    let cropped = match input.fit_mode {
        FitMode::Crop => {
            let r = compute_crop_rect(
                src_w,
                src_h,
                layout.target_width_mm,
                layout.target_height_mm,
                input.crop_offset_x,
                input.crop_offset_y,
            );
            image::imageops::crop_imm(&rgb, r.x, r.y, r.width, r.height).to_image()
        }
        FitMode::Fit | FitMode::Stretch => rgb,
    };

    // Convert RGB8 to 24-bit BGR bottom-up DIB (4-byte aligned scanlines)
    let cw = cropped.width() as usize;
    let ch = cropped.height() as usize;
    let row_stride = (cw * 3 + 3) & !3;
    let mut dib_bits = vec![0u8; row_stride * ch];
    let src_raw = cropped.as_raw();
    for y in 0..ch {
        let src_row = (ch - 1 - y) * cw * 3;
        let dst_row = y * row_stride;
        for x in 0..cw {
            dib_bits[dst_row + x * 3] = src_raw[src_row + x * 3 + 2]; // B
            dib_bits[dst_row + x * 3 + 1] = src_raw[src_row + x * 3 + 1]; // G
            dib_bits[dst_row + x * 3 + 2] = src_raw[src_row + x * 3]; // R
        }
    }

    let bmi = BitmapInfoHeader {
        bi_size: std::mem::size_of::<BitmapInfoHeader>() as u32,
        bi_width: cw as i32,
        bi_height: ch as i32,
        bi_planes: 1,
        bi_bit_count: 24,
        bi_compression: BI_RGB,
        bi_size_image: dib_bits.len() as u32,
        bi_x_pels_per_meter: 0,
        bi_y_pels_per_meter: 0,
        bi_clr_used: 0,
        bi_clr_important: 0,
    };

    let driver_w = to_wide("WINSPOOL");
    let device_w = to_wide(printer_name);
    let doc_name_w = to_wide("RustPrint A4");

    unsafe {
        let dm_ptr = devmode.map(|b| b.as_ptr()).unwrap_or(ptr::null());
        let hdc = CreateDCW(driver_w.as_ptr(), device_w.as_ptr(), ptr::null(), dm_ptr);
        if hdc.is_null() {
            return Err(format!("Не удалось создать GDI-контекст для «{printer_name}»"));
        }

        let dpi_x = GetDeviceCaps(hdc, LOGPIXELSX).max(72) as f64;
        let dpi_y = GetDeviceCaps(hdc, LOGPIXELSY).max(72) as f64;
        let off_x = GetDeviceCaps(hdc, PHYSICALOFFSETX) as f64;
        let off_y = GetDeviceCaps(hdc, PHYSICALOFFSETY) as f64;
        let phys_w = GetDeviceCaps(hdc, PHYSICALWIDTH) as f64;
        let phys_h = GetDeviceCaps(hdc, PHYSICALHEIGHT) as f64;

        let doc_info = DocInfoW {
            cb_size: std::mem::size_of::<DocInfoW>() as i32,
            lpsz_doc_name: doc_name_w.as_ptr(),
            lpsz_output: ptr::null(),
            lpsz_datatype: ptr::null(),
            fw_type: 0,
        };

        if StartDocW(hdc, &doc_info) <= 0 {
            DeleteDC(hdc);
            return Err("Не удалось начать задание печати (StartDocW)".to_string());
        }
        if StartPage(hdc) <= 0 {
            AbortDoc(hdc);
            DeleteDC(hdc);
            return Err("Не удалось начать страницу (StartPage)".to_string());
        }

        // Exact 1:1 physical coordinates in printer device dots
        let x_dots = ((layout.placed_x_mm / 25.4) * dpi_x - off_x).round() as i32;
        let y_dots = ((layout.placed_y_mm / 25.4) * dpi_y - off_y).round() as i32;
        let w_dots = ((layout.placed_width_mm / 25.4) * dpi_x).round() as i32;
        let h_dots = ((layout.placed_height_mm / 25.4) * dpi_y).round() as i32;

        StretchDIBits(
            hdc,
            x_dots,
            y_dots,
            w_dots,
            h_dots,
            0,
            0,
            cw as i32,
            ch as i32,
            dib_bits.as_ptr(),
            &bmi,
            DIB_RGB_COLORS,
            SRCCOPY,
        );

        // Vector crop marks in exact printer dots
        if options.draw_crop_marks {
            let pen_w = ((dpi_x / 300.0).round() as i32).max(1);
            let pen = CreatePen(PS_SOLID, pen_w, 0x00000000);
            let old = SelectObject(hdc, pen);
            let gap_x = ((1.5 / 25.4) * dpi_x).round() as i32;
            let gap_y = ((1.5 / 25.4) * dpi_y).round() as i32;
            let len_x = ((5.0 / 25.4) * dpi_x).round() as i32;
            let len_y = ((5.0 / 25.4) * dpi_y).round() as i32;
            let l = x_dots;
            let r = x_dots + w_dots;
            let t = y_dots;
            let b = y_dots + h_dots;

            let line = |x1: i32, y1: i32, x2: i32, y2: i32| {
                MoveToEx(hdc, x1, y1, ptr::null_mut());
                LineTo(hdc, x2, y2);
            };
            line(l - gap_x - len_x, t, l - gap_x, t);
            line(l, t - gap_y - len_y, l, t - gap_y);
            line(r + gap_x, t, r + gap_x + len_x, t);
            line(r, t - gap_y - len_y, r, t - gap_y);
            line(l - gap_x - len_x, b, l - gap_x, b);
            line(l, b + gap_y, l, b + gap_y + len_y);
            line(r + gap_x, b, r + gap_x + len_x, b);
            line(r, b + gap_y, r, b + gap_y + len_y);

            SelectObject(hdc, old);
            DeleteObject(pen);
        }

        // Vector 50 mm calibration ruler in exact printer dots
        if options.draw_calibration_ruler {
            let cal = if input.calibration_scale.is_finite() && input.calibration_scale > 0.0 {
                input.calibration_scale.clamp(0.5, 2.0)
            } else {
                1.0
            };
            let pen_w = ((dpi_x / 250.0).round() as i32).max(1);
            let pen = CreatePen(PS_SOLID, pen_w, 0x00262626);
            let old = SelectObject(hdc, pen);

            let ruler_len = ((50.0 * cal / 25.4) * dpi_x).round() as i32;
            let margin_y = ((8.0 / 25.4) * dpi_y).round() as i32;
            let tick_big = ((2.5 / 25.4) * dpi_y).round() as i32;
            let tick_sm = ((1.2 / 25.4) * dpi_y).round() as i32;
            let page_w_dots = ((layout.page_width_mm / 25.4) * dpi_x).round() as i32;
            let page_h_dots = ((layout.page_height_mm / 25.4) * dpi_y).round() as i32;

            let y_base = (page_h_dots - margin_y - off_y.round() as i32).max(tick_big + 10);
            let x_start = ((page_w_dots - ruler_len) / 2) - off_x.round() as i32;

            MoveToEx(hdc, x_start, y_base, ptr::null_mut());
            LineTo(hdc, x_start + ruler_len, y_base);
            for i in 0..=5 {
                let tx = x_start + (ruler_len * i) / 5;
                let th = if i == 0 || i == 5 { tick_big } else { tick_sm };
                MoveToEx(hdc, tx, y_base, ptr::null_mut());
                LineTo(hdc, tx, y_base - th);
            }

            SelectObject(hdc, old);
            DeleteObject(pen);
        }

        EndPage(hdc);
        EndDoc(hdc);
        DeleteDC(hdc);

        let left_mm = (off_x / dpi_x) * 25.4;
        let top_mm = (off_y / dpi_y) * 25.4;
        let pw_mm = (phys_w / dpi_x) * 25.4;
        let ph_mm = (phys_h / dpi_y) * 25.4;
        Ok(format!(
            "Отправлено на «{printer_name}» (1:1 GDI @ {:.0}×{:.0} DPI, лист {:.0}×{:.0} мм, отступ {:.1}/{:.1} мм)",
            dpi_x, dpi_y, pw_mm, ph_mm, left_mm, top_mm
        ))
    }
}

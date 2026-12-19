#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod a4_canvas;
mod ipp_client;
mod ppd_store;
mod win_print;

use std::fs;
use std::path::Path;

use a4_canvas::{show_a4_canvas, CanvasState};
use egui::{Color32, ColorImage, Context, FontData, FontDefinitions, FontFamily, RichText, TextureHandle, TextureOptions};
use ipp_client::{print_ipp_job, probe_ipp_printer, IppPrinterInfo};
use photo_engine::image_ops::decode_oriented_rgb;
use photo_engine::{
    calculate_layout, convert_unit, export_a4_pdf, inspect_image, parse_ppd_driver, FitMode,
    ImageInfo, LayoutInput, LayoutResult, MeasurementUnit, PageOrientation, PdfOptions,
};
use ppd_store::{PpdLibrary, SavedPpdDriver};
use win_print::{list_windows_printers, open_printer_properties, print_a4_gdi};

const EPSON_PAPERS: &[(&str, &str)] = &[
    ("Epson Premium Glossy", "photographic-glossy"),
    ("Epson Ultra Glossy", "photographic-high-gloss"),
    ("Epson Premium Semigloss", "photographic-semi-gloss"),
    ("Epson Photo Paper Glossy", "photographic"),
    ("Epson Matte (Матовая)", "photographic-matte"),
    ("Photo Quality Ink Jet", "stationery-coated"),
    ("Обычная бумага (Plain Paper)", "stationery"),
    ("Конверт (Envelope)", "envelope"),
];

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("RustPrint A4 — Точная печать фото (Windows x64)")
            .with_inner_size([1240.0, 820.0])
            .with_min_inner_size([920.0, 640.0]),
        ..Default::default()
    };

    eframe::run_native(
        "RustPrint A4",
        options,
        Box::new(|cc| {
            setup_cyrillic_fonts(&cc.egui_ctx);
            Ok(Box::new(RustPrintDesktopApp::new()))
        }),
    )
}

fn setup_cyrillic_fonts(ctx: &Context) {
    let mut fonts = FontDefinitions::default();
    let candidates = [
        r"C:\Windows\Fonts\segoeui.ttf",
        r"C:\Windows\Fonts\arial.ttf",
        r"C:\Windows\Fonts\tahoma.ttf",
    ];
    for path in candidates {
        if let Ok(bytes) = fs::read(path) {
            fonts
                .font_data
                .insert("windows_ui".to_owned(), FontData::from_owned(bytes));
            fonts
                .families
                .entry(FontFamily::Proportional)
                .or_default()
                .insert(0, "windows_ui".to_owned());
            fonts
                .families
                .entry(FontFamily::Monospace)
                .or_default()
                .push("windows_ui".to_owned());
            ctx.set_fonts(fonts);
            return;
        }
    }
}

struct RustPrintDesktopApp {
    // Image state
    image_bytes: Option<Vec<u8>>,
    image_info: Option<ImageInfo>,
    image_file_name: String,
    preview_texture: Option<TextureHandle>,

    // Dimensions & layout
    width_text: String,
    height_text: String,
    unit: MeasurementUnit,
    dpi_text: String,
    lock_aspect_ratio: bool,
    fit_mode: FitMode,
    crop_offset_x: f32,
    crop_offset_y: f32,
    orientation: PageOrientation,
    non_printable_margin_mm: f32,

    // Extended positioning & bleed
    position_x_mm: Option<f64>,
    position_y_mm: Option<f64>,
    pos_x_text: String,
    pos_y_text: String,
    allow_bleed_clip: bool,

    // PDF & calibration
    draw_crop_marks: bool,
    draw_calibration_ruler: bool,
    calibration_scale: f32,
    measured_ruler_text: String,

    // Windows native printing
    win_printers: Vec<String>,
    selected_win_printer: Option<String>,
    win_devmode: Option<Vec<u8>>,

    // Custom PPD driver library
    ppd_library: PpdLibrary,
    show_ppd_details: bool,

    // Direct IPP (Wi-Fi Direct / LAN)
    ipp_host: String,
    ipp_printer: Option<IppPrinterInfo>,
    selected_media_display: String,
    selected_media_ipp: String,
    ipp_quality: i32,
    ipp_color_mode: String,

    // Canvas & status
    canvas_state: CanvasState,
    layout: LayoutResult,
    status_message: String,
    error_message: String,
}

impl RustPrintDesktopApp {
    fn new() -> Self {
        let win_printers = list_windows_printers();
        let selected_win_printer = win_printers.first().cloned();
        let ppd_library = PpdLibrary::load();

        let initial_margin = ppd_library
            .active()
            .filter(|d| d.has_a4_margins)
            .map(|d| d.max_margin_mm().clamp(0.0, 20.0))
            .unwrap_or(4.0);

        let mut app = Self {
            image_bytes: None,
            image_info: None,
            image_file_name: String::new(),
            preview_texture: None,
            width_text: "100.0".to_string(),
            height_text: "150.0".to_string(),
            unit: MeasurementUnit::Millimeters,
            dpi_text: "300".to_string(),
            lock_aspect_ratio: true,
            fit_mode: FitMode::Fit,
            crop_offset_x: 0.0,
            crop_offset_y: 0.0,
            orientation: PageOrientation::Portrait,
            non_printable_margin_mm: initial_margin,
            position_x_mm: None,
            position_y_mm: None,
            pos_x_text: String::new(),
            pos_y_text: String::new(),
            allow_bleed_clip: false,
            draw_crop_marks: true,
            draw_calibration_ruler: true,
            calibration_scale: 1.0,
            measured_ruler_text: "50.0".to_string(),
            win_printers,
            selected_win_printer,
            win_devmode: None,
            ppd_library,
            show_ppd_details: true,
            ipp_host: "192.168.223.1".to_string(),
            ipp_printer: None,
            selected_media_display: EPSON_PAPERS[0].0.to_string(),
            selected_media_ipp: EPSON_PAPERS[0].1.to_string(),
            ipp_quality: 5,
            ipp_color_mode: "color".to_string(),
            canvas_state: CanvasState::default(),
            layout: calculate_layout(LayoutInput {
                source_width_px: 0,
                source_height_px: 0,
                target_width: 100.0,
                target_height: 150.0,
                unit: MeasurementUnit::Millimeters,
                dpi: 300.0,
                fit_mode: FitMode::Fit,
                crop_offset_x: 0.0,
                crop_offset_y: 0.0,
                orientation: PageOrientation::Portrait,
                non_printable_margin_mm: initial_margin as f64,
                position_x_mm: None,
                position_y_mm: None,
                calibration_scale: 1.0,
                allow_bleed_clip: false,
            }),
            status_message: "Готово к работе. Откройте фото или перетащите файл в окно.".to_string(),
            error_message: String::new(),
        };
        app.recalculate(true);
        app
    }

    fn parse_dpi(&self) -> f64 {
        self.dpi_text
            .replace(',', ".")
            .parse::<f64>()
            .ok()
            .filter(|&v| v > 0.0)
            .unwrap_or(300.0)
    }

    fn build_layout_input(&self) -> LayoutInput {
        let (sw, sh) = self
            .image_info
            .as_ref()
            .map(|i| (i.width_px, i.height_px))
            .unwrap_or((0, 0));
        LayoutInput {
            source_width_px: sw,
            source_height_px: sh,
            target_width: self.width_text.replace(',', ".").parse::<f64>().unwrap_or(0.0),
            target_height: self.height_text.replace(',', ".").parse::<f64>().unwrap_or(0.0),
            unit: self.unit,
            dpi: self.parse_dpi(),
            fit_mode: self.fit_mode,
            crop_offset_x: self.crop_offset_x as f64,
            crop_offset_y: self.crop_offset_y as f64,
            orientation: self.orientation,
            non_printable_margin_mm: self.non_printable_margin_mm as f64,
            position_x_mm: self.position_x_mm,
            position_y_mm: self.position_y_mm,
            calibration_scale: self.calibration_scale as f64,
            allow_bleed_clip: self.allow_bleed_clip,
        }
    }

    fn build_pdf_options(&self) -> PdfOptions {
        PdfOptions {
            draw_crop_marks: self.draw_crop_marks,
            draw_calibration_ruler: self.draw_calibration_ruler,
            jpeg_quality: 95,
        }
    }

    fn recalculate(&mut self, sync_pos_text: bool) {
        self.layout = calculate_layout(self.build_layout_input());
        if sync_pos_text {
            self.pos_x_text = format!("{:.1}", self.layout.placed_x_mm);
            self.pos_y_text = format!("{:.1}", self.layout.placed_y_mm);
        }
    }

    fn load_image_from_path(&mut self, ctx: &Context, path: &Path) {
        self.error_message.clear();
        let bytes = match fs::read(path) {
            Ok(b) => b,
            Err(e) => {
                self.error_message = format!("Не удалось прочитать файл: {e}");
                return;
            }
        };
        let info = match inspect_image(bytes.clone()) {
            Ok(i) => i,
            Err(e) => {
                self.error_message = format!("Ошибка формата изображения: {e}");
                return;
            }
        };
        let rgb = match decode_oriented_rgb(&bytes) {
            Ok(r) => r,
            Err(e) => {
                self.error_message = format!("Ошибка декодирования: {e}");
                return;
            }
        };

        // Downscale preview texture if huge for snappy 60 FPS egui rendering
        let (pw, ph) = rgb.dimensions();
        let preview_rgb = if pw > 1800 || ph > 1800 {
            let scale = (1800.0 / pw as f64).min(1800.0 / ph as f64);
            let nw = (pw as f64 * scale).round().max(1.0) as u32;
            let nh = (ph as f64 * scale).round().max(1.0) as u32;
            image::imageops::resize(&rgb, nw, nh, image::imageops::FilterType::Triangle)
        } else {
            rgb
        };

        let color_img = ColorImage::from_rgb(
            [preview_rgb.width() as usize, preview_rgb.height() as usize],
            preview_rgb.as_raw(),
        );
        let tex = ctx.load_texture("a4_photo_preview", color_img, TextureOptions::LINEAR);

        let aspect = info.width_px as f64 / (info.height_px as f64).max(1.0);
        let (def_w_mm, def_h_mm) = if aspect >= 1.0 {
            (150.0, 150.0 / aspect)
        } else {
            (150.0 * aspect, 150.0)
        };
        let dpi = self.parse_dpi();
        let w_u = convert_unit(def_w_mm, MeasurementUnit::Millimeters, self.unit, dpi);
        let h_u = convert_unit(def_h_mm, MeasurementUnit::Millimeters, self.unit, dpi);

        self.image_bytes = Some(bytes);
        self.image_info = Some(info.clone());
        self.image_file_name = path
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("photo")
            .to_string();
        self.preview_texture = Some(tex);
        self.width_text = format_dim(w_u, self.unit);
        self.height_text = format_dim(h_u, self.unit);
        self.position_x_mm = None;
        self.position_y_mm = None;
        self.crop_offset_x = 0.0;
        self.crop_offset_y = 0.0;
        self.status_message = format!(
            "Загружено: {} ({} × {} px, EXIF ориентация {})",
            self.image_file_name, info.width_px, info.height_px, info.exif_orientation
        );
        self.recalculate(true);
    }

    fn align_photo(&mut self, horiz: i32, vert: i32) {
        let m = self.non_printable_margin_mm as f64;
        let pw = self.layout.page_width_mm;
        let ph = self.layout.page_height_mm;
        let iw = self.layout.placed_width_mm;
        let ih = self.layout.placed_height_mm;

        self.position_x_mm = match horiz {
            -1 => Some(m),
            1 => Some(pw - m - iw),
            _ => None,
        };
        self.position_y_mm = match vert {
            -1 => Some(m),
            1 => Some(ph - m - ih),
            _ => None,
        };
        self.recalculate(true);
    }

    fn apply_ppd(&mut self, driver: &SavedPpdDriver) {
        if driver.has_a4_margins {
            self.non_printable_margin_mm = driver.max_margin_mm().clamp(0.0, 20.0);
        }
        if let Some(dpi) = driver
            .default_resolution_dpi
            .or_else(|| driver.resolutions.iter().find(|r| (300..=360).contains(&r.dpi)).map(|r| r.dpi))
        {
            self.dpi_text = dpi.to_string();
        }
        if let Some(media) = driver
            .default_media_type
            .as_deref()
            .and_then(|kw| driver.media_types.iter().find(|m| m.keyword == kw))
            .or_else(|| driver.media_types.first())
        {
            self.selected_media_display = media.display_name.clone();
            self.selected_media_ipp = media.ipp_keyword.clone();
        }
        self.status_message = format!(
            "Активен PPD: {} • поля A4: {:.1} мм • бумаг: {}",
            driver.model_name,
            self.non_printable_margin_mm,
            driver.media_types.len()
        );
        self.recalculate(false);
    }
}

impl eframe::App for RustPrintDesktopApp {
    fn update(&mut self, ctx: &Context, _frame: &mut eframe::Frame) {
        // Support drag-and-drop image or .ppd files directly onto the window
        let dropped = ctx.input(|i| i.raw.dropped_files.clone());
        for file in dropped {
            if let Some(path) = file.path {
                let ext = path
                    .extension()
                    .and_then(|e| e.to_str())
                    .unwrap_or("")
                    .to_lowercase();
                if ext == "ppd" || ext == "gz" {
                    self.import_ppd_path(&path);
                } else {
                    self.load_image_from_path(ctx, &path);
                }
            }
        }

        // Top toolbar
        egui::TopBottomPanel::top("top_bar").show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.heading("RustPrint A4");
                ui.separator();
                if ui.button("📂 Открыть фото").clicked() {
                    if let Some(path) = rfd::FileDialog::new()
                        .add_filter("Изображения", &["png", "jpg", "jpeg", "webp", "bmp", "tif", "tiff"])
                        .pick_file()
                    {
                        self.load_image_from_path(ctx, &path);
                    }
                }

                let can_export = self.image_bytes.is_some() && self.layout.valid;
                if ui
                    .add_enabled(can_export, egui::Button::new("💾 Сохранить PDF"))
                    .clicked()
                {
                    self.save_pdf_dialog();
                }

                if ui
                    .add_enabled(
                        can_export && self.selected_win_printer.is_some(),
                        egui::Button::new("🖨 Печать 1:1 (Windows)"),
                    )
                    .clicked()
                {
                    self.print_windows_now();
                }

                ui.separator();
                ui.toggle_value(&mut self.canvas_state.move_mode, "✋ Перемещать фото");
                if ui.button("🔍 Сброс зума").clicked() {
                    self.canvas_state.zoom = 1.0;
                    self.canvas_state.pan = egui::Vec2::ZERO;
                }
            });
        });

        // Bottom status bar
        egui::TopBottomPanel::bottom("status_bar").show(ctx, |ui| {
            ui.horizontal(|ui| {
                if !self.error_message.is_empty() {
                    ui.colored_label(Color32::from_rgb(239, 83, 80), format!("⚠ {}", self.error_message));
                } else {
                    ui.label(&self.status_message);
                }
            });
        });

        // Right scrollable controls panel
        egui::SidePanel::right("controls_panel")
            .resizable(true)
            .default_width(410.0)
            .min_width(350.0)
            .show(ctx, |ui| {
                egui::ScrollArea::vertical().show(ui, |ui| {
                    self.ui_dimensions_card(ui);
                    ui.add_space(8.0);
                    self.ui_position_card(ui);
                    ui.add_space(8.0);
                    self.ui_calibration_card(ui);
                    ui.add_space(8.0);
                    self.ui_windows_print_card(ui);
                    ui.add_space(8.0);
                    self.ui_ppd_driver_card(ui);
                    ui.add_space(8.0);
                    self.ui_ipp_direct_card(ui);
                    ui.add_space(16.0);
                });
            });

        // Central A4 Preview Panel
        egui::CentralPanel::default().show(ctx, |ui| {
            // Metrics & Warning banners above canvas
            ui.label(
                RichText::new(format!(
                    "Лист A4: {:.0}×{:.0} мм ({:.2}×{:.2} pt)  •  Итог фото: {:.1}×{:.1} мм ({}×{} px)  •  Эфф. DPI: {:.0}",
                    self.layout.page_width_mm,
                    self.layout.page_height_mm,
                    self.layout.page_width_pt,
                    self.layout.page_height_pt,
                    self.layout.placed_width_mm,
                    self.layout.placed_height_mm,
                    self.layout.placed_width_px,
                    self.layout.placed_height_px,
                    self.layout.effective_dpi
                ))
                .small(),
            );

            self.ui_warning_banners(ui);
            ui.add_space(4.0);

            let mut dragged_pos: Option<(f64, f64)> = None;
            show_a4_canvas(
                ui,
                &mut self.canvas_state,
                self.preview_texture.as_ref(),
                &self.layout,
                self.fit_mode,
                self.crop_offset_x,
                self.crop_offset_y,
                self.non_printable_margin_mm,
                self.draw_crop_marks,
                self.draw_calibration_ruler,
                self.calibration_scale,
                self.allow_bleed_clip,
                &mut |x, y| {
                    dragged_pos = Some((x, y));
                },
            );
            if let Some((nx, ny)) = dragged_pos {
                let rx = (nx * 10.0).round() / 10.0;
                let ry = (ny * 10.0).round() / 10.0;
                self.position_x_mm = Some(rx);
                self.position_y_mm = Some(ry);
                self.pos_x_text = format!("{rx:.1}");
                self.pos_y_text = format!("{ry:.1}");
                self.recalculate(false);
            }
        });
    }
}

impl RustPrintDesktopApp {
    fn ui_warning_banners(&mut self, ui: &mut egui::Ui) {
        // Fit size mismatch warning
        if self.fit_mode == FitMode::Fit && self.image_info.is_some() {
            let dw = (self.layout.target_width_mm - self.layout.placed_width_mm).abs();
            let dh = (self.layout.target_height_mm - self.layout.placed_height_mm).abs();
            if dw >= 0.8 || dh >= 0.8 {
                ui.horizontal(|ui| {
                    ui.colored_label(
                        Color32::from_rgb(255, 167, 38),
                        format!(
                            "⚠ Fit уменьшил размер до {:.1}×{:.1} мм (вместо {:.1}×{:.1} мм).",
                            self.layout.placed_width_mm,
                            self.layout.placed_height_mm,
                            self.layout.target_width_mm,
                            self.layout.target_height_mm
                        ),
                    );
                    if ui.small_button("Stretch (ровно в мм)").clicked() {
                        self.fit_mode = FitMode::Stretch;
                        self.recalculate(self.position_x_mm.is_none());
                    }
                });
            }
        }

        // Crop warning
        if self.fit_mode == FitMode::Crop {
            if let Some(info) = &self.image_info {
                if info.width_px > 0 && info.height_px > 0 && self.layout.target_height_mm > 0.0 {
                    let src_a = info.width_px as f64 / info.height_px as f64;
                    let dst_a = self.layout.target_width_mm / self.layout.target_height_mm;
                    if (src_a - dst_a).abs() > 0.015 {
                        let (axis, pct) = if src_a > dst_a {
                            ("слева/справа", (((src_a - dst_a) / src_a) * 100.0).round() as i32)
                        } else {
                            ("сверху/снизу", (((dst_a - src_a) / dst_a) * 100.0).round() as i32)
                        };
                        ui.horizontal(|ui| {
                            ui.colored_label(
                                Color32::from_rgb(100, 181, 246),
                                format!("✂ Crop обрезает {axis} (~{pct}%)."),
                            );
                            if ui.small_button("Fit").clicked() {
                                self.fit_mode = FitMode::Fit;
                                self.recalculate(self.position_x_mm.is_none());
                            }
                            if ui.small_button("Stretch").clicked() {
                                self.fit_mode = FitMode::Stretch;
                                self.recalculate(self.position_x_mm.is_none());
                            }
                        });
                    }
                }
            }
        }

        if self.layout.exceeds_page_bounds && !self.allow_bleed_clip {
            ui.colored_label(
                Color32::from_rgb(239, 83, 80),
                "⛔ Фото выходит за границы листа A4. Уменьшите размер или включите «Обрезать по краю A4».",
            );
        } else if self.layout.exceeds_page_bounds && self.allow_bleed_clip {
            ui.colored_label(
                Color32::from_rgb(255, 167, 38),
                "ℹ Вынос за границы A4: полупрозрачная часть будет обрезана по краю листа.",
            );
        }

        if self.layout.enters_non_printable_zone {
            ui.colored_label(
                Color32::from_rgb(255, 183, 77),
                format!(
                    "⚠ Фото заходит в непечатаемую зону ({:.1} мм от края).",
                    self.non_printable_margin_mm
                ),
            );
        }

        if self.layout.low_dpi_warning && self.image_info.is_some() {
            ui.colored_label(
                Color32::from_rgb(255, 213, 79),
                format!(
                    "⚠ Низкое качество: {:.0} DPI (рекомендуется ≥ 180–300 DPI).",
                    self.layout.effective_dpi
                ),
            );
        }
    }

    fn ui_dimensions_card(&mut self, ui: &mut egui::Ui) {
        egui::Frame::group(ui.style()).show(ui, |ui| {
            ui.strong("1. Размеры, единицы и режим подгонки");
            ui.add_space(4.0);

            // Units
            ui.horizontal(|ui| {
                ui.label("Единицы:");
                let units = [
                    (MeasurementUnit::Millimeters, "мм"),
                    (MeasurementUnit::Centimeters, "см"),
                    (MeasurementUnit::Inches, "дюймы"),
                    (MeasurementUnit::Pixels, "px"),
                ];
                for (u, label) in units {
                    if ui.selectable_label(self.unit == u, label).clicked() && self.unit != u {
                        let dpi = self.parse_dpi();
                        let cw = self.width_text.replace(',', ".").parse::<f64>().unwrap_or(0.0);
                        let ch = self.height_text.replace(',', ".").parse::<f64>().unwrap_or(0.0);
                        let nw = convert_unit(cw, self.unit, u, dpi);
                        let nh = convert_unit(ch, self.unit, u, dpi);
                        self.unit = u;
                        self.width_text = format_dim(nw, u);
                        self.height_text = format_dim(nh, u);
                        self.recalculate(false);
                    }
                }
            });

            // Width / Lock / Height
            ui.horizontal(|ui| {
                ui.label("Ш:");
                let w_resp = ui.add(egui::TextEdit::singleline(&mut self.width_text).desired_width(82.0));
                if w_resp.changed() {
                    if self.lock_aspect_ratio {
                        if let (Some(info), Ok(wv)) = (&self.image_info, self.width_text.replace(',', ".").parse::<f64>()) {
                            if info.width_px > 0 && info.height_px > 0 && wv > 0.0 {
                                let aspect = info.width_px as f64 / info.height_px as f64;
                                self.height_text = format_dim(wv / aspect, self.unit);
                            }
                        }
                    }
                    self.recalculate(self.position_x_mm.is_none());
                }

                let lock_label = if self.lock_aspect_ratio { "🔒" } else { "🔓" };
                if ui
                    .button(lock_label)
                    .on_hover_text("Блокировка пропорций (разблокировка включает Stretch)")
                    .clicked()
                {
                    self.lock_aspect_ratio = !self.lock_aspect_ratio;
                    if self.lock_aspect_ratio {
                        if let (Some(info), Ok(wv)) = (&self.image_info, self.width_text.replace(',', ".").parse::<f64>()) {
                            if info.width_px > 0 && info.height_px > 0 && wv > 0.0 {
                                let aspect = info.width_px as f64 / info.height_px as f64;
                                self.height_text = format_dim(wv / aspect, self.unit);
                            }
                        }
                    } else if self.fit_mode == FitMode::Fit {
                        self.fit_mode = FitMode::Stretch;
                        self.status_message = "Пропорции разблокированы — включён Stretch (ровно по введённым Ш×В)".to_string();
                    }
                    self.recalculate(self.position_x_mm.is_none());
                }

                ui.label("В:");
                let h_resp = ui.add(egui::TextEdit::singleline(&mut self.height_text).desired_width(82.0));
                if h_resp.changed() {
                    if self.lock_aspect_ratio {
                        if let (Some(info), Ok(hv)) = (&self.image_info, self.height_text.replace(',', ".").parse::<f64>()) {
                            if info.width_px > 0 && info.height_px > 0 && hv > 0.0 {
                                let aspect = info.width_px as f64 / info.height_px as f64;
                                self.width_text = format_dim(hv * aspect, self.unit);
                            }
                        }
                    }
                    self.recalculate(self.position_y_mm.is_none());
                }
            });

            // DPI + Orientation
            ui.horizontal(|ui| {
                ui.label("DPI:");
                if ui.add(egui::TextEdit::singleline(&mut self.dpi_text).desired_width(60.0)).changed() {
                    self.recalculate(false);
                }
                ui.separator();
                if ui.selectable_label(self.orientation == PageOrientation::Portrait, "Книжная").clicked() {
                    self.orientation = PageOrientation::Portrait;
                    self.position_x_mm = None;
                    self.position_y_mm = None;
                    self.recalculate(true);
                }
                if ui.selectable_label(self.orientation == PageOrientation::Landscape, "Альбомная").clicked() {
                    self.orientation = PageOrientation::Landscape;
                    self.position_x_mm = None;
                    self.position_y_mm = None;
                    self.recalculate(true);
                }
            });

            // FitMode
            ui.horizontal(|ui| {
                ui.label("Режим:");
                for (m, name) in [
                    (FitMode::Fit, "Fit"),
                    (FitMode::Stretch, "Stretch"),
                    (FitMode::Crop, "Crop"),
                ] {
                    if ui.selectable_label(self.fit_mode == m, name).clicked() {
                        self.fit_mode = m;
                        self.recalculate(self.position_x_mm.is_none());
                    }
                }
            });

            if self.fit_mode == FitMode::Crop {
                if ui.add(egui::Slider::new(&mut self.crop_offset_x, -1.0..=1.0).text("Смещение X")).changed() {
                    self.recalculate(false);
                }
                if ui.add(egui::Slider::new(&mut self.crop_offset_y, -1.0..=1.0).text("Смещение Y")).changed() {
                    self.recalculate(false);
                }
            }
        });
    }

    fn ui_position_card(&mut self, ui: &mut egui::Ui) {
        egui::Frame::group(ui.style()).show(ui, |ui| {
            ui.strong("2. Позиция на листе A4 и вынос за границы");
            ui.add_space(4.0);

            // 3x3 alignment grid
            let grid = [
                [("↖ Верх-Л", -1, -1), ("↑ Верх", 0, -1), ("↗ Верх-П", 1, -1)],
                [("← Лево", -1, 0), ("⊙ Центр", 0, 0), ("→ Право", 1, 0)],
                [("↙ Низ-Л", -1, 1), ("↓ Низ", 0, 1), ("↘ Низ-П", 1, 1)],
            ];
            for row in grid {
                ui.columns(3, |cols| {
                    for (idx, (label, hx, vy)) in row.iter().enumerate() {
                        if cols[idx].button(*label).clicked() {
                            self.align_photo(*hx, *vy);
                        }
                    }
                });
            }

            ui.add_space(4.0);
            ui.horizontal(|ui| {
                ui.label("X (мм):");
                if ui.add(egui::TextEdit::singleline(&mut self.pos_x_text).desired_width(75.0)).changed() {
                    if let Ok(v) = self.pos_x_text.replace(',', ".").parse::<f64>() {
                        self.position_x_mm = Some(v);
                        self.recalculate(false);
                    }
                }
                ui.label("Y (мм):");
                if ui.add(egui::TextEdit::singleline(&mut self.pos_y_text).desired_width(75.0)).changed() {
                    if let Ok(v) = self.pos_y_text.replace(',', ".").parse::<f64>() {
                        self.position_y_mm = Some(v);
                        self.recalculate(false);
                    }
                }
            });

            if ui
                .checkbox(&mut self.allow_bleed_clip, "Обрезать по краю A4 (вынос за границы)")
                .changed()
            {
                self.recalculate(false);
            }
        });
    }

    fn ui_calibration_card(&mut self, ui: &mut egui::Ui) {
        egui::Frame::group(ui.style()).show(ui, |ui| {
            ui.strong("3. Метки реза, поля и калибровка");
            ui.add_space(4.0);

            ui.horizontal(|ui| {
                ui.checkbox(&mut self.draw_crop_marks, "Метки реза");
                ui.checkbox(&mut self.draw_calibration_ruler, "Линейка 50 мм");
            });

            if ui
                .add(egui::Slider::new(&mut self.non_printable_margin_mm, 0.0..=15.0).text("Непечатаемая зона (мм)"))
                .changed()
            {
                self.recalculate(false);
            }

            ui.horizontal(|ui| {
                if ui
                    .add(egui::Slider::new(&mut self.calibration_scale, 0.85..=1.15).text("Масштаб"))
                    .changed()
                {
                    self.recalculate(false);
                }
                if ui.small_button("1.000").clicked() {
                    self.calibration_scale = 1.0;
                    self.recalculate(false);
                }
            });

            ui.horizontal(|ui| {
                ui.label("Факт линейки 50 мм:");
                ui.add(egui::TextEdit::singleline(&mut self.measured_ruler_text).desired_width(58.0));
                if ui.button("Откалибр.").clicked() {
                    if let Ok(m) = self.measured_ruler_text.replace(',', ".").parse::<f64>() {
                        if (35.0..=65.0).contains(&m) {
                            let new_s = ((self.calibration_scale as f64) * (50.0 / m)).clamp(0.85, 1.15) as f32;
                            self.calibration_scale = new_s;
                            self.measured_ruler_text = "50.0".to_string();
                            self.status_message = format!("Калибровка обновлена: {new_s:.3} (по замеру {m:.1} мм)");
                            self.recalculate(false);
                        } else {
                            self.error_message = "Введите замер линейки от 35 до 65 мм".to_string();
                        }
                    }
                }
            });
        });
    }

    fn ui_windows_print_card(&mut self, ui: &mut egui::Ui) {
        egui::Frame::group(ui.style()).show(ui, |ui| {
            ui.strong("4. Печать Windows 1:1 (нативный GDI + драйвер Epson)");
            ui.add_space(4.0);

            ui.horizontal(|ui| {
                let current_name = self
                    .selected_win_printer
                    .clone()
                    .unwrap_or_else(|| "Нет принтеров".to_string());
                egui::ComboBox::from_id_salt("win_printer_combo")
                    .selected_text(current_name)
                    .width(230.0)
                    .show_ui(ui, |ui| {
                        for p in &self.win_printers {
                            if ui
                                .selectable_label(self.selected_win_printer.as_deref() == Some(p.as_str()), p)
                                .clicked()
                            {
                                self.selected_win_printer = Some(p.clone());
                                self.win_devmode = None;
                            }
                        }
                    });
                if ui.button("🔄").on_hover_text("Обновить список принтеров Windows").clicked() {
                    self.win_printers = list_windows_printers();
                    if self.selected_win_printer.is_none() {
                        self.selected_win_printer = self.win_printers.first().cloned();
                    }
                }
            });

            ui.horizontal(|ui| {
                if ui
                    .add_enabled(
                        self.selected_win_printer.is_some(),
                        egui::Button::new("⚙ Настройки драйвера (бумага/качество)"),
                    )
                    .clicked()
                {
                    if let Some(name) = self.selected_win_printer.clone() {
                        match open_printer_properties(&name, self.win_devmode.as_deref()) {
                            Ok(dm) => {
                                self.win_devmode = Some(dm);
                                self.error_message.clear();
                                self.status_message = format!("Настройки драйвера «{name}» сохранены для печати 1:1");
                            }
                            Err(e) => {
                                self.status_message = e;
                            }
                        }
                    }
                }
            });

            let can_print = self.image_bytes.is_some() && self.layout.valid && self.selected_win_printer.is_some();
            if ui
                .add_enabled(can_print, egui::Button::new("🖨 Печатать 1:1 через драйвер Windows"))
                .clicked()
            {
                self.print_windows_now();
            }
        });
    }

    fn ui_ppd_driver_card(&mut self, ui: &mut egui::Ui) {
        egui::Frame::group(ui.style()).show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.strong("5. Кастомные драйверы (.ppd / .ppd.gz)");
                if ui.button("📄 Загрузить PPD").clicked() {
                    if let Some(path) = rfd::FileDialog::new()
                        .add_filter("PPD драйверы", &["ppd", "gz"])
                        .pick_file()
                    {
                        self.import_ppd_path(&path);
                    }
                }
            });

            if self.ppd_library.drivers.is_empty() {
                ui.label(
                    RichText::new("Загрузите .ppd / .ppd.gz (например, Epson EcoTank L3250) — парсер Rust извлечёт реальные поля A4, бумаги и DPI.")
                        .small(),
                );
            } else {
                if ui
                    .selectable_label(self.ppd_library.active_id.is_none(), "Стандартный профиль Epson")
                    .clicked()
                {
                    self.ppd_library.active_id = None;
                    self.ppd_library.save();
                }

                let mut to_select: Option<SavedPpdDriver> = None;
                let mut to_delete: Option<String> = None;
                for d in &self.ppd_library.drivers {
                    let active = self.ppd_library.active_id.as_deref() == Some(d.id.as_str());
                    ui.horizontal(|ui| {
                        if ui
                            .selectable_label(active, format!("{} ({}, бумаг: {})", d.model_name, d.manufacturer, d.media_types.len()))
                            .clicked()
                        {
                            to_select = Some(d.clone());
                        }
                        if ui.small_button("🗑").clicked() {
                            to_delete = Some(d.id.clone());
                        }
                    });
                }

                if let Some(d) = to_select {
                    self.ppd_library.active_id = Some(d.id.clone());
                    self.ppd_library.save();
                    self.apply_ppd(&d);
                }
                if let Some(del_id) = to_delete {
                    self.ppd_library.drivers.retain(|d| d.id != del_id);
                    if self.ppd_library.active_id.as_deref() == Some(del_id.as_str()) {
                        self.ppd_library.active_id = None;
                    }
                    self.ppd_library.save();
                }

                if let Some(active) = self.ppd_library.active().cloned() {
                    ui.checkbox(&mut self.show_ppd_details, "Показать разобранные параметры PPD");
                    if self.show_ppd_details {
                        ui.label(RichText::new(format!("Модель: {}", active.nick_name)).small());
                        if active.has_a4_margins {
                            ui.label(
                                RichText::new(format!(
                                    "Поля A4: Л={:.1}  В={:.1}  П={:.1}  Н={:.1} мм",
                                    active.margin_left, active.margin_top, active.margin_right, active.margin_bottom
                                ))
                                .small(),
                            );
                        }
                        if !active.resolutions.is_empty() {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("DPI из PPD:").small());
                                for r in &active.resolutions {
                                    if ui.small_button(format!("{} DPI", r.dpi)).clicked() {
                                        self.dpi_text = r.dpi.to_string();
                                        self.recalculate(false);
                                    }
                                }
                            });
                        }
                    }
                }
            }
        });
    }

    fn ui_ipp_direct_card(&mut self, ui: &mut egui::Ui) {
        egui::Frame::group(ui.style()).show(ui, |ui| {
            ui.strong("6. Прямая IPP-печать (Wi-Fi Direct / LAN, PWG-Raster)");
            ui.add_space(4.0);

            ui.horizontal(|ui| {
                ui.label("IP:");
                ui.add(egui::TextEdit::singleline(&mut self.ipp_host).desired_width(130.0));
                if ui.button("🔍 Опросить IPP").clicked() {
                    self.error_message.clear();
                    match probe_ipp_printer(&self.ipp_host, 631) {
                        Ok(info) => {
                            let fmts = info.document_formats.join(", ");
                            self.status_message = format!(
                                "Найден IPP: {} ({}) • форматы: {}",
                                info.make_and_model,
                                info.path,
                                if fmts.is_empty() { "—" } else { &fmts }
                            );
                            self.ipp_printer = Some(info);
                        }
                        Err(e) => {
                            self.error_message = e;
                        }
                    }
                }
            });

            if let Some(p) = &self.ipp_printer {
                ui.label(
                    RichText::new(format!(
                        "Подключён: {} ({}:631{})",
                        p.make_and_model, p.host, p.path
                    ))
                    .small()
                    .color(Color32::from_rgb(129, 199, 132)),
                );
            }

            // Paper type selector (from active PPD or built-in Epson list)
            let ppd_media = self
                .ppd_library
                .active()
                .map(|d| d.media_types.clone())
                .unwrap_or_default();

            ui.horizontal(|ui| {
                ui.label("Бумага:");
                egui::ComboBox::from_id_salt("ipp_paper_combo")
                    .selected_text(&self.selected_media_display)
                    .width(240.0)
                    .show_ui(ui, |ui| {
                        if !ppd_media.is_empty() {
                            for m in &ppd_media {
                                if ui
                                    .selectable_label(self.selected_media_display == m.display_name, &m.display_name)
                                    .clicked()
                                {
                                    self.selected_media_display = m.display_name.clone();
                                    self.selected_media_ipp = m.ipp_keyword.clone();
                                }
                            }
                        } else {
                            for (label, kw) in EPSON_PAPERS {
                                if ui
                                    .selectable_label(self.selected_media_display == *label, *label)
                                    .clicked()
                                {
                                    self.selected_media_display = (*label).to_string();
                                    self.selected_media_ipp = (*kw).to_string();
                                }
                            }
                        }
                    });
            });

            ui.horizontal(|ui| {
                ui.label("Качество:");
                for (val, lbl) in [(3, "Черновик"), (4, "Стандарт"), (5, "Высокое")] {
                    if ui.selectable_label(self.ipp_quality == val, lbl).clicked() {
                        self.ipp_quality = val;
                    }
                }
            });

            ui.horizontal(|ui| {
                ui.label("Цвет:");
                for (kw, lbl) in [("color", "Цветная"), ("monochrome", "Ч/б")] {
                    if ui.selectable_label(self.ipp_color_mode == kw, lbl).clicked() {
                        self.ipp_color_mode = kw.to_string();
                    }
                }
            });

            let can_ipp = self.image_bytes.is_some() && self.layout.valid && self.ipp_printer.is_some();
            if ui
                .add_enabled(can_ipp, egui::Button::new("📡 Отправить напрямую по IPP"))
                .clicked()
            {
                if let (Some(printer), Some(bytes)) = (self.ipp_printer.clone(), self.image_bytes.as_deref()) {
                    let input = self.build_layout_input();
                    let opts = self.build_pdf_options();
                    match print_ipp_job(
                        &printer,
                        bytes,
                        &input,
                        &opts,
                        &self.selected_media_ipp,
                        self.ipp_quality,
                        &self.ipp_color_mode,
                    ) {
                        Ok(msg) => {
                            self.error_message.clear();
                            self.status_message = msg;
                        }
                        Err(e) => {
                            self.error_message = e;
                        }
                    }
                }
            }
        });
    }

    fn import_ppd_path(&mut self, path: &Path) {
        self.error_message.clear();
        let bytes = match fs::read(path) {
            Ok(b) => b,
            Err(e) => {
                self.error_message = format!("Не удалось прочитать PPD: {e}");
                return;
            }
        };
        let parsed = match parse_ppd_driver(bytes) {
            Ok(p) => p,
            Err(e) => {
                self.error_message = format!("Ошибка разбора PPD: {e}");
                return;
            }
        };
        let fname = path
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("driver.ppd")
            .to_string();
        let saved = SavedPpdDriver::from_parsed(fname, &parsed);
        self.ppd_library
            .drivers
            .retain(|d| !(d.model_name == saved.model_name && d.file_name == saved.file_name));
        self.ppd_library.drivers.insert(0, saved.clone());
        self.ppd_library.active_id = Some(saved.id.clone());
        self.ppd_library.save();
        self.apply_ppd(&saved);
    }

    fn save_pdf_dialog(&mut self) {
        let Some(bytes) = self.image_bytes.as_ref() else {
            return;
        };
        if let Some(save_path) = rfd::FileDialog::new()
            .set_file_name("RustPrint_A4.pdf")
            .add_filter("PDF документ", &["pdf"])
            .save_file()
        {
            match export_a4_pdf(bytes.clone(), self.build_layout_input(), self.build_pdf_options()) {
                Ok(pdf) => match fs::write(&save_path, &pdf) {
                    Ok(_) => {
                        self.error_message.clear();
                        self.status_message = format!(
                            "PDF сохранён: {} ({} КБ)",
                            save_path.display(),
                            pdf.len() / 1024
                        );
                    }
                    Err(e) => {
                        self.error_message = format!("Ошибка записи PDF: {e}");
                    }
                },
                Err(e) => {
                    self.error_message = format!("Ошибка генерации PDF: {e}");
                }
            }
        }
    }

    fn print_windows_now(&mut self) {
        let (Some(printer), Some(bytes)) = (self.selected_win_printer.clone(), self.image_bytes.as_deref()) else {
            return;
        };
        match print_a4_gdi(
            &printer,
            self.win_devmode.as_deref(),
            bytes,
            &self.build_layout_input(),
            &self.build_pdf_options(),
        ) {
            Ok(msg) => {
                self.error_message.clear();
                self.status_message = msg;
            }
            Err(e) => {
                self.error_message = e;
            }
        }
    }
}

fn format_dim(val: f64, unit: MeasurementUnit) -> String {
    match unit {
        MeasurementUnit::Pixels => format!("{val:.0}"),
        MeasurementUnit::Inches | MeasurementUnit::Centimeters => format!("{val:.2}"),
        MeasurementUnit::Millimeters => format!("{val:.1}"),
    }
}

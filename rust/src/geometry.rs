pub const MM_PER_INCH: f64 = 25.4;
pub const PT_PER_INCH: f64 = 72.0;
pub const A4_SHORT_MM: f64 = 210.0;
pub const A4_LONG_MM: f64 = 297.0;
pub const LOW_DPI_THRESHOLD: f64 = 180.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MeasurementUnit {
    Millimeters,
    Centimeters,
    Inches,
    Pixels,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FitMode {
    Crop,
    Fit,
    Stretch,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PageOrientation {
    Portrait,
    Landscape,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LayoutInput {
    pub source_width_px: u32,
    pub source_height_px: u32,
    pub target_width: f64,
    pub target_height: f64,
    pub unit: MeasurementUnit,
    pub dpi: f64,
    pub fit_mode: FitMode,
    pub crop_offset_x: f64,
    pub crop_offset_y: f64,
    pub orientation: PageOrientation,
    pub non_printable_margin_mm: f64,
    pub position_x_mm: Option<f64>,
    pub position_y_mm: Option<f64>,
    pub calibration_scale: f64,
    pub allow_bleed_clip: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LayoutResult {
    pub page_width_mm: f64,
    pub page_height_mm: f64,
    pub page_width_pt: f64,
    pub page_height_pt: f64,
    pub target_width_mm: f64,
    pub target_height_mm: f64,
    pub placed_x_mm: f64,
    pub placed_y_mm: f64,
    pub placed_width_mm: f64,
    pub placed_height_mm: f64,
    pub placed_width_px: u32,
    pub placed_height_px: u32,
    pub placed_x_pt: f64,
    pub placed_y_pt: f64,
    pub placed_width_pt: f64,
    pub placed_height_pt: f64,
    pub effective_dpi: f64,
    pub low_dpi_warning: bool,
    pub exceeds_page_bounds: bool,
    pub enters_non_printable_zone: bool,
    pub valid: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CropRectPx {
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
}

pub fn mm_to_px(mm: f64, dpi: f64) -> f64 {
    (mm / MM_PER_INCH) * dpi
}

pub fn px_to_mm(px: f64, dpi: f64) -> f64 {
    (px / dpi) * MM_PER_INCH
}

pub fn mm_to_pt(mm: f64) -> f64 {
    (mm / MM_PER_INCH) * PT_PER_INCH
}

pub fn unit_to_mm(value: f64, unit: MeasurementUnit, dpi: f64) -> f64 {
    match unit {
        MeasurementUnit::Millimeters => value,
        MeasurementUnit::Centimeters => value * 10.0,
        MeasurementUnit::Inches => value * MM_PER_INCH,
        MeasurementUnit::Pixels => {
            if dpi > 0.0 {
                px_to_mm(value, dpi)
            } else {
                0.0
            }
        }
    }
}

pub fn mm_to_unit(mm: f64, unit: MeasurementUnit, dpi: f64) -> f64 {
    match unit {
        MeasurementUnit::Millimeters => mm,
        MeasurementUnit::Centimeters => mm / 10.0,
        MeasurementUnit::Inches => mm / MM_PER_INCH,
        MeasurementUnit::Pixels => mm_to_px(mm, dpi),
    }
}

pub fn page_size_mm(orientation: PageOrientation) -> (f64, f64) {
    match orientation {
        PageOrientation::Portrait => (A4_SHORT_MM, A4_LONG_MM),
        PageOrientation::Landscape => (A4_LONG_MM, A4_SHORT_MM),
    }
}

pub fn compute_crop_rect(
    src_w: u32,
    src_h: u32,
    dst_w_mm: f64,
    dst_h_mm: f64,
    offset_x: f64,
    offset_y: f64,
) -> CropRectPx {
    if src_w == 0 || src_h == 0 || dst_w_mm <= 0.0 || dst_h_mm <= 0.0 {
        return CropRectPx {
            x: 0,
            y: 0,
            width: src_w.max(1),
            height: src_h.max(1),
        };
    }

    let src_aspect = src_w as f64 / src_h as f64;
    let dst_aspect = dst_w_mm / dst_h_mm;

    if (src_aspect - dst_aspect).abs() < 1e-6 {
        return CropRectPx {
            x: 0,
            y: 0,
            width: src_w,
            height: src_h,
        };
    }

    if src_aspect > dst_aspect {
        // Source is wider: crop horizontally
        let crop_h = src_h;
        let crop_w = ((src_h as f64) * dst_aspect).round().clamp(1.0, src_w as f64) as u32;
        let max_shift = (src_w - crop_w) as f64;
        let norm = (offset_x.clamp(-1.0, 1.0) + 1.0) * 0.5;
        let x = (max_shift * norm).round().clamp(0.0, max_shift) as u32;
        CropRectPx {
            x,
            y: 0,
            width: crop_w,
            height: crop_h,
        }
    } else {
        // Source is taller: crop vertically
        let crop_w = src_w;
        let crop_h = ((src_w as f64) / dst_aspect).round().clamp(1.0, src_h as f64) as u32;
        let max_shift = (src_h - crop_h) as f64;
        let norm = (offset_y.clamp(-1.0, 1.0) + 1.0) * 0.5;
        let y = (max_shift * norm).round().clamp(0.0, max_shift) as u32;
        CropRectPx {
            x: 0,
            y,
            width: crop_w,
            height: crop_h,
        }
    }
}

pub fn calculate_layout_internal(input: &LayoutInput) -> LayoutResult {
    let dpi = if input.dpi.is_finite() && input.dpi > 0.0 {
        input.dpi
    } else {
        300.0
    };
    let calibration = if input.calibration_scale.is_finite() && input.calibration_scale > 0.0 {
        input.calibration_scale.clamp(0.5, 2.0)
    } else {
        1.0
    };
    let margin = if input.non_printable_margin_mm.is_finite() && input.non_printable_margin_mm >= 0.0 {
        input.non_printable_margin_mm
    } else {
        4.0
    };

    let (page_w_mm, page_h_mm) = page_size_mm(input.orientation);
    let page_w_pt = mm_to_pt(page_w_mm);
    let page_h_pt = mm_to_pt(page_h_mm);

    let raw_target_w_mm = if input.target_width.is_finite() {
        unit_to_mm(input.target_width, input.unit, dpi)
    } else {
        0.0
    };
    let raw_target_h_mm = if input.target_height.is_finite() {
        unit_to_mm(input.target_height, input.unit, dpi)
    } else {
        0.0
    };

    let box_w_mm = raw_target_w_mm.max(0.0);
    let box_h_mm = raw_target_h_mm.max(0.0);

    // Apply FitMode to get uncalibrated placed dimensions inside the target box
    let (uncalibrated_w_mm, uncalibrated_h_mm, used_src_w, used_src_h) =
        if box_w_mm <= 0.0 || box_h_mm <= 0.0 || input.source_width_px == 0 || input.source_height_px == 0 {
            (box_w_mm, box_h_mm, input.source_width_px as f64, input.source_height_px as f64)
        } else {
            match input.fit_mode {
                FitMode::Crop => {
                    let crop = compute_crop_rect(
                        input.source_width_px,
                        input.source_height_px,
                        box_w_mm,
                        box_h_mm,
                        input.crop_offset_x,
                        input.crop_offset_y,
                    );
                    (box_w_mm, box_h_mm, crop.width as f64, crop.height as f64)
                }
                FitMode::Fit => {
                    let src_w = input.source_width_px as f64;
                    let src_h = input.source_height_px as f64;
                    let scale = (box_w_mm / src_w).min(box_h_mm / src_h);
                    (src_w * scale, src_h * scale, src_w, src_h)
                }
                FitMode::Stretch => {
                    (box_w_mm, box_h_mm, input.source_width_px as f64, input.source_height_px as f64)
                }
            }
        };

    // Apply printer calibration scale
    let placed_w_mm = uncalibrated_w_mm * calibration;
    let placed_h_mm = uncalibrated_h_mm * calibration;

    // Default to centered on the A4 sheet if no custom coordinates provided
    let placed_x_mm = match input.position_x_mm {
        Some(x) if x.is_finite() => x,
        _ => (page_w_mm - placed_w_mm) * 0.5,
    };
    let placed_y_mm = match input.position_y_mm {
        Some(y) if y.is_finite() => y,
        _ => (page_h_mm - placed_h_mm) * 0.5,
    };

    let placed_w_px = mm_to_px(uncalibrated_w_mm, dpi).round().max(0.0) as u32;
    let placed_h_px = mm_to_px(uncalibrated_h_mm, dpi).round().max(0.0) as u32;

    let placed_x_pt = mm_to_pt(placed_x_mm);
    let placed_y_pt = mm_to_pt(placed_y_mm);
    let placed_w_pt = mm_to_pt(placed_w_mm);
    let placed_h_pt = mm_to_pt(placed_h_mm);

    let effective_dpi = if uncalibrated_w_mm > 0.0 && uncalibrated_h_mm > 0.0 && used_src_w > 0.0 && used_src_h > 0.0 {
        let dpi_x = used_src_w / (uncalibrated_w_mm / MM_PER_INCH);
        let dpi_y = used_src_h / (uncalibrated_h_mm / MM_PER_INCH);
        dpi_x.min(dpi_y)
    } else {
        0.0
    };

    let eps = 1e-4;
    let positive_size = raw_target_w_mm > eps && raw_target_h_mm > eps && placed_w_mm > eps && placed_h_mm > eps;
    let exceeds_page_bounds = !positive_size
        || placed_x_mm < -eps
        || placed_y_mm < -eps
        || (placed_x_mm + placed_w_mm) > (page_w_mm + eps)
        || (placed_y_mm + placed_h_mm) > (page_h_mm + eps);

    let enters_non_printable_zone = !exceeds_page_bounds
        && (placed_x_mm < margin - eps
            || placed_y_mm < margin - eps
            || (placed_x_mm + placed_w_mm) > (page_w_mm - margin + eps)
            || (placed_y_mm + placed_h_mm) > (page_h_mm - margin + eps));

    let low_dpi_warning = effective_dpi > 0.0 && effective_dpi < LOW_DPI_THRESHOLD;

    let overlaps_page = positive_size
        && (placed_x_mm + placed_w_mm) > eps
        && placed_x_mm < (page_w_mm - eps)
        && (placed_y_mm + placed_h_mm) > eps
        && placed_y_mm < (page_h_mm - eps);

    let is_valid = input.source_width_px > 0
        && input.source_height_px > 0
        && positive_size
        && (!exceeds_page_bounds || (input.allow_bleed_clip && overlaps_page));

    LayoutResult {
        page_width_mm: page_w_mm,
        page_height_mm: page_h_mm,
        page_width_pt: page_w_pt,
        page_height_pt: page_h_pt,
        target_width_mm: box_w_mm,
        target_height_mm: box_h_mm,
        placed_x_mm,
        placed_y_mm,
        placed_width_mm: placed_w_mm,
        placed_height_mm: placed_h_mm,
        placed_width_px: placed_w_px,
        placed_height_px: placed_h_px,
        placed_x_pt,
        placed_y_pt,
        placed_width_pt: placed_w_pt,
        placed_height_pt: placed_h_pt,
        effective_dpi,
        low_dpi_warning,
        exceeds_page_bounds,
        enters_non_printable_zone,
        valid: is_valid,
    }
}

use egui::{Color32, Pos2, Rect, Sense, Stroke, TextureHandle, Ui, Vec2};
use photo_engine::{FitMode, LayoutResult};

const SNAP_THRESHOLD_MM: f64 = 3.0;

pub struct CanvasState {
    pub zoom: f32,
    pub pan: Vec2,
    pub move_mode: bool,
    pub is_dragging_photo: bool,
    pub drag_accum_x_mm: f64,
    pub drag_accum_y_mm: f64,
    pub snap_guide_x_mm: Option<f64>,
    pub snap_guide_y_mm: Option<f64>,
}

impl Default for CanvasState {
    fn default() -> Self {
        Self {
            zoom: 1.0,
            pan: Vec2::ZERO,
            move_mode: false,
            is_dragging_photo: false,
            drag_accum_x_mm: 0.0,
            drag_accum_y_mm: 0.0,
            snap_guide_x_mm: None,
            snap_guide_y_mm: None,
        }
    }
}

#[allow(clippy::too_many_arguments)]
pub fn show_a4_canvas(
    ui: &mut Ui,
    canvas_state: &mut CanvasState,
    texture: Option<&TextureHandle>,
    layout: &LayoutResult,
    fit_mode: FitMode,
    crop_offset_x: f32,
    crop_offset_y: f32,
    non_printable_margin_mm: f32,
    draw_crop_marks: bool,
    draw_calibration_ruler: bool,
    calibration_scale: f32,
    allow_bleed_clip: bool,
    on_dragged: &mut dyn FnMut(f64, f64),
) {
    let available = ui.available_size();
    let canvas_size = Vec2::new(available.x.max(280.0), available.y.max(360.0));
    let (response, painter) = ui.allocate_painter(canvas_size, Sense::click_and_drag());
    let rect = response.rect;

    // Background
    painter.rect_filled(rect, 8.0, Color32::from_rgb(36, 40, 48));

    // Scroll wheel zoom
    if response.hovered() {
        let scroll = ui.input(|i| i.smooth_scroll_delta.y);
        if scroll.abs() > 0.1 {
            let factor = (1.0 + scroll * 0.002).clamp(0.85, 1.15);
            canvas_state.zoom = (canvas_state.zoom * factor).clamp(0.5, 5.0);
            if canvas_state.zoom <= 1.01 {
                canvas_state.pan = Vec2::ZERO;
            }
        }
    }

    let page_w_mm = layout.page_width_mm as f32;
    let page_h_mm = layout.page_height_mm as f32;
    let padding = 28.0;
    let base_px_per_mm = ((rect.width() - padding * 2.0) / page_w_mm)
        .min((rect.height() - padding * 2.0) / page_h_mm)
        .max(0.5);
    let px_per_mm = base_px_per_mm * canvas_state.zoom;

    let sheet_w = page_w_mm * px_per_mm;
    let sheet_h = page_h_mm * px_per_mm;
    let sheet_center = rect.center() + canvas_state.pan;
    let sheet_rect = Rect::from_center_size(sheet_center, Vec2::new(sheet_w, sheet_h));

    // Pointer interaction:
    // - Right or middle drag pans the canvas
    // - Left drag moves the photo ONLY when move_mode is ON or Shift is held (prevents accidental scatter!)
    let shift_held = ui.input(|i| i.modifiers.shift);
    let allow_photo_drag = texture.is_some() && (canvas_state.move_mode || shift_held);

    if response.drag_started_by(egui::PointerButton::Primary) && allow_photo_drag {
        canvas_state.is_dragging_photo = true;
        canvas_state.drag_accum_x_mm = layout.placed_x_mm;
        canvas_state.drag_accum_y_mm = layout.placed_y_mm;
        canvas_state.snap_guide_x_mm = None;
        canvas_state.snap_guide_y_mm = None;
    }

    if response.dragged_by(egui::PointerButton::Primary) && canvas_state.is_dragging_photo {
        let delta = response.drag_delta();
        canvas_state.drag_accum_x_mm += (delta.x / px_per_mm) as f64;
        canvas_state.drag_accum_y_mm += (delta.y / px_per_mm) as f64;

        let page_w = layout.page_width_mm;
        let page_h = layout.page_height_mm;
        let img_w = layout.placed_width_mm;
        let img_h = layout.placed_height_mm;
        let margin = non_printable_margin_mm as f64;

        let mut snapped_x = canvas_state.drag_accum_x_mm;
        let mut guide_x = None;
        let x_targets = [
            ((page_w - img_w) * 0.5, page_w * 0.5),
            (margin, margin),
            (page_w - margin - img_w, page_w - margin),
            (0.0, 0.0),
            (page_w - img_w, page_w),
        ];
        for (cand, guide) in x_targets {
            if (canvas_state.drag_accum_x_mm - cand).abs() <= SNAP_THRESHOLD_MM {
                snapped_x = cand;
                guide_x = Some(guide);
                break;
            }
        }

        let mut snapped_y = canvas_state.drag_accum_y_mm;
        let mut guide_y = None;
        let y_targets = [
            ((page_h - img_h) * 0.5, page_h * 0.5),
            (margin, margin),
            (page_h - margin - img_h, page_h - margin),
            (0.0, 0.0),
            (page_h - img_h, page_h),
        ];
        for (cand, guide) in y_targets {
            if (canvas_state.drag_accum_y_mm - cand).abs() <= SNAP_THRESHOLD_MM {
                snapped_y = cand;
                guide_y = Some(guide);
                break;
            }
        }

        canvas_state.snap_guide_x_mm = guide_x;
        canvas_state.snap_guide_y_mm = guide_y;
        on_dragged(snapped_x, snapped_y);
    }

    if response.drag_stopped() {
        canvas_state.is_dragging_photo = false;
        canvas_state.snap_guide_x_mm = None;
        canvas_state.snap_guide_y_mm = None;
    }

    if response.dragged_by(egui::PointerButton::Secondary)
        || response.dragged_by(egui::PointerButton::Middle)
        || (response.dragged_by(egui::PointerButton::Primary) && !canvas_state.is_dragging_photo && canvas_state.zoom > 1.01)
    {
        canvas_state.pan += response.drag_delta();
    }

    // Drop shadow
    painter.rect_filled(
        sheet_rect.translate(Vec2::new(5.0, 7.0)),
        2.0,
        Color32::from_black_alpha(90),
    );

    // White A4 sheet
    painter.rect_filled(sheet_rect, 0.0, Color32::WHITE);

    // Non-printable margin dashed border
    if non_printable_margin_mm > 0.0 {
        let m_px = non_printable_margin_mm * px_per_mm;
        let margin_rect = sheet_rect.shrink(m_px);
        if margin_rect.width() > 2.0 && margin_rect.height() > 2.0 {
            let color = if layout.enters_non_printable_zone {
                Color32::from_rgb(230, 81, 0)
            } else {
                Color32::from_rgb(160, 160, 160)
            };
            draw_dashed_rect(&painter, margin_rect, Stroke::new(1.2_f32, color), 6.0, 4.0);
        }
    }

    // Placed photo rect
    if layout.placed_width_mm > 0.0 && layout.placed_height_mm > 0.0 {
        let img_min = Pos2::new(
            sheet_rect.min.x + layout.placed_x_mm as f32 * px_per_mm,
            sheet_rect.min.y + layout.placed_y_mm as f32 * px_per_mm,
        );
        let img_size = Vec2::new(
            layout.placed_width_mm as f32 * px_per_mm,
            layout.placed_height_mm as f32 * px_per_mm,
        );
        let img_rect = Rect::from_min_size(img_min, img_size);

        // Compute UV crop rect for Crop mode
        let uv_rect = if let Some(tex) = texture {
            let tex_size = tex.size_vec2();
            if fit_mode == FitMode::Crop && tex_size.x > 0.0 && tex_size.y > 0.0 && layout.target_height_mm > 0.0 {
                let src_aspect = tex_size.x / tex_size.y;
                let dst_aspect = (layout.target_width_mm / layout.target_height_mm) as f32;
                if (src_aspect - dst_aspect).abs() < 1e-4 {
                    Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0))
                } else if src_aspect > dst_aspect {
                    let frac_w = (dst_aspect / src_aspect).clamp(0.01, 1.0);
                    let norm = (crop_offset_x.clamp(-1.0, 1.0) + 1.0) * 0.5;
                    let u0 = (1.0 - frac_w) * norm;
                    Rect::from_min_max(Pos2::new(u0, 0.0), Pos2::new(u0 + frac_w, 1.0))
                } else {
                    let frac_h = (src_aspect / dst_aspect).clamp(0.01, 1.0);
                    let norm = (crop_offset_y.clamp(-1.0, 1.0) + 1.0) * 0.5;
                    let v0 = (1.0 - frac_h) * norm;
                    Rect::from_min_max(Pos2::new(0.0, v0), Pos2::new(1.0, v0 + frac_h))
                }
            } else {
                Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0))
            }
        } else {
            Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0))
        };

        // 1) Semi-transparent ghost outside A4 sheet when image extends past page edge
        if layout.exceeds_page_bounds {
            if let Some(tex) = texture {
                painter.image(
                    tex.id(),
                    img_rect,
                    uv_rect,
                    Color32::from_white_alpha(85),
                );
            }
        }

        // 2) Full-opacity image, crop marks & ruler clipped strictly to the A4 sheet
        let sheet_painter = painter.with_clip_rect(sheet_rect.intersect(rect));
        if let Some(tex) = texture {
            sheet_painter.image(tex.id(), img_rect, uv_rect, Color32::WHITE);
        } else {
            sheet_painter.rect_filled(img_rect, 0.0, Color32::from_rgb(208, 231, 250));
        }

        // Crop marks
        if draw_crop_marks && layout.valid {
            let gap = 1.5 * px_per_mm;
            let len = 5.0 * px_per_mm;
            let stroke = Stroke::new(1.1_f32, Color32::from_rgb(25, 25, 25));
            let l = img_rect.min.x;
            let r = img_rect.max.x;
            let t = img_rect.min.y;
            let b = img_rect.max.y;
            sheet_painter.line_segment([Pos2::new(l - gap - len, t), Pos2::new(l - gap, t)], stroke);
            sheet_painter.line_segment([Pos2::new(l, t - gap - len), Pos2::new(l, t - gap)], stroke);
            sheet_painter.line_segment([Pos2::new(r + gap, t), Pos2::new(r + gap + len, t)], stroke);
            sheet_painter.line_segment([Pos2::new(r, t - gap - len), Pos2::new(r, t - gap)], stroke);
            sheet_painter.line_segment([Pos2::new(l - gap - len, b), Pos2::new(l - gap, b)], stroke);
            sheet_painter.line_segment([Pos2::new(l, b + gap), Pos2::new(l, b + gap + len)], stroke);
            sheet_painter.line_segment([Pos2::new(r + gap, b), Pos2::new(r + gap + len, b)], stroke);
            sheet_painter.line_segment([Pos2::new(r, b + gap), Pos2::new(r, b + gap + len)], stroke);
        }

        // 50 mm calibration ruler
        if draw_calibration_ruler {
            let ruler_len = 50.0 * calibration_scale * px_per_mm;
            let margin_px = 8.0 * px_per_mm;
            let tick_big = 2.5 * px_per_mm;
            let tick_sm = 1.2 * px_per_mm;
            let bottom_free = sheet_rect.max.y - img_rect.max.y;
            let top_free = img_rect.min.y - sheet_rect.min.y;
            let y_base = if bottom_free >= 14.0 * px_per_mm || bottom_free >= top_free {
                sheet_rect.max.y - margin_px
            } else {
                sheet_rect.min.y + margin_px + tick_big
            };
            let x_start = sheet_rect.min.x + (sheet_rect.width() - ruler_len) * 0.5;
            let stroke = Stroke::new(1.2_f32, Color32::from_rgb(45, 45, 45));
            sheet_painter.line_segment([Pos2::new(x_start, y_base), Pos2::new(x_start + ruler_len, y_base)], stroke);
            for i in 0..=5 {
                let tx = x_start + ruler_len * (i as f32) / 5.0;
                let th = if i == 0 || i == 5 { tick_big } else { tick_sm };
                sheet_painter.line_segment([Pos2::new(tx, y_base), Pos2::new(tx, y_base - th)], stroke);
            }
            sheet_painter.text(
                Pos2::new(x_start + ruler_len * 0.5, y_base - tick_big - 2.0),
                egui::Align2::CENTER_BOTTOM,
                "50 mm",
                egui::FontId::proportional(10.0),
                Color32::from_rgb(45, 45, 45),
            );
        }

        // Magnetic snap guide lines
        if canvas_state.is_dragging_photo {
            let guide_stroke = Stroke::new(1.8_f32, Color32::from_rgb(0, 188, 212));
            if let Some(gx) = canvas_state.snap_guide_x_mm {
                let x = sheet_rect.min.x + gx as f32 * px_per_mm;
                painter.line_segment([Pos2::new(x, sheet_rect.min.y), Pos2::new(x, sheet_rect.max.y)], guide_stroke);
            }
            if let Some(gy) = canvas_state.snap_guide_y_mm {
                let y = sheet_rect.min.y + gy as f32 * px_per_mm;
                painter.line_segment([Pos2::new(sheet_rect.min.x, y), Pos2::new(sheet_rect.max.x, y)], guide_stroke);
            }
        }

        // Photo border
        let border_color = if canvas_state.is_dragging_photo {
            Color32::from_rgb(0, 188, 212)
        } else if layout.exceeds_page_bounds && !allow_bleed_clip {
            Color32::from_rgb(211, 47, 47)
        } else if layout.exceeds_page_bounds && allow_bleed_clip {
            Color32::from_rgb(255, 152, 0)
        } else {
            Color32::from_rgb(27, 94, 138)
        };
        painter.rect_stroke(img_rect, 0.0, Stroke::new(1.8_f32, border_color));
    }

    // Sheet outer border
    let sheet_border = if layout.exceeds_page_bounds && !allow_bleed_clip {
        Color32::from_rgb(211, 47, 47)
    } else if layout.exceeds_page_bounds && allow_bleed_clip {
        Color32::from_rgb(255, 152, 0)
    } else {
        Color32::from_rgb(175, 175, 175)
    };
    painter.rect_stroke(sheet_rect, 0.0, Stroke::new(1.6_f32, sheet_border));

    // Hint overlay at bottom
    let hint = if texture.is_none() {
        "Нажмите «Открыть фото» или перетащите изображение сюда"
    } else if canvas_state.is_dragging_photo {
        "Перетаскивание активно (магнит ~3 мм к центру и полям)"
    } else if canvas_state.move_mode {
        "Режим перемещения ВКЛ: тяните фото ЛКМ • Колёсико — зум • ПКМ — панорама"
    } else {
        "Shift + ЛКМ (или кнопка «Перемещать фото») — двигать фото • Колёсико — зум"
    };
    painter.text(
        Pos2::new(rect.center().x, rect.max.y - 10.0),
        egui::Align2::CENTER_BOTTOM,
        hint,
        egui::FontId::proportional(11.5),
        Color32::from_rgb(205, 212, 222),
    );
}

fn draw_dashed_rect(painter: &egui::Painter, rect: Rect, stroke: Stroke, dash: f32, gap: f32) {
    draw_dashed_line(painter, rect.left_top(), rect.right_top(), stroke, dash, gap);
    draw_dashed_line(painter, rect.right_top(), rect.right_bottom(), stroke, dash, gap);
    draw_dashed_line(painter, rect.right_bottom(), rect.left_bottom(), stroke, dash, gap);
    draw_dashed_line(painter, rect.left_bottom(), rect.left_top(), stroke, dash, gap);
}

fn draw_dashed_line(painter: &egui::Painter, a: Pos2, b: Pos2, stroke: Stroke, dash: f32, gap: f32) {
    let dir = b - a;
    let total = dir.length();
    if total < 0.5 {
        return;
    }
    let unit = dir / total;
    let mut dist = 0.0;
    while dist < total {
        let end = (dist + dash).min(total);
        painter.line_segment([a + unit * dist, a + unit * end], stroke);
        dist += dash + gap;
    }
}

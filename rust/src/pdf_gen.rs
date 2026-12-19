use pdf_writer::{Content, Filter, Finish, Name, Pdf, Rect, Ref, Str};

use crate::geometry::{mm_to_pt, LayoutInput, LayoutResult};
use crate::image_ops::prepare_image_for_pdf;
use crate::EngineError;

#[derive(Debug, Clone, uniffi::Record)]
pub struct PdfOptions {
    pub draw_crop_marks: bool,
    pub draw_calibration_ruler: bool,
    pub jpeg_quality: u8,
}

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct PageMarginsMm {
    pub left: f64,
    pub top: f64,
    pub right: f64,
    pub bottom: f64,
}

impl Default for PageMarginsMm {
    fn default() -> Self {
        Self {
            left: 0.0,
            top: 0.0,
            right: 0.0,
            bottom: 0.0,
        }
    }
}

pub fn build_a4_pdf(
    bytes: &[u8],
    input: &LayoutInput,
    layout: &LayoutResult,
    options: &PdfOptions,
) -> Result<Vec<u8>, EngineError> {
    build_a4_pdf_with_margins(bytes, input, layout, options, PageMarginsMm::default())
}

pub fn build_a4_pdf_with_margins(
    bytes: &[u8],
    input: &LayoutInput,
    layout: &LayoutResult,
    options: &PdfOptions,
    margins: PageMarginsMm,
) -> Result<Vec<u8>, EngineError> {
    if !layout.valid {
        return Err(EngineError::InvalidLayout {
            reason: "Image exceeds A4 page bounds or has non-positive dimensions".to_string(),
        });
    }

    let (jpeg_bytes, img_w_px, img_h_px) =
        prepare_image_for_pdf(bytes, input, layout, options.jpeg_quality)?;

    let mut pdf = Pdf::new();

    let catalog_id = Ref::new(1);
    let page_tree_id = Ref::new(2);
    let page_id = Ref::new(3);
    let content_id = Ref::new(4);
    let image_id = Ref::new(5);
    let font_id = Ref::new(6);

    let image_name = Name(b"Im0");
    let font_name = Name(b"F1");

    pdf.catalog(catalog_id).pages(page_tree_id);
    pdf.pages(page_tree_id).kids([page_id]).count(1);

    let safe_left_mm = if margins.left.is_finite() { margins.left.max(0.0) } else { 0.0 };
    let safe_top_mm = if margins.top.is_finite() { margins.top.max(0.0) } else { 0.0 };
    let safe_right_mm = if margins.right.is_finite() { margins.right.max(0.0) } else { 0.0 };
    let safe_bottom_mm = if margins.bottom.is_finite() { margins.bottom.max(0.0) } else { 0.0 };

    let m_left_pt = mm_to_pt(safe_left_mm) as f32;
    let m_top_pt = mm_to_pt(safe_top_mm) as f32;
    let m_right_pt = mm_to_pt(safe_right_mm) as f32;
    let m_bottom_pt = mm_to_pt(safe_bottom_mm) as f32;

    let full_page_w_pt = layout.page_width_pt as f32;
    let full_page_h_pt = layout.page_height_pt as f32;

    // Printable MediaBox: when Android PrintManager reports non-zero hardware minMargins
    // (e.g., 3 mm on EcoTank L3250), shrinking MediaBox by those exact margins and shifting
    // content by (-left, -bottom) forces the print spooler scale factor to be exactly 1.0000.
    let page_w_pt = (full_page_w_pt - m_left_pt - m_right_pt).max(1.0);
    let page_h_pt = (full_page_h_pt - m_top_pt - m_bottom_pt).max(1.0);

    {
        let mut page = pdf.page(page_id);
        page.parent(page_tree_id);
        page.media_box(Rect::new(0.0, 0.0, page_w_pt, page_h_pt));
        page.contents(content_id);
        let mut resources = page.resources();
        resources.x_objects().pair(image_name, image_id);
        resources.fonts().pair(font_name, font_id);
        resources.finish();
    }

    // Standard Type1 Helvetica font (built into every PDF viewer/printer)
    pdf.type1_font(font_id).base_font(Name(b"Helvetica"));

    // Embed JPEG image XObject
    {
        let mut image = pdf.image_xobject(image_id, &jpeg_bytes);
        image.filter(Filter::DctDecode);
        image.width(img_w_px as i32);
        image.height(img_h_px as i32);
        image.color_space().device_rgb();
        image.bits_per_component(8);
    }

    // Build page content stream
    let mut content = Content::new();

    let img_x_pt = (layout.placed_x_pt as f32) - m_left_pt;
    let img_w_pt = layout.placed_width_pt as f32;
    let img_h_pt = layout.placed_height_pt as f32;
    // PDF origin is bottom-left; layout.placed_y_pt is measured from top edge of full A4 sheet
    let img_y_pdf = ((layout.page_height_pt - layout.placed_y_pt - layout.placed_height_pt) as f32) - m_bottom_pt;

    // Draw the image at exact physical coordinates in pt, cleanly clipped to the page MediaBox
    content.save_state();
    content.rect(0.0, 0.0, page_w_pt, page_h_pt);
    content.clip_nonzero();
    content.end_path();
    content.transform([img_w_pt, 0.0, 0.0, img_h_pt, img_x_pt, img_y_pdf]);
    content.x_object(image_name);
    content.restore_state();

    // Optional crop marks at the 4 corners of the image
    if options.draw_crop_marks {
        draw_crop_marks(
            &mut content,
            img_x_pt,
            img_y_pdf,
            img_w_pt,
            img_h_pt,
            page_w_pt,
            page_h_pt,
        );
    }

    // Optional 50 mm calibration ruler on a free edge of the sheet
    if options.draw_calibration_ruler {
        let calibration = if input.calibration_scale.is_finite() && input.calibration_scale > 0.0 {
            input.calibration_scale.clamp(0.5, 2.0)
        } else {
            1.0
        };
        draw_calibration_ruler(
            &mut content,
            font_name,
            page_w_pt,
            page_h_pt,
            img_y_pdf,
            img_h_pt,
            calibration,
        );
    }

    let content_bytes = content.finish();
    pdf.stream(content_id, &content_bytes);

    Ok(pdf.finish())
}

fn draw_crop_marks(
    content: &mut Content,
    x: f32,
    y: f32,
    w: f32,
    h: f32,
    page_w: f32,
    page_h: f32,
) {
    let gap = mm_to_pt(1.5) as f32;
    let len = mm_to_pt(5.0) as f32;

    content.save_state();
    content.set_stroke_gray(0.0);
    content.set_line_width(0.35);

    let left = x;
    let right = x + w;
    let bottom = y;
    let top = y + h;

    let mut line = |x1: f32, y1: f32, x2: f32, y2: f32| {
        let cx1 = x1.clamp(0.0, page_w);
        let cy1 = y1.clamp(0.0, page_h);
        let cx2 = x2.clamp(0.0, page_w);
        let cy2 = y2.clamp(0.0, page_h);
        if (cx1 - cx2).abs() > 0.5 || (cy1 - cy2).abs() > 0.5 {
            content.move_to(cx1, cy1);
            content.line_to(cx2, cy2);
        }
    };

    // Bottom-left
    line(left - gap - len, bottom, left - gap, bottom);
    line(left, bottom - gap - len, left, bottom - gap);

    // Bottom-right
    line(right + gap, bottom, right + gap + len, bottom);
    line(right, bottom - gap - len, right, bottom - gap);

    // Top-left
    line(left - gap - len, top, left - gap, top);
    line(left, top + gap, left, top + gap + len);

    // Top-right
    line(right + gap, top, right + gap + len, top);
    line(right, top + gap, right, top + gap + len);

    content.stroke();
    content.restore_state();
}

fn draw_calibration_ruler(
    content: &mut Content,
    font_name: Name,
    page_w: f32,
    page_h: f32,
    img_y_pdf: f32,
    img_h_pt: f32,
    calibration_scale: f64,
) {
    let ruler_mm = 50.0;
    let ruler_len_pt = (mm_to_pt(ruler_mm) * calibration_scale) as f32;
    let margin_pt = mm_to_pt(8.0) as f32;
    let tick_large = mm_to_pt(2.5) as f32;
    let tick_small = mm_to_pt(1.2) as f32;

    // Place at bottom free margin if room exists, otherwise top free margin
    let bottom_free = img_y_pdf;
    let top_free = page_h - (img_y_pdf + img_h_pt);
    let y_base = if bottom_free >= mm_to_pt(14.0) as f32 || bottom_free >= top_free {
        margin_pt
    } else {
        page_h - margin_pt - tick_large - 8.0
    };

    let x_start = ((page_w - ruler_len_pt) * 0.5).max(margin_pt);
    let x_end = x_start + ruler_len_pt;

    content.save_state();
    content.set_stroke_gray(0.15);
    content.set_fill_gray(0.15);
    content.set_line_width(0.5);

    // Main 50 mm baseline
    content.move_to(x_start, y_base);
    content.line_to(x_end, y_base);

    // Ticks every 10 mm
    for i in 0..=5 {
        let tx = x_start + (ruler_len_pt * (i as f32) / 5.0);
        let tick_h = if i == 0 || i == 5 { tick_large } else { tick_small };
        content.move_to(tx, y_base);
        content.line_to(tx, y_base + tick_h);
    }
    content.stroke();

    // Label: "50 mm" (plus scale factor if != 1.0)
    let label = if (calibration_scale - 1.0).abs() > 1e-4 {
        format!("50 mm (scale {:.3})", calibration_scale)
    } else {
        "50 mm".to_string()
    };

    content.begin_text();
    content.set_font(font_name, 7.5);
    content.next_line(x_start + ruler_len_pt * 0.5 - 14.0, y_base + tick_large + 2.5);
    content.show(Str(label.as_bytes()));
    content.end_text();

    content.restore_state();
}

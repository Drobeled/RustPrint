use fast_image_resize::images::Image;
use fast_image_resize::{FilterType, PixelType, ResizeAlg, ResizeOptions, Resizer};
use image::{Rgb, RgbImage};

use crate::geometry::{compute_crop_rect, mm_to_px, FitMode, LayoutInput, LayoutResult};
use crate::image_ops::decode_oriented_rgb;
use crate::pdf_gen::PdfOptions;
use crate::EngineError;

const PWG_HEADER_LEN: usize = 1796;

/// Generates a PWG 5102.4 (PWG-Raster v2, `image/pwg-raster`) binary stream for an exact A4 sheet.
/// Uses big-endian `"RaS2"` sync word, sRGB 24-bit color space, and PackBits RLE scanline encoding.
/// Pixels outside the A4 page bounds are cleanly clipped (supporting bleed / out-of-bounds placement).
pub fn build_a4_pwg_raster(
    bytes: &[u8],
    input: &LayoutInput,
    layout: &LayoutResult,
    options: &PdfOptions,
    raster_dpi: u32,
    media_type: &str,
) -> Result<Vec<u8>, EngineError> {
    if !layout.valid {
        return Err(EngineError::InvalidLayout {
            reason: "Invalid layout dimensions for PWG-Raster export".to_string(),
        });
    }

    let dpi = raster_dpi.clamp(150, 600);
    let page_w_px = mm_to_px(layout.page_width_mm, dpi as f64).round().max(1.0) as u32;
    let page_h_px = mm_to_px(layout.page_height_mm, dpi as f64).round().max(1.0) as u32;

    // Decode & apply EXIF orientation
    let rgb = decode_oriented_rgb(bytes)?;
    let (src_w, src_h) = rgb.dimensions();

    let cropped: RgbImage = match input.fit_mode {
        FitMode::Crop => {
            let rect = compute_crop_rect(
                src_w,
                src_h,
                layout.target_width_mm,
                layout.target_height_mm,
                input.crop_offset_x,
                input.crop_offset_y,
            );
            image::imageops::crop_imm(&rgb, rect.x, rect.y, rect.width, rect.height).to_image()
        }
        FitMode::Fit | FitMode::Stretch => rgb,
    };

    let dst_w_px = mm_to_px(layout.placed_width_mm, dpi as f64).round().max(1.0) as u32;
    let dst_h_px = mm_to_px(layout.placed_height_mm, dpi as f64).round().max(1.0) as u32;

    let resized: RgbImage = if cropped.width() == dst_w_px && cropped.height() == dst_h_px {
        cropped
    } else {
        let src_image = Image::from_vec_u8(
            cropped.width(),
            cropped.height(),
            cropped.into_raw(),
            PixelType::U8x3,
        )
        .map_err(|e| EngineError::ProcessingFailed {
            reason: format!("PWG-Raster source image error: {e}"),
        })?;
        let mut dst_image = Image::new(dst_w_px, dst_h_px, PixelType::U8x3);
        let mut resizer = Resizer::new();
        let resize_opts = ResizeOptions::new().resize_alg(ResizeAlg::Convolution(FilterType::Lanczos3));
        resizer
            .resize(&src_image, &mut dst_image, Some(&resize_opts))
            .map_err(|e| EngineError::ProcessingFailed {
                reason: format!("PWG-Raster resize failed: {e}"),
            })?;
        RgbImage::from_raw(dst_w_px, dst_h_px, dst_image.into_vec()).ok_or_else(|| {
            EngineError::ProcessingFailed {
                reason: "Failed to create RGB buffer for PWG-Raster".to_string(),
            }
        })?
    };

    // White A4 canvas
    let mut canvas = RgbImage::from_pixel(page_w_px, page_h_px, Rgb([255, 255, 255]));

    // Blit resized image onto canvas at exact physical mm coordinates (clipping out-of-bounds cleanly)
    let x0 = mm_to_px(layout.placed_x_mm, dpi as f64).round() as i64;
    let y0 = mm_to_px(layout.placed_y_mm, dpi as f64).round() as i64;

    let dst_x_start = x0.max(0) as u32;
    let dst_y_start = y0.max(0) as u32;
    let dst_x_end = (x0 + dst_w_px as i64).min(page_w_px as i64).max(0) as u32;
    let dst_y_end = (y0 + dst_h_px as i64).min(page_h_px as i64).max(0) as u32;

    if dst_x_start < dst_x_end && dst_y_start < dst_y_end {
        let canvas_raw = canvas.as_mut();
        let img_raw = resized.as_raw();
        let copy_w = (dst_x_end - dst_x_start) as usize;
        let src_x_off = (dst_x_start as i64 - x0) as usize;

        for dy in dst_y_start..dst_y_end {
            let sy = (dy as i64 - y0) as usize;
            let dst_idx = ((dy as usize) * (page_w_px as usize) + (dst_x_start as usize)) * 3;
            let src_idx = (sy * (dst_w_px as usize) + src_x_off) * 3;
            canvas_raw[dst_idx..dst_idx + copy_w * 3]
                .copy_from_slice(&img_raw[src_idx..src_idx + copy_w * 3]);
        }
    }

    // Optional crop marks
    if options.draw_crop_marks {
        let gap = mm_to_px(1.5, dpi as f64).round() as i64;
        let len = mm_to_px(5.0, dpi as f64).round() as i64;
        let thickness = (dpi / 150).max(1) as i64;
        let left = x0;
        let right = x0 + dst_w_px as i64;
        let top = y0;
        let bottom = y0 + dst_h_px as i64;
        let black = Rgb([0, 0, 0]);

        // Top-left
        draw_hline(&mut canvas, left - gap - len, left - gap, top, thickness, black);
        draw_vline(&mut canvas, left, top - gap - len, top - gap, thickness, black);
        // Top-right
        draw_hline(&mut canvas, right + gap, right + gap + len, top, thickness, black);
        draw_vline(&mut canvas, right, top - gap - len, top - gap, thickness, black);
        // Bottom-left
        draw_hline(&mut canvas, left - gap - len, left - gap, bottom, thickness, black);
        draw_vline(&mut canvas, left, bottom + gap, bottom + gap + len, thickness, black);
        // Bottom-right
        draw_hline(&mut canvas, right + gap, right + gap + len, bottom, thickness, black);
        draw_vline(&mut canvas, right, bottom + gap, bottom + gap + len, thickness, black);
    }

    // Optional 50 mm calibration ruler
    if options.draw_calibration_ruler {
        let calibration = if input.calibration_scale.is_finite() && input.calibration_scale > 0.0 {
            input.calibration_scale.clamp(0.5, 2.0)
        } else {
            1.0
        };
        let ruler_len = mm_to_px(50.0 * calibration, dpi as f64).round() as i64;
        let margin_px = mm_to_px(8.0, dpi as f64).round() as i64;
        let tick_large = mm_to_px(2.5, dpi as f64).round() as i64;
        let tick_small = mm_to_px(1.2, dpi as f64).round() as i64;
        let thickness = (dpi / 150).max(1) as i64;
        let gray = Rgb([38, 38, 38]);

        let bottom_free = (page_h_px as i64) - (y0 + dst_h_px as i64);
        let top_free = y0;
        let y_base = if bottom_free >= mm_to_px(14.0, dpi as f64).round() as i64 || bottom_free >= top_free {
            (page_h_px as i64) - margin_px
        } else {
            margin_px + tick_large
        };
        let x_start = (((page_w_px as i64) - ruler_len) / 2).max(margin_px);
        draw_hline(&mut canvas, x_start, x_start + ruler_len, y_base, thickness, gray);
        for i in 0..=5 {
            let tx = x_start + (ruler_len * i) / 5;
            let th = if i == 0 || i == 5 { tick_large } else { tick_small };
            draw_vline(&mut canvas, tx, y_base - th, y_base, thickness, gray);
        }
    }

    // Assemble PWG-Raster v2 binary stream: "RaS2" + 1796-byte page header + PackBits compressed rows
    let mut out = Vec::with_capacity(4 + PWG_HEADER_LEN + (page_w_px as usize) * (page_h_px as usize) / 4);
    out.extend_from_slice(b"RaS2");
    out.extend_from_slice(&build_pwg_page_header(
        page_w_px,
        page_h_px,
        dpi,
        layout.page_width_mm,
        layout.page_height_mm,
        media_type,
    ));

    encode_pwg_packbits_rgb(&canvas, &mut out);
    Ok(out)
}

fn build_pwg_page_header(
    width_px: u32,
    height_px: u32,
    dpi: u32,
    page_w_mm: f64,
    page_h_mm: f64,
    media_type: &str,
) -> [u8; PWG_HEADER_LEN] {
    let mut h = [0u8; PWG_HEADER_LEN];

    // [0..64] PwgRaster string ("PwgRaster")
    write_cstr(&mut h, 0, 64, "PwgRaster");
    // [64..128] MediaColor
    write_cstr(&mut h, 64, 64, "white");
    // [128..192] MediaType
    write_cstr(&mut h, 128, 64, media_type);
    // [276..284] HWResolution [x, y] in DPI
    write_u32_be(&mut h, 276, dpi);
    write_u32_be(&mut h, 280, dpi);
    // [352..360] PageSize in whole points (integer)
    let page_w_pt = ((page_w_mm / 25.4) * 72.0).round() as u32;
    let page_h_pt = ((page_h_mm / 25.4) * 72.0).round() as u32;
    write_u32_be(&mut h, 352, page_w_pt);
    write_u32_be(&mut h, 356, page_h_pt);
    // [368..372] NumCopies = 1
    write_u32_be(&mut h, 368, 1);
    // [372..376] Width (pixels)
    write_u32_be(&mut h, 372, width_px);
    // [376..380] Height (pixels)
    write_u32_be(&mut h, 376, height_px);
    // [384..388] BitsPerColor = 8
    write_u32_be(&mut h, 384, 8);
    // [388..392] BitsPerPixel = 24
    write_u32_be(&mut h, 388, 24);
    // [392..396] BytesPerLine = width_px * 3
    write_u32_be(&mut h, 392, width_px * 3);
    // [396..400] ColorOrder = 0 (CUPS_ORDER_CHUNKED)
    write_u32_be(&mut h, 396, 0);
    // [400..404] ColorSpace = 19 (CUPS_CSPACE_SRGB)
    write_u32_be(&mut h, 400, 19);
    // [420..424] NumColors = 3
    write_u32_be(&mut h, 420, 3);
    // [424..428] TotalPageCount = 1
    write_u32_be(&mut h, 424, 1);
    // [428..432] CrossFeedTransform = 1
    write_u32_be(&mut h, 428, 1);
    // [432..436] FeedTransform = 1
    write_u32_be(&mut h, 432, 1);
    // [440..448] ImageBoxRight, ImageBoxBottom
    write_u32_be(&mut h, 444, width_px);
    write_u32_be(&mut h, 448, height_px);

    h
}

fn write_cstr(buf: &mut [u8], offset: usize, max_len: usize, s: &str) {
    let bytes = s.as_bytes();
    let n = bytes.len().min(max_len.saturating_sub(1));
    buf[offset..offset + n].copy_from_slice(&bytes[..n]);
}

fn write_u32_be(buf: &mut [u8], offset: usize, val: u32) {
    buf[offset..offset + 4].copy_from_slice(&val.to_be_bytes());
}

/// PWG-Raster PackBits encoder for 3-byte RGB pixels with whole-line repeat compression.
fn encode_pwg_packbits_rgb(canvas: &RgbImage, out: &mut Vec<u8>) {
    let width = canvas.width() as usize;
    let height = canvas.height() as usize;
    let stride = width * 3;
    let raw = canvas.as_raw();

    let mut y = 0;
    while y < height {
        let row = &raw[y * stride..(y + 1) * stride];
        // Count consecutive identical rows (max 256 -> byte value 255)
        let mut repeat = 1usize;
        while repeat < 256 && (y + repeat) < height {
            let next_row = &raw[(y + repeat) * stride..(y + repeat + 1) * stride];
            if next_row == row {
                repeat += 1;
            } else {
                break;
            }
        }
        out.push((repeat - 1) as u8);

        // PackBits on 3-byte pixels
        let mut x = 0;
        while x < width {
            let px = &row[x * 3..(x + 1) * 3];
            // Check for run of identical pixels (2..=128)
            let mut run = 1usize;
            while run < 128 && (x + run) < width && &row[(x + run) * 3..(x + run + 1) * 3] == px {
                run += 1;
            }
            if run >= 2 {
                out.push((run - 1) as u8);
                out.extend_from_slice(px);
                x += run;
            } else {
                // Literal sequence of non-repeating pixels (1..=128)
                let start = x;
                x += 1;
                while (x - start) < 128 && x < width {
                    let cur = &row[x * 3..(x + 1) * 3];
                    if (x + 1) < width && &row[(x + 1) * 3..(x + 2) * 3] == cur {
                        break;
                    }
                    x += 1;
                }
                let count = x - start;
                // PWG PackBits literal count byte is (257 - count)
                out.push((257 - count) as u8);
                out.extend_from_slice(&row[start * 3..x * 3]);
            }
        }
        y += repeat;
    }
}

fn draw_hline(canvas: &mut RgbImage, x1: i64, x2: i64, y: i64, thickness: i64, color: Rgb<u8>) {
    let w = canvas.width() as i64;
    let h = canvas.height() as i64;
    let xs = x1.min(x2).max(0);
    let xe = x1.max(x2).min(w - 1);
    if xs > xe {
        return;
    }
    let half = thickness / 2;
    for dy in (y - half)..=(y + half) {
        if dy < 0 || dy >= h {
            continue;
        }
        for dx in xs..=xe {
            canvas.put_pixel(dx as u32, dy as u32, color);
        }
    }
}

fn draw_vline(canvas: &mut RgbImage, x: i64, y1: i64, y2: i64, thickness: i64, color: Rgb<u8>) {
    let w = canvas.width() as i64;
    let h = canvas.height() as i64;
    let ys = y1.min(y2).max(0);
    let ye = y1.max(y2).min(h - 1);
    if ys > ye {
        return;
    }
    let half = thickness / 2;
    for dx in (x - half)..=(x + half) {
        if dx < 0 || dx >= w {
            continue;
        }
        for dy in ys..=ye {
            canvas.put_pixel(dx as u32, dy as u32, color);
        }
    }
}

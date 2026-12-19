use std::io::Cursor;

use exif::{In, Reader, Tag};
use fast_image_resize::images::Image;
use fast_image_resize::{FilterType, PixelType, ResizeAlg, ResizeOptions, Resizer};
use image::codecs::jpeg::JpegEncoder;
use image::{DynamicImage, RgbImage};

use crate::geometry::{compute_crop_rect, FitMode, LayoutInput, LayoutResult};
use crate::EngineError;

const MAX_OUTPUT_DIMENSION_PX: u32 = 8192;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImageInfo {
    pub width_px: u32,
    pub height_px: u32,
    pub exif_orientation: u32,
}

pub fn read_exif_orientation(bytes: &[u8]) -> u32 {
    let mut cursor = Cursor::new(bytes);
    let Ok(exif_data) = Reader::new().read_from_container(&mut cursor) else {
        return 1;
    };
    let Some(field) = exif_data.get_field(Tag::Orientation, In::PRIMARY) else {
        return 1;
    };
    field.value.get_uint(0).unwrap_or(1)
}

pub fn apply_exif_orientation(img: DynamicImage, orientation: u32) -> DynamicImage {
    match orientation {
        2 => img.fliph(),
        3 => img.rotate180(),
        4 => img.flipv(),
        5 => img.rotate90().fliph(),
        6 => img.rotate90(),
        7 => img.rotate270().fliph(),
        8 => img.rotate270(),
        _ => img,
    }
}

pub fn inspect_image_bytes(bytes: &[u8]) -> Result<ImageInfo, EngineError> {
    if bytes.is_empty() {
        return Err(EngineError::InvalidImage {
            reason: "Empty image buffer".to_string(),
        });
    }
    let orientation = read_exif_orientation(bytes);
    let reader = image::ImageReader::new(Cursor::new(bytes))
        .with_guessed_format()
        .map_err(|e| EngineError::InvalidImage {
            reason: format!("Failed to read image format: {e}"),
        })?;
    let (raw_w, raw_h) = reader
        .into_dimensions()
        .map_err(|e| EngineError::InvalidImage {
            reason: format!("Failed to decode image dimensions: {e}"),
        })?;

    let (width_px, height_px) = match orientation {
        5..=8 => (raw_h, raw_w),
        _ => (raw_w, raw_h),
    };

    Ok(ImageInfo {
        width_px,
        height_px,
        exif_orientation: orientation,
    })
}

pub fn decode_oriented_rgb(bytes: &[u8]) -> Result<RgbImage, EngineError> {
    let orientation = read_exif_orientation(bytes);
    let decoded = image::load_from_memory(bytes).map_err(|e| EngineError::InvalidImage {
        reason: format!("Failed to decode image: {e}"),
    })?;
    let oriented = apply_exif_orientation(decoded, orientation);
    Ok(oriented.to_rgb8())
}

pub fn prepare_image_for_pdf(
    bytes: &[u8],
    input: &LayoutInput,
    layout: &LayoutResult,
    jpeg_quality: u8,
) -> Result<(Vec<u8>, u32, u32), EngineError> {
    let rgb = decode_oriented_rgb(bytes)?;
    let (src_w, src_h) = rgb.dimensions();

    // Step 1: Crop if FitMode::Crop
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

    // Step 2: Determine target pixel size (clamped to prevent excessive memory usage)
    let mut dst_w = layout.placed_width_px.max(1);
    let mut dst_h = layout.placed_height_px.max(1);

    if dst_w > MAX_OUTPUT_DIMENSION_PX || dst_h > MAX_OUTPUT_DIMENSION_PX {
        let scale = (MAX_OUTPUT_DIMENSION_PX as f64 / dst_w as f64)
            .min(MAX_OUTPUT_DIMENSION_PX as f64 / dst_h as f64);
        dst_w = ((dst_w as f64) * scale).round().max(1.0) as u32;
        dst_h = ((dst_h as f64) * scale).round().max(1.0) as u32;
    }

    // Step 3: High-quality SIMD Lanczos3 resize with fast_image_resize
    let final_rgb = if cropped.width() == dst_w && cropped.height() == dst_h {
        cropped
    } else {
        let src_image = Image::from_vec_u8(
            cropped.width(),
            cropped.height(),
            cropped.into_raw(),
            PixelType::U8x3,
        )
        .map_err(|e| EngineError::ProcessingFailed {
            reason: format!("Failed to construct source resize image: {e}"),
        })?;

        let mut dst_image = Image::new(dst_w, dst_h, PixelType::U8x3);
        let mut resizer = Resizer::new();
        let options = ResizeOptions::new()
            .resize_alg(ResizeAlg::Convolution(FilterType::Lanczos3));
        resizer
            .resize(&src_image, &mut dst_image, Some(&options))
            .map_err(|e| EngineError::ProcessingFailed {
                reason: format!("Image resize failed: {e}"),
            })?;

        RgbImage::from_raw(dst_w, dst_h, dst_image.into_vec()).ok_or_else(|| {
            EngineError::ProcessingFailed {
                reason: "Failed to build RGB buffer from resized pixels".to_string(),
            }
        })?
    };

    // Step 4: Encode to high-quality JPEG for PDF DCTDecode stream
    let quality = jpeg_quality.clamp(50, 100);
    let mut jpeg_buf = Vec::new();
    let mut encoder = JpegEncoder::new_with_quality(&mut jpeg_buf, quality);
    encoder
        .encode(
            final_rgb.as_raw(),
            final_rgb.width(),
            final_rgb.height(),
            image::ExtendedColorType::Rgb8,
        )
        .map_err(|e| EngineError::ProcessingFailed {
            reason: format!("JPEG encoding failed: {e}"),
        })?;

    Ok((jpeg_buf, final_rgb.width(), final_rgb.height()))
}

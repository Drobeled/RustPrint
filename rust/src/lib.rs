pub mod geometry;
pub mod image_ops;
pub mod pdf_gen;
pub mod ppd;
pub mod pwg_raster;

use thiserror::Error;

pub use geometry::{
    calculate_layout_internal, mm_to_pt, mm_to_px, mm_to_unit, px_to_mm, unit_to_mm, FitMode,
    LayoutInput, LayoutResult, MeasurementUnit, PageOrientation,
};
pub use image_ops::{inspect_image_bytes, ImageInfo};
pub use pdf_gen::{build_a4_pdf, build_a4_pdf_with_margins, PageMarginsMm, PdfOptions};
pub use ppd::{parse_ppd_bytes, PpdDriverInfo, PpdMediaType, PpdResolution};
pub use pwg_raster::build_a4_pwg_raster;

uniffi::setup_scaffolding!();

#[derive(Debug, Error, uniffi::Error)]
pub enum EngineError {
    #[error("Invalid image: {reason}")]
    InvalidImage { reason: String },
    #[error("Invalid layout: {reason}")]
    InvalidLayout { reason: String },
    #[error("Invalid driver: {reason}")]
    InvalidDriver { reason: String },
    #[error("Processing failed: {reason}")]
    ProcessingFailed { reason: String },
}

#[uniffi::export]
pub fn inspect_image(bytes: Vec<u8>) -> Result<ImageInfo, EngineError> {
    inspect_image_bytes(&bytes)
}

#[uniffi::export]
pub fn calculate_layout(input: LayoutInput) -> LayoutResult {
    calculate_layout_internal(&input)
}

#[uniffi::export]
pub fn convert_unit(
    value: f64,
    from_unit: MeasurementUnit,
    to_unit: MeasurementUnit,
    dpi: f64,
) -> f64 {
    let safe_dpi = if dpi.is_finite() && dpi > 0.0 { dpi } else { 300.0 };
    let mm = unit_to_mm(value, from_unit, safe_dpi);
    mm_to_unit(mm, to_unit, safe_dpi)
}

#[uniffi::export]
pub fn export_a4_pdf(
    bytes: Vec<u8>,
    input: LayoutInput,
    options: PdfOptions,
) -> Result<Vec<u8>, EngineError> {
    let layout = calculate_layout_internal(&input);
    build_a4_pdf(&bytes, &input, &layout, &options)
}

#[uniffi::export]
pub fn export_printable_a4_pdf(
    bytes: Vec<u8>,
    input: LayoutInput,
    options: PdfOptions,
    margins: PageMarginsMm,
) -> Result<Vec<u8>, EngineError> {
    let layout = calculate_layout_internal(&input);
    build_a4_pdf_with_margins(&bytes, &input, &layout, &options, margins)
}

#[uniffi::export]
pub fn export_a4_pwg_raster(
    bytes: Vec<u8>,
    input: LayoutInput,
    options: PdfOptions,
    raster_dpi: u32,
    media_type: String,
) -> Result<Vec<u8>, EngineError> {
    let layout = calculate_layout_internal(&input);
    build_a4_pwg_raster(&bytes, &input, &layout, &options, raster_dpi, &media_type)
}

#[uniffi::export]
pub fn parse_ppd_driver(bytes: Vec<u8>) -> Result<PpdDriverInfo, EngineError> {
    parse_ppd_bytes(&bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use image::{ImageBuffer, Rgb};
    use std::io::{Cursor, Write};

    fn make_test_png(width: u32, height: u32) -> Vec<u8> {
        let img: ImageBuffer<Rgb<u8>, Vec<u8>> = ImageBuffer::from_fn(width, height, |x, y| {
            Rgb([(x % 256) as u8, (y % 256) as u8, 128])
        });
        let mut out = Vec::new();
        img.write_to(&mut Cursor::new(&mut out), image::ImageFormat::Png)
            .expect("encode test png");
        out
    }

    #[test]
    fn unit_conversion_formulas_are_exact() {
        assert!((mm_to_px(25.4, 300.0) - 300.0).abs() < 1e-6);
        assert!((px_to_mm(300.0, 300.0) - 25.4).abs() < 1e-6);
        assert!((mm_to_pt(25.4) - 72.0).abs() < 1e-6);
        assert!((mm_to_pt(210.0) - 595.27559).abs() < 0.01);
        assert!((mm_to_pt(297.0) - 841.88976).abs() < 0.01);
        assert!((convert_unit(10.0, MeasurementUnit::Centimeters, MeasurementUnit::Millimeters, 300.0) - 100.0).abs() < 1e-6);
        assert!((convert_unit(1.0, MeasurementUnit::Inches, MeasurementUnit::Millimeters, 300.0) - 25.4).abs() < 1e-6);
        assert!((convert_unit(600.0, MeasurementUnit::Pixels, MeasurementUnit::Inches, 300.0) - 2.0).abs() < 1e-6);
    }

    #[test]
    fn layout_detects_bounds_non_printable_zone_and_bleed() {
        let base = LayoutInput {
            source_width_px: 3000,
            source_height_px: 2000,
            target_width: 150.0,
            target_height: 100.0,
            unit: MeasurementUnit::Millimeters,
            dpi: 300.0,
            fit_mode: FitMode::Crop,
            crop_offset_x: 0.0,
            crop_offset_y: 0.0,
            orientation: PageOrientation::Portrait,
            non_printable_margin_mm: 4.0,
            position_x_mm: None,
            position_y_mm: None,
            calibration_scale: 1.0,
            allow_bleed_clip: false,
        };

        let ok = calculate_layout(base.clone());
        assert!(ok.valid);
        assert!(!ok.exceeds_page_bounds);
        assert!(!ok.enters_non_printable_zone);

        let mut near_edge = base.clone();
        near_edge.target_width = 206.0;
        let res_margin = calculate_layout(near_edge);
        assert!(res_margin.valid);
        assert!(res_margin.enters_non_printable_zone);

        // Out of bounds blocked by default
        let mut shifted_off = base.clone();
        shifted_off.position_x_mm = Some(-20.0);
        let res_blocked = calculate_layout(shifted_off.clone());
        assert!(res_blocked.exceeds_page_bounds);
        assert!(!res_blocked.valid);

        // Allowed when allow_bleed_clip = true
        shifted_off.allow_bleed_clip = true;
        let res_bleed = calculate_layout(shifted_off);
        assert!(res_bleed.exceeds_page_bounds);
        assert!(res_bleed.valid);
    }

    #[test]
    fn inspect_and_export_a4_pdf_produces_valid_pdf() {
        let png = make_test_png(600, 400);
        let info = inspect_image(png.clone()).expect("inspect png");
        assert_eq!(info.width_px, 600);
        assert_eq!(info.height_px, 400);

        let input = LayoutInput {
            source_width_px: info.width_px,
            source_height_px: info.height_px,
            target_width: 100.0,
            target_height: 150.0,
            unit: MeasurementUnit::Millimeters,
            dpi: 300.0,
            fit_mode: FitMode::Fit,
            crop_offset_x: 0.0,
            crop_offset_y: 0.0,
            orientation: PageOrientation::Portrait,
            non_printable_margin_mm: 4.0,
            position_x_mm: None,
            position_y_mm: None,
            calibration_scale: 1.0,
            allow_bleed_clip: false,
        };
        let options = PdfOptions {
            draw_crop_marks: true,
            draw_calibration_ruler: true,
            jpeg_quality: 92,
        };

        let pdf_bytes = export_a4_pdf(png, input, options).expect("export pdf");
        assert!(pdf_bytes.starts_with(b"%PDF-"));
        let pdf_text = String::from_utf8_lossy(&pdf_bytes);
        assert!(pdf_text.contains("/MediaBox"));
        assert!(pdf_text.contains("595.2"));
        assert!(pdf_text.contains("841.8"));
        assert!(pdf_text.contains("50 mm"));
    }

    #[test]
    fn printable_a4_pdf_compensates_hardware_margins_in_mediabox() {
        let png = make_test_png(1209, 603);
        let input = LayoutInput {
            source_width_px: 1209,
            source_height_px: 603,
            target_width: 155.9,
            target_height: 85.0,
            unit: MeasurementUnit::Millimeters,
            dpi: 300.0,
            fit_mode: FitMode::Stretch,
            crop_offset_x: 0.0,
            crop_offset_y: 0.0,
            orientation: PageOrientation::Portrait,
            non_printable_margin_mm: 4.0,
            position_x_mm: None,
            position_y_mm: None,
            calibration_scale: 1.0,
            allow_bleed_clip: false,
        };
        let options = PdfOptions {
            draw_crop_marks: true,
            draw_calibration_ruler: true,
            jpeg_quality: 92,
        };
        let margins = PageMarginsMm {
            left: 3.0,
            top: 3.0,
            right: 3.0,
            bottom: 3.0,
        };

        let pdf_bytes = export_printable_a4_pdf(png, input, options, margins).expect("export printable pdf");
        let pdf_text = String::from_utf8_lossy(&pdf_bytes);
        assert!(pdf_text.contains("578.2"));
        assert!(pdf_text.contains("824.8"));
    }

    #[test]
    fn parse_ppd_and_ppd_gz_extracts_epson_l3250_fields() {
        let sample_ppd = r#"*PPD-Adobe: "4.3"
*Manufacturer: "EPSON"
*ModelName: "Epson L3250 Series"
*NickName: "Epson L3250 Series - epson-inkjet-printer-escpr 1.7.26"
*ColorDevice: True
*cupsFilter: "application/vnd.cups-raster 0 epson-escpr-wrapper"
*ImageableArea A4/A4: "8.50 8.50 586.78 833.39"
*DefaultMediaType: PLAIN_NORMAL
*MediaType PLAIN_NORMAL/Plain Paper - Standard: ""
*MediaType PGLOSSY_HIGH/Epson Premium Glossy - High: ""
*MediaType PMMATTE_HIGH/Epson Matte - High: ""
*DefaultResolution: 360x360dpi
*Resolution 360x360dpi/360x360 dpi: ""
*Resolution 720x720dpi/720x720 dpi: ""
"#;

        let parsed = parse_ppd_driver(sample_ppd.as_bytes().to_vec()).expect("parse plain ppd");
        assert_eq!(parsed.manufacturer, "EPSON");
        assert_eq!(parsed.model_name, "Epson L3250 Series");
        assert!(parsed.has_a4_margins);
        assert!((parsed.a4_margins_mm.left - 3.0).abs() < 0.2);
        assert!((parsed.a4_margins_mm.top - 3.0).abs() < 0.2);
        assert_eq!(parsed.media_types.len(), 3);
        assert_eq!(parsed.media_types[1].ipp_keyword, "photographic-glossy");
        assert_eq!(parsed.resolutions.len(), 2);
        assert_eq!(parsed.resolutions[0].dpi, 360);

        // Also verify .ppd.gz decompression
        let mut gz = GzEncoder::new(Vec::new(), Compression::default());
        gz.write_all(sample_ppd.as_bytes()).unwrap();
        let gz_bytes = gz.finish().unwrap();
        let parsed_gz = parse_ppd_driver(gz_bytes).expect("parse gz ppd");
        assert_eq!(parsed_gz.model_name, "Epson L3250 Series");
        assert_eq!(parsed_gz.media_types.len(), 3);
    }

    #[test]
    fn export_a4_pwg_raster_produces_valid_ras2_stream() {
        let png = make_test_png(400, 200);
        let input = LayoutInput {
            source_width_px: 400,
            source_height_px: 200,
            target_width: 155.9,
            target_height: 85.0,
            unit: MeasurementUnit::Millimeters,
            dpi: 300.0,
            fit_mode: FitMode::Stretch,
            crop_offset_x: 0.0,
            crop_offset_y: 0.0,
            orientation: PageOrientation::Portrait,
            non_printable_margin_mm: 3.0,
            position_x_mm: Some(-10.0),
            position_y_mm: Some(20.0),
            calibration_scale: 1.0,
            allow_bleed_clip: true,
        };
        let options = PdfOptions {
            draw_crop_marks: true,
            draw_calibration_ruler: true,
            jpeg_quality: 92,
        };

        let ras = export_a4_pwg_raster(
            png,
            input,
            options,
            150,
            "photographic-glossy".to_string(),
        )
        .expect("export pwg raster");

        assert!(ras.starts_with(b"RaS2"));
        assert!(ras.len() > 4 + 1796);
        let width_px = u32::from_be_bytes([ras[4 + 372], ras[4 + 373], ras[4 + 374], ras[4 + 375]]);
        let height_px = u32::from_be_bytes([ras[4 + 376], ras[4 + 377], ras[4 + 378], ras[4 + 379]]);
        // 210 mm @ 150 DPI = 1240 px, 297 mm @ 150 DPI = 1754 px
        assert_eq!(width_px, 1240);
        assert_eq!(height_px, 1754);
    }
}

use std::io::Read;

use flate2::read::GzDecoder;

use crate::geometry::{A4_LONG_MM, A4_SHORT_MM, MM_PER_INCH, PT_PER_INCH};
use crate::pdf_gen::PageMarginsMm;
use crate::EngineError;

#[derive(Debug, Clone, uniffi::Record)]
pub struct PpdMediaType {
    pub keyword: String,
    pub display_name: String,
    pub ipp_keyword: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PpdResolution {
    pub dpi: u32,
    pub label: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PpdDriverInfo {
    pub model_name: String,
    pub nick_name: String,
    pub manufacturer: String,
    pub color_device: bool,
    pub a4_margins_mm: PageMarginsMm,
    pub has_a4_margins: bool,
    pub default_media_type: Option<String>,
    pub media_types: Vec<PpdMediaType>,
    pub default_resolution_dpi: Option<u32>,
    pub resolutions: Vec<PpdResolution>,
    pub filters: Vec<String>,
}

fn pt_to_mm(pt: f64) -> f64 {
    (pt / PT_PER_INCH) * MM_PER_INCH
}

fn strip_quotes(s: &str) -> String {
    let trimmed = s.trim();
    if trimmed.len() >= 2 && trimmed.starts_with('"') && trimmed.ends_with('"') {
        trimmed[1..trimmed.len() - 1].to_string()
    } else {
        trimmed.to_string()
    }
}

fn split_keyword_and_translation(spec: &str) -> (String, String) {
    let trimmed = spec.trim();
    if let Some((kw, tr)) = trimmed.split_once('/') {
        (kw.trim().to_string(), tr.trim().to_string())
    } else {
        (trimmed.to_string(), trimmed.to_string())
    }
}

pub fn map_ppd_media_to_ipp(keyword: &str, display_name: &str) -> String {
    let combined = format!("{} {}", keyword, display_name).to_lowercase();
    if combined.contains("ultra") && combined.contains("gloss") {
        "photographic-high-gloss".to_string()
    } else if combined.contains("semi") && combined.contains("gloss") {
        "photographic-semi-gloss".to_string()
    } else if combined.contains("premium") && combined.contains("gloss") {
        "photographic-glossy".to_string()
    } else if combined.contains("gloss") || combined.contains("pglossy") || combined.contains("pgpp") {
        "photographic-glossy".to_string()
    } else if combined.contains("matte") || combined.contains("pmmatte") || combined.contains("archival") {
        "photographic-matte".to_string()
    } else if combined.contains("coated") || combined.contains("inkjet") || combined.contains("ink jet") {
        "stationery-coated".to_string()
    } else if combined.contains("envelope") || combined.contains("env") {
        "envelope".to_string()
    } else if combined.contains("photo") {
        "photographic".to_string()
    } else {
        "stationery".to_string()
    }
}

fn parse_dpi_from_text(text: &str) -> Option<u32> {
    // Matches patterns like "360x360dpi", "720dpi", "300x300", "600"
    let mut digits = String::new();
    for ch in text.chars() {
        if ch.is_ascii_digit() {
            digits.push(ch);
        } else if !digits.is_empty() {
            break;
        }
    }
    let val: u32 = digits.parse().ok()?;
    if (72..=5760).contains(&val) {
        Some(val)
    } else {
        None
    }
}

pub fn parse_ppd_bytes(bytes: &[u8]) -> Result<PpdDriverInfo, EngineError> {
    if bytes.is_empty() {
        return Err(EngineError::InvalidDriver {
            reason: "Пустой файл драйвера PPD".to_string(),
        });
    }

    // Automatically decompress gzip (.ppd.gz) if gzip magic header is present
    let raw_text_bytes: Vec<u8> = if bytes.len() >= 2 && bytes[0] == 0x1F && bytes[1] == 0x8B {
        let mut decoder = GzDecoder::new(bytes);
        let mut decompressed = Vec::new();
        decoder
            .read_to_end(&mut decompressed)
            .map_err(|e| EngineError::InvalidDriver {
                reason: format!("Не удалось распаковать .ppd.gz: {e}"),
            })?;
        decompressed
    } else {
        bytes.to_vec()
    };

    let text = String::from_utf8_lossy(&raw_text_bytes);

    let mut is_ppd = false;
    let mut manufacturer = String::new();
    let mut model_name = String::new();
    let mut nick_name = String::new();
    let mut color_device = true;
    let mut a4_margins_mm = PageMarginsMm::default();
    let mut has_a4_margins = false;
    let mut default_media_type: Option<String> = None;
    let mut media_types: Vec<PpdMediaType> = Vec::new();
    let mut seen_media_keys = std::collections::HashSet::new();
    let mut default_resolution_dpi: Option<u32> = None;
    let mut resolutions: Vec<PpdResolution> = Vec::new();
    let mut seen_dpis = std::collections::HashSet::new();
    let mut filters: Vec<String> = Vec::new();

    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with("*%") {
            continue;
        }
        if line.starts_with("*PPD-Adobe:") {
            is_ppd = true;
            continue;
        }
        if !line.starts_with('*') {
            continue;
        }
        let Some((lhs, rhs)) = line.split_once(':') else {
            continue;
        };
        let lhs = lhs.trim();
        let rhs = rhs.trim();

        if lhs.eq_ignore_ascii_case("*Manufacturer") {
            manufacturer = strip_quotes(rhs);
            is_ppd = true;
        } else if lhs.eq_ignore_ascii_case("*ModelName") {
            model_name = strip_quotes(rhs);
            is_ppd = true;
        } else if lhs.eq_ignore_ascii_case("*NickName") || lhs.eq_ignore_ascii_case("*ShortNickName") {
            if nick_name.is_empty() || lhs.eq_ignore_ascii_case("*NickName") {
                nick_name = strip_quotes(rhs);
            }
            is_ppd = true;
        } else if lhs.eq_ignore_ascii_case("*ColorDevice") {
            color_device = rhs.eq_ignore_ascii_case("true");
        } else if lhs.eq_ignore_ascii_case("*DefaultMediaType") {
            default_media_type = Some(strip_quotes(rhs));
        } else if lhs.eq_ignore_ascii_case("*DefaultResolution") {
            default_resolution_dpi = parse_dpi_from_text(rhs);
        } else if lhs.eq_ignore_ascii_case("*cupsFilter") || lhs.eq_ignore_ascii_case("*cupsFilter2") {
            let val = strip_quotes(rhs);
            if !val.is_empty() && !filters.contains(&val) {
                filters.push(val);
            }
        } else if let Some(rest) = lhs.strip_prefix("*ImageableArea ") {
            let (page_kw, _) = split_keyword_and_translation(rest);
            let is_a4 = page_kw.eq_ignore_ascii_case("A4")
                || page_kw.eq_ignore_ascii_case("iso_a4_210x297mm")
                || page_kw.eq_ignore_ascii_case("A4.Fullbleed");
            if is_a4 && (!has_a4_margins || page_kw.eq_ignore_ascii_case("A4")) {
                let coords_str = strip_quotes(rhs);
                let nums: Vec<f64> = coords_str
                    .split_whitespace()
                    .filter_map(|t| t.parse::<f64>().ok())
                    .collect();
                if nums.len() == 4 {
                    let llx_mm = pt_to_mm(nums[0]).max(0.0);
                    let lly_mm = pt_to_mm(nums[1]).max(0.0);
                    let urx_mm = pt_to_mm(nums[2]);
                    let ury_mm = pt_to_mm(nums[3]);
                    let right_mm = (A4_SHORT_MM - urx_mm).max(0.0);
                    let top_mm = (A4_LONG_MM - ury_mm).max(0.0);
                    a4_margins_mm = PageMarginsMm {
                        left: (llx_mm * 10.0).round() / 10.0,
                        top: (top_mm * 10.0).round() / 10.0,
                        right: (right_mm * 10.0).round() / 10.0,
                        bottom: (lly_mm * 10.0).round() / 10.0,
                    };
                    has_a4_margins = true;
                    is_ppd = true;
                }
            }
        } else if let Some(rest) = lhs.strip_prefix("*MediaType ") {
            let (kw, tr) = split_keyword_and_translation(rest);
            if !kw.is_empty() && seen_media_keys.insert(kw.clone()) {
                let ipp_kw = map_ppd_media_to_ipp(&kw, &tr);
                media_types.push(PpdMediaType {
                    keyword: kw,
                    display_name: tr,
                    ipp_keyword: ipp_kw,
                });
                is_ppd = true;
            }
        } else if let Some(rest) = lhs.strip_prefix("*Resolution ") {
            let (kw, tr) = split_keyword_and_translation(rest);
            if let Some(dpi) = parse_dpi_from_text(&kw).or_else(|| parse_dpi_from_text(&tr)) {
                if seen_dpis.insert(dpi) {
                    resolutions.push(PpdResolution {
                        dpi,
                        label: if tr.is_empty() { format!("{dpi} DPI") } else { tr },
                    });
                }
                is_ppd = true;
            }
        }
    }

    if !is_ppd {
        return Err(EngineError::InvalidDriver {
            reason: "Файл не похож на корректный драйвер PPD (не найден заголовок *PPD-Adobe или секции принтера)".to_string(),
        });
    }

    resolutions.sort_by_key(|r| r.dpi);

    if model_name.is_empty() {
        model_name = if !nick_name.is_empty() {
            nick_name.clone()
        } else {
            "Custom PPD Printer".to_string()
        };
    }
    if nick_name.is_empty() {
        nick_name = model_name.clone();
    }
    if manufacturer.is_empty() {
        manufacturer = if model_name.to_lowercase().contains("epson") {
            "EPSON".to_string()
        } else {
            "Unknown".to_string()
        };
    }

    Ok(PpdDriverInfo {
        model_name,
        nick_name,
        manufacturer,
        color_device,
        a4_margins_mm,
        has_a4_margins,
        default_media_type,
        media_types,
        default_resolution_dpi,
        resolutions,
        filters,
    })
}

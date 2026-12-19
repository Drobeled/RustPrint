use std::fs;
use std::path::PathBuf;

use photo_engine::{PageMarginsMm, PpdDriverInfo, PpdMediaType, PpdResolution};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SavedPpdDriver {
    pub id: String,
    pub file_name: String,
    pub model_name: String,
    pub nick_name: String,
    pub manufacturer: String,
    pub color_device: bool,
    pub has_a4_margins: bool,
    pub margin_left: f64,
    pub margin_top: f64,
    pub margin_right: f64,
    pub margin_bottom: f64,
    pub default_media_type: Option<String>,
    pub media_types: Vec<SavedPpdMedia>,
    pub default_resolution_dpi: Option<u32>,
    pub resolutions: Vec<SavedPpdResolution>,
    pub filters: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SavedPpdMedia {
    pub keyword: String,
    pub display_name: String,
    pub ipp_keyword: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SavedPpdResolution {
    pub dpi: u32,
    pub label: String,
}

impl SavedPpdDriver {
    pub fn from_parsed(file_name: String, info: &PpdDriverInfo) -> Self {
        let ts = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        Self {
            id: format!("ppd_{ts}"),
            file_name,
            model_name: info.model_name.clone(),
            nick_name: info.nick_name.clone(),
            manufacturer: info.manufacturer.clone(),
            color_device: info.color_device,
            has_a4_margins: info.has_a4_margins,
            margin_left: info.a4_margins_mm.left,
            margin_top: info.a4_margins_mm.top,
            margin_right: info.a4_margins_mm.right,
            margin_bottom: info.a4_margins_mm.bottom,
            default_media_type: info.default_media_type.clone(),
            media_types: info
                .media_types
                .iter()
                .map(|m: &PpdMediaType| SavedPpdMedia {
                    keyword: m.keyword.clone(),
                    display_name: m.display_name.clone(),
                    ipp_keyword: m.ipp_keyword.clone(),
                })
                .collect(),
            default_resolution_dpi: info.default_resolution_dpi,
            resolutions: info
                .resolutions
                .iter()
                .map(|r: &PpdResolution| SavedPpdResolution {
                    dpi: r.dpi,
                    label: r.label.clone(),
                })
                .collect(),
            filters: info.filters.clone(),
        }
    }

    pub fn margins_mm(&self) -> PageMarginsMm {
        PageMarginsMm {
            left: self.margin_left,
            top: self.margin_top,
            right: self.margin_right,
            bottom: self.margin_bottom,
        }
    }

    pub fn max_margin_mm(&self) -> f32 {
        self.margin_left
            .max(self.margin_top)
            .max(self.margin_right)
            .max(self.margin_bottom) as f32
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct PpdLibrary {
    pub drivers: Vec<SavedPpdDriver>,
    pub active_id: Option<String>,
}

impl PpdLibrary {
    fn storage_path() -> PathBuf {
        let base = std::env::var("APPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|_| PathBuf::from("."));
        base.join("RustPrintA4").join("ppd_library.json")
    }

    pub fn load() -> Self {
        let path = Self::storage_path();
        fs::read_to_string(&path)
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default()
    }

    pub fn save(&self) {
        let path = Self::storage_path();
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        if let Ok(json) = serde_json::to_string_pretty(self) {
            let _ = fs::write(path, json);
        }
    }

    pub fn active(&self) -> Option<&SavedPpdDriver> {
        let id = self.active_id.as_deref()?;
        self.drivers.iter().find(|d| d.id == id)
    }
}

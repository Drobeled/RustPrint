use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicI32, Ordering};
use std::time::Duration;

use photo_engine::{export_a4_pdf, export_a4_pwg_raster, LayoutInput, PageOrientation, PdfOptions};

static REQ_ID: AtomicI32 = AtomicI32::new(1);

const TAG_OPERATION_ATTRS: u8 = 0x01;
const TAG_JOB_ATTRS: u8 = 0x02;
const TAG_END_ATTRS: u8 = 0x03;

const TAG_INTEGER: u8 = 0x21;
const TAG_ENUM: u8 = 0x23;
const TAG_RESOLUTION: u8 = 0x32;
const TAG_TEXT_WITH_LANG: u8 = 0x35;
const TAG_NAME_WITH_LANG: u8 = 0x36;
const TAG_TEXT: u8 = 0x41;
const TAG_NAME: u8 = 0x42;
const TAG_KEYWORD: u8 = 0x44;
const TAG_URI: u8 = 0x45;
const TAG_CHARSET: u8 = 0x47;
const TAG_NATURAL_LANG: u8 = 0x48;
const TAG_MIME_MEDIA_TYPE: u8 = 0x49;

const OP_PRINT_JOB: u16 = 0x0002;
const OP_GET_PRINTER_ATTRS: u16 = 0x000B;

#[derive(Debug, Clone)]
pub struct IppPrinterInfo {
    pub host: String,
    pub port: u16,
    pub path: String,
    pub make_and_model: String,
    pub document_formats: Vec<String>,
    pub media_types: Vec<String>,
    pub resolutions_dpi: Vec<u32>,
}

impl IppPrinterInfo {
    pub fn supports_pdf(&self) -> bool {
        self.document_formats
            .iter()
            .any(|f| f.eq_ignore_ascii_case("application/pdf"))
    }

    pub fn supports_pwg_raster(&self) -> bool {
        self.document_formats
            .iter()
            .any(|f| f.eq_ignore_ascii_case("image/pwg-raster"))
    }

    pub fn best_raster_dpi(&self) -> u32 {
        self.resolutions_dpi
            .iter()
            .copied()
            .filter(|&d| (180..=360).contains(&d))
            .max()
            .unwrap_or(300)
    }
}

pub fn probe_ipp_printer(host: &str, port: u16) -> Result<IppPrinterInfo, String> {
    let clean_host = host
        .trim()
        .trim_start_matches("http://")
        .trim_start_matches("https://")
        .split('/')
        .next()
        .unwrap_or("")
        .to_string();
    if clean_host.is_empty() {
        return Err("Введите IP-адрес принтера".to_string());
    }

    let paths = ["/ipp/print", "/ipp/printer", "/Epson_IPP_Printer", "/"];
    let mut last_err = String::new();

    for path in paths {
        let uri = format!("ipp://{clean_host}:{port}{path}");
        let req = build_get_attrs_request(&uri, 2, 0);
        match post_ipp_http(&clean_host, port, path, &req, 3) {
            Ok((http_code, body)) => {
                let parsed = parse_ipp_response(&body).or_else(|| {
                    let req11 = build_get_attrs_request(&uri, 1, 1);
                    post_ipp_http(&clean_host, port, path, &req11, 3)
                        .ok()
                        .and_then(|(_, b)| parse_ipp_response(&b))
                });
                if let Some(p) = parsed {
                    if p.status_code <= 0x00FF {
                        let model = p
                            .str_attrs
                            .get("printer-make-and-model")
                            .and_then(|v| v.first())
                            .or_else(|| p.str_attrs.get("printer-name").and_then(|v| v.first()))
                            .cloned()
                            .unwrap_or_else(|| format!("IPP Принтер ({clean_host})"));
                        return Ok(IppPrinterInfo {
                            host: clean_host,
                            port,
                            path: path.to_string(),
                            make_and_model: model,
                            document_formats: p
                                .str_attrs
                                .get("document-format-supported")
                                .cloned()
                                .unwrap_or_default(),
                            media_types: p
                                .str_attrs
                                .get("media-type-supported")
                                .cloned()
                                .unwrap_or_default(),
                            resolutions_dpi: p.resolutions_dpi,
                        });
                    } else {
                        last_err = format!("{path}: HTTP {http_code}, IPP 0x{:04X}", p.status_code);
                    }
                } else {
                    last_err = format!("{path}: HTTP {http_code}, тело {} байт", body.len());
                }
            }
            Err(e) => {
                last_err = format!("{path}: {e}");
            }
        }
    }

    Err(format!("Принтер {clean_host}:{port} не ответил по IPP ({last_err})"))
}

pub fn print_ipp_job(
    printer: &IppPrinterInfo,
    image_bytes: &[u8],
    input: &LayoutInput,
    options: &PdfOptions,
    media_type_ipp: &str,
    quality_ipp: i32,
    color_mode_ipp: &str,
) -> Result<String, String> {
    let uri = format!("ipp://{}:{}{}", printer.host, printer.port, printer.path);
    let is_landscape = input.orientation == PageOrientation::Landscape;

    let (payload, mime, label) = if printer.supports_pdf() {
        let pdf = export_a4_pdf(image_bytes.to_vec(), input.clone(), options.clone())
            .map_err(|e| format!("Ошибка PDF: {e}"))?;
        (pdf, "application/pdf", "PDF (1:1)".to_string())
    } else if printer.supports_pwg_raster() || printer.document_formats.is_empty() {
        let dpi = printer.best_raster_dpi();
        let ras = export_a4_pwg_raster(
            image_bytes.to_vec(),
            input.clone(),
            options.clone(),
            dpi,
            media_type_ipp.to_string(),
        )
        .map_err(|e| format!("Ошибка PWG-Raster: {e}"))?;
        (ras, "image/pwg-raster", format!("PWG-Raster {dpi} DPI (1:1)"))
    } else {
        return Err(format!(
            "Принтер не поддерживает PDF/PWG-Raster по IPP (доступно: {})",
            printer.document_formats.join(", ")
        ));
    };

    let req = build_print_job_request(
        &uri,
        "RustPrint_A4",
        mime,
        media_type_ipp,
        quality_ipp,
        color_mode_ipp,
        is_landscape,
        &payload,
        2,
        0,
    );

    let (code, body) = post_ipp_http(&printer.host, printer.port, &printer.path, &req, 30)?;
    let parsed = parse_ipp_response(&body).ok_or_else(|| {
        format!(
            "Пустой ответ IPP от {}:{} (HTTP {code}, {} байт)",
            printer.host,
            printer.port,
            body.len()
        )
    })?;

    if parsed.status_code <= 0x00FF {
        let job_id = parsed
            .int_attrs
            .get("job-id")
            .and_then(|v| v.first())
            .copied();
        let job_str = job_id.map(|id| format!(" (задание #{id})")).unwrap_or_default();
        Ok(format!(
            "Отправлено на {}{job_str} • {label} • бумага: {media_type_ipp}",
            printer.make_and_model
        ))
    } else {
        let msg = parsed
            .str_attrs
            .get("status-message")
            .and_then(|v| v.first())
            .cloned()
            .unwrap_or_default();
        Err(format!(
            "Принтер отклонил IPP-задание ($mime): 0x{:04X} {msg}",
            parsed.status_code
        ))
    }
}

fn post_ipp_http(
    host: &str,
    port: u16,
    path: &str,
    body: &[u8],
    timeout_secs: u64,
) -> Result<(u16, Vec<u8>), String> {
    let addr = format!("{host}:{port}")
        .to_socket_addrs()
        .map_err(|e| format!("DNS/адрес: {e}"))?
        .next()
        .ok_or_else(|| "Неверный адрес принтера".to_string())?;

    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_secs(timeout_secs.min(5)))
        .map_err(|e| format!("Подключение: {e}"))?;
    let _ = stream.set_read_timeout(Some(Duration::from_secs(timeout_secs)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(timeout_secs)));

    let header = format!(
        "POST {path} HTTP/1.1\r\nHost: {host}:{port}\r\nContent-Type: application/ipp\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    stream
        .write_all(header.as_bytes())
        .and_then(|_| stream.write_all(body))
        .and_then(|_| stream.flush())
        .map_err(|e| format!("Отправка: {e}"))?;

    let mut raw = Vec::new();
    let _ = stream.read_to_end(&mut raw);
    if raw.is_empty() {
        return Err("Пустой ответ TCP".to_string());
    }

    let split = raw
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .ok_or_else(|| "Некорректный HTTP-заголовок".to_string())?;
    let head_str = String::from_utf8_lossy(&raw[..split]);
    let status_code = head_str
        .lines()
        .next()
        .and_then(|l| l.split_whitespace().nth(1))
        .and_then(|c| c.parse::<u16>().ok())
        .unwrap_or(0);

    let mut body_bytes = raw[split + 4..].to_vec();
    if head_str.to_lowercase().contains("transfer-encoding: chunked") {
        body_bytes = decode_chunked(&body_bytes);
    }

    Ok((status_code, body_bytes))
}

fn decode_chunked(data: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < data.len() {
        let Some(crlf) = data[i..].windows(2).position(|w| w == b"\r\n") else {
            break;
        };
        let len_str = String::from_utf8_lossy(&data[i..i + crlf]);
        let hex = len_str.split(';').next().unwrap_or("").trim();
        let Ok(chunk_len) = usize::from_str_radix(hex, 16) else {
            break;
        };
        i += crlf + 2;
        if chunk_len == 0 || i + chunk_len > data.len() {
            break;
        }
        out.extend_from_slice(&data[i..i + chunk_len]);
        i += chunk_len + 2;
    }
    out
}

fn build_get_attrs_request(printer_uri: &str, major: u8, minor: u8) -> Vec<u8> {
    let mut buf = Vec::with_capacity(256);
    buf.push(major);
    buf.push(minor);
    buf.extend_from_slice(&OP_GET_PRINTER_ATTRS.to_be_bytes());
    buf.extend_from_slice(&REQ_ID.fetch_add(1, Ordering::Relaxed).to_be_bytes());
    buf.push(TAG_OPERATION_ATTRS);
    write_attr(&mut buf, TAG_CHARSET, "attributes-charset", "utf-8");
    write_attr(&mut buf, TAG_NATURAL_LANG, "attributes-natural-language", "en");
    write_attr(&mut buf, TAG_URI, "printer-uri", printer_uri);

    let reqs = [
        "printer-make-and-model",
        "printer-name",
        "document-format-supported",
        "media-type-supported",
        "printer-resolution-supported",
    ];
    for (idx, attr) in reqs.iter().enumerate() {
        write_attr(
            &mut buf,
            TAG_KEYWORD,
            if idx == 0 { "requested-attributes" } else { "" },
            attr,
        );
    }
    buf.push(TAG_END_ATTRS);
    buf
}

#[allow(clippy::too_many_arguments)]
fn build_print_job_request(
    printer_uri: &str,
    job_name: &str,
    mime_type: &str,
    media_type_ipp: &str,
    quality_ipp: i32,
    color_mode_ipp: &str,
    is_landscape: bool,
    payload: &[u8],
    major: u8,
    minor: u8,
) -> Vec<u8> {
    let mut buf = Vec::with_capacity(512 + payload.len());
    buf.push(major);
    buf.push(minor);
    buf.extend_from_slice(&OP_PRINT_JOB.to_be_bytes());
    buf.extend_from_slice(&REQ_ID.fetch_add(1, Ordering::Relaxed).to_be_bytes());

    buf.push(TAG_OPERATION_ATTRS);
    write_attr(&mut buf, TAG_CHARSET, "attributes-charset", "utf-8");
    write_attr(&mut buf, TAG_NATURAL_LANG, "attributes-natural-language", "en");
    write_attr(&mut buf, TAG_URI, "printer-uri", printer_uri);
    write_attr(&mut buf, TAG_NAME, "requesting-user-name", "RustPrint");
    write_attr(&mut buf, TAG_NAME, "job-name", job_name);
    write_attr(&mut buf, TAG_MIME_MEDIA_TYPE, "document-format", mime_type);

    buf.push(TAG_JOB_ATTRS);
    write_attr(&mut buf, TAG_KEYWORD, "media", "iso_a4_210x297mm");
    write_attr(
        &mut buf,
        TAG_KEYWORD,
        "media-type",
        if media_type_ipp.is_empty() { "stationery" } else { media_type_ipp },
    );
    write_int_attr(&mut buf, TAG_ENUM, "print-quality", quality_ipp);
    write_attr(&mut buf, TAG_KEYWORD, "print-color-mode", color_mode_ipp);
    write_attr(&mut buf, TAG_KEYWORD, "print-scaling", "none");
    write_int_attr(&mut buf, TAG_ENUM, "orientation-requested", if is_landscape { 4 } else { 3 });
    write_int_attr(&mut buf, TAG_INTEGER, "copies", 1);

    buf.push(TAG_END_ATTRS);
    buf.extend_from_slice(payload);
    buf
}

fn write_attr(buf: &mut Vec<u8>, tag: u8, name: &str, val: &str) {
    buf.push(tag);
    buf.extend_from_slice(&(name.len() as u16).to_be_bytes());
    buf.extend_from_slice(name.as_bytes());
    buf.extend_from_slice(&(val.len() as u16).to_be_bytes());
    buf.extend_from_slice(val.as_bytes());
}

fn write_int_attr(buf: &mut Vec<u8>, tag: u8, name: &str, val: i32) {
    buf.push(tag);
    buf.extend_from_slice(&(name.len() as u16).to_be_bytes());
    buf.extend_from_slice(name.as_bytes());
    buf.extend_from_slice(&4u16.to_be_bytes());
    buf.extend_from_slice(&val.to_be_bytes());
}

struct ParsedIpp {
    status_code: u16,
    str_attrs: HashMap<String, Vec<String>>,
    int_attrs: HashMap<String, Vec<i32>>,
    resolutions_dpi: Vec<u32>,
}

fn parse_ipp_response(bytes: &[u8]) -> Option<ParsedIpp> {
    if bytes.len() < 8 {
        return None;
    }
    let status_code = u16::from_be_bytes([bytes[2], bytes[3]]);
    let mut pos = 8usize;
    let mut str_attrs: HashMap<String, Vec<String>> = HashMap::new();
    let mut int_attrs: HashMap<String, Vec<i32>> = HashMap::new();
    let mut resolutions = Vec::new();
    let mut last_name = String::new();

    while pos < bytes.len() {
        let tag = bytes[pos];
        pos += 1;
        if tag == TAG_END_ATTRS {
            break;
        }
        if tag <= 0x0F {
            continue;
        }
        if pos + 2 > bytes.len() {
            break;
        }
        let name_len = u16::from_be_bytes([bytes[pos], bytes[pos + 1]]) as usize;
        pos += 2;
        if pos + name_len > bytes.len() {
            break;
        }
        let name = if name_len > 0 {
            let s = String::from_utf8_lossy(&bytes[pos..pos + name_len]).to_string();
            last_name = s.clone();
            s
        } else {
            last_name.clone()
        };
        pos += name_len;

        if pos + 2 > bytes.len() {
            break;
        }
        let val_len = u16::from_be_bytes([bytes[pos], bytes[pos + 1]]) as usize;
        pos += 2;
        if pos + val_len > bytes.len() {
            break;
        }
        let val = &bytes[pos..pos + val_len];
        pos += val_len;

        match tag {
            TAG_TEXT | TAG_NAME | TAG_KEYWORD | TAG_URI | TAG_CHARSET | TAG_NATURAL_LANG | TAG_MIME_MEDIA_TYPE => {
                str_attrs
                    .entry(name)
                    .or_default()
                    .push(String::from_utf8_lossy(val).to_string());
            }
            TAG_TEXT_WITH_LANG | TAG_NAME_WITH_LANG => {
                if val.len() >= 4 {
                    let lang_len = u16::from_be_bytes([val[0], val[1]]) as usize;
                    if val.len() >= 2 + lang_len + 2 {
                        let txt_len = u16::from_be_bytes([val[2 + lang_len], val[3 + lang_len]]) as usize;
                        let start = 4 + lang_len;
                        if val.len() >= start + txt_len {
                            str_attrs
                                .entry(name)
                                .or_default()
                                .push(String::from_utf8_lossy(&val[start..start + txt_len]).to_string());
                        }
                    }
                }
            }
            TAG_INTEGER | TAG_ENUM => {
                if val.len() == 4 {
                    let v = i32::from_be_bytes([val[0], val[1], val[2], val[3]]);
                    int_attrs.entry(name).or_default().push(v);
                }
            }
            TAG_RESOLUTION => {
                if val.len() == 9 && name == "printer-resolution-supported" {
                    let cross = i32::from_be_bytes([val[0], val[1], val[2], val[3]]);
                    let units = val[8];
                    let dpi = match units {
                        3 => cross.max(0) as u32,
                        4 => ((cross.max(0) as f64) * 2.54).round() as u32,
                        _ => cross.max(0) as u32,
                    };
                    if dpi > 0 && !resolutions.contains(&dpi) {
                        resolutions.push(dpi);
                    }
                }
            }
            _ => {}
        }
    }

    resolutions.sort_unstable();
    Some(ParsedIpp {
        status_code,
        str_attrs,
        int_attrs,
        resolutions_dpi: resolutions,
    })
}

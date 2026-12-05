//! The game's "Fire Emblem Awakening" wordmark for ExaltDS's menu, read from the player's own game file: the title
//! screen's picture (ui/title_E.ctpk, texture "titleUpper") is decoded and cropped to the lettering. Nothing of the
//! game is shipped with the app; the menu keeps the result in its own files.
//!
//! The result is `w` and `h` as little endian u32, then w*h RGBA bytes.

/// The 3DS texture formats the picture can use: only RGBA8, which is what the title screen's picture is.
const RGBA8: u32 = 0;
/// Alpha below this is background when cropping.
const VISIBLE: u8 = 16;
/// The 3DS's top screen, which the title picture is drawn for.
const SCREEN: (usize, usize) = (400, 240);

fn u16_at(data: &[u8], at: usize) -> Option<u32> { Some(u16::from_le_bytes(data.get(at..at + 2)?.try_into().ok()?) as u32) }
fn u32_at(data: &[u8], at: usize) -> Option<u32> { Some(u32::from_le_bytes(data.get(at..at + 4)?.try_into().ok()?)) }

/// Where pixel (x, y) of an 8x8 tile sits in the 3DS's Morton order.
fn morton(x: usize, y: usize) -> usize {
    (0..3).fold(0, |acc, bit| acc | ((x >> bit) & 1) << (2 * bit) | ((y >> bit) & 1) << (2 * bit + 1))
}

/// Decodes the texture whose name contains `name` (a CTPK, already unpacked) and crops it to what is drawn.
pub fn wordmark(ctpk: &[u8], name: &str) -> Result<(u32, u32, Vec<u8>), String> {
    let bad = || "the title picture is not in the expected format".to_owned();
    if ctpk.get(..4) != Some(b"CTPK") { return Err(bad()); }
    let count = u16_at(ctpk, 6).ok_or_else(bad)? as usize;
    let data_start = u32_at(ctpk, 8).ok_or_else(bad)? as usize;
    for index in 0..count.min(64) {
        let entry = 0x20 + index * 0x20;
        let name_at = u32_at(ctpk, entry).ok_or_else(bad)? as usize;
        let tail = ctpk.get(name_at..).ok_or_else(bad)?;
        let found = &tail[..tail.iter().position(|&b| b == 0).ok_or_else(bad)?];
        if !String::from_utf8_lossy(found).to_ascii_lowercase().contains(&name.to_ascii_lowercase()) { continue; }
        let size = u32_at(ctpk, entry + 4).ok_or_else(bad)? as usize;
        let offset = data_start + u32_at(ctpk, entry + 8).ok_or_else(bad)? as usize;
        let format = u32_at(ctpk, entry + 12).ok_or_else(bad)?;
        let (w, h) = (u16_at(ctpk, entry + 16).ok_or_else(bad)? as usize, u16_at(ctpk, entry + 18).ok_or_else(bad)? as usize);
        if format != RGBA8 || w % 8 != 0 || h % 8 != 0 || w == 0 || h == 0 || size < w * h * 4 { return Err(bad()); }
        let pixels = ctpk.get(offset..offset + w * h * 4).ok_or_else(bad)?;
        let mut image = vec![0u8; w * h * 4];
        let mut at = 0;
        for tile_y in (0..h).step_by(8) {
            for tile_x in (0..w).step_by(8) {
                let tile = &pixels[at..at + 256];
                at += 256;
                for y in 0..8 {
                    for x in 0..8 {
                        // stored as A, B, G, R
                        let p = &tile[morton(x, y) * 4..][..4];
                        let to = ((tile_y + y) * w + tile_x + x) * 4;
                        image[to..to + 4].copy_from_slice(&[p[3], p[2], p[1], p[0]]);
                    }
                }
            }
        }
        // the picture is the top screen (400x240) in a larger texture; what lies outside it is padding
        let (seen_w, seen_h) = (w.min(SCREEN.0), h.min(SCREEN.1));
        let (mut x0, mut y0, mut x1, mut y1) = (w, h, 0, 0);
        for y in 0..seen_h {
            for x in 0..seen_w {
                if image[(y * w + x) * 4 + 3] >= VISIBLE { x0 = x0.min(x); y0 = y0.min(y); x1 = x1.max(x + 1); y1 = y1.max(y + 1); }
            }
        }
        if x1 <= x0 { return Err("the title picture is empty".to_owned()); }
        let mut out = Vec::with_capacity((x1 - x0) * (y1 - y0) * 4);
        for y in y0..y1 { out.extend_from_slice(&image[(y * w + x0) * 4..(y * w + x1) * 4]); }
        return Ok(((x1 - x0) as u32, (y1 - y0) as u32, out));
    }
    Err(format!("the title picture has no {name} texture"))
}

#[cfg(target_os = "android")]
mod jni_bridge {
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;
    use std::path::{Path, PathBuf};

    /// Reads the wordmark from the game file and writes it to `out`.
    fn extract(rom: &Path, out: &Path) -> Result<(), String> {
        let title = zakuro_fs::Title::load(rom).map_err(|e| format!("The game file can't be read: {e}"))?;
        let romfs = title.romfs.as_ref().ok_or("the game has no RomFS")?;
        // the language folder's picture first (the English one: E in the US release, U in the European
        // one), then the Japanese one
        let packed = ["ui/title_E.ctpk.lz", "ui/title_U.ctpk.lz", "ui/title.ctpk.lz"].iter().find_map(|name| {
            let file = romfs.lookup(name).ok()?;
            title.read_romfs(&file, 0, file.data_size as usize)
        }).ok_or("the game has no title picture")?;
        let ctpk = exalt_mods::lz::unpack(packed)?;
        let (w, h, rgba) = super::wordmark(&ctpk, "titleUpper")?;
        let mut bytes = Vec::with_capacity(8 + rgba.len());
        bytes.extend_from_slice(&w.to_le_bytes());
        bytes.extend_from_slice(&h.to_le_bytes());
        bytes.extend_from_slice(&rgba);
        std::fs::write(out, bytes).map_err(|e| format!("{}: {e}", out.display()))
    }

    /// Null when the wordmark was written, else what went wrong.
    #[no_mangle]
    pub extern "system" fn Java_io_github_zakuro_android_Logo_nativeExtract<'a>(mut env: JNIEnv<'a>, _: JClass<'a>, rom: JString<'a>, out: JString<'a>) -> jstring {
        let text = |env: &mut JNIEnv<'a>, s: &JString<'a>| env.get_string(s).map(String::from).unwrap_or_default();
        let (rom, out) = (PathBuf::from(text(&mut env, &rom)), PathBuf::from(text(&mut env, &out)));
        let result = std::panic::catch_unwind(|| extract(&rom, &out)).unwrap_or_else(|_| Err("Reading the title picture failed unexpectedly.".to_owned()));
        match result {
            Ok(()) => std::ptr::null_mut(),
            Err(error) => env.new_string(error).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A CTPK with one 8x8 RGBA8 texture drawn at pixel (3, 2) only.
    fn sample() -> Vec<u8> {
        let mut ctpk = vec![0u8; 0x100];
        ctpk[..4].copy_from_slice(b"CTPK");
        ctpk[6] = 1;
        ctpk[8..12].copy_from_slice(&0x100u32.to_le_bytes());
        ctpk[0x20..0x24].copy_from_slice(&0x80u32.to_le_bytes()); // name
        ctpk[0x24..0x28].copy_from_slice(&256u32.to_le_bytes()); // size
        ctpk[0x30..0x32].copy_from_slice(&8u16.to_le_bytes());
        ctpk[0x32..0x34].copy_from_slice(&8u16.to_le_bytes());
        ctpk[0x80..0x8E].copy_from_slice(b"titleUpper.tga");
        let mut tile = vec![0u8; 256];
        tile[morton(3, 2) * 4..][..4].copy_from_slice(&[255, 30, 20, 10]); // A, B, G, R
        ctpk.extend_from_slice(&tile);
        ctpk
    }

    #[test]
    fn the_drawn_pixel_is_found_and_cropped_to() {
        let (w, h, rgba) = wordmark(&sample(), "titleupper").unwrap();
        assert_eq!((w, h), (1, 1));
        assert_eq!(rgba, [10, 20, 30, 255]);
    }

    #[test]
    fn other_pictures_and_formats_are_refused() {
        assert!(wordmark(&sample(), "titleLower").is_err());
        let mut other = sample();
        other[0x2C] = 3; // RGB565
        assert!(wordmark(&other, "titleUpper").is_err());
        assert!(wordmark(b"nope", "titleUpper").is_err());
    }
}

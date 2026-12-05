//! The pictures EmblemDS's game picker shows on the top screen while a game is pointed at, read from the
//! player's own game file when the game is set up: a backdrop (a painted scene or the world map, which the
//! picker blurs behind its glass) and the game's title logo. Nothing of any game is shipped with the app; the
//! picker keeps the results in its own files.
//!
//! The games keep these as textures in two containers: CTPK (Awakening's ui and chapter pictures) and BCH
//! (Echoes' and Fates' ui materials; Fates' title screen effects keep theirs in an ARC). Each result is `w`
//! and `h` as little endian u32, then w*h RGBA bytes, the format cart_art and Logo use.

use crate::cart_art::Texture;

fn u16_at(data: &[u8], at: usize) -> Option<u32> { Some(u16::from_le_bytes(data.get(at..at.checked_add(2)?)?.try_into().ok()?) as u32) }
fn u32_at(data: &[u8], at: usize) -> Option<u32> { Some(u32::from_le_bytes(data.get(at..at.checked_add(4)?)?.try_into().ok()?)) }

/// The bytes the first mip level of a PICA format takes (the formats cart_art's decode knows).
fn level_bytes(format: u32, width: u32, height: u32) -> Option<usize> {
    let texels = width as usize * height as usize;
    Some(match format {
        0 => texels * 4,
        1 => texels * 3,
        2..=6 => texels * 2,
        7..=9 => texels,
        10..=12 => texels / 2,
        13 => texels,
        _ => return None,
    })
}

fn plausible(width: u32, height: u32) -> bool {
    width >= 8 && height >= 8 && width <= 1024 && height <= 1024 && width % 8 == 0 && height % 8 == 0
}

/// The textures of a CTPK (already unpacked): a 0x20 byte header, then a 0x20 byte entry per texture (its
/// name's offset, size, data offset from the data start, PICA format, width and height as u16).
pub fn ctpk_textures(ctpk: &[u8]) -> Vec<Texture<'_>> {
    let mut found = Vec::new();
    let _ = (|| -> Option<()> {
        if ctpk.get(..4)? != b"CTPK" { return None; }
        let count = u16_at(ctpk, 6)? as usize;
        let data_start = u32_at(ctpk, 8)? as usize;
        for index in 0..count.min(256) {
            let entry = 0x20 + index * 0x20;
            let name_at = u32_at(ctpk, entry)? as usize;
            let name = ctpk.get(name_at..)?.split(|&b| b == 0).next().map(|n| String::from_utf8_lossy(n).into_owned()).unwrap_or_default();
            let offset = data_start.checked_add(u32_at(ctpk, entry + 8)? as usize)?;
            let format = u32_at(ctpk, entry + 12)?;
            let (width, height) = (u16_at(ctpk, entry + 16)?, u16_at(ctpk, entry + 18)?);
            if !plausible(width, height) { continue; }
            let Some(size) = level_bytes(format, width, height) else { continue };
            let Some(data) = ctpk.get(offset..offset.checked_add(size)?) else { continue };
            found.push(Texture { name, width, height, format, data });
        }
        Some(())
    })();
    found
}

/// The files of a Fates ARC (already unpacked), as (name, bytes). Its layout is the games' usual binary: a
/// 0x20 byte header (file size, data size, pointer count, label count), the data, a pointer table, then labels
/// (data offset, name offset into the names after them), offsets counted from 0x20. The label "Count" holds
/// the file count and "Info" a 16 byte record per file: its name (an offset from 0x20), index, size, and where
/// it starts, counted from 0x80, where the files begin.
pub fn arc_files(arc: &[u8]) -> Vec<(String, &[u8])> {
    const BASE: usize = 0x20;
    const FILES: usize = 0x80;
    let mut found = Vec::new();
    let _ = (|| -> Option<()> {
        if u32_at(arc, 0)? as usize != arc.len() { return None; }
        let (data, pointers, labels) = (u32_at(arc, 4)? as usize, u32_at(arc, 8)? as usize, u32_at(arc, 12)? as usize);
        let label_table = BASE.checked_add(data)?.checked_add(pointers.checked_mul(4)?)?;
        let names = label_table.checked_add(labels.checked_mul(8)?)?;
        let name_at = |at: usize| arc.get(at..).and_then(|rest| rest.split(|&b| b == 0).next()).map(|n| String::from_utf8_lossy(n).into_owned());
        // where the label named `wanted` points
        let label = |wanted: &str| (0..labels.min(64)).find_map(|i| {
            let entry = label_table + i * 8;
            if name_at(names.checked_add(u32_at(arc, entry + 4)? as usize)?)? != wanted { return None; }
            Some(BASE + u32_at(arc, entry)? as usize)
        });
        let count = (u32_at(arc, label("Count")?)? as usize).min(256);
        let info = label("Info")?;
        for index in 0..count {
            let record = info.checked_add(index * 16)?;
            let name = name_at(BASE.checked_add(u32_at(arc, record)? as usize)?)?;
            let (size, start) = (u32_at(arc, record + 8)? as usize, FILES.checked_add(u32_at(arc, record + 12)? as usize)?);
            let Some(bytes) = arc.get(start..start.checked_add(size)?) else { continue };
            found.push((name, bytes));
        }
        Some(())
    })();
    found
}

/// PICA registers of texture unit 0 that a BCH's texture commands set: the size (width << 16 | height), the
/// data's address and the format.
const TEXUNIT0_DIM: u32 = 0x82;
const TEXUNIT0_ADDR: u32 = 0x85;
const TEXUNIT0_TYPE: u32 = 0x8E;

/// Relocation kinds (BCH version 0x21 and later) that make a GPU command's address point into the data
/// section and into the extended data section, as Echoes' and Fates' files have them.
const RELOCATE_TO_DATA: u32 = 0x25;
const RELOCATE_TO_EXTENDED: u32 = 0x2A;

/// The textures of a BCH (H3D, already unpacked; the layout of version 0x21 and later, which Echoes and Fates
/// use). A BCH keeps each texture as the GPU commands that set it up. Before the file's relocation is
/// applied, the address a command sets is the texture's offset in a data section; the relocation entry for
/// that word says which (the data or the extended data). The commands are read rather than the texture
/// records, which keeps the reader to the header and the relocation table. Names are not read.
pub fn bch_textures(bch: &[u8]) -> Vec<Texture<'_>> {
    let mut found = Vec::new();
    let _ = (|| -> Option<()> {
        if bch.get(..4)? != b"BCH\0" || *bch.get(4)? <= 0x20 { return None; }
        let commands = u32_at(bch, 0x10)? as usize;
        let (data, extended, relocation) = (u32_at(bch, 0x14)? as usize, u32_at(bch, 0x18)? as usize, u32_at(bch, 0x1C)? as usize);
        let commands_len = u32_at(bch, 0x28)? as usize;
        let (data_len, extended_len, relocation_len) = (u32_at(bch, 0x2C)? as usize, u32_at(bch, 0x30)? as usize, u32_at(bch, 0x34)? as usize);
        let words = bch.get(commands..commands.checked_add(commands_len)?)?;
        // the section each relocated command word points into, by its offset in the commands
        let mut sections = std::collections::HashMap::new();
        for at in (relocation..relocation.checked_add(relocation_len)?).step_by(4) {
            let entry = u32_at(bch, at)?;
            let base = match entry >> 25 {
                RELOCATE_TO_DATA => (data, data_len),
                RELOCATE_TO_EXTENDED => (extended, extended_len),
                _ => continue,
            };
            sections.insert(((entry & 0x1FF_FFFF) << 2) as usize, base);
        }
        let mut address_at = 0;
        let mut state: (Option<u32>, Option<u32>, Option<u32>) = (None, None, None);
        let mut at = 0;
        while at + 8 <= words.len() {
            let param = u32_at(words, at)?;
            let header = u32_at(words, at + 4)?;
            let register = header & 0xFFFF;
            let extra = ((header >> 20) & 0x7FF) as usize;
            let consecutive = header >> 31 != 0;
            let mut set = |register: u32, value: u32, offset: usize| match register {
                TEXUNIT0_DIM => state.0 = Some(value),
                TEXUNIT0_ADDR => { state.1 = Some(value); address_at = offset; }
                TEXUNIT0_TYPE => state.2 = Some(value),
                _ => {}
            };
            set(register, param, at);
            for n in 0..extra {
                let offset = at + 8 + n * 4;
                set(if consecutive { register + 1 + n as u32 } else { register }, u32_at(words, offset)?, offset);
            }
            at += 8 + extra * 4;
            at = (at + 7) & !7;
            if let (Some(dim), Some(address), Some(format)) = state {
                state = (None, None, None);
                let (width, height) = (dim >> 16, dim & 0xFFFF);
                let Some(&(base, len)) = sections.get(&address_at) else { continue };
                if !plausible(width, height) { continue; }
                let Some(size) = level_bytes(format, width, height) else { continue };
                let start = address as usize;
                if start.checked_add(size).is_none_or(|end| end > len) { continue; }
                let Some(pixels) = bch.get(base + start..base + start + size) else { continue };
                if !found.iter().any(|t: &Texture| t.data.as_ptr() == pixels.as_ptr()) {
                    found.push(Texture { name: format!("{address:x}"), width, height, format, data: pixels });
                }
            }
        }
        Some(())
    })();
    found
}

/// A decoded picture: width, height, RGBA rows top first.
#[derive(Debug, Clone, PartialEq)]
pub struct Picture {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

impl Picture {
    fn of(texture: &Texture) -> Option<Picture> {
        Some(Picture { width: texture.width, height: texture.height, rgba: crate::cart_art::decode(texture)? })
    }

    /// The picture `by` times smaller, each pixel the average of `by` x `by`, the colours weighed by their
    /// alpha so clear pixels don't darken the edges.
    fn shrink(&self, by: u32) -> Picture {
        if by <= 1 { return self.clone(); }
        let (w, h, by) = ((self.width / by).max(1), (self.height / by).max(1), by as usize);
        let mut rgba = Vec::with_capacity(w as usize * h as usize * 4);
        for y in 0..h as usize {
            for x in 0..w as usize {
                let (mut sum, mut alpha, mut n) = ([0u64; 3], 0u64, 0u64);
                for dy in 0..by {
                    for dx in 0..by {
                        let (sx, sy) = ((x * by + dx).min(self.width as usize - 1), (y * by + dy).min(self.height as usize - 1));
                        let p = &self.rgba[(sy * self.width as usize + sx) * 4..][..4];
                        for c in 0..3 { sum[c] += p[c] as u64 * p[3] as u64; }
                        alpha += p[3] as u64;
                        n += 1;
                    }
                }
                let colour = |c: usize| if alpha == 0 { 0 } else { (sum[c] / alpha) as u8 };
                rgba.extend_from_slice(&[colour(0), colour(1), colour(2), (alpha / n) as u8]);
            }
        }
        Picture { width: w, height: h, rgba }
    }

    /// The `w` x `h` rectangle at the top left (a top screen picture is 400x240 in a 512x256 texture).
    fn crop(&self, w: u32, h: u32) -> Picture {
        let (w, h) = (w.min(self.width), h.min(self.height));
        let mut rgba = Vec::with_capacity(w as usize * h as usize * 4);
        for y in 0..h as usize {
            let row = y * self.width as usize * 4;
            rgba.extend_from_slice(&self.rgba[row..row + w as usize * 4]);
        }
        Picture { width: w, height: h, rgba }
    }

    /// Cut to what is drawn (alpha at least VISIBLE), or None when nothing is.
    fn trim(&self) -> Option<Picture> {
        let (w, h) = (self.width as usize, self.height as usize);
        let (mut x0, mut y0, mut x1, mut y1) = (w, h, 0, 0);
        for y in 0..h {
            for x in 0..w {
                if self.rgba[(y * w + x) * 4 + 3] >= VISIBLE { x0 = x0.min(x); y0 = y0.min(y); x1 = x1.max(x + 1); y1 = y1.max(y + 1); }
            }
        }
        if x1 <= x0 { return None; }
        let mut rgba = Vec::with_capacity((x1 - x0) * (y1 - y0) * 4);
        for y in y0..y1 { rgba.extend_from_slice(&self.rgba[(y * w + x0) * 4..(y * w + x1) * 4]); }
        Some(Picture { width: (x1 - x0) as u32, height: (y1 - y0) as u32, rgba })
    }

    /// The picture at half its size and blurred (three passes of a box blur, about a Gaussian), for the
    /// backdrop behind the picker's glass. Done once, here, so the picker never blurs while it draws.
    pub fn blurred(&self, radius: usize) -> Picture {
        let (w, h) = ((self.width / 2).max(1) as usize, (self.height / 2).max(1) as usize);
        let src_w = self.width as usize;
        let mut pixels = vec![[0u32; 4]; w * h];
        for y in 0..h {
            for x in 0..w {
                let mut sum = [0u32; 4];
                for (dx, dy) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
                    let at = ((2 * y + dy).min(self.height as usize - 1) * src_w + (2 * x + dx).min(src_w - 1)) * 4;
                    for c in 0..4 { sum[c] += self.rgba[at + c] as u32; }
                }
                pixels[y * w + x] = sum.map(|s| s / 4);
            }
        }
        for _ in 0..3 {
            pixels = box_pass(&pixels, w, h, radius, true);
            pixels = box_pass(&pixels, w, h, radius, false);
        }
        Picture { width: w as u32, height: h as u32, rgba: pixels.iter().flat_map(|p| p.map(|c| c as u8)).collect() }
    }

    /// `w`, `h`, then the RGBA bytes: what the picker reads.
    pub fn bytes(&self) -> Vec<u8> { crate::cart_art::picture(self.width, self.height, &self.rgba) }
}

/// One pass of a box blur along rows (across) or columns, the edges held.
fn box_pass(pixels: &[[u32; 4]], w: usize, h: usize, radius: usize, across: bool) -> Vec<[u32; 4]> {
    let (lines, length) = if across { (h, w) } else { (w, h) };
    let at = |line: usize, i: usize| if across { line * w + i } else { i * w + line };
    let span = 2 * radius as u32 + 1;
    let mut out = vec![[0u32; 4]; pixels.len()];
    for line in 0..lines {
        let mut sum = [0u32; 4];
        for i in 0..=2 * radius {
            let p = pixels[at(line, i.saturating_sub(radius).min(length - 1))];
            for c in 0..4 { sum[c] += p[c]; }
        }
        for i in 0..length {
            out[at(line, i)] = sum.map(|s| s / span);
            let leaving = pixels[at(line, i.saturating_sub(radius))];
            let entering = pixels[at(line, (i + radius + 1).min(length - 1))];
            for c in 0..4 { sum[c] = sum[c] + entering[c] - leaving[c]; }
        }
    }
    out
}

/// Alpha below this is background when trimming a logo.
const VISIBLE: u8 = 16;
/// The 3DS's top screen, which the backdrops are painted for.
const SCREEN: (u32, u32) = (400, 240);

/// Where a game keeps a picture: a file of its RomFS and the texture in it (a CTPK texture's name, or a BCH
/// texture's offset in its section, as bch_textures names them).
struct Source {
    file: &'static str,
    texture: &'static str,
}

/// What the picker shows for a game: its backdrop, and its logo (None: the title screen's picture
/// "titleUpper", cut to the wordmark, as Logo does).
struct Art {
    backdrop: Source,
    logo: Option<Source>,
}

/// The pictures of each game EmblemDS plays (EmblemGames.java), by title ID. The US releases only, which are
/// the only ones setup accepts.
fn art(program_id: u64) -> Option<Art> {
    Some(match program_id {
        // Awakening (USA, EUR): the Exalt's crest on parchment behind its chapter titles; the title screen's wordmark
        exalt_mods::USA | exalt_mods::EUR => Art { backdrop: Source { file: "chapter/bg/part1.ctpk.lz", texture: "story_009" }, logo: None },
        // Echoes: the title screen (the crest on crimson cloth) and its logo, from the title's material in
        // the North American English folder (the one outside it has the Japanese subtitle)
        0x0004_0000_001B_4000 => Art {
            backdrop: Source { file: "ui/mat/@NOA_EN/Title.bch.lz", texture: "10000" },
            logo: Some(Source { file: "ui/mat/@NOA_EN/Title.bch.lz", texture: "20800" }),
        },
        // Fates: the opening's dragon scroll; the title screen's "Fire Emblem Fates" (white lettering with
        // alpha, the one with no path under it), which HD texture packs redraw. ui/TitleLogo.bch's black on
        // white card isn't what packs redraw.
        0x0004_0000_0017_9800 => Art {
            backdrop: Source { file: "ui/OP.bch.lz", texture: "0" },
            logo: Some(Source { file: "effect/Tlp_Title_AB.arc.lz", texture: "8e580" }),
        },
        _ => return None,
    })
}

/// Where the picker's pictures come from: the game's own textures, or the pictures a texture pack draws in
/// their place (when it has them).
pub enum Look<'p> {
    Own,
    Pack(&'p zakuro_gpu::pack::Pack),
}

/// The largest logo kept: a pack's picture is halved until it fits (Backdrop.java reads at most 8 MiB).
const LOGO_MAX: u32 = 2048;

/// The named texture of an unpacked CTPK or BCH.
fn texture<'a>(textures: &'a [Texture<'a>], name: &str) -> Option<&'a Texture<'a>> {
    textures.iter().find(|t| t.name.eq_ignore_ascii_case(name) || t.name.trim_end_matches(".tga").eq_ignore_ascii_case(name))
}

/// The textures of a CTPK, a BCH, or the BCH files in an ARC.
fn textures(file: &[u8]) -> Vec<Texture<'_>> {
    if file.starts_with(b"CTPK") { return ctpk_textures(file); }
    if file.starts_with(b"BCH\0") { return bch_textures(file); }
    arc_files(file).into_iter().flat_map(|(_, inner)| bch_textures(inner)).collect()
}

/// The named texture of an unpacked CTPK or BCH, decoded.
#[cfg(test)]
fn find(file: &[u8], name: &str) -> Option<Picture> {
    Picture::of(texture(&textures(file), name)?)
}

/// A texture as `look` shows it, and how many times the texture's size that picture is. None when the
/// pack has no picture for it (matched as the renderer matches them: zakuro_gpu::pack) or its picture
/// isn't a whole multiple of the texture's size.
fn shown(t: &Texture, look: &Look) -> Option<(Picture, u32)> {
    let pack = match look {
        Look::Own => return Some((Picture::of(t)?, 1)),
        Look::Pack(pack) => pack,
    };
    let format = zakuro_gpu::texture::TextureFormat::from_raw(t.format);
    let Some(material) = pack.find(t.data, format, t.width, t.height, &mut Vec::new()) else {
        log::info!("EmblemDS: the texture pack has no picture for the {}x{} texture {}", t.width, t.height, t.name);
        return None;
    };
    let hd = match material.read_now(u32::MAX) {
        Ok(hd) => hd,
        Err(error) => {
            log::warn!("EmblemDS: the texture pack's picture {:016X} can't be read: {error}", material.hash());
            return None;
        }
    };
    let by = hd.width / t.width;
    if by == 0 || hd.width != t.width * by || hd.height != t.height * by {
        log::warn!("EmblemDS: the texture pack's {}x{} picture for the {}x{} texture {} isn't a multiple of it", hd.width, hd.height, t.width, t.height, t.name);
        return None;
    }
    log::info!("EmblemDS: the texture {} ({}x{}) is drawn {by}x larger from the texture pack", t.name, t.width, t.height);
    // the first level: the picture at its own size
    let rgba = hd.texels[..hd.width as usize * hd.height as usize * 4].to_vec();
    Some((Picture { width: hd.width, height: hd.height, rgba }, by))
}

/// Reads a game's backdrop and logo with `read_file` (a RomFS path to its unpacked bytes), as `look` shows
/// them. Either may be missing: the picker then does without it (or, for a pack, uses the game's own). The
/// backdrop comes out at the texture's own size whatever the look (it is blurred anyway), the logo as large as
/// its picture.
pub fn read(program_id: u64, read_file: impl Fn(&str) -> Option<Vec<u8>>, look: &Look) -> Result<(Option<Picture>, Option<Picture>), String> {
    let art = art(program_id).ok_or_else(|| format!("no backdrop is known for title {program_id:016X}"))?;
    let named = |file: &str, name: &str| read_file(file).and_then(|f| shown(texture(&textures(&f), name)?, look));
    let backdrop = named(art.backdrop.file, art.backdrop.texture).map(|(p, by)| p.crop(SCREEN.0 * by, SCREEN.1 * by).shrink(by));
    let logo = match &art.logo {
        Some(source) => named(source.file, source.texture).and_then(|(p, _)| p.trim()),
        // the title screen's picture: the top screen in a larger texture, the rest padding; in the English
        // folder, E in the US release, U in the European one
        None => named(if program_id == exalt_mods::EUR { "ui/title_U.ctpk.lz" } else { "ui/title_E.ctpk.lz" }, "titleUpper").and_then(|(p, by)| p.crop(SCREEN.0 * by, SCREEN.1 * by).trim()),
    };
    let logo = logo.map(|mut logo| {
        while logo.width > LOGO_MAX || logo.height > LOGO_MAX { logo = logo.shrink(2); }
        logo
    });
    Ok((backdrop, logo))
}

/// How far the backdrop is blurred, in pixels of its half-size copy (200x120 for a top screen picture).
pub const BLUR_RADIUS: usize = 4;

#[cfg(target_os = "android")]
mod jni_bridge {
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;
    use std::path::{Path, PathBuf};

    fn write(path: &Path, bytes: &[u8]) -> Result<(), String> {
        let part = path.with_extension("part");
        std::fs::write(&part, bytes).map_err(|e| format!("{}: {e}", part.display()))?;
        std::fs::rename(&part, path).map_err(|e| format!("{}: {e}", path.display()))
    }

    /// Writes the backdrop, blurred, to `backdrop` and the logo to `logo` (each removed when the game has
    /// none the picker can use), and the game's own details to `info`: its HOME Menu name and publisher,
    /// product code and title ID, a `key=value` line each. With a texture pack (`textures`, a folder as the
    /// game reads it), what the pack draws in their place goes to `hd_backdrop` and `hd_logo` (each removed
    /// when the pack has no picture for it). An error only when the game file can't be read.
    fn extract(rom: &Path, [backdrop, logo, info]: [&Path; 3], textures: Option<&Path>, [hd_backdrop, hd_logo]: [&Path; 2]) -> Result<(), String> {
        let title = zakuro_fs::Title::load(rom).map_err(|e| format!("The game file can't be read: {e}"))?;
        let smdh = title.exefs_file("icon").and_then(zakuro_fs::smdh::Smdh::parse);
        let clean = |s: &str| s.replace(['\n', '\r', '='], " ").trim().to_owned();
        let details = format!(
            "name={}\npublisher={}\nproduct={}\ntitle={:016X}\n",
            smdh.as_ref().map(|s| clean(&s.name)).unwrap_or_default(),
            smdh.as_ref().map(|s| clean(&s.publisher)).unwrap_or_default(),
            clean(title.ncch.product_code.trim_end_matches('\0')),
            title.program_id()
        );
        write(info, details.as_bytes())?;
        let romfs = title.romfs.as_ref().ok_or("the game has no RomFS")?;
        let read_file = |name: &str| {
            let file = romfs.lookup(name).ok()?;
            exalt_mods::lz::unpack(title.read_romfs(&file, 0, file.data_size as usize)?).ok()
        };
        let (picture, wordmark) = super::read(title.program_id(), &read_file, &super::Look::Own)?;
        let pack = textures.and_then(zakuro_gpu::pack::Pack::open);
        let (hd_picture, hd_wordmark) = match &pack {
            Some(pack) => super::read(title.program_id(), &read_file, &super::Look::Pack(pack))?,
            None => (None, None),
        };
        let blur = |p: Option<super::Picture>| p.map(|p| p.blurred(super::BLUR_RADIUS));
        for (path, found, hd) in [(backdrop, blur(picture), false), (logo, wordmark, false), (hd_backdrop, blur(hd_picture), true), (hd_logo, hd_wordmark, true)] {
            match found {
                Some(p) => write(path, &p.bytes())?,
                None => {
                    // a pack without a picture for it is usual: the picker shows the game's own
                    if !hd { log::warn!("EmblemDS: {} has no {} the picker can use", rom.display(), path.display()); }
                    let _ = std::fs::remove_file(path);
                }
            }
        }
        Ok(())
    }

    /// Null when the game was read (each picture written when the game has it), else what went wrong.
    #[no_mangle]
    pub extern "system" fn Java_io_github_zakuro_android_Backdrop_nativeExtract<'a>(mut env: JNIEnv<'a>, _: JClass<'a>, rom: JString<'a>, backdrop: JString<'a>, logo: JString<'a>, info: JString<'a>, textures: JString<'a>, hd_backdrop: JString<'a>, hd_logo: JString<'a>) -> jstring {
        // the picker's process starts no game: its log goes to logcat from here on
        crate::platform::init_log();
        let text = |env: &mut JNIEnv<'a>, s: &JString<'a>| env.get_string(s).map(String::from).unwrap_or_default();
        let [rom, backdrop, logo, info, textures, hd_backdrop, hd_logo] =
            [&rom, &backdrop, &logo, &info, &textures, &hd_backdrop, &hd_logo].map(|s| PathBuf::from(text(&mut env, s)));
        // no texture pack: an empty path
        let textures = (!textures.as_os_str().is_empty()).then_some(textures.as_path());
        let result = std::panic::catch_unwind(|| extract(&rom, [&backdrop, &logo, &info], textures, [&hd_backdrop, &hd_logo])).unwrap_or_else(|_| Err("Reading the game's backdrop failed unexpectedly.".to_owned()));
        match result {
            Ok(()) => std::ptr::null_mut(),
            Err(error) => env.new_string(error).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// An 8x8 RGBA8 texture in a CTPK whose texels are all `rgba`, named "tex.tga".
    fn ctpk(rgba: [u8; 4]) -> Vec<u8> {
        let mut c = vec![0u8; 0x80];
        c[..4].copy_from_slice(b"CTPK");
        c[6] = 1;
        c[8..12].copy_from_slice(&0x80u32.to_le_bytes());
        c[0x20..0x24].copy_from_slice(&0x60u32.to_le_bytes());
        c[0x24..0x28].copy_from_slice(&256u32.to_le_bytes());
        c[0x30..0x32].copy_from_slice(&8u16.to_le_bytes());
        c[0x32..0x34].copy_from_slice(&8u16.to_le_bytes());
        c[0x60..0x67].copy_from_slice(b"tex.tga");
        for _ in 0..64 { c.extend_from_slice(&[rgba[3], rgba[2], rgba[1], rgba[0]]); } // stored A, B, G, R
        c
    }

    #[test]
    fn a_ctpk_texture_is_found_by_name() {
        let file = ctpk([10, 20, 30, 255]);
        let picture = find(&file, "tex").unwrap();
        assert_eq!((picture.width, picture.height), (8, 8));
        assert_eq!(&picture.rgba[..4], &[10, 20, 30, 255]);
        assert!(find(&file, "other").is_none());
        assert!(ctpk_textures(b"CTPK").is_empty());
    }

    /// A version 0x22 BCH with one 8x8 RGBA8 texture in its extended data, set up by three commands whose
    /// address word the relocation table sends there.
    fn bch() -> Vec<u8> {
        let mut b = vec![0u8; 0x200];
        b[..4].copy_from_slice(b"BCH\0");
        b[4] = 0x22;
        let (commands, extended, relocation) = (0x80u32, 0x100u32, 0x1F0u32);
        b[0x10..0x14].copy_from_slice(&commands.to_le_bytes());
        b[0x14..0x18].copy_from_slice(&extended.to_le_bytes());
        b[0x18..0x1C].copy_from_slice(&extended.to_le_bytes());
        b[0x1C..0x20].copy_from_slice(&relocation.to_le_bytes());
        b[0x28..0x2C].copy_from_slice(&24u32.to_le_bytes()); // three commands
        b[0x30..0x34].copy_from_slice(&256u32.to_le_bytes());
        b[0x34..0x38].copy_from_slice(&4u32.to_le_bytes());
        for (n, (register, value)) in [(0x82u32, 8u32 << 16 | 8), (0x85, 0), (0x8E, 0)].into_iter().enumerate() {
            let at = commands as usize + n * 8;
            b[at..at + 4].copy_from_slice(&value.to_le_bytes());
            b[at + 4..at + 8].copy_from_slice(&(0x000F_0000 | register).to_le_bytes());
        }
        // the address word is the second command's parameter, 8 bytes into the commands
        b[0x1F0..0x1F4].copy_from_slice(&(RELOCATE_TO_EXTENDED << 25 | 8 >> 2).to_le_bytes());
        b[0x100..0x104].copy_from_slice(&[255, 3, 2, 1]);
        b
    }

    #[test]
    fn a_bch_texture_is_found_through_its_commands() {
        let file = bch();
        let textures = bch_textures(&file);
        assert_eq!(textures.len(), 1);
        assert_eq!((textures[0].name.as_str(), textures[0].width, textures[0].format), ("0", 8, 0));
        assert_eq!(&find(&file, "0").unwrap().rgba[..4], &[1, 2, 3, 255]);
        // without the relocation entry the address can't be placed, and the texture isn't guessed at
        let mut unplaced = file.clone();
        unplaced[0x1F0..0x1F4].copy_from_slice(&0u32.to_le_bytes());
        assert!(bch_textures(&unplaced).is_empty());
        let mut short = file;
        short.truncate(0x140);
        assert!(bch_textures(&short).is_empty());
    }

    /// `inner` as the one file of a Fates ARC named "model.bch", laid out as Tlp_Title_AB.arc is.
    fn arc(inner: &[u8]) -> Vec<u8> {
        let mut a = vec![0u8; 0x80];
        a.extend_from_slice(inner);
        let count = a.len() - 0x20;
        a.extend_from_slice(&1u32.to_le_bytes()); // Count
        let info = a.len() - 0x20;
        let names = [&b"Count\0"[..], b"Info\0", b"model.bch\0"];
        // Info: name (filled in below), index, size, start from 0x80
        let name_field = a.len();
        a.extend_from_slice(&[0; 4]);
        a.extend_from_slice(&0u32.to_le_bytes());
        a.extend_from_slice(&(inner.len() as u32).to_le_bytes());
        a.extend_from_slice(&0u32.to_le_bytes());
        let data = a.len() - 0x20;
        a.extend_from_slice(&(name_field as u32 - 0x20).to_le_bytes()); // one pointer: the name field
        let mut name_at = 0u32;
        for (target, name) in [(count, names[0]), (info, names[1])] {
            a.extend_from_slice(&(target as u32).to_le_bytes());
            a.extend_from_slice(&name_at.to_le_bytes());
            name_at += name.len() as u32;
        }
        let file_name = a.len() + names[0].len() + names[1].len() - 0x20;
        a[name_field..name_field + 4].copy_from_slice(&(file_name as u32).to_le_bytes());
        for name in names { a.extend_from_slice(name); }
        let len = a.len() as u32;
        a[0..4].copy_from_slice(&len.to_le_bytes());
        a[4..8].copy_from_slice(&(data as u32).to_le_bytes());
        a[8..12].copy_from_slice(&1u32.to_le_bytes());
        a[12..16].copy_from_slice(&2u32.to_le_bytes());
        a
    }

    #[test]
    fn an_arcs_bch_textures_are_found() {
        let inner = bch();
        let file = arc(&inner);
        let files = arc_files(&file);
        assert_eq!(files.len(), 1);
        assert_eq!((files[0].0.as_str(), files[0].1), ("model.bch", &inner[..]));
        assert_eq!(&find(&file, "0").unwrap().rgba[..4], &[1, 2, 3, 255]);
        // a size that isn't the file's, or a file running past the end, gives nothing
        let mut wrong = file.clone();
        wrong[0] ^= 1;
        assert!(arc_files(&wrong).is_empty());
        let mut long = file;
        let record = 0x80 + inner.len() + 4;
        long[record + 8..record + 12].copy_from_slice(&0x10_0000u32.to_le_bytes());
        assert!(arc_files(&long).is_empty());
    }

    #[test]
    fn crop_trim_and_blur() {
        let mut p = Picture { width: 4, height: 2, rgba: vec![0; 32] };
        p.rgba[(1 * 4 + 2) * 4..][..4].copy_from_slice(&[9, 9, 9, 200]);
        let t = p.trim().unwrap();
        assert_eq!((t.width, t.height, &t.rgba[..]), (1, 1, &[9u8, 9, 9, 200][..]));
        assert_eq!(p.crop(2, 1).rgba.len(), 8);
        // a flat picture stays flat when blurred, at half its size
        let flat = Picture { width: 16, height: 8, rgba: [40u8, 80, 120, 255].repeat(128) };
        let blurred = flat.blurred(3);
        assert_eq!((blurred.width, blurred.height), (8, 4));
        assert!(blurred.rgba.chunks(4).all(|p| p == [40, 80, 120, 255]));
    }

    #[test]
    fn a_texture_packs_picture_takes_the_textures_place() {
        let file = ctpk([10, 20, 30, 255]);
        let textures = ctpk_textures(&file);
        let t = &textures[0];
        let dir = std::env::temp_dir().join(format!("emblem-pack-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        // a picture twice the texture's size, named for it as Citra dumps them
        let hash = zakuro_gpu::pack::hash(zakuro_gpu::pack::Hashing::Rows, t.data, zakuro_gpu::texture::TextureFormat::Rgba8, 8, 8, &mut Vec::new()).unwrap();
        let mut texels = [200u8, 100, 50, 255].repeat(256);
        texels[..4].copy_from_slice(&[0, 0, 0, 0]);
        let png = std::fs::File::create(dir.join(format!("tex1_8x8_{hash:016X}_0.png"))).unwrap();
        let mut encoder = png::Encoder::new(png, 16, 16);
        encoder.set_color(png::ColorType::Rgba);
        encoder.write_header().unwrap().write_image_data(&texels).unwrap();
        let pack = zakuro_gpu::pack::Pack::open(&dir).unwrap();
        let (hd, by) = shown(t, &Look::Pack(&pack)).unwrap();
        assert_eq!((hd.width, hd.height, by), (16, 16, 2));
        assert_eq!(&hd.rgba[4..8], &[200, 100, 50, 255]);
        // shrunk back, the clear pixel lowers the alpha but doesn't darken the colour
        let small = hd.shrink(2);
        assert_eq!((small.width, small.height), (8, 8));
        assert_eq!(&small.rgba[..4], &[200, 100, 50, 191]);
        // a texture the pack has no picture for: the game's own is used instead (by the caller)
        let other = ctpk([1, 2, 3, 255]);
        assert!(shown(&ctpk_textures(&other)[0], &Look::Pack(&pack)).is_none());
        let (own, by) = shown(&ctpk_textures(&other)[0], &Look::Own).unwrap();
        assert_eq!((own.width, by, &own.rgba[..4]), (8, 1, &[1u8, 2, 3, 255][..]));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// Reads the backdrop and logo of real dumps as setup does: EMBLEM_DUMPS=path;path, EMBLEM_OUT=folder
    /// (backdrop-N.bin, blurred-N.bin, logo-N.bin). With EMBLEM_PACKS=folder;folder (a texture pack for each
    /// dump, or empty), also what each pack draws in their place (hd-backdrop-N.bin, hd-logo-N.bin).
    #[test]
    #[ignore]
    fn real_dumps() {
        let (Ok(roms), Ok(out)) = (std::env::var("EMBLEM_DUMPS"), std::env::var("EMBLEM_OUT")) else { return };
        for (n, rom) in roms.split(';').enumerate() {
            let title = zakuro_fs::Title::load(std::path::Path::new(rom)).unwrap();
            let romfs = title.romfs.as_ref().unwrap();
            let read_file = |name: &str| {
                let file = romfs.lookup(name).ok()?;
                exalt_mods::lz::unpack(title.read_romfs(&file, 0, file.data_size as usize)?).ok()
            };
            let (backdrop, logo) = read(title.program_id(), &read_file, &Look::Own).unwrap();
            let (backdrop, logo) = (backdrop.expect("a backdrop"), logo.expect("a logo"));
            eprintln!("{rom}: backdrop {}x{}, logo {}x{}", backdrop.width, backdrop.height, logo.width, logo.height);
            std::fs::write(format!("{out}/backdrop-{n}.bin"), backdrop.bytes()).unwrap();
            std::fs::write(format!("{out}/blurred-{n}.bin"), backdrop.blurred(BLUR_RADIUS).bytes()).unwrap();
            std::fs::write(format!("{out}/logo-{n}.bin"), logo.bytes()).unwrap();
            let packs = std::env::var("EMBLEM_PACKS").unwrap_or_default();
            let Some(pack) = packs.split(';').nth(n).filter(|p| !p.is_empty()) else { continue };
            let pack = zakuro_gpu::pack::Pack::open(std::path::Path::new(pack)).expect("a texture pack");
            let (backdrop, logo) = read(title.program_id(), &read_file, &Look::Pack(&pack)).unwrap();
            for (name, found) in [("hd-backdrop", backdrop), ("hd-logo", logo)] {
                eprintln!("{rom}: {name} {:?}", found.as_ref().map(|p| (p.width, p.height)));
                if let Some(p) = found { std::fs::write(format!("{out}/{name}-{n}.bin"), p.bytes()).unwrap(); }
            }
        }
    }

    /// Lists every texture of a real dump's RomFS (CTPK, BCH and ARC files, LZ-packed or not) that a texture pack
    /// has a picture for, to find which of the game's textures a pack replaces: EMBLEM_DUMPS=path;path,
    /// EMBLEM_PACKS=folder;folder (one per dump), EMBLEM_OUT=folder (matches-N.txt: file, texture, size, format, picture).
    #[test]
    #[ignore]
    fn real_pack_matches() {
        let (Ok(roms), Ok(packs), Ok(out)) = (std::env::var("EMBLEM_DUMPS"), std::env::var("EMBLEM_PACKS"), std::env::var("EMBLEM_OUT")) else { return };
        for (n, (rom, pack)) in roms.split(';').zip(packs.split(';')).enumerate() {
            let title = zakuro_fs::Title::load(std::path::Path::new(rom)).unwrap();
            let romfs = title.romfs.as_ref().unwrap();
            let pack = zakuro_gpu::pack::Pack::open(std::path::Path::new(pack)).expect("a texture pack");
            let mut lines = Vec::new();
            let mut dirs = vec![(String::new(), romfs.root().unwrap())];
            while let Some((path, dir)) = dirs.pop() {
                for (_, sub) in romfs.subdirs(&dir) { dirs.push((format!("{path}{}/", sub.name), sub)); }
                for (_, file) in romfs.files(&dir) {
                    let Some(raw) = title.read_romfs(&file, 0, file.data_size as usize) else { continue };
                    let bytes = exalt_mods::lz::unpack(raw).unwrap_or_else(|_| raw.to_vec());
                    for t in textures(&bytes) {
                        let format = zakuro_gpu::texture::TextureFormat::from_raw(t.format);
                        if let Some(m) = pack.find(t.data, format, t.width, t.height, &mut Vec::new()) {
                            lines.push(format!("{path}{}\t{}\t{}x{}\tf{}\t{:016X}", file.name, t.name, t.width, t.height, t.format, m.hash()));
                        }
                    }
                }
            }
            eprintln!("{rom}: {} textures with a picture", lines.len());
            std::fs::write(format!("{out}/matches-{n}.txt"), lines.join("\n")).unwrap();
        }
    }

    /// Writes every texture of real files for a look: EMBLEM_TEX=path;path (unpacked CTPK or BCH files),
    /// EMBLEM_OUT=folder. Each is <file's index>-<texture's index>-<w>x<h>-f<format>.bin.
    #[test]
    #[ignore]
    fn real_textures() {
        let (Ok(files), Ok(out)) = (std::env::var("EMBLEM_TEX"), std::env::var("EMBLEM_OUT")) else { return };
        for (n, path) in files.split(';').enumerate() {
            let bytes = std::fs::read(path).unwrap();
            let textures = if bytes.starts_with(b"CTPK") { ctpk_textures(&bytes) } else { bch_textures(&bytes) };
            for (i, t) in textures.iter().enumerate() {
                eprintln!("{path}: {i} {} {}x{} format {}", t.name, t.width, t.height, t.format);
                let Some(rgba) = crate::cart_art::decode(t) else { continue };
                std::fs::write(format!("{out}/{n}-{i}-{}x{}-f{}.bin", t.width, t.height, t.format), crate::cart_art::picture(t.width, t.height, &rgba)).unwrap();
            }
        }
    }
}

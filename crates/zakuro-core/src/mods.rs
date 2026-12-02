//! mods, kept in the data directory's mods folder under the title's id, laid
//! out the way Luma3DS and Citra take them.

use std::path::{Path, PathBuf};

use zakuro_common::memory_map::PAGE_SIZE;
use zakuro_fs::ncch::ExHeader;
use zakuro_fs::{lz77, patch, FsError, Title};

/// the folder a title's mods go in.
pub fn dir(data_dir: &Path, program_id: u64) -> PathBuf {
    let mods = data_dir.join("mods");
    let upper = mods.join(format!("{program_id:016X}"));
    let lower = mods.join(format!("{program_id:016x}"));
    if !upper.exists() && lower.exists() { lower } else { upper }
}

/// the folder of a title's texture pack, in its mods folder, laid out as in
/// Citra's load/textures/<title id>.
pub fn textures(data_dir: &Path, program_id: u64) -> PathBuf {
    dir(data_dir, program_id).join("textures")
}

/// the files that change a title's code, each in the mod's folder or in its
/// exefs folder.
const CODE: [&str; 3] = ["code.bin", "code.ips", "code.bps"];

/// the folder, in a title's mods folder, of IPS patches that each change the
/// code, applied in the order of their names after code.ips. the 3DSFE mod
/// loader keeps a mod's patches there, and ExaltDS stages its mod layers'
/// patches there as `<layer number>-<layer>-<patch>.ips`.
const IPS_DIR: &str = "ips";

/// the extended header a mod gives in place of the title's, in its folder,
/// which a mod that makes the code longer needs.
const EXHEADER: &str = "exheader.bin";

/// whether the title's mods folder holds a mod.
pub fn present(data_dir: &Path, program_id: u64) -> bool {
    let dir = dir(data_dir, program_id);
    let files = ["romfs", "romfs_ext"].iter().any(|part| std::fs::read_dir(dir.join(part)).is_ok_and(|mut entries| entries.next().is_some()));
    files || CODE.iter().any(|name| find(&dir, name).is_some()) || !ips_patches(&dir).is_empty() || dir.join(EXHEADER).is_file()
}

/// the .ips files in the title's ips folder, in the order they apply.
fn ips_patches(dir: &Path) -> Vec<PathBuf> {
    let Ok(entries) = std::fs::read_dir(dir.join(IPS_DIR)) else { return Vec::new() };
    let mut patches: Vec<PathBuf> = entries
        .filter_map(|entry| entry.ok().map(|entry| entry.path()))
        .filter(|path| path.is_file() && path.extension().is_some_and(|extension| extension.eq_ignore_ascii_case("ips")))
        .collect();
    patches.sort_by_key(|path| path.file_name().map(|name| name.to_ascii_lowercase()));
    patches
}

/// the exheader.bin of the title's mods, the 0x400 bytes that describe the
/// program and what they say, when it looks like the title's, its code
/// starting where the title's does, as an exheader still encrypted would
/// not. the code in the ExeFS is the game's own, so whether it is
/// compressed stays as the game's exheader says.
pub fn exheader(title: &Title, data_dir: &Path) -> Option<(Vec<u8>, ExHeader)> {
    let path = dir(data_dir, title.program_id()).join(EXHEADER);
    let mut bytes = std::fs::read(&path).ok()?;
    let Some(described) = bytes.get(..ExHeader::HASHED_SIZE) else {
        log::warn!("mods: {} is {} bytes, an exheader has {}", path.display(), bytes.len(), ExHeader::HASHED_SIZE);
        return None;
    };
    match ExHeader::parse(described) {
        Ok(mut exheader) if exheader.text.address == title.exheader.text.address => {
            exheader.compress_code = title.exheader.compress_code;
            bytes.truncate(ExHeader::HASHED_SIZE);
            bytes[0x0D] = bytes[0x0D] & !1 | title.exheader.compress_code as u8;
            Some((bytes, exheader))
        }
        Ok(_) => {
            log::warn!("mods: {} is not this game's exheader, or is still encrypted, it is left out", path.display());
            None
        }
        Err(error) => {
            log::warn!("mods: {}: {error}", path.display());
            None
        }
    }
}

fn find(dir: &Path, name: &str) -> Option<PathBuf> {
    [dir.join("exefs").join(name), dir.join(name)].into_iter().find(|path| path.is_file())
}

/// a patch format, applying a patch to data.
type Patch = fn(&[u8], &[u8]) -> Result<Vec<u8>, FsError>;

/// the title's code with its mods' changes to it, a code.bin in its place,
/// then a code.ips or code.bps patch over it, then the patches in the ips folder, and whether there were any.
pub fn code(title: &Title, data_dir: Option<&Path>) -> Result<(Vec<u8>, bool), FsError> {
    let original = title.code()?;
    let Some(data_dir) = data_dir else {
        return Ok((original, false));
    };
    let mut code = original.clone();
    let dir = dir(data_dir, title.program_id());
    if let Some(path) = find(&dir, "code.bin") {
        match std::fs::read(&path) {
            Ok(bytes) => {
                code = decompressed(bytes, title);
                log::info!("mods: the game's code is {}", path.display());
            }
            Err(error) => log::warn!("mods: {}: {error}", path.display()),
        }
    }
    let patches: [(&str, Patch); 2] = [("code.ips", patch::ips), ("code.bps", patch::bps)];
    for (name, apply) in patches {
        let Some(path) = find(&dir, name) else { continue };
        match std::fs::read(&path).map_err(FsError::from).and_then(|patch| apply(&patch, &code)) {
            Ok(patched) => {
                code = patched;
                log::info!("mods: {} patched the game's code", path.display());
            }
            Err(error) => log::warn!("mods: {}: {error}", path.display()),
        }
    }
    for path in ips_patches(&dir) {
        match std::fs::read(&path).map_err(FsError::from).and_then(|patch| patch::ips(&patch, &code)) {
            Ok(patched) => {
                code = patched;
                log::info!("mods: {} patched the game's code", path.display());
            }
            Err(error) => log::warn!("mods: {}: {error}", path.display()),
        }
    }
    let modded = code != original;
    Ok((code, modded))
}

/// a code.bin as the game runs it. most are kept decompressed, one that is
/// too short for the segments the exheader describes is still compressed.
fn decompressed(bytes: Vec<u8>, title: &Title) -> Vec<u8> {
    let exheader = &title.exheader;
    let needed = (exheader.text.num_pages + exheader.rodata.num_pages) * PAGE_SIZE + exheader.data.size;
    if bytes.len() >= needed as usize {
        return bytes;
    }
    lz77::decompress(&bytes).unwrap_or(bytes)
}

/// lays the title's mods over it, saying in the log what they changed.
pub fn lay(title: &mut Title, data_dir: Option<&Path>) {
    let Some(data_dir) = data_dir else {
        return;
    };
    let dir = dir(data_dir, title.program_id());
    if !dir.is_dir() {
        return;
    }
    if let Some((_, exheader)) = exheader(title, data_dir) {
        log::info!("mods: the game's exheader is {}", dir.join(EXHEADER).display());
        title.exheader = exheader;
    }
    match title.lay_mods(&dir) {
        Ok(Some(changes)) => log::info!(
            "mods from {}: {} files replaced, {} added, {} patched, {} removed",
            dir.display(),
            changes.replaced,
            changes.added,
            changes.patched,
            changes.removed
        ),
        Ok(None) => log::info!("mods: {} changes nothing in the game's files", dir.display()),
        Err(error) => log::warn!("mods: {} can't be laid over the game: {error}", dir.display()),
    }
    // and over the update's files, which a game reads besides its own
    if let Some(update) = title.update_mut() {
        match update.title.lay_mods(&dir) {
            Ok(Some(changes)) => log::info!(
                "mods over the update's files: {} replaced, {} added, {} patched, {} removed",
                changes.replaced,
                changes.added,
                changes.patched,
                changes.removed
            ),
            Ok(None) => {}
            Err(error) => log::warn!("mods: {} can't be laid over the update: {error}", dir.display()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use zakuro_fs::testing::{ncch, write};

    const GAME: u64 = 0x0004_0000_00AB_CD01;

    /// an IPS patch that writes bytes at offset.
    fn ips(offset: u32, bytes: &[u8]) -> Vec<u8> {
        let mut out = b"PATCH".to_vec();
        out.extend_from_slice(&offset.to_be_bytes()[1..]);
        out.extend_from_slice(&(bytes.len() as u16).to_be_bytes());
        out.extend_from_slice(bytes);
        out.extend_from_slice(b"EOF");
        out
    }

    fn title(test: &str) -> Title {
        let path = write(test, "game.cxi", &ncch(GAME, Some(&[0u8; 16]), &[]));
        Title::load(&path).unwrap()
    }

    fn mods(test: &str) -> (PathBuf, PathBuf) {
        let data = std::env::temp_dir().join(format!("zakuro-mods-{}-{test}", std::process::id()));
        let _ = std::fs::remove_dir_all(&data);
        let dir = dir(&data, GAME);
        std::fs::create_dir_all(dir.join(IPS_DIR)).unwrap();
        (data, dir)
    }

    #[test]
    fn ips_folder_patches_apply_in_name_order_after_code_ips() {
        let (data, dir) = mods("order");
        let title = title("order");
        // the later name wins where two patches write the same byte; code.ips goes before them all
        std::fs::write(dir.join("code.ips"), ips(0, &[9, 9, 9])).unwrap();
        std::fs::write(dir.join(IPS_DIR).join("10-b.IPS"), ips(1, &[2])).unwrap();
        std::fs::write(dir.join(IPS_DIR).join("02-a.ips"), ips(1, &[1, 1])).unwrap();
        std::fs::write(dir.join(IPS_DIR).join("notes.txt"), b"not a patch").unwrap();
        let (code, modded) = code(&title, Some(&data)).unwrap();
        assert!(modded);
        assert_eq!(&code[..4], &[9, 2, 1, 0]);
        assert!(present(&data, GAME));
        let _ = std::fs::remove_dir_all(data);
    }

    #[test]
    fn a_broken_ips_patch_is_skipped_and_the_others_still_apply() {
        let (data, dir) = mods("broken");
        let title = title("broken");
        std::fs::write(dir.join(IPS_DIR).join("1-bad.ips"), b"nope").unwrap();
        std::fs::write(dir.join(IPS_DIR).join("2-good.ips"), ips(3, &[7])).unwrap();
        let (code, modded) = code(&title, Some(&data)).unwrap();
        assert!(modded);
        assert_eq!(code[3], 7);
        let _ = std::fs::remove_dir_all(data);
    }

    #[test]
    fn an_empty_ips_folder_is_no_mod() {
        let (data, _) = mods("empty");
        assert!(!present(&data, GAME));
        let _ = std::fs::remove_dir_all(data);
    }
}

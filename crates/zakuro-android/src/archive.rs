//! Opening a mod's 7z archive into a folder of its own, for ExaltDS's mod import (SevenZip.java).
//! The archive is untrusted: names are checked so nothing lands outside the folder, links are
//! refused, and the total size and the number of files are bounded as they are written (the sizes
//! an archive declares are not believed).

use std::io::Write;
use std::path::{Component, Path, PathBuf};

use sevenz_rust2::{ArchiveReader, Error, Password};

/// the attribute 7-Zip sets for a Unix mode kept in the high 16 bits
const UNIX_EXTENSION: u32 = 0x8000;
const WINDOWS_REPARSE_POINT: u32 = 0x400;
const UNIX_TYPE_MASK: u32 = 0o170000;
const UNIX_SYMLINK: u32 = 0o120000;
const UNIX_REGULAR: u32 = 0o100000;
/// the most folders a name may nest, as ImportPlan.MAX_DEPTH allows the import that reads the folder
const MAX_DEPTH: usize = 64;

fn refuse(text: String) -> Error {
    std::io::Error::other(text).into()
}

/// where a file of the archive goes below folder, or why it can't.
fn target(folder: &Path, name: &str) -> Result<PathBuf, String> {
    let mut path = folder.to_path_buf();
    let mut depth = 0;
    // 7z paths use '/'; a '\' is taken as a separator too, as Windows tools write them
    for part in name.split(['/', '\\']) {
        if part.is_empty() || part == "." {
            continue;
        }
        depth += 1;
        if depth > MAX_DEPTH + 1 {
            return Err(format!("The archive's folders nest more than {MAX_DEPTH} deep: {name}"));
        }
        let component = Path::new(part);
        let plain = component.components().count() == 1 && matches!(component.components().next(), Some(Component::Normal(_)));
        if !plain || part.contains(['\0', ':']) {
            return Err(format!("The archive has a file name that is not allowed: {name}"));
        }
        path.push(part);
    }
    if path == folder {
        return Err(format!("The archive has an empty file name: {name}"));
    }
    Ok(path)
}

/// the kind of file an entry's attributes say it is: Ok when it is a plain file or folder.
fn plain(name: &str, attributes: u32) -> Result<(), String> {
    let mode = attributes >> 16;
    let link = attributes & WINDOWS_REPARSE_POINT != 0
        || (attributes & UNIX_EXTENSION != 0 && mode & UNIX_TYPE_MASK == UNIX_SYMLINK);
    let other = attributes & UNIX_EXTENSION != 0 && !matches!(mode & UNIX_TYPE_MASK, 0 | UNIX_REGULAR | 0o040000);
    if link || other {
        return Err(format!("The archive has a link or special file, which is not imported: {name}"));
    }
    Ok(())
}

/// how many of dir and the folders above it, up to folder, don't exist yet: those making dir would create.
fn missing_folders(folder: &Path, dir: &Path) -> usize {
    dir.ancestors().take_while(|at| *at != folder && !at.exists()).count()
}

/// unpacks the 7z archive into folder (which exists), at most max_bytes of files and max_files
/// files and folders.
pub fn extract(archive: &Path, folder: &Path, max_bytes: u64, max_files: usize) -> Result<(), String> {
    let mut reader = ArchiveReader::open(archive, Password::empty()).map_err(|e| format!("This 7z archive can't be read: {e}"))?;
    let (mut entries, mut written) = (0usize, 0u64);
    reader
        .for_each_entries(|entry, data| {
            if entry.is_anti_item() {
                return Ok(true);
            }
            plain(entry.name(), entry.windows_attributes()).map_err(refuse)?;
            let path = target(folder, entry.name()).map_err(refuse)?;
            // folders count too, those a name only implies included, before any is made: an archive of
            // empty or deeply nested folders is bounded like one of files
            entries += 1 + path.parent().map_or(0, |parent| missing_folders(folder, parent));
            if entries > max_files {
                return Err(refuse(format!("The archive has more than {max_files} files and folders.")));
            }
            if entry.is_directory() {
                std::fs::create_dir_all(&path)?;
                return Ok(true);
            }
            if let Some(parent) = path.parent() {
                std::fs::create_dir_all(parent)?;
            }
            let mut out = std::fs::File::create(&path)?;
            let mut buffer = vec![0u8; 1 << 16];
            loop {
                let n = data.read(&mut buffer)?;
                if n == 0 {
                    break;
                }
                written += n as u64;
                if written > max_bytes {
                    return Err(refuse(format!("The archive unpacks to more than {} MB.", max_bytes >> 20)));
                }
                out.write_all(&buffer[..n])?;
            }
            Ok(true)
        })
        .map_err(|e| e.to_string())
}

#[cfg(target_os = "android")]
mod jni_bridge {
    use jni::objects::{JClass, JString};
    use jni::sys::{jint, jlong, jstring};
    use jni::JNIEnv;
    use std::path::PathBuf;

    /// Null when the archive was unpacked, else what went wrong.
    #[no_mangle]
    pub extern "system" fn Java_io_github_zakuro_android_SevenZip_nativeExtract<'a>(
        mut env: JNIEnv<'a>,
        _: JClass<'a>,
        archive: JString<'a>,
        folder: JString<'a>,
        max_bytes: jlong,
        max_files: jint,
    ) -> jstring {
        let text = |env: &mut JNIEnv<'a>, s: &JString<'a>| env.get_string(s).map(String::from).unwrap_or_default();
        let (archive, folder) = (PathBuf::from(text(&mut env, &archive)), PathBuf::from(text(&mut env, &folder)));
        let result = std::panic::catch_unwind(|| super::extract(&archive, &folder, max_bytes.max(0) as u64, max_files.max(0) as usize))
            .unwrap_or_else(|_| Err("Unpacking the archive failed unexpectedly.".to_owned()));
        match result {
            Ok(()) => std::ptr::null_mut(),
            Err(error) => env.new_string(error).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_stay_below_the_folder() {
        let folder = Path::new("/out");
        assert_eq!(target(folder, "a/b.txt").unwrap(), Path::new("/out/a/b.txt"));
        assert_eq!(target(folder, "a\\b.txt").unwrap(), Path::new("/out/a/b.txt"));
        assert_eq!(target(folder, "./a//b").unwrap(), Path::new("/out/a/b"));
        // a leading slash is no way out of the folder: the name is taken as relative
        assert_eq!(target(folder, "/etc/passwd").unwrap(), Path::new("/out/etc/passwd"));
        for bad in ["../x", "a/../../x", "C:/x", "a/b:c", "a/..\\x", "", "/", "a/\0"] {
            assert!(target(folder, bad).is_err(), "{bad:?} was allowed");
        }
        // a file in MAX_DEPTH nested folders is as deep as a name may go
        let deep = |folders: usize| format!("{}f", "d/".repeat(folders));
        assert!(target(folder, &deep(MAX_DEPTH)).is_ok());
        assert!(target(folder, &deep(MAX_DEPTH + 1)).unwrap_err().contains("nest more than"));
    }

    #[test]
    fn implied_folders_are_counted() {
        let folder = std::env::temp_dir().join(format!("zakuro-7z-count-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&folder);
        std::fs::create_dir_all(folder.join("a")).unwrap();
        assert_eq!(missing_folders(&folder, &folder), 0);
        assert_eq!(missing_folders(&folder, &folder.join("a")), 0);
        assert_eq!(missing_folders(&folder, &folder.join("a/b/c")), 2);
        assert_eq!(missing_folders(&folder, &folder.join("x/y/z")), 3);
        std::fs::remove_dir_all(&folder).unwrap();
    }

    #[test]
    fn links_and_special_files_are_refused() {
        assert!(plain("a", 0x20).is_ok());
        assert!(plain("a", UNIX_EXTENSION | (UNIX_REGULAR | 0o644) << 16).is_ok());
        assert!(plain("a", UNIX_EXTENSION | (UNIX_SYMLINK | 0o777) << 16).is_err());
        assert!(plain("a", WINDOWS_REPARSE_POINT).is_err());
        assert!(plain("a", UNIX_EXTENSION | (0o060000 | 0o644) << 16).is_err());
    }

    #[test]
    fn real_archives_unpack_and_a_bound_stops_a_bomb() {
        let mods = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../../mods/awakening_qol_patches_100.7z");
        if !mods.is_file() {
            return; // the player's mods are not in the repository
        }
        let folder = std::env::temp_dir().join(format!("zakuro-7z-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&folder);
        std::fs::create_dir_all(&folder).unwrap();
        extract(&mods, &folder, 1 << 30, 1000).unwrap();
        assert!(folder.join("mods/00040000000A0500/ips/voice_select.ips").is_file());
        assert!(extract(&mods, &folder, 1 << 30, 5).unwrap_err().contains("more than 5 files and folders"));
        assert!(extract(&mods, &folder, 1000, 1000).unwrap_err().contains("unpacks to more than"));
        std::fs::remove_dir_all(&folder).unwrap();
    }
}

//! Writes a title's game-code overrides (exalt_mods::overrides) to a folder, for building its code
//! off the device (Awakening-Port's tools/build-title-android.sh, `3dsrecomp build --overrides`).
//!
//! Usage: cargo run -p exalt-mods --example overrides -- <title ID, hex> <out dir>

fn main() -> Result<(), String> {
    let args: Vec<String> = std::env::args().collect();
    let [_, id, out] = args.as_slice() else { return Err("usage: overrides <title ID, hex> <out dir>".into()) };
    let id = u64::from_str_radix(id.trim_start_matches("0x"), 16).map_err(|e| format!("{id}: {e}"))?;
    let files = exalt_mods::overrides(id)?;
    if files.is_empty() {
        return Err(format!("{id:016X} has no overrides"));
    }
    std::fs::create_dir_all(out).map_err(|e| format!("{out}: {e}"))?;
    for (name, text) in files {
        let path = std::path::Path::new(out).join(name);
        std::fs::write(&path, text).map_err(|e| format!("{}: {e}", path.display()))?;
        println!("{}", path.display());
    }
    Ok(())
}

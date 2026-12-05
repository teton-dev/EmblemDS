//! ExaltDS's mod layers for Fire Emblem Awakening, built on the device from the player's own copy
//! of the game (nothing of the game is shipped): the feet mod's models and Naga's Tear (USA
//! and EUR). Each writes a layer folder, `<out>/romfs/...`, which ExaltDS links into the game's
//! mods folder.

pub mod feet;
pub mod lz;
pub mod naga;

/// Fire Emblem Awakening, USA and EUR
pub const USA: u64 = 0x0004_0000_000A_0500;
pub const EUR: u64 = 0x0004_0000_0009_F100;

/// Fire Emblem Echoes: Shadows of Valentia, USA (CTR-P-AJJE)
pub const ECHOES_USA: u64 = 0x0004_0000_001B_4000;

/// Fire Emblem Fates, USA: Special Edition (CTR-P-BFZE, all three paths on one card) and
/// Conquest (CTR-P-BFYE), both read from the player's dumps (2026-12-03).
pub const FATES_SPECIAL_USA: u64 = 0x0004_0000_0017_9800;
pub const FATES_CONQUEST_USA: u64 = 0x0004_0000_0017_9600;

/// ExaltDS's game-code overrides for Awakening, compiled into title.so with the game's own code
/// (3dsrecomp's overrides): Recall Fate in the battle map menu, the feet ground hook, and the
/// SpotPass bonuses on by default. Written at USA addresses; see `overrides` for EUR.
const AWAKENING_OVERRIDES: &[(&str, &str)] = &[
    ("recall_fate.c", include_str!("../overrides/recall_fate.c")),
    ("feet.c", include_str!("../overrides/feet.c")),
    ("bonus_box.c", include_str!("../overrides/bonus_box.c")),
];

/// Every USA address the overrides and Recall Fate (zakuro-android's recall.rs) use, with its EUR
/// address: `<USA> <EUR> <how>` per line, made by Awakening-Port's tools/relocate-eur.py --table
/// from both executables (code by matched instruction runs to the function's return, data by the
/// matched code's literal pools, vtables slot by slot).
const AWAKENING_EUR_ADDRESSES: &str = include_str!("awakening_eur.txt");

/// Whether a literal is an address of Awakening's executable (text, rodata, data and bss of both
/// releases), which must be mapped for EUR.
fn is_address(value: u32) -> bool {
    (0x0010_0000..0x0053_0000).contains(&value)
}

/// A USA address's place in another Awakening release: itself for USA, from the table for EUR,
/// None for an address the table doesn't have or a title that isn't Awakening.
pub fn awakening_address(program_id: u64, usa: u32) -> Option<u32> {
    match program_id {
        USA => Some(usa),
        EUR => AWAKENING_EUR_ADDRESSES
            .lines()
            .filter(|line| !line.starts_with('#'))
            .filter_map(|line| {
                let mut words = line.split_whitespace();
                Some((u32::from_str_radix(words.next()?, 16).ok()?, u32::from_str_radix(words.next()?, 16).ok()?))
            })
            .find(|&(from, _)| from == usa)
            .map(|(_, to)| to),
        _ => None,
    }
}

/// C source written at USA addresses, with every address literal (`0x` and 5 to 8 hex digits in
/// Awakening's range) replaced by its place in program_id's release, the same number of digits.
/// Fails on an address the table lacks, so nothing is built half moved.
fn relocate_source(program_id: u64, name: &str, text: &str) -> Result<String, String> {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find("0x") {
        out.push_str(&rest[..at + 2]);
        rest = &rest[at + 2..];
        let digits = rest.bytes().take_while(u8::is_ascii_hexdigit).count();
        let followed = rest.as_bytes().get(digits).is_some_and(|&b| b == b'_');
        let value = u32::from_str_radix(&rest[..digits.min(8)], 16).ok().filter(|_| (5..=8).contains(&digits) && !followed);
        match value.filter(|&v| is_address(v)) {
            Some(usa) => {
                let moved = awakening_address(program_id, usa)
                    .ok_or_else(|| format!("{name}: 0x{usa:08X} has no place in {program_id:016X} (exalt-mods src/awakening_eur.txt)"))?;
                out.push_str(&format!("{moved:0width$X}", width = digits));
            }
            None => out.push_str(&rest[..digits]),
        }
        rest = &rest[digits..];
    }
    out.push_str(rest);
    Ok(out)
}

/// The game-code overrides for a title, as (file name, C source). 3dsrecomp replaces functions by
/// address with no check of the title, so each release gets its own addresses (USA as written,
/// EUR mapped) and every other title none.
pub fn overrides(program_id: u64) -> Result<Vec<(&'static str, String)>, String> {
    match program_id {
        USA | EUR => AWAKENING_OVERRIDES.iter().map(|&(name, text)| Ok((name, relocate_source(program_id, name, text)?))).collect(),
        _ => Ok(Vec::new()),
    }
}

/// Whether the Awakening layers (the feet models, Naga's Tear) are made for this title.
pub fn awakening_layers(program_id: u64) -> bool {
    matches!(program_id, USA | EUR)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn awakening_usa_and_eur_get_the_overrides() {
        let usa = overrides(USA).unwrap();
        assert_eq!(usa.len(), 3);
        // USA's are the files as written
        for ((name, text), (file, original)) in usa.iter().zip(AWAKENING_OVERRIDES) {
            assert_eq!((name, text.as_str()), (file, *original));
        }
        assert_eq!(overrides(EUR).unwrap().len(), 3);
        assert!(overrides(ECHOES_USA).unwrap().is_empty());
        assert!(awakening_layers(USA) && awakening_layers(EUR));
        assert!(!awakening_layers(ECHOES_USA));
    }

    /// Any title that isn't Awakening (Fates among them) gets no overrides and no layers.
    #[test]
    fn a_title_without_an_entry_gets_nothing_of_awakening() {
        for id in [FATES_SPECIAL_USA, FATES_CONQUEST_USA, 0x0004_0000_0000_0000, u64::MAX] {
            assert!(overrides(id).unwrap().is_empty());
            assert!(!awakening_layers(id));
            assert_eq!(awakening_address(id, 0x0030_6300), None);
        }
    }

    /// EUR's copy has no USA address left: every address literal is one of the table's EUR side,
    /// and the replaced functions are at the EUR places checked by hand (fe-awakening-recomp's
    /// feet hook, EUR 0x306964 and its loop return 0x2607CC).
    #[test]
    fn eur_overrides_are_at_eur_addresses() {
        let eur_side: Vec<u32> = AWAKENING_EUR_ADDRESSES
            .lines()
            .filter(|line| !line.starts_with('#'))
            .map(|line| u32::from_str_radix(line.split_whitespace().nth(1).unwrap(), 16).unwrap())
            .collect();
        for (name, text) in overrides(EUR).unwrap() {
            let mut rest = text.as_str();
            while let Some(at) = rest.find("0x") {
                rest = &rest[at + 2..];
                let digits = rest.bytes().take_while(u8::is_ascii_hexdigit).count();
                if (5..=8).contains(&digits) && rest.as_bytes().get(digits) != Some(&b'_') {
                    let value = u32::from_str_radix(&rest[..digits], 16).unwrap();
                    assert!(!is_address(value) || eur_side.contains(&value), "{name}: 0x{value:X} is not an EUR address of the table");
                }
                rest = &rest[digits..];
            }
        }
        let feet = &overrides(EUR).unwrap()[1].1;
        assert!(feet.contains("RECOMP_OVERRIDE(0x00306964)") && feet.contains("#define FEET_LOOP_RETURN 0x002607CCu"));
        assert!(!feet.contains("0x00306300"));
        assert_eq!(awakening_address(EUR, 0x0030_6300), Some(0x0030_6964));
        assert_eq!(awakening_address(EUR, 0x004D_1100), Some(0x004D_2100));
        assert_eq!(awakening_address(USA, 0x004D_1100), Some(0x004D_1100));
    }

    /// An address the table lacks fails the whole relocation instead of staying at USA's place.
    #[test]
    fn an_address_without_a_place_is_refused() {
        let error = relocate_source(EUR, "x.c", "#define X 0x00123458u").unwrap_err();
        assert!(error.contains("0x00123458"), "{error}");
        // not addresses: short or long numbers, flags, sizes, digit groups
        let kept = "0x110 0x7_0000 0x8000_0000 0x54454546u 0x12C";
        assert_eq!(relocate_source(EUR, "x.c", kept).unwrap(), kept);
    }
}

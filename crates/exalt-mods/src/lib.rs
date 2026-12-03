//! ExaltDS's mod layers for Fire Emblem Awakening, built on the device from the player's own copy
//! of the game (nothing of the game is shipped): the feet mod's models (USA and EUR) and Naga's
//! Tear (USA). Each writes a layer folder, `<out>/romfs/...`, which ExaltDS links into the game's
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

/// ExaltDS's game-code overrides for Awakening's USA release, compiled into title.so with the
/// game's own code (3dsrecomp's overrides): Recall Fate in the battle map menu, the feet ground
/// hook, and the SpotPass bonuses on by default.
const AWAKENING_USA_OVERRIDES: &[(&str, &str)] = &[
    ("recall_fate.c", include_str!("../overrides/recall_fate.c")),
    ("feet.c", include_str!("../overrides/feet.c")),
    ("bonus_box.c", include_str!("../overrides/bonus_box.c")),
];

/// The game-code overrides for a title. 3dsrecomp replaces functions by address with no check of
/// the title, so each set belongs to one release only and every other title gets none.
pub fn overrides(program_id: u64) -> &'static [(&'static str, &'static str)] {
    match program_id {
        USA => AWAKENING_USA_OVERRIDES,
        _ => &[],
    }
}

/// Whether the Awakening layers (the feet models, Naga's Tear) are made for this title.
pub fn awakening_layers(program_id: u64) -> bool {
    program_id == USA
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_awakening_usa_gets_its_overrides() {
        assert_eq!(overrides(USA).len(), 3);
        assert!(overrides(ECHOES_USA).is_empty());
        assert!(overrides(EUR).is_empty());
        assert!(awakening_layers(USA));
        assert!(!awakening_layers(ECHOES_USA));
    }

    /// Any title that isn't Awakening USA (Fates among them) gets no overrides and no layers.
    #[test]
    fn a_title_without_an_entry_gets_nothing_of_awakening() {
        for id in [FATES_SPECIAL_USA, FATES_CONQUEST_USA, 0x0004_0000_0000_0000, u64::MAX] {
            assert!(overrides(id).is_empty());
            assert!(!awakening_layers(id));
        }
    }
}

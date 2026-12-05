//! Which game a dump is, for EmblemDS's setup (setup.rs): apart from the setup itself so the
//! host's tests can check it.

/// The games setup accepts. EmblemGames.java lists the same games with what the picker shows.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Game {
    /// Fire Emblem Awakening, USA: the only one with EmblemDS's own mods.
    Awakening,
    /// Fire Emblem Echoes: Shadows of Valentia, USA (CTR-P-AJJE).
    Echoes,
    /// Fire Emblem Fates Special Edition, USA: all three paths on one card. Its title ID
    /// (exalt_mods::FATES_SPECIAL_USA) and product code (CTR-P-BFZE) must both match: EmblemGames.java
    /// knows it by the title ID, so a dump with the code but another ID would set up a title it has
    /// no entry for.
    FatesSpecial,
}

const FATES_SPECIAL_CODE: &str = "CTR-P-BFZE";

impl Game {
    #[cfg_attr(not(target_os = "android"), allow(dead_code))] // called by setup.rs, on Android only
    pub(crate) fn of(title: &zakuro_fs::Title) -> Result<Game, String> {
        Self::identify(title.program_id(), title.ncch.product_code.trim_end_matches('\0'))
    }

    fn identify(program_id: u64, product_code: &str) -> Result<Game, String> {
        match program_id {
            exalt_mods::USA => return Ok(Game::Awakening),
            exalt_mods::ECHOES_USA => return Ok(Game::Echoes),
            exalt_mods::EUR => return Err("This is the European release of Fire Emblem Awakening. EmblemDS supports the US release (00040000000A0500) for now.".into()),
            _ => {}
        }
        let fates_id = program_id == exalt_mods::FATES_SPECIAL_USA;
        let fates_code = product_code == FATES_SPECIAL_CODE;
        match (fates_id, fates_code) {
            (true, true) => Ok(Game::FatesSpecial),
            (true, false) | (false, true) => Err(format!(
                "This file is not a Fire Emblem Fates Special Edition (US) EmblemDS can set up: its title ID is {program_id:016X} and its product code {product_code}; Special Edition has {:016X} and {FATES_SPECIAL_CODE}.",
                exalt_mods::FATES_SPECIAL_USA
            )),
            (false, false) => Err(format!(
                "EmblemDS doesn't support this game ({program_id:016X}, {product_code}). It plays the US releases of Fire Emblem Awakening, Fire Emblem Echoes: Shadows of Valentia and Fire Emblem Fates Special Edition."
            )),
        }
    }

    /// Whether EmblemDS's Awakening layers (feet, Naga's Tear) apply; its overrides come from
    /// exalt_mods::overrides by title.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))] // called by setup.rs, on Android only
    pub(crate) fn has_awakening_mods(self) -> bool { self == Game::Awakening }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fates_special_needs_its_title_id_and_product_code() {
        assert_eq!(Game::identify(exalt_mods::FATES_SPECIAL_USA, FATES_SPECIAL_CODE), Ok(Game::FatesSpecial));
        // the product code alone (another title ID) and the title ID alone are both refused, naming what was found
        let code_only = Game::identify(0x0004_0000_0017_9A00, FATES_SPECIAL_CODE).unwrap_err();
        assert!(code_only.contains("0004000000179A00") && code_only.contains(FATES_SPECIAL_CODE), "{code_only}");
        let id_only = Game::identify(exalt_mods::FATES_SPECIAL_USA, "CTR-P-BFYE").unwrap_err();
        assert!(id_only.contains("0004000000179800") && id_only.contains("CTR-P-BFYE"), "{id_only}");
        assert!(Game::identify(exalt_mods::FATES_CONQUEST_USA, "CTR-P-BFYE").is_err());
    }

    #[test]
    fn awakening_and_echoes_are_known_by_title_id() {
        assert_eq!(Game::identify(exalt_mods::USA, "CTR-P-AFEE"), Ok(Game::Awakening));
        assert_eq!(Game::identify(exalt_mods::ECHOES_USA, "CTR-P-AJJE"), Ok(Game::Echoes));
        assert!(Game::identify(exalt_mods::EUR, "CTR-P-AFEP").is_err());
    }
}

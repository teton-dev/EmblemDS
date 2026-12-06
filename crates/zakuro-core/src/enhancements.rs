//! enhancements, the community's codes that make games run at 60 FPS and
//! the like, for the builds of games they were tested on, which a player
//! turns on by name instead of finding and pasting the code.

use crate::cheats::Cheat;

/// the codes, one game after another, its title id and name, then each
/// enhancement, its name, the build it is for, who made it and what to know
/// about it, and its code.
const LIST: &str = include_str!("enhancements.txt");

/// one enhancement for a game.
#[derive(Debug, Clone, PartialEq)]
pub struct Enhancement {
    pub name: String,
    pub author: String,
    /// what a player should know before turning it on, empty if nothing.
    pub note: String,
    pub lines: Vec<String>,
}

/// the build a title runs, which an enhancement's code has to be made for:
/// its update's version, or else its cartridge's revision.
pub fn build(title: &zakuro_fs::Title) -> String {
    match title.update() {
        Some(update) => format!("update {}.{}", update.version >> 10, update.version >> 4 & 0x3F),
        None => format!("rev{}", title.exheader.remaster_version),
    }
}

/// the enhancements for a game of program_id running build.
pub fn for_title(program_id: u64, build: &str) -> Vec<Enhancement> {
    let mut found: Vec<Enhancement> = Vec::new();
    let (mut game, mut taking) = (false, false);
    for line in LIST.lines().map(str::trim).filter(|line| !line.is_empty() && !line.starts_with('#')) {
        if let Some(header) = line.strip_prefix('=') {
            let id = header.split_whitespace().next().and_then(|id| u64::from_str_radix(id, 16).ok());
            game = id == Some(program_id);
            taking = false;
        } else if let Some((name, rest)) = line.split_once('|').filter(|_| game) {
            let mut fields = rest.split('|').map(str::trim);
            let made_for = fields.next().unwrap_or_default();
            taking = made_for == "any" || made_for == build;
            if taking {
                found.push(Enhancement {
                    name: name.trim().to_owned(),
                    author: fields.next().unwrap_or_default().to_owned(),
                    note: fields.next().unwrap_or_default().to_owned(),
                    lines: Vec::new(),
                });
            }
        } else if game && taking {
            if let Some(enhancement) = found.last_mut() {
                enhancement.lines.push(line.to_owned());
            }
        }
    }
    found
}

/// enhancements that leave out a title's own glow and have its 3D scene brightened in its
/// place: the title, the build, the enhancement, and the copy of the scene the title still
/// makes where the glow went, which marks the moment, after the 3D and before the 2D.
const TONED: [(u64, &str, &str, zakuro_gpu::ToneCopy); 3] = [
    (
        0x0004_0000_000A_0500,
        "rev0",
        "No glow",
        // Fire Emblem Awakening's scene, 256x416 RGBA8, into its glow's buffer
        // the lift, then 133% brightness, 102% contrast and 110% more saturation, chosen by eye
        AWAKENING_TONE,
    ),
    // Awakening EUR: the same glow pass (the same code from 0x18D368, EUR's place for USA's
    // 0x18D3A0) into the same buffers
    (0x0004_0000_0009_F100, "rev0", "No glow", AWAKENING_TONE),
    (
        0x0004_0000_001B_4000,
        "rev0",
        "No glow",
        // Fire Emblem Echoes' battle scene, 256x400 RGBA8, copied onto itself where the bloom
        // was left out, on every frame (enhancements.txt). a bloom of its brighter parts and a
        // lift fitted to the game's own glow over 16 steady battle frames (mean colour, chroma,
        // brightness percentiles and edges: bloom 1.3), then the bloom taken to 1.0, softer.
        // faded: through the swirls the copy's line width says how much of it to lay
        zakuro_gpu::ToneCopy { input: 0x1800_0000, output: 0x1800_0000, size: 0x6_4000, lift: 0.3, gain: 1.0, contrast: 1.0, saturation: 1.1, bloom: 1.0, threshold: 0.4, faded: true },
    ),
];

const AWAKENING_TONE: zakuro_gpu::ToneCopy =
    zakuro_gpu::ToneCopy { input: 0x1800_0000, output: 0x1838_0000, size: 0x6_8000, lift: 1.0, gain: 1.33, contrast: 1.02, saturation: 1.375, bloom: 0.0, threshold: 0.0, faded: false };

/// the buffers a title draws twice as wide as the screen and halves itself, its own
/// supersampling, which the host's GPU draws at half the scale across above 1x: the title,
/// the build, and each buffer's address and width. at 1x the title's own halving stays.
const SQUEEZED: [(u64, &str, Buffers); 1] = [(
    0x0004_0000_001B_4000,
    "rev0",
    // Fire Emblem Echoes' 3D scene, 480 of 512 columns drawn, color and depth, which a
    // bilinear draw halves into the 240 of the top screen's (map and battle alike)
    &[(0x1F00_0000, 512), (0x1F30_0000, 512)],
)];

/// buffers by address and width in pixels.
type Buffers = &'static [(u32, u32)];

/// the buffers of this build drawn at half the scale across above 1x, see SQUEEZED.
pub fn squeezed(program_id: u64, build: &str) -> Vec<(u32, u32)> {
    SQUEEZED.iter().filter(|&&(id, made_for, _)| id == program_id && made_for == build).flat_map(|&(.., buffers)| buffers.iter().copied()).collect()
}

/// buffers a build works on a tile at a time through the transfer engine and draws alike,
/// which the host's GPU keeps on itself whole: the title, the build, and each buffer's
/// address, length in bytes and width in pixels (RGBA8, tiled). every transfer, copy and
/// fill inside one goes in whole tiles, so what reads it at another width sees its tiles
/// in another order, which the GPU copies as they are at any scale, rather than the CPU
/// waiting for the buffer to come down.
const HELD: [(u64, &str, Regions); 2] = [
    (
        0x0004_0000_001B_4000,
        "rev0",
        // Fire Emblem Echoes' battle glow (the swirls into and out of a battle, a special
        // attack's flash): the scene halved into it, padded, halved twice more inside it and
        // read back at 64 and 32 wide by the blur draws drawn into it at 128
        &[(0x1F10_8D00, 0x2_0000, 128)],
    ),
    (
        0x0004_0000_0017_9800,
        "rev0",
        // Fire Emblem Fates' battle glow, the same engine's: drawn at 128x256, read back at
        // 128x200 and worked on through the transfer engine on every battle frame
        &[(0x1F0A_6280, 0x2_0000, 128)],
    ),
];

/// buffers by address, length in bytes and width in pixels.
type Regions = &'static [(u32, u32, u32)];

/// the buffers of this build the GPU keeps on itself whole, see HELD.
pub fn held(program_id: u64, build: &str) -> Vec<(u32, u32, u32)> {
    HELD.iter().filter(|&&(id, made_for, _)| id == program_id && made_for == build).flat_map(|&(.., regions)| regions.iter().copied()).collect()
}

/// the enhancements of this build that leave out a glow, and the copy marking where the scene
/// is brightened in its place.
pub fn tones(program_id: u64, build: &str) -> Vec<(String, zakuro_gpu::ToneCopy)> {
    TONED.iter().filter(|&&(id, made_for, ..)| id == program_id && made_for == build).map(|&(_, _, name, tone)| (name.to_owned(), tone)).collect()
}

/// the game's enhancements as cheats of its own, the ones named in on
/// turned on, which go nowhere near the player's cheat file.
pub fn cheats(program_id: u64, build: &str, on: &[String]) -> Vec<Cheat> {
    for_title(program_id, build)
        .into_iter()
        .map(|enhancement| {
            let credit = if enhancement.name == "No Outlines" {
                "Community code from the CTRPF code archive; matches the existing Ultra Moon v1.0 override.".to_owned()
            } else {
                format!("Code by {}, from the 60 FPS thread on GBAtemp.", enhancement.author)
            };
            let notes = [enhancement.note, credit].into_iter().filter(|line| !line.is_empty()).collect();
            let mut cheat = Cheat::new(&enhancement.name, enhancement.lines, notes);
            cheat.builtin = true;
            cheat.enabled = on.contains(&enhancement.name);
            cheat
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// each enhancement is for its own game and build, with its note and
    /// who made it, and only its own code.
    #[test]
    fn a_game_gets_the_enhancements_for_its_build() {
        let enhancements = for_title(0x0004_0000_0008_C300, "rev2");
        assert_eq!(enhancements.len(), 1);
        let fps = &enhancements[0];
        assert_eq!((fps.name.as_str(), fps.author.as_str()), ("60 FPS", "Hazerou"));
        assert!(!fps.note.is_empty());
        assert_eq!(fps.lines, ["D3000000 08000000", "2020A748 0000003C", "D2000000 00000000"]);
        assert!(for_title(0x0004_0000_0008_C300, "rev0").is_empty());
        assert!(for_title(0x0004_0000_0008_C300, "update 1.1").is_empty());

        let cheats = cheats(0x0004_0000_0008_C300, "rev2", &["60 FPS".to_owned()]);
        assert!(cheats[0].enabled && cheats[0].builtin);
        assert_eq!(cheats[0].notes.len(), 2);
    }

    #[test]
    fn ultra_moon_outlines_patch_is_limited_to_the_original_build() {
        let id = 0x0004_0000_001B_5100;
        let original = for_title(id, "rev0");
        let outlines = original.iter().find(|code| code.name == "No Outlines").unwrap();
        assert_eq!(outlines.lines, ["0042E2B8 E320F000"]);
        assert!(!for_title(id, "rev1").iter().any(|code| code.name == "No Outlines"));
        assert!(!for_title(id, "update 1.2").iter().any(|code| code.name == "No Outlines"));
        let cheats = cheats(id, "rev0", &["No Outlines".into()]);
        assert!(cheats.iter().find(|cheat| cheat.name == "No Outlines").unwrap().enabled);
        assert!(!cheats.iter().find(|cheat| cheat.name == "60 FPS").unwrap().enabled);
    }

    /// Awakening USA's 16:9, relocated from the EUR code: its sites, and a cave in the text
    /// mapping's padding past the static-constructor table the game walks at boot.
    #[test]
    fn awakening_usa_widescreen_writes_its_relocated_sites() {
        let id = 0x0004_0000_000A_0500;
        let wide = for_title(id, "rev0").into_iter().find(|code| code.name == "16:9").unwrap();
        assert!(for_title(id, "rev1").is_empty());
        assert_eq!(wide.lines.len(), 43);
        let words: Vec<(u32, u32)> = wide
            .lines
            .iter()
            .map(|line| (u32::from_str_radix(&line[..8], 16).unwrap(), u32::from_str_radix(&line[9..], 16).unwrap()))
            .collect();
        let sites: Vec<u32> = words.iter().map(|&(addr, _)| addr).filter(|addr| !(0x0045_9C00..0x0045_9CE0).contains(addr)).collect();
        assert_eq!(sites, [0x002F_DCAC, 0x003D_4DFC, 0x002E_9FAC, 0x002D_13AC]);
        // the map camera's 5:3 becomes 16:9, and the hooks branch into the cave
        assert!(words.contains(&(0x003D_4DFC, (16.0f32 / 9.0).to_bits())));
        assert!(words.iter().all(|&(addr, _)| addr < 0x0010_0000 + 0x0035_A000), "inside the text mapping");
        assert!(words.iter().filter(|&&(addr, _)| addr >= 0x0045_9B88).all(|&(addr, _)| addr >= 0x0045_9C00), "past the constructor table");
    }

    /// Awakening USA without its glow: the pass makes its copy of the scene, the moment the
    /// scene is brightened in its place, and then leaves for its own return at 0x18D98C.
    #[test]
    fn awakening_usa_without_glow_copies_the_scene_and_leaves() {
        let id = 0x0004_0000_000A_0500;
        let plain = for_title(id, "rev0").into_iter().find(|code| code.name == "No glow").unwrap();
        assert_eq!(plain.lines, ["0018D3F4 EA000164"]);
        // b 0x18D98C from 0x18D3F4, right after the call that copies the scene
        assert_eq!(0x0018_D3F4 + 8 + 4 * (0xEA00_0164u32 & 0x00FF_FFFF), 0x0018_D98C);
        let found = tones(id, "rev0");
        assert_eq!(found.len(), 1);
        assert_eq!((found[0].0.as_str(), found[0].1.input, found[0].1.output, found[0].1.size), ("No glow", 0x1800_0000, 0x1838_0000, 0x6_8000));
        assert!(tones(id, "rev1").is_empty());
    }

    /// Awakening EUR has USA's enhancements at its own addresses: 16:9 is fe-awakening-recomp's
    /// own EUR code (USA's is relocated from it), the rest relocated from USA (relocate-eur.py).
    #[test]
    fn awakening_eur_has_the_usa_enhancements_at_its_addresses() {
        let (usa, eur) = (0x0004_0000_000A_0500, 0x0004_0000_0009_F100);
        let names = |id| for_title(id, "rev0").into_iter().map(|e| e.name).filter(|n| !n.contains("baseline")).collect::<Vec<_>>();
        assert_eq!(names(eur), names(usa));
        let lines = |name: &str| for_title(eur, "rev0").into_iter().find(|e| e.name == name).unwrap().lines;
        let wide = lines("16:9");
        assert_eq!(wide.len(), 43);
        assert_eq!(&wide[..2], ["002FE310 EB0572FA", "0045AF00 EE18CA90"]);
        assert!(wide.contains(&format!("003D57F4 {:08X}", (16.0f32 / 9.0).to_bits())));
        assert_eq!(lines("No glow"), ["0018D3BC EA000164"]);
        let original = lines("Combat 60 fps (original speed)");
        assert_eq!(&original[..2], ["00100258 E3A01000", "001008C4 E3A02001"]);
        assert!(original.contains(&"002FB610 E5900010".to_owned()) && original.contains(&"002FB670 004D295C".to_owned()));
        assert_eq!(tones(eur, "rev0"), tones(usa, "rev0"));
        assert!(for_title(eur, "rev1").is_empty());
    }

    /// Echoes USA's 16:9: three projection builders' division by the aspect each become a call
    /// into its hook in the zeros after the text, written before the calls that reach it.
    #[test]
    fn echoes_usa_widescreen_hooks_each_projection_builder() {
        let id = 0x0004_0000_001B_4000;
        let wide = for_title(id, "rev0").into_iter().find(|code| code.name == "16:9").unwrap();
        let words: Vec<(u32, u32)> = wide
            .lines
            .iter()
            .map(|line| (u32::from_str_radix(&line[..8], 16).unwrap(), u32::from_str_radix(&line[9..], 16).unwrap()))
            .collect();
        let (cave, calls) = words.split_at(words.len() - 3);
        assert!(cave.iter().all(|&(addr, _)| (0x0052_7400..0x0052_8000).contains(&addr)), "after the No glow and Combat 60 fps caves, inside the text's last page");
        // bl from each builder's vdiv to its hook: 0x527400, 0x527430, 0x527460
        let target = |(site, word): (u32, u32)| site.wrapping_add(8).wrapping_add((((word << 8) as i32) >> 6) as u32);
        assert!(calls.iter().all(|&(_, word)| word >> 24 == 0xEB));
        let reached: Vec<(u32, u32)> = calls.iter().map(|&call| (call.0, target(call))).collect();
        assert_eq!(reached, [(0x0012_BC2C, 0x0052_7400), (0x003E_2B70, 0x0052_7430), (0x0019_1DDC, 0x0052_7460)]);
        // the aspect window, 1.6 up to 1.75, and the widening, 16/15
        assert!(cave.contains(&(0x0052_7490, 0x3FCC_CCCD)) && cave.contains(&(0x0052_7494, 0x0013_3333)));
        assert_eq!(f32::from_bits(cave.iter().find(|&&(addr, _)| addr == 0x0052_7498).unwrap().1), 16.0 / 15.0);
        // the window holds 5:3 and leaves out 4:3 and 16:9
        let inside = |aspect: f32| aspect.to_bits().wrapping_sub(0x3FCC_CCCD) < 0x0013_3333;
        assert!(inside(5.0 / 3.0) && !inside(4.0 / 3.0) && !inside(16.0 / 9.0));
    }

    /// Echoes' glow pass branches into code of its own at the end of the text, which leaves
    /// the pass out on steady frames and copies the scene onto itself for the tone.
    #[test]
    fn echoes_usa_without_glow_marks_the_scene_with_a_copy_onto_itself() {
        let id = 0x0004_0000_001B_4000;
        let plain = for_title(id, "rev0").into_iter().find(|code| code.name == "No glow").unwrap();
        // the branch goes in last, once what it reaches is there: b 0x527100 from 0x19AF30
        let branch = plain.lines.last().unwrap();
        assert_eq!(branch, "0019AF30 EA0E3072");
        assert_eq!(0x0019_AF30 + 8 + 4 * (0xEA0E_3072u32 & 0x00FF_FFFF), 0x0052_7100);
        // the cave, then the glow term taken out of the composite (0x19A998, 0x19A9F4) and of
        // the radial path's (0x19ADF8, 0x19AE58)
        let composites = plain.lines.len() - 5..plain.lines.len() - 1;
        assert!(plain.lines[..composites.start].iter().all(|line| line.starts_with("00527")));
        assert_eq!(&plain.lines[composites], ["0019A998 E3A01000", "0019A9F4 E3A01001", "0019ADF8 E3A01000", "0019AE58 E3A01001"]);
        let found = tones(id, "rev0");
        assert_eq!((found.len(), found[0].0.as_str(), found[0].1.input, found[0].1.output, found[0].1.size), (1, "No glow", 0x1800_0000, 0x1800_0000, 0x6_4000));
        // the copy's line width carries the glow's strength through the swirls, up to the
        // whole copy, 0x6400 units of 16 bytes: the cave's 0x6400 / (255^2 * 128^2), so a
        // battle's glow weight of 0x80, squared, gives the whole copy, and its clamp
        assert!(found[0].1.faded);
        let units = plain.lines.iter().find(|line| line.starts_with("005271C4")).unwrap();
        let units = f32::from_bits(u32::from_str_radix(&units[9..], 16).unwrap());
        assert!((units * 255.0 * 255.0 * 128.0 * 128.0 - 0x6400 as f32).abs() < 0.5, "{units}");
        assert!(plain.lines.contains(&"0052716C 83A01B19".to_owned()), "movhi r1, #0x6400");
        // the strength taken by the scene's own glow weight squared: ldrb r1, [r12, #0x10];
        // mul r2, r1, r1, a village's 0x40 a quarter of a battle's 0x80
        assert!(plain.lines.contains(&"00527144 E5DC1010".to_owned()) && plain.lines.contains(&"00527148 E0020191".to_owned()));
        // the cave stays clear of Combat 60 fps's at 0x527200
        assert!(plain.lines.iter().filter(|line| line.starts_with("00527")).all(|line| u32::from_str_radix(&line[..8], 16).unwrap() < 0x0052_7200));
    }

    #[test]
    fn every_listed_code_is_code() {
        for line in LIST.lines().map(str::trim).filter(|line| !line.is_empty() && !line.starts_with('#') && !line.starts_with('=') && !line.contains('|')) {
            assert!(crate::cheats::is_code(line), "{line}");
        }
    }

    /// Fates Special Edition rev0 at 60 fps in battle: the wait for one vblank in the main loop and
    /// the delta clamped from 1, the two words found in the game's pacing (0x6DCA84), and the caves
    /// that step its frame-counted battle timers by that delta
    #[test]
    fn fates_special_rev0_combat_60_patches_its_wait_its_delta_and_its_frame_counted_timers() {
        let combat = for_title(0x0004_0000_0017_9800, "rev0").into_iter().find(|code| code.name == "Combat 60 fps").unwrap();
        let words: Vec<(u32, u32)> = combat
            .lines
            .iter()
            .map(|line| (u32::from_str_radix(&line[..8], 16).unwrap(), u32::from_str_radix(&line[9..], 16).unwrap()))
            .collect();
        // The main loop's wait and the delta's floor, then the calls into the caves.
        let sites = [
            (0x0010_6190, 0xE3A0_5001),
            (0x0010_98DC, 0x33A0_2001),
            (0x001F_1A80, 0xEB10_79DE),
            (0x001C_83EC, 0xEB11_1F96),
            (0x001C_8528, 0x1B11_1F4B),
            (0x001C_852C, 0xE320_F000),
            (0x0020_6DC4, 0xCB10_2535),
            (0x0020_6E28, 0xEB10_2517),
        ];
        for site in sites {
            assert!(words.contains(&site), "{site:08X?}");
        }
        // Everything else is the caves, in the text segment's zero padding (0x61011C..0x611000).
        let caves: Vec<u32> = words.iter().filter(|word| !sites.contains(word)).map(|&(address, _)| address).collect();
        assert_eq!(caves.len(), (0x0061_02B8 - 0x0061_0200) / 4);
        assert!(caves.iter().enumerate().all(|(i, &address)| address == 0x0061_0200 + 4 * i as u32));
        assert!(for_title(0x0004_0000_0017_9800, "rev1").is_empty());
    }

    /// Fates Special Edition's 16:9: the camera's draw (0x4DB474) calls, in place of one
    /// instruction after copying its projection, a hook in the zeros after the text, past Combat
    /// 60 fps's caves, written before the call that reaches it. The camera's own projection and
    /// frustum, which its aiming reads, are left as they are.
    #[test]
    fn fates_special_rev0_widescreen_widens_only_the_cameras_drawn_projection() {
        let wide = for_title(0x0004_0000_0017_9800, "rev0").into_iter().find(|code| code.name == "16:9").unwrap();
        let words: Vec<(u32, u32)> = wide
            .lines
            .iter()
            .map(|line| (u32::from_str_radix(&line[..8], 16).unwrap(), u32::from_str_radix(&line[9..], 16).unwrap()))
            .collect();
        let (&call, cave) = words.split_last().unwrap();
        assert!(cave.iter().enumerate().all(|(i, &(address, _))| address == 0x0061_0400 + 4 * i as u32), "one run from 0x610400");
        assert!(cave.last().unwrap().0 < 0x0061_0500, "inside the text's zero padding, clear of 0x610300's and the data");
        // bl from the draw's add r0, sp, #0x50 to the hook, which ends with that add and returns
        let target = |(site, word): (u32, u32)| site.wrapping_add(8).wrapping_add((((word << 8) as i32) >> 6) as u32);
        assert_eq!(call.1 >> 24, 0xEB);
        assert_eq!((call.0, target(call)), (0x004D_B490, 0x0061_0400));
        assert!(cave.contains(&(0x0061_0438, 0xE28D_0050)) && cave.contains(&(0x0061_043C, 0xE12F_FF1E)));
        // the aspect window, 1.6 up to 1.75, and m[0][0] 15/16 as large: 16/15 as wide
        assert!(cave.contains(&(0x0061_0440, 0x3FCC_CCCD)) && cave.contains(&(0x0061_0444, 0x0013_3333)));
        assert_eq!(f32::from_bits(cave.iter().find(|&&(addr, _)| addr == 0x0061_0448).unwrap().1), 15.0 / 16.0);
        // the window holds 5:3 and leaves out 4:3 and 16:9
        let inside = |aspect: f32| aspect.to_bits().wrapping_sub(0x3FCC_CCCD) < 0x0013_3333;
        assert!(inside(5.0 / 3.0) && !inside(4.0 / 3.0) && !inside(16.0 / 9.0));
    }

    #[test]
    fn echoes_and_fates_rev0_keep_their_glow_buffers_on_the_gpu() {
        assert_eq!(held(0x0004_0000_001B_4000, "rev0"), vec![(0x1F10_8D00, 0x2_0000, 128)]);
        assert!(held(0x0004_0000_001B_4000, "update 1.1").is_empty());
        assert_eq!(held(0x0004_0000_0017_9800, "rev0"), vec![(0x1F0A_6280, 0x2_0000, 128)]);
        assert!(held(0x0004_0000_000A_0500, "rev0").is_empty());
    }

    #[test]
    fn only_echoes_rev0_draws_its_scene_squeezed() {
        assert_eq!(squeezed(0x0004_0000_001B_4000, "rev0"), vec![(0x1F00_0000, 512), (0x1F30_0000, 512)]);
        assert!(squeezed(0x0004_0000_001B_4000, "update 1.1").is_empty());
        assert!(squeezed(0x0004_0000_000A_0500, "rev0").is_empty());
    }
}

package dev.omnihub.thor.core

data class SystemStat(val system: String, val size: Long, val games: List<Node>)

data class RomTip(val title: String, val detail: String, val nodes: List<Node>, val saves: Long)

/** The game library on an emulation handheld: sizes per system and space tips. */
object Roms {
    private val folders: Map<String, String> = buildMap {
        fun add(name: String, list: String) = list.split(' ').forEach { put(it, name) }
        add("NES", "nes famicom fds")
        add("SNES", "snes sfc superfamicom")
        add("Nintendo 64", "n64")
        add("GameCube", "gc gamecube ngc")
        add("Wii", "wii")
        add("Wii U", "wiiu")
        add("Switch", "switch")
        add("Game Boy", "gb gameboy")
        add("Game Boy Color", "gbc")
        add("Game Boy Advance", "gba")
        add("Nintendo DS", "nds ds")
        add("Nintendo 3DS", "3ds n3ds")
        add("PlayStation", "psx ps1 playstation")
        add("PlayStation 2", "ps2")
        add("PSP", "psp")
        add("PS Vita", "psvita vita")
        add("Dreamcast", "dc dreamcast")
        add("Saturn", "saturn")
        add("Mega Drive", "megadrive genesis md")
        add("Sega CD", "segacd megacd")
        add("Master System", "mastersystem sms")
        add("Game Gear", "gamegear gg")
        add("Arcade", "arcade mame fbneo neogeo cps1 cps2 cps3")
        add("PC Engine", "pcengine tg16 pcenginecd")
    }

    private val byExt: Map<String, String> = mapOf(
        "nes" to "NES", "sfc" to "SNES", "smc" to "SNES", "n64" to "Nintendo 64", "z64" to "Nintendo 64", "v64" to "Nintendo 64",
        "gcm" to "GameCube", "rvz" to "GameCube / Wii", "wbfs" to "Wii", "wud" to "Wii U", "wux" to "Wii U",
        "nsp" to "Switch", "xci" to "Switch", "nsz" to "Switch", "gb" to "Game Boy", "gbc" to "Game Boy Color",
        "gba" to "Game Boy Advance", "nds" to "Nintendo DS", "3ds" to "Nintendo 3DS", "cia" to "Nintendo 3DS", "cci" to "Nintendo 3DS",
        "cso" to "PSP", "pbp" to "PlayStation", "vpk" to "PS Vita", "gdi" to "Dreamcast", "cdi" to "Dreamcast",
        "md" to "Mega Drive", "gen" to "Mega Drive", "sms" to "Master System", "gg" to "Game Gear", "pce" to "PC Engine",
    )

    /** Extensions that only mean a game ("md" is also a text file, "iso" any disc). */
    val EXTENSIONS: Set<String> = byExt.keys - "md" + setOf("chd", "cue", "iso", "m3u")

    private val inside = setOf("zip", "7z", "iso", "chd", "cue", "bin", "img", "ciso", "gcz")
    private val romRoots = setOf("roms", "rom", "emulation", "games")
    private val notGames = setOf("saves", "states", "save", "savestates", "bios", "media", "images", "videos", "covers", "downloaded_media")

    fun systemOf(n: Node): String? {
        if (n.isDir) return null
        val parts = n.path.lowercase().split('/').dropLast(1)
        if (parts.any { it in notGames }) return null
        // The folder right under "ROMs" names the system best.
        val root = parts.indexOfLast { it in romRoots }
        val named = parts.drop(root + 1).firstNotNullOfOrNull { folders[it] }
        val ext = n.extension
        if (named != null && (ext in EXTENSIONS || ext in inside || ext == "md")) return named
        return if (ext == "md") null else byExt[ext]
    }

    fun library(root: Node): List<SystemStat> =
        root.files().mapNotNull { f -> systemOf(f)?.let { it to f } }.groupBy({ it.first }, { it.second })
            .map { (s, l) -> SystemStat(s, l.sumOf { it.size }, l.sortedByDescending { it.size }) }
            .sortedByDescending { it.size }

    /** "Zelda (USA) (Rev 1).sfc" and "Zelda (Europe).zip" share the title "zelda". */
    fun title(name: String): String =
        name.substringBeforeLast('.').replace(Regex("\\([^)]*\\)|\\[[^]]*]"), "").lowercase().trim().replace(Regex("\\s+"), " ")

    private val disc = Regex("\\((disc|disk|cd|track)\\s*\\d+", RegexOption.IGNORE_CASE)

    fun tips(root: Node): List<RomTip> {
        val out = ArrayList<RomTip>()
        for (sys in library(root)) {
            // The same game packed and unpacked, or in several regions.
            sys.games.filter { !disc.containsMatchIn(it.name) && it.extension !in setOf("cue", "bin", "gdi", "m3u") }
                .groupBy { it.parent to title(it.name) }.values.filter { it.size > 1 }
                .forEach { group ->
                    val keep = group.maxBy { it.size }
                    out.add(RomTip("${sys.system}: ${group.size} copies of ${title(keep.name)}", "Other regions or a zipped and unzipped copy. Check which one you play before removing any.", group, group.sumOf { it.size } - keep.size))
                }
        }
        // Raw disc images that emulators also read as CHD, which is much smaller.
        val raw = root.files().filter { (it.extension == "iso" || it.extension == "bin") && it.size > 100L shl 20 }
            .filter { systemOf(it) in setOf("PlayStation", "PlayStation 2", "Saturn", "Sega CD", "Dreamcast", "PC Engine") }
            .sortedByDescending { it.size }.toList()
        if (raw.isNotEmpty()) {
            out.add(RomTip("${raw.size} disc images could be CHD", "CHD (made on a PC with MAME's chdman) is lossless and usually 30 to 50% smaller. The saving shown is an estimate at 35%.", raw, raw.sumOf { it.size } * 35 / 100))
        }
        return out.sortedByDescending { it.saves }
    }
}

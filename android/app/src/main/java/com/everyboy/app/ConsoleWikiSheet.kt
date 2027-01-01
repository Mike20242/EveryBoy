package com.everyboy.app

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Editorial "Wiki-style" modal sheet displayed when long-pressing any handheld on the
 * EveryBoy Newsstand bookshelf. Data verified against English Wikipedia articles.
 */
object ConsoleWikiSheet {

    data class Entry(
        val console: ConsoleType,
        val subtitle: String,
        val released: String,
        val discontinued: String,
        val modelCode: String,
        val cpu: String,
        val memory: String,
        val display: String,
        val audio: String,
        val power: String,
        val sales: String,
        val accentHex: String,
        val summary: String,
        val history: List<String>,
        val wikiSource: String
    )

    private val entries = mapOf(
        ConsoleType.DMG to Entry(
            console = ConsoleType.DMG,
            subtitle = "Dot Matrix Game · 4th Generation Handheld",
            released = "JP Apr 21, 1989 · NA Jul 31, 1989 · EU Sep 28, 1990",
            discontinued = "Mar 23, 2003 (Game Boy line)",
            modelCode = "DMG-001",
            cpu = "Custom 8-bit Sharp LR35902 (4.19 MHz)",
            memory = "8 KB WRAM · 8 KB VRAM",
            display = "160×144 px · 2.6 in reflective STN LCD (4 olive shades)",
            audio = "4-channel PSG (mono speaker, stereo headphones)",
            power = "4× AA batteries (~15–30 hours)",
            sales = "118.69 million (combined GB, Pocket, Light & GBC)",
            accentHex = "#6E870B",
            summary = "Developed by Nintendo R&D1 and led by Gunpei Yokoi, the Game Boy was Nintendo's first handheld to use interchangeable ROM cartridges. It succeeded the Game & Watch line and competed against the Sega Game Gear, Atari Lynx, and NEC TurboExpress.",
            history = listOf(
                "Apr 21, 1989 — Launched in Japan alongside Super Mario Land, Alleyway, Baseball, and Yakuman.",
                "Jul 31, 1989 — Launched in North America bundled with Tetris, driving mainstream adoption.",
                "Sep 28, 1990 — Launched in Europe; later expanded by the Play It Loud! color series (1995).",
                "Mar 23, 2003 — Original Game Boy hardware line officially discontinued after 14 years."
            ),
            wikiSource = "en.wikipedia.org/wiki/Game_Boy"
        ),
        ConsoleType.MGB to Entry(
            console = ConsoleType.MGB,
            subtitle = "Compact Monochrome Revision",
            released = "JP Jul 21, 1996 · NA Sep 3, 1996 · EU 1996",
            discontinued = "2003 (part of original Game Boy line)",
            modelCode = "MGB-001",
            cpu = "Custom 8-bit Sharp LR35902 (4.19 MHz)",
            memory = "8 KB WRAM · 8 KB VRAM",
            display = "160×144 px · improved greyscale STN LCD",
            audio = "4-channel PSG (mono speaker, stereo headphones)",
            power = "2× AAA batteries (~10 hours)",
            sales = "Included in 118.69 million Game Boy family total",
            accentHex = "#6E7378",
            summary = "A smaller, lighter redesign of the original DMG-001 that switched from four AA batteries to two AAA batteries. Its improved black-and-white LCD offered noticeably faster pixel response and less ghosting than the original olive-green screen.",
            history = listOf(
                "Jul 21, 1996 — Debuted in Japan as a slimmer, lighter revision initially in metallic silver.",
                "Sep 3, 1996 — Released in North America with a smaller bezel and updated power LED indicator.",
                "Introduced the revised mgb_boot.bin startup ROM (setting register A = 0xFF at handoff).",
                "Apr 14, 1998 — Followed in Japan by the electroluminescent backlit Game Boy Light (MGL-001)."
            ),
            wikiSource = "en.wikipedia.org/wiki/Game_Boy#Game_Boy_Pocket"
        ),
        ConsoleType.GBC to Entry(
            console = ConsoleType.GBC,
            subtitle = "8-Bit Color Handheld · 5th Generation",
            released = "JP Oct 21, 1998 · NA Nov 18, 1998 · EU Nov 23, 1998",
            discontinued = "Mar 31, 2003",
            modelCode = "CGB-001",
            cpu = "Custom 8-bit Sharp LR35902 (4.19 / 8.38 MHz)",
            memory = "32 KB WRAM · 16 KB VRAM (4× DMG RAM)",
            display = "160×144 px · color TFT LCD (32,768 colors, 56 on screen)",
            audio = "4-channel PSG (mono speaker, stereo headphones)",
            power = "2× AA batteries (~10 hours)",
            sales = "Included in 118.69 million Game Boy family total",
            accentHex = "#7C4DB3",
            summary = "The direct successor to the original Game Boy, featuring a color TFT screen, double-speed CPU mode, four times the memory, and an infrared communications port—while maintaining full backward compatibility with monochrome Game Boy cartridges.",
            history = listOf(
                "Oct 21, 1998 — Launched in Japan in red, blue, green, yellow, cyan, and atomic purple shells.",
                "Nov 1998 — Launched in North America (Nov 18) and Europe (Nov 23) as a holiday flagship.",
                "Supported dual-mode carts (playable on DMG & GBC) and GBC-only carts requiring gbc_bios.bin.",
                "Mar 31, 2003 — Discontinued worldwide following the rise of the Game Boy Advance SP."
            ),
            wikiSource = "en.wikipedia.org/wiki/Game_Boy_Color"
        ),
        ConsoleType.SGB to Entry(
            console = ConsoleType.SGB,
            subtitle = "SNES Game Boy Cartridge Peripheral",
            released = "JP Jun 14, 1994 · NA Jun 1994 · EU Sep 1994",
            discontinued = "Late 1990s (replaced by SGB2 in Japan)",
            modelCode = "SHVC-027 / SNS-027",
            cpu = "Game Boy ICD2 hardware inside SNES cartridge",
            memory = "8 KB WRAM · 8 KB VRAM + SNES border tile memory",
            display = "256×224 SNES border + 160×144 GB window",
            audio = "GB PSG + optional SNES SPC700 audio",
            power = "Powered by SNES cartridge slot",
            sales = "Retailed at US$59.99 / £49.99 at launch",
            accentHex = "#4B4E54",
            summary = "An official Super Nintendo Entertainment System peripheral containing internal Game Boy hardware that allowed monochrome Game Boy cartridges to be played on a television screen with custom color palettes and SNES artwork borders.",
            history = listOf(
                "Jun 14, 1994 — Released in Japan; reached North America later in June 1994 (US$59.99).",
                "Sep 1994 — Released in Europe (£49.99); distributed in South Korea as the Super Mini Comboy by Hyundai Electronics.",
                "Communicated via JOYP serial packets for 4-palette colorization, custom borders, and up to 4-player multiplayer.",
                "Ran ~2.4% faster than a handheld DMG because its clock was derived directly from the SNES."
            ),
            wikiSource = "en.wikipedia.org/wiki/Super_Game_Boy"
        ),
        ConsoleType.SGB2 to Entry(
            console = ConsoleType.SGB2,
            subtitle = "Japan-Exclusive Revised SNES Peripheral",
            released = "JP Jan 30, 1998",
            discontinued = "Late 1990s / early 2000s",
            modelCode = "SHVC-042",
            cpu = "Game Boy ICD2 + dedicated quartz crystal",
            memory = "8 KB WRAM · 8 KB VRAM + SNES border tile memory",
            display = "256×224 SNES border + 160×144 GB window",
            audio = "GB PSG + optional SNES SPC700 audio",
            power = "Powered by SNES cartridge slot",
            sales = "Japan-exclusive release",
            accentHex = "#2F5C9A",
            summary = "A Japan-exclusive revision of the Super Game Boy featuring a translucent blue shell, a dedicated quartz crystal oscillator to match true handheld clock speed, a green LED indicator, and a built-in Link Cable port.",
            history = listOf(
                "Jan 30, 1998 — Released exclusively in Japan alongside a dedicated translucent blue casing.",
                "Added an independent crystal oscillator, fixing the original SGB's ~2.4% speed discrepancy.",
                "Added a Game Boy Link Cable port enabling direct Pokémon trading and battles with handhelds.",
                "Shipped with updated boot ROM (sgb2_boot.bin, A = 0xFF) and a distinct default border."
            ),
            wikiSource = "en.wikipedia.org/wiki/Super_Game_Boy#Super_Game_Boy_2"
        ),
        ConsoleType.GBA to Entry(
            console = ConsoleType.GBA,
            subtitle = "32-Bit Handheld · GBA & GBA SP Family",
            released = "GBA: JP Mar 21, 2001 · NA Jun 11, 2001 · EU Jun 22, 2001",
            discontinued = "2010 (global GBA line)",
            modelCode = "AGB-001 · AGS-001 · AGS-101",
            cpu = "32-bit ARM7TDMI (16.78 MHz) + LR35902 compat core",
            memory = "288 KB WRAM (256 KB EWRAM + 32 KB IWRAM) · 96 KB VRAM",
            display = "240×160 px · 3:2 widescreen TFT LCD (32,768 colors)",
            audio = "4-ch GB PSG + dual 8-bit Direct Sound FIFOs",
            power = "GBA: 2× AA · SP: rechargeable Li-ion battery",
            sales = "81.51 million total GBA line (incl. 43.57M GBA SP)",
            accentHex = "#1E6BC8",
            summary = "Nintendo's 32-bit successor to the Game Boy Color delivered a powerful ARM7TDMI processor and 3:2 display while keeping full hardware backward compatibility with GB/GBC games. The GBA SP added a compact clamshell body, illuminated screen, and rechargeable battery.",
            history = listOf(
                "Mar 21, 2001 — Launched in Japan; NA Jun 11, 2001, EU Jun 22, 2001 (China 2004 as iQue Game Boy Advance).",
                "Feb 14, 2003 — GBA SP (AGS-001, frontlit) launched in Japan; NA Mar 23, 2003, EU Mar 28, 2003.",
                "2004 — Wireless Adapter (AGB-015) bundled with Pokémon FireRed/LeafGreen for cable-free multiplayer.",
                "Sep 2005 — Revised backlit GBA SP (AGS-101) introduced alongside the Game Boy Micro; line discontinued in 2010."
            ),
            wikiSource = "en.wikipedia.org/wiki/Game_Boy_Advance_SP"
        )
    )

    fun show(context: Context, console: ConsoleType, onLaunch: () -> Unit) {
        val entry = entries[console] ?: return
        val accent = Color.parseColor(entry.accentHex)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F5EFE2"))
                setStroke(dp(2), Color.parseColor("#C2A982"))
            }
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }

        val badge = TextView(context).apply {
            text = "${console.shortName} · ${entry.modelCode}"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(badge)

        val title = TextView(context).apply {
            text = console.fullName
            textSize = 22f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(Color.parseColor("#2A1F14"))
            setPadding(0, dp(8), 0, dp(2))
        }
        root.addView(title)

        val subtitle = TextView(context).apply {
            text = entry.subtitle
            textSize = 13f
            setTextColor(Color.parseColor("#6D5942"))
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(subtitle)

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Wikipedia infobox-style specs panel
        val specBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#EAE0CD"))
                setStroke(dp(1), Color.parseColor("#CFC0A5"))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        fun addSpec(k: String, v: String) {
            val tv = TextView(context).apply {
                text = "$k: $v"
                textSize = 11.8f
                setTextColor(Color.parseColor("#3B2E1E"))
                setPadding(0, dp(2), 0, dp(2))
            }
            specBox.addView(tv)
        }
        addSpec("Released", entry.released)
        addSpec("Discontinued", entry.discontinued)
        addSpec("CPU", entry.cpu)
        addSpec("Memory", entry.memory)
        addSpec("Display", entry.display)
        addSpec("Audio", entry.audio)
        addSpec("Power", entry.power)
        addSpec("Units sold", entry.sales)
        addSpec("BIOS file", console.biosFileName)
        body.addView(specBox)

        val summaryTitle = TextView(context).apply {
            text = "Overview"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#3E2C1B"))
            setPadding(0, dp(12), 0, dp(4))
        }
        body.addView(summaryTitle)

        val summaryTv = TextView(context).apply {
            text = entry.summary
            textSize = 12.8f
            setLineSpacing(dp(2).toFloat(), 1.15f)
            setTextColor(Color.parseColor("#4A3A28"))
        }
        body.addView(summaryTv)

        val histTitle = TextView(context).apply {
            text = "Release History & Milestones"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#3E2C1B"))
            setPadding(0, dp(12), 0, dp(4))
        }
        body.addView(histTitle)

        for (item in entry.history) {
            val line = TextView(context).apply {
                text = "• $item"
                textSize = 12.3f
                setLineSpacing(dp(1).toFloat(), 1.15f)
                setTextColor(Color.parseColor("#4A3A28"))
                setPadding(0, dp(2), 0, dp(3))
            }
            body.addView(line)
        }

        val sourceTv = TextView(context).apply {
            text = "Source: Wikipedia (${entry.wikiSource})"
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#8A7459"))
            setPadding(0, dp(10), 0, dp(2))
        }
        body.addView(sourceTv)

        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(340)
        ))

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12), 0, 0)
        }
        val closeBtn = TextView(context).apply {
            text = "Close"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#5C4630"))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { dialog.dismiss() }
        }
        val launchBtn = TextView(context).apply {
            text = "Open ${console.shortName}"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(accent)
            }
            setOnClickListener {
                dialog.dismiss()
                onLaunch()
            }
        }
        btnRow.addView(closeBtn)
        btnRow.addView(launchBtn)
        root.addView(btnRow)

        dialog.setContentView(root)
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.90f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }
}

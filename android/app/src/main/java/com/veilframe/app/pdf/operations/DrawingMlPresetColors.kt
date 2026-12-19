package com.veilframe.app.pdf.operations

import java.io.IOException

/** DrawingML named RGB colors. Use the conventional Office RGB value for
 * light goldenrod yellow, not the inconsistent first-edition ECMA value.
 * Unknown names fail rather than silently receiving an arbitrary color.
 *
 * ECMA-376 ST_PresetColorVal; Microsoft Open XML PresetColorValues.
 */
internal object DrawingMlPresetColors {
    private val base=mapOf(
        "aliceBlue" to 0xF0F8FF, "antiqueWhite" to 0xFAEBD7, "aqua" to 0x00FFFF, "aquamarine" to 0x7FFFD4,
        "azure" to 0xF0FFFF, "beige" to 0xF5F5DC, "bisque" to 0xFFE4C4, "black" to 0x000000,
        "blanchedAlmond" to 0xFFEBCD, "blue" to 0x0000FF, "blueViolet" to 0x8A2BE2, "brown" to 0xA52A2A,
        "burlyWood" to 0xDEB887, "cadetBlue" to 0x5F9EA0, "chartreuse" to 0x7FFF00, "chocolate" to 0xD2691E,
        "coral" to 0xFF7F50, "cornflowerBlue" to 0x6495ED, "cornsilk" to 0xFFF8DC, "crimson" to 0xDC143C,
        "cyan" to 0x00FFFF, "deepPink" to 0xFF1493, "deepSkyBlue" to 0x00BFFF, "dimGray" to 0x696969,
        "dkBlue" to 0x00008B, "dkCyan" to 0x008B8B, "dkGoldenrod" to 0xB8860B, "dkGray" to 0xA9A9A9,
        "dkGreen" to 0x006400, "dkKhaki" to 0xBDB76B, "dkMagenta" to 0x8B008B, "dkOliveGreen" to 0x556B2F,
        "dkOrange" to 0xFF8C00, "dkOrchid" to 0x9932CC, "dkRed" to 0x8B0000, "dkSalmon" to 0xE9967A,
        "dkSeaGreen" to 0x8FBC8B, "dkSlateBlue" to 0x483D8B, "dkSlateGray" to 0x2F4F4F, "dkTurquoise" to 0x00CED1,
        "dkViolet" to 0x9400D3, "dodgerBlue" to 0x1E90FF, "firebrick" to 0xB22222, "floralWhite" to 0xFFFAF0,
        "forestGreen" to 0x228B22, "fuchsia" to 0xFF00FF, "gainsboro" to 0xDCDCDC, "ghostWhite" to 0xF8F8FF,
        "gold" to 0xFFD700, "goldenrod" to 0xDAA520, "gray" to 0x808080, "green" to 0x008000,
        "greenYellow" to 0xADFF2F, "honeydew" to 0xF0FFF0, "hotPink" to 0xFF69B4, "indianRed" to 0xCD5C5C,
        "indigo" to 0x4B0082, "ivory" to 0xFFFFF0, "khaki" to 0xF0E68C, "lavender" to 0xE6E6FA,
        "lavenderBlush" to 0xFFF0F5, "lawnGreen" to 0x7CFC00, "lemonChiffon" to 0xFFFACD, "lime" to 0x00FF00,
        "limeGreen" to 0x32CD32, "linen" to 0xFAF0E6, "ltBlue" to 0xADD8E6, "ltCoral" to 0xF08080,
        "ltCyan" to 0xE0FFFF, "ltGoldenrodYellow" to 0xFAFAD2, "ltGray" to 0xD3D3D3, "ltGreen" to 0x90EE90,
        "ltPink" to 0xFFB6C1, "ltSalmon" to 0xFFA07A, "ltSeaGreen" to 0x20B2AA, "ltSkyBlue" to 0x87CEFA,
        "ltSlateGray" to 0x778899, "ltSteelBlue" to 0xB0C4DE, "ltYellow" to 0xFFFFE0, "magenta" to 0xFF00FF,
        "maroon" to 0x800000, "medAquamarine" to 0x66CDAA, "medBlue" to 0x0000CD, "medOrchid" to 0xBA55D3,
        "medPurple" to 0x9370DB, "medSeaGreen" to 0x3CB371, "medSlateBlue" to 0x7B68EE, "medSpringGreen" to 0x00FA9A,
        "medTurquoise" to 0x48D1CC, "medVioletRed" to 0xC71585, "midnightBlue" to 0x191970, "mintCream" to 0xF5FFFA,
        "mistyRose" to 0xFFE4E1, "moccasin" to 0xFFE4B5, "navajoWhite" to 0xFFDEAD, "navy" to 0x000080,
        "oldLace" to 0xFDF5E6, "olive" to 0x808000, "oliveDrab" to 0x6B8E23, "orange" to 0xFFA500,
        "orangeRed" to 0xFF4500, "orchid" to 0xDA70D6, "paleGoldenrod" to 0xEEE8AA, "paleGreen" to 0x98FB98,
        "paleTurquoise" to 0xAFEEEE, "paleVioletRed" to 0xDB7093, "papayaWhip" to 0xFFEFD5, "peachPuff" to 0xFFDAB9,
        "peru" to 0xCD853F, "pink" to 0xFFC0CB, "plum" to 0xDDA0DD, "powderBlue" to 0xB0E0E6,
        "purple" to 0x800080, "red" to 0xFF0000, "rosyBrown" to 0xBC8F8F, "royalBlue" to 0x4169E1,
        "saddleBrown" to 0x8B4513, "salmon" to 0xFA8072, "sandyBrown" to 0xF4A460, "seaGreen" to 0x2E8B57,
        "seaShell" to 0xFFF5EE, "sienna" to 0xA0522D, "silver" to 0xC0C0C0, "skyBlue" to 0x87CEEB,
        "slateBlue" to 0x6A5ACD, "slateGray" to 0x708090, "snow" to 0xFFFAFA, "springGreen" to 0x00FF7F,
        "steelBlue" to 0x4682B4, "tan" to 0xD2B48C, "teal" to 0x008080, "thistle" to 0xD8BFD8,
        "tomato" to 0xFF6347, "turquoise" to 0x40E0D0, "violet" to 0xEE82EE, "wheat" to 0xF5DEB3,
        "white" to 0xFFFFFF, "whiteSmoke" to 0xF5F5F5, "yellow" to 0xFFFF00, "yellowGreen" to 0x9ACD32
    )

    fun resolve(name: String): Int {
        val canonical=when {
            name.startsWith("dark") -> "dk"+name.drop(4)
            name.startsWith("light") -> "lt"+name.drop(5)
            name.startsWith("medium") -> "med"+name.drop(6)
            else -> name
        }.replace("Grey","Gray").let { if(it=="grey") "gray" else it }
        return (base[canonical] ?: throw IOException("Unknown DrawingML preset color: "+name)) or 0xff000000.toInt()
    }
}

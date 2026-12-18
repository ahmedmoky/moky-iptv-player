package tv.mazaj.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val RAINBOW = Brush.horizontalGradient(
    listOf(Color(0xFFE63946), Color(0xFFF4A300), Color(0xFFF2E600), Color(0xFF3DBE5A), Color(0xFF2F7DF6), Color(0xFF8E44AD)),
)

/**
 * Small label for what a film carries (HDR10, Dolby Vision, Dolby Atmos...). Our own drawing, in the spirit of the
 * well-known marks: the official logos are licensed trademarks and are not copied.
 */
@Composable
fun FormatBadge(kind: String) {
    val shape = RoundedCornerShape(5.dp)
    when {
        kind.startsWith("HDR") -> {
            // HDR10 / HDR10+ : bold HDR, light 10, and the spectrum bar under it.
            Column(
                Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max).clip(shape).background(Color(0xFF0B0B0F)).padding(horizontal = 7.dp, vertical = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("HDR", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black)
                    Text(kind.removePrefix("HDR"), color = Color(0xFFBFC5D2), fontSize = 13.sp, fontWeight = FontWeight.Light)
                }
                Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(2.dp)).background(RAINBOW))
            }
        }
        kind.startsWith("Dolby") -> {
            // Dolby Vision / Dolby Atmos / Dolby Digital+ : white outline, the word "Dolby" small above the kind.
            Column(
                Modifier.clip(shape).background(Color(0xFF0B0B0F)).padding(horizontal = 7.dp, vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("DOLBY", color = Color(0xFFBFC5D2), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                Text(kind.removePrefix("Dolby ").uppercase(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
            }
        }
        else -> {
            Box(Modifier.clip(shape).background(Color(0xFF0B0B0F)).padding(horizontal = 7.dp, vertical = 4.dp)) {
                Text(kind.uppercase(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
            }
        }
    }
}

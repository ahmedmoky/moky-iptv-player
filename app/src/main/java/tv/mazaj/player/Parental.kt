package tv.mazaj.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.delay

/** Content warnings, Netflix style, worked out from TMDB's keywords and genres (TMDB has no parents' guide). */
object Warnings {
    private val RULES = listOf(
        "sex" to Regex("nudity|nude|sex|erotic|naked|rape|stripper|prostitut|adultery"),
        "violence" to Regex("violen|gore|bloody|murder|torture|massacre|brutal|serial killer|shootout|war crime"),
        "drugs" to Regex("drug|alcohol|smoking|cocaine|heroin|addict|cannabis|drunk|overdose"),
        "language" to Regex("profanity|swear|vulgar|strong language"),
        "scary" to Regex("horror|ghost|haunted|demon|slasher|possession|zombie|monster"),
    )
    private const val HORROR = 27

    fun detect(keywords: List<String>, genreIds: List<Int>): List<String> {
        val k = keywords.map { it.lowercase() }
        return RULES.filter { (key, rx) -> k.any { rx.containsMatchIn(it) } || (key == "scary" && HORROR in genreIds) }.map { it.first }
    }

    fun label(key: String) = when (key) {
        "sex" -> tr("جنس وعري", "Sex & nudity")
        "violence" -> tr("عنف", "Violence")
        "drugs" -> tr("مخدرات وكحول وتدخين", "Alcohol, drugs & smoking")
        "language" -> tr("ألفاظ نابية", "Strong language")
        "scary" -> tr("مشاهد مخيفة", "Frightening scenes")
        else -> key
    }
}

/** Age limits the household can choose; 18 means "no limit". */
val AGE_LIMITS = listOf(7, 12, 13, 15, 16, 18)

fun ageLimitText(limit: Int) = if (limit >= 18) tr("بدون حد", "No limit") else tr("حتى +$limit", "Up to +$limit")

/**
 * A 4-digit PIN pad that works with a remote. [confirm] asks for the new PIN twice (setting it);
 * otherwise the digits are checked against [expected]. Back closes it through [onDismiss].
 */
@Composable
fun PinDialog(
    title: String,
    expected: String?,
    confirm: Boolean = false,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    var typed by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { focus.requestFocus() } }

    fun press(d: String) {
        if (typed.length >= 4) return
        typed += d
        error = null
        if (typed.length < 4) return
        val pin = typed
        typed = ""
        when {
            confirm && first == null -> first = pin
            confirm -> if (pin == first) onDone(pin) else { first = null; error = tr("الرمزان غير متطابقين، أعد المحاولة", "The codes don't match, try again") }
            pin == expected -> onDone(pin)
            else -> error = tr("رمز خاطئ", "Wrong PIN")
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.clip(RoundedCornerShape(18.dp)).background(Color(0xF71C1C24)).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (confirm && first != null) tr("أعد كتابة الرمز للتأكيد", "Enter it again to confirm") else title,
                color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            )
            Row(Modifier.padding(vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { i -> Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < typed.length) Color.White else Color(0xFF4A4A55))) }
            }
            Text(error ?: " ", color = C.red, fontSize = 14.sp)
            val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "✕"))
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                keys.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { k ->
                            Surface(
                                onClick = {
                                    when (k) { "⌫" -> typed = typed.dropLast(1); "✕" -> onDismiss(); else -> press(k) }
                                },
                                modifier = Modifier.width(76.dp).then(if (k == "5") Modifier.focusRequester(focus) else Modifier),
                                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                                colors = ClickableSurfaceDefaults.colors(
                                    containerColor = C.card, contentColor = Color.White,
                                    focusedContainerColor = Color.White, focusedContentColor = Color.Black,
                                ),
                            ) { Box(Modifier.padding(vertical = 12.dp), contentAlignment = Alignment.Center) { Text(k, fontSize = 22.sp, fontWeight = FontWeight.Bold) } }
                        }
                    }
                }
            }
        }
    }
}

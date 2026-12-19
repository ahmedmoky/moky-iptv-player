package tv.mazaj.player

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The subscription's hosts: the app uses the first that works and moves to the next when one fails.
 * Plain Android views, like the sign-in screen, so the TV keyboard works for typing an address.
 */
class ServersActivity : BaseActivity() {
    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val results = HashMap<String, Long>()
    private var testing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireAccount()) return
        prefs = Prefs(this)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(48), px(36), px(48), px(36))
        }
        col.addView(TextView(this).apply {
            text = tr("السيرفرات", "Servers")
            setTextColor(0xFFFFFFFF.toInt()); textSize = 32f; setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = tr(
                "لو اشتراكك له أكثر من عنوان، أضفها هنا. البرنامج يستخدم أول سيرفر شغال، ولو وقع أو النت فيه مشكلة يحوّل للي بعده لوحده. اضغط على سيرفر لتغيير ترتيبه أو حذفه.",
                "If your subscription has more than one address, add them here. The app uses the first server that works and switches to the next by itself when one fails. Press a server to reorder or delete it.",
            )
            setTextColor(ContextCompat.getColor(context, R.color.muted)); textSize = 16f
            setPadding(0, px(8), 0, px(16))
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)

        val field = EditText(this, null, 0, R.style.TvField).apply {
            hint = tr("عنوان سيرفر جديد (مثال: http://example.com:8080)", "New server address (e.g. http://example.com:8080)")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            textDirection = View.TEXT_DIRECTION_LTR
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
        }
        col.addView(field, LinearLayout.LayoutParams(px(640), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(18) })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(18), 0, 0) }
        val add = Button(this, null, 0, R.style.TvButton).apply { text = tr("إضافة", "Add") }
        val test = Button(this, null, 0, R.style.TvButton).apply { text = tr("اختبار الكل", "Test all") }
        buttons.addView(add); buttons.addView(test)
        col.addView(buttons)
        status = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.muted)); textSize = 16f
            setPadding(0, px(16), 0, 0)
        }
        col.addView(status)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg))
            addView(col)
        })

        add.setOnClickListener {
            val typed = field.text.toString()
            // Several addresses can be typed at once, separated by spaces, commas or new lines.
            val parts = typed.split(Regex("[\\s,]+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) { status.text = tr("اكتب عنوان السيرفر", "Type a server address"); return@setOnClickListener }
            val good = parts.mapNotNull { runCatching { Xtream.normalize(it) }.getOrNull() }
            if (good.isEmpty()) { status.text = tr("عنوان السيرفر غير صحيح", "Invalid server address"); return@setOnClickListener }
            save(hosts() + good)
            field.setText("")
            status.text = tr("تمت الإضافة. جاري الاختبار…", "Added. Testing…")
            testAll()
        }
        test.setOnClickListener { testAll() }
        render()
        testAll()
    }

    private fun hosts(): List<String> = runCatching { Repo.api.hosts }.getOrDefault(prefs.hosts)

    private fun save(list: List<String>) {
        val l = list.distinct()
        prefs.hosts = l
        // The host in use stays in use if it is still listed; otherwise the first one.
        if (prefs.server !in l) prefs.server = l.firstOrNull().orEmpty()
        Repo.updateHosts(this)
        render()
    }

    private fun render() {
        list.removeAllViews()
        val dp = resources.displayMetrics.density
        val hs = hosts()
        val current = runCatching { Repo.api.base }.getOrDefault(prefs.server)
        hs.forEachIndexed { i, h ->
            val r = results[h]
            val state = when {
                r == null -> if (testing) tr("جاري الاختبار…", "testing…") else ""
                r < 0 -> tr("لا يعمل", "not working")
                else -> "$r ms"
            }
            val b = Button(this, null, 0, R.style.TvButton).apply {
                text = buildString {
                    append("${i + 1}.  ").append(h)
                    if (h == current) append("   ●  ").append(tr("المستخدم الآن", "in use"))
                    if (state.isNotEmpty()) append("   ·  ").append(state)
                }
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textDirection = View.TEXT_DIRECTION_LTR
                setTextColor(if (r != null && r < 0) 0xFFFF6B6B.toInt() else 0xFFFFFFFF.toInt())
                setOnClickListener { actions(h) }
            }
            list.addView(b, LinearLayout.LayoutParams((640 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        }
    }

    private fun actions(h: String) {
        val hs = hosts()
        val i = hs.indexOf(h)
        val opts = mutableListOf<Pair<String, () -> Unit>>()
        opts += tr("استخدمه الآن", "Use it now") to {
            val ms = results[h]
            if (ms != null && ms < 0) status.text = tr("هذا السيرفر لم يعمل في آخر اختبار", "This server did not work in the last test")
            prefs.server = h
            Repo.updateHosts(this)
            render()
        }
        if (i > 0) opts += tr("اجعله الأول", "Move to the top") to { save(listOf(h) + hs.filter { it != h }) }
        if (hs.size > 1) opts += tr("احذفه", "Delete") to { save(hs.filter { it != h }) }
        AlertDialog.Builder(this)
            .setTitle(h)
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton(tr("إلغاء", "Cancel"), null)
            .show()
    }

    private fun testAll() {
        if (testing) return
        testing = true
        results.clear()
        render()
        lifecycleScope.launch {
            val api = runCatching { Repo.api }.getOrNull()
            val hs = hosts()
            val r = withContext(Dispatchers.IO) {
                hs.map { h -> async { h to (api?.probe(h) ?: -1L) } }.awaitAll()
            }
            results.putAll(r)
            testing = false
            val ok = r.count { it.second >= 0 }
            status.text = tr("$ok من ${hs.size} شغالين", "$ok of ${hs.size} working")
            render()
        }
    }
}

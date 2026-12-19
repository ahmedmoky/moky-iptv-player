package tv.mazaj.player

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sign-in with an Xtream Codes account (plain Android views: the TV keyboard works best with them). */
class LoginActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        val p = Prefs(this)
        val server = findViewById<EditText>(R.id.server)
        val user = findViewById<EditText>(R.id.user)
        val pass = findViewById<EditText>(R.id.pass)
        val go = findViewById<Button>(R.id.go)
        val lang = findViewById<Button>(R.id.lang)
        val status = findViewById<TextView>(R.id.status)
        findViewById<TextView>(R.id.subtitle).text = tr("سجّل دخولك بحساب Xtream Codes", "Sign in with your Xtream Codes account")
        server.hint = tr("عنوان السيرفر (مثال: http://example.com:8080)", "Server URL (e.g. http://example.com:8080)")
        user.hint = tr("اسم المستخدم", "Username")
        pass.hint = tr("كلمة السر", "Password")
        go.text = tr("دخول", "Sign in")
        lang.text = if (Lang.ar) "English" else "العربية"
        server.setText(p.server)
        user.setText(p.user)
        lang.setOnClickListener {
            p.lang = if (Lang.ar) "en" else "ar"
            recreate()
        }
        go.setOnClickListener {
            val s = server.text.toString().trim()
            val u = user.text.toString().trim()
            val pw = pass.text.toString().trim()
            if (s.isEmpty() || u.isEmpty() || pw.isEmpty()) {
                status.text = tr("اكتب عنوان السيرفر واسم المستخدم وكلمة السر", "Enter the server, username and password")
                return@setOnClickListener
            }
            go.isEnabled = false
            status.text = tr("جاري التحقق من الحساب…", "Checking your account…")
            lifecycleScope.launch {
                try {
                    val api = Xtream(s, u, pw)
                    val acc = withContext(Dispatchers.IO) { api.account() }
                    // Signing in again with the same account keeps its other hosts.
                    val keep = if (p.user == u) p.hosts.filter { it != api.base } else emptyList()
                    p.server = api.base
                    p.hosts = listOf(api.base) + keep
                    p.user = u
                    p.pass = pw
                    p.expires = acc.expires
                    p.maxConnections = acc.maxConnections
                    Repo.clearCache(this@LoginActivity)
                    Repo.reset()
                    Repo.ensure(this@LoginActivity)
                    startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                    finish()
                } catch (e: Exception) {
                    status.text = "${tr("فشل الدخول", "Sign-in failed")}: ${e.message ?: e.javaClass.simpleName}"
                    go.isEnabled = true
                }
            }
        }
    }
}

package com.multimuse.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * MultiMuse Android MVP (第一版).
 *
 * Card wall of Muse accounts; each account gets its own WebView bound to
 * its own AndroidX Webkit profile (ProfileStore) BEFORE any page loads, so
 * cookies/storage/login state stay isolated per account — the Android
 * equivalent of the desktop build's per-account WebView2 folders. Quota is
 * read with the same method as desktop 1.0.7 (see QuotaBridge), shown as
 * remaining percent with an honest read timestamp. Extra/top-up tokens are
 * deliberately not shown.
 *
 * Approach informed by MIT-licensed muse-switcher / muse-switcher-indo /
 * muse-multi; this code is written from scratch, no third-party app code
 * is bundled.
 */
class MainActivity : Activity() {

    data class Account(
        val id: String,
        var name: String,
        var quotaLeft: Int? = null,        // remaining percent 0-100
        var quotaReset: String? = null,    // e.g. "1/6"
        var quotaReadAt: Long = 0L,        // epoch millis of last good read
        var status: String = "待登录 · 点卡片登录", // 登录正常 / 待登录 / 读取中 / 读取失败
        var email: String = ""
    )

    private val accounts = mutableListOf<Account>()
    private val webViews = mutableMapOf<String, WebView>()
    private val pageLoaded = mutableSetOf<String>()
    private val lastCheckAt = mutableMapOf<String, Long>()
    private val pendingQuota = mutableMapOf<String, String>() // requestId -> accountId
    private val logLines = mutableListOf<String>()

    private lateinit var root: FrameLayout
    private lateinit var pageHost: FrameLayout
    private lateinit var tabBar: LinearLayout
    private lateinit var homeCards: LinearLayout
    private lateinit var manageList: LinearLayout
    private lateinit var logText: TextView
    private lateinit var chatHost: FrameLayout
    private lateinit var chatTitle: TextView
    private lateinit var banner: TextView

    private var currentTab = 0
    private var searchQuery = ""
    private var onlyPending = false
    private lateinit var pendingCapsule: TextView
    private var openAccountId: String? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private var multiProfileOk = false
    private var docStartOk = false
    private var webMessageOk = false

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("multimuse", MODE_PRIVATE) }

    private val colors = intArrayOf(
        Color.rgb(46, 125, 91), Color.rgb(201, 111, 46), Color.rgb(58, 110, 165),
        Color.rgb(122, 82, 190), Color.rgb(190, 60, 90), Color.rgb(140, 110, 40)
    )
    private val ink = Color.rgb(38, 34, 28)
    private val muted = Color.rgb(120, 112, 100)
    private val paper = Color.rgb(247, 243, 236)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selfCheck()
        loadAccounts()
        loadLog()
        buildUi()
        // Preload every account hidden so login state + quota work without
        // tapping each card first (same as desktop build).
        accounts.forEachIndexed { i, a ->
            handler.postDelayed({ ensureWebView(a) }, 400L * i)
        }
        handler.postDelayed({ refreshAllQuota(manual = false) }, 6000)
        addLog("App 启动，自检：多账号隔离=${if (multiProfileOk) "支持" else "不支持"}")
        // 打开自动检查更新（有新版才弹窗，失败静默）
        handler.postDelayed({ UpdateChecker.check(this, manual = false) { addLog(it) } }, 3000)
    }

    override fun onResume() {
        super.onResume()
        // Returning to the app refreshes quota (throttled inside).
        if (openAccountId == null && currentTab == 0) {
            handler.postDelayed({ refreshAllQuota(manual = false) }, 800)
        }
    }

    override fun onDestroy() {
        webViews.values.forEach { it.destroy() }
        super.onDestroy()
    }

    // ---------- self check ----------

    private fun selfCheck() {
        multiProfileOk = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        docStartOk = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        webMessageOk = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    }

    private fun webViewVersion(): String = try {
        val pkg = WebViewCompat.getCurrentWebViewPackage(this)
        if (pkg != null) "${pkg.packageName} ${pkg.versionName}" else "未知"
    } catch (e: Exception) {
        "未知"
    }

    // ---------- persistence ----------

    private fun loadAccounts() {
        val raw = prefs.getString("accounts", null)
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    accounts.add(
                        Account(
                            id = o.getString("id"),
                            name = o.optString("name", "账号"),
                            quotaLeft = if (o.has("left") && !o.isNull("left")) o.getInt("left") else null,
                            quotaReset = o.optString("reset", "").ifEmpty { null },
                            quotaReadAt = o.optLong("readAt", 0L),
                            status = if (o.optLong("readAt", 0L) > 0) "登录正常" else "待登录 · 点卡片登录",
                            email = o.optString("email", "")
                        )
                    )
                }
            } catch (e: Exception) {
                accounts.clear()
            }
        }
        if (accounts.isEmpty()) {
            listOf("司理理", "婉儿", "海棠朵朵").forEach {
                accounts.add(Account(id = UUID.randomUUID().toString(), name = it))
            }
            saveAccounts()
        }
    }

    private fun saveAccounts() {
        val arr = JSONArray()
        for (a in accounts) {
            val o = JSONObject()
            o.put("id", a.id)
            o.put("name", a.name)
            if (a.quotaLeft != null) o.put("left", a.quotaLeft)
            if (a.quotaReset != null) o.put("reset", a.quotaReset)
            o.put("readAt", a.quotaReadAt)
            o.put("email", a.email)
            arr.put(o)
        }
        prefs.edit().putString("accounts", arr.toString()).apply()
    }

    private fun loadLog() {
        val raw = prefs.getString("log", "") ?: ""
        if (raw.isNotEmpty()) logLines.addAll(raw.split("\n").takeLast(100))
    }

    private fun addLog(msg: String) {
        val t = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
        logLines.add("$t  $msg")
        while (logLines.size > 100) logLines.removeAt(0)
        prefs.edit().putString("log", logLines.joinToString("\n")).apply()
        if (::logText.isInitialized) logText.text = logLines.reversed().joinToString("\n")
    }

    // ---------- UI scaffolding ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, color: Int = ink, bold: Boolean = false): TextView {
        val tv = TextView(this)
        tv.text = s
        tv.textSize = size
        tv.setTextColor(color)
        if (bold) tv.typeface = Typeface.DEFAULT_BOLD
        return tv
    }

    private fun rounded(bg: Int, radiusDp: Int = 16): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(radiusDp).toFloat()
        d.setColor(bg)
        return d
    }

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(paper)

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        // targetSdk 35 draws edge-to-edge: keep title/banner below the
        // status bar and the tab bar above the navigation bar.
        root.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val top = insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            val bottom = insets.systemWindowInsetBottom
            column.setPadding(0, top, 0, 0)
            if (::tabBar.isInitialized) {
                tabBar.setPadding(0, 0, 0, bottom)
                tabBar.layoutParams = LinearLayout.LayoutParams(-1, dp(58) + bottom)
            }
            insets
        }

        banner = text("", 13f, Color.WHITE)
        banner.setPadding(dp(14), dp(8), dp(14), dp(8))
        banner.setBackgroundColor(Color.rgb(176, 48, 48))
        banner.visibility = View.GONE
        if (!multiProfileOk) {
            banner.text = "警告：这台手机的 WebView 不支持多账号隔离，账号登录态会互相影响。请先到应用商店更新 Android System WebView / Chrome，再回来登录。"
            banner.visibility = View.VISIBLE
        }
        column.addView(banner, LinearLayout.LayoutParams(-1, -2))

        pageHost = FrameLayout(this)
        column.addView(pageHost, LinearLayout.LayoutParams(-1, 0, 1f))

        tabBar = LinearLayout(this)
        tabBar.orientation = LinearLayout.HORIZONTAL
        tabBar.setBackgroundColor(Color.WHITE)
        tabBar.elevation = dp(6).toFloat()
        column.addView(tabBar, LinearLayout.LayoutParams(-1, dp(58)))

        val tabs = listOf("首页", "群聊", "账号管理", "任务记录", "设置")
        val tabIcons = listOf(R.drawable.ic_tab_home, R.drawable.ic_tab_chat, R.drawable.ic_tab_people, R.drawable.ic_tab_clock, R.drawable.ic_tab_gear)
        tabs.forEachIndexed { i, label ->
            val b = text(label, 12f, muted)
            b.gravity = Gravity.CENTER
            val icon = getDrawable(tabIcons[i])?.mutate()
            icon?.setTint(muted)
            icon?.setBounds(0, 0, dp(22), dp(22))
            b.setCompoundDrawables(null, icon, null, null)
            b.compoundDrawablePadding = dp(2)
            b.setOnClickListener { showTab(i) }
            tabBar.addView(b, LinearLayout.LayoutParams(0, -1, 1f))
        }

        buildHomePage()
        buildGroupPage()
        buildManagePage()
        buildLogPage()
        buildSettingsPage()
        buildChatPage()

        setContentView(root)
        showTab(0)
    }

    private fun page(index: Int): FrameLayout {
        val f = FrameLayout(this)
        f.tag = "page$index"
        f.visibility = View.GONE
        pageHost.addView(f, FrameLayout.LayoutParams(-1, -1))
        return f
    }

    private fun showTab(index: Int) {
        currentTab = index
        openAccountId = null
        for (i in 0 until pageHost.childCount) {
            val child = pageHost.getChildAt(i)
            child.visibility = if (child.tag == "page$index") View.VISIBLE else View.GONE
        }
        for (i in 0 until tabBar.childCount) {
            val tv = tabBar.getChildAt(i) as TextView
            tv.setTextColor(if (i == index) colors[0] else muted)
            tv.compoundDrawables[1]?.setTint(if (i == index) colors[0] else muted)
            tv.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        if (index == 0) {
            rebuildCards()
            handler.postDelayed({ refreshAllQuota(manual = false) }, 600)
        }
        if (index == 2) rebuildManage()
    }

    private fun header(parent: LinearLayout, title: String, sub: String, actionLabel: String?, action: (() -> Unit)?) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(18), dp(16), dp(18), dp(6))
        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        titles.addView(text(title, 24f, ink, bold = true))
        titles.addView(text(sub, 13f, muted))
        row.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        if (actionLabel != null && action != null) {
            val b = Button(this)
            b.text = actionLabel
            b.textSize = 14f
            b.setTextColor(Color.WHITE)
            b.background = rounded(colors[0], 20)
            b.setPadding(dp(16), dp(6), dp(16), dp(6))
            b.setOnClickListener { action() }
            row.addView(b, LinearLayout.LayoutParams(-2, -2))
        }
        parent.addView(row)
    }

    // ---------- home / cards ----------

    private fun circleButton(label: String, sizeSp: Float): TextView {
        val b = text(label, sizeSp, ink, bold = true)
        b.gravity = Gravity.CENTER
        b.background = rounded(Color.WHITE, 28)
        b.elevation = dp(2).toFloat()
        b.isClickable = true
        return b
    }

    private fun buildHomePage() {
        val p = page(0)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        p.addView(column, FrameLayout.LayoutParams(-1, -1))

        // Top bar like the reference: round menu | Muse / 多账号终端 | round +
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(16), dp(12), dp(16), dp(4))
        val menu = circleButton("☰", 17f)
        menu.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("MultiMuse")
                .setItems(arrayOf("刷新额度", "账号管理", "设置")) { _, which ->
                    when (which) {
                        0 -> { refreshAllQuota(manual = true); toast("正在刷新额度…") }
                        1 -> showTab(2)
                        else -> showTab(4)
                    }
                }
                .show()
        }
        top.addView(menu, LinearLayout.LayoutParams(dp(46), dp(46)))
        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        titles.gravity = Gravity.CENTER_HORIZONTAL
        val title = text("Muse", 24f, ink, bold = true)
        title.gravity = Gravity.CENTER
        titles.addView(title)
        val sub = text("多账号终端", 12f, muted)
        sub.gravity = Gravity.CENTER
        titles.addView(sub)
        top.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val add = circleButton("＋", 20f)
        add.setOnClickListener { addAccount() }
        top.addView(add, LinearLayout.LayoutParams(dp(46), dp(46)))
        column.addView(top)

        // Search + pending capsule
        val searchRow = LinearLayout(this)
        searchRow.orientation = LinearLayout.HORIZONTAL
        searchRow.gravity = Gravity.CENTER_VERTICAL
        searchRow.setPadding(dp(16), dp(10), dp(16), dp(4))
        val search = EditText(this)
        search.hint = "⌕  编号、名字或尾号"
        search.textSize = 14f
        search.setSingleLine(true)
        search.background = rounded(Color.WHITE, 24)
        search.setPadding(dp(16), dp(10), dp(16), dp(10))
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) {
                searchQuery = e?.toString()?.trim() ?: ""
                rebuildCards()
            }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
        })
        searchRow.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        pendingCapsule = text("", 13f, muted)
        pendingCapsule.gravity = Gravity.CENTER
        pendingCapsule.background = rounded(Color.WHITE, 24)
        pendingCapsule.setPadding(dp(14), dp(11), dp(14), dp(11))
        pendingCapsule.isClickable = true
        pendingCapsule.setOnClickListener {
            onlyPending = !onlyPending
            rebuildCards()
        }
        val capLp = LinearLayout.LayoutParams(-2, -2)
        capLp.leftMargin = dp(10)
        searchRow.addView(pendingCapsule, capLp)
        column.addView(searchRow)

        val scroll = ScrollView(this)
        homeCards = LinearLayout(this)
        homeCards.orientation = LinearLayout.VERTICAL
        homeCards.setPadding(dp(14), dp(8), dp(14), dp(18))
        scroll.addView(homeCards)
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        rebuildCards()
    }

    private fun isPending(a: Account): Boolean = a.quotaReadAt == 0L

    private fun rebuildCards() {
        if (!::homeCards.isInitialized) return
        if (::pendingCapsule.isInitialized) {
            val n = accounts.count { isPending(it) }
            pendingCapsule.text = "待登录 $n"
            pendingCapsule.setTextColor(if (onlyPending) colors[0] else muted)
        }
        homeCards.removeAllViews()
        val visible = accounts.withIndex().filter { (i, a) ->
            (!onlyPending || isPending(a)) &&
                (searchQuery.isEmpty() || a.name.contains(searchQuery) ||
                    (i + 1).toString() == searchQuery || a.email.contains(searchQuery))
        }
        if (visible.isEmpty()) {
            val empty = text("没有符合的账号", 14f, muted)
            empty.gravity = Gravity.CENTER
            empty.setPadding(0, dp(30), 0, 0)
            homeCards.addView(empty)
        }
        visible.chunked(2).forEach { pair ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            pair.forEachIndexed { j, (i, a) ->
                val card = cardView(i, a)
                val lp = LinearLayout.LayoutParams(0, -2, 1f)
                if (j == 0) lp.rightMargin = dp(6) else lp.leftMargin = dp(6)
                lp.bottomMargin = dp(12)
                card.layoutParams = lp
                row.addView(card)
            }
            if (pair.size == 1) {
                val spacer = View(this)
                val lp = LinearLayout.LayoutParams(0, 1, 1f)
                lp.leftMargin = dp(6)
                row.addView(spacer, lp)
            }
            homeCards.addView(row)
        }
        val tip = text("额度只读页面数据，不调用模型、不扣额度。读不到时保留上次值并标注读取时间。长按卡片可填邮箱。", 12f, muted)
        tip.setPadding(dp(6), dp(4), dp(6), 0)
        homeCards.addView(tip)
    }

    private fun cardView(index: Int, a: Account): View {
        val accent = colors[index % colors.size]
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(Color.WHITE, 20)
        card.elevation = dp(3).toFloat()
        card.setPadding(dp(14), dp(14), dp(14), dp(12))
        card.isClickable = true
        card.setOnClickListener { openChat(a) }
        card.setOnLongClickListener { editEmail(a); true }

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        val badge = text("${index + 1}", 16f, Color.WHITE, bold = true)
        badge.gravity = Gravity.CENTER
        badge.background = rounded(accent, 11)
        top.addView(badge, LinearLayout.LayoutParams(dp(38), dp(38)))
        val names = LinearLayout(this)
        names.orientation = LinearLayout.VERTICAL
        names.setPadding(dp(9), 0, 0, 0)
        names.addView(text(a.name, 16f, ink, bold = true))
        val (statusLabel, statusColor) = when {
            a.status == "登录正常" -> "● 网络在线" to colors[0]
            a.status == "读取中" -> "● 读取中" to muted
            a.status.startsWith("读取失败") -> "● 读取失败" to Color.rgb(176, 48, 48)
            else -> "● 待登录" to Color.rgb(201, 111, 46)
        }
        names.addView(text(statusLabel, 12f, statusColor))
        top.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(top)

        val sub = text(
            if (isPending(a)) "点卡片登录" else "系统网络 · 登录正常", 12f, muted
        )
        sub.setPadding(0, dp(9), 0, 0)
        card.addView(sub)

        val quotaRow = LinearLayout(this)
        quotaRow.orientation = LinearLayout.HORIZONTAL
        quotaRow.gravity = Gravity.CENTER_VERTICAL
        quotaRow.setPadding(0, dp(10), 0, 0)
        quotaRow.addView(text("免费方案剩余", 13f, muted), LinearLayout.LayoutParams(0, -2, 1f))
        val leftText = if (a.quotaLeft != null) "${a.quotaLeft}%" else "—"
        quotaRow.addView(text(leftText, 16f, accent, bold = true))
        card.addView(quotaRow)

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progress = a.quotaLeft ?: 0
        bar.progressTintList = android.content.res.ColorStateList.valueOf(
            when {
                (a.quotaLeft ?: 100) <= 15 -> Color.rgb(176, 48, 48)
                (a.quotaLeft ?: 100) <= 35 -> Color.rgb(201, 111, 46)
                else -> accent
            }
        )
        val barLp = LinearLayout.LayoutParams(-1, dp(5))
        barLp.topMargin = dp(6)
        card.addView(bar, barLp)

        val meta = LinearLayout(this)
        meta.orientation = LinearLayout.HORIZONTAL
        meta.setPadding(0, dp(8), 0, 0)
        meta.addView(text("网页读取", 12f, muted), LinearLayout.LayoutParams(0, -2, 1f))
        val readAt = if (a.quotaReadAt > 0)
            SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(a.quotaReadAt))
        else "尚未读取"
        meta.addView(text(readAt, 12f, muted))
        card.addView(meta)

        if (a.quotaReset != null) {
            val reset = text("${a.quotaReset} 重置", 12f, muted)
            reset.setPadding(0, dp(3), 0, 0)
            card.addView(reset)
        }

        val emailRow = text(
            "⚿ " + if (a.email.isNotEmpty()) a.email else "邮箱待填写（长按填写）",
            12f, if (a.email.isNotEmpty()) accent else muted
        )
        emailRow.setPadding(0, dp(9), 0, 0)
        emailRow.setSingleLine(true)
        emailRow.ellipsize = android.text.TextUtils.TruncateAt.END
        card.addView(emailRow)
        return card
    }

    private fun editEmail(a: Account) {
        val input = EditText(this)
        input.hint = "登录邮箱（只作标记，可不填）"
        input.setText(a.email)
        AlertDialog.Builder(this)
            .setTitle("${a.name} 的邮箱")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                a.email = input.text.toString().trim()
                saveAccounts()
                rebuildCards()
                rebuildManage()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- other tabs ----------

    private fun simplePage(index: Int, title: String, sub: String, body: String) {
        val p = page(index)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        p.addView(column, FrameLayout.LayoutParams(-1, -1))
        header(column, title, sub, null, null)
        val tv = text(body, 15f, ink)
        tv.setPadding(dp(18), dp(12), dp(18), dp(12))
        tv.setLineSpacing(dp(4).toFloat(), 1f)
        column.addView(tv)
    }

    private fun buildGroupPage() {
        simplePage(
            1, "群聊", "第二版",
            "群聊放第二版做。\n\n计划：一句话同时发给司理理、婉儿、海棠朵朵，三个账号的回复汇总到这里。\n\n第一版先把三账号登录切换和额度跑稳。"
        )
    }

    private fun buildManagePage() {
        val p = page(2)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        p.addView(column, FrameLayout.LayoutParams(-1, -1))
        header(column, "账号管理", "增删、改名", "＋ 添加账号") { addAccount() }
        val scroll = ScrollView(this)
        manageList = LinearLayout(this)
        manageList.orientation = LinearLayout.VERTICAL
        manageList.setPadding(dp(14), dp(6), dp(14), dp(18))
        scroll.addView(manageList)
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        rebuildManage()
    }

    private fun rebuildManage() {
        if (!::manageList.isInitialized) return
        manageList.removeAllViews()
        accounts.forEachIndexed { i, a ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = rounded(Color.WHITE, 14)
            row.setPadding(dp(14), dp(10), dp(10), dp(10))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.bottomMargin = dp(10)
            row.layoutParams = lp
            row.addView(
                text("${i + 1}. ${a.name}", 16f, ink, bold = true),
                LinearLayout.LayoutParams(0, -2, 1f)
            )
            val emailBtn = Button(this)
            emailBtn.text = "邮箱"
            emailBtn.setOnClickListener { editEmail(a) }
            row.addView(emailBtn)
            val rename = Button(this)
            rename.text = "重命名"
            rename.setOnClickListener { renameAccount(a) }
            row.addView(rename)
            val del = Button(this)
            del.text = "删除"
            del.setOnClickListener { deleteAccount(a) }
            row.addView(del)
            manageList.addView(row)
        }
        val tip = text("删除账号只删卡片，不会自动退出该账号的网页登录；重新添加同名账号会是新的登录容器。", 12f, muted)
        tip.setPadding(dp(6), dp(6), dp(6), 0)
        manageList.addView(tip)
    }

    private fun buildLogPage() {
        val p = page(3)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        p.addView(column, FrameLayout.LayoutParams(-1, -1))
        header(column, "任务记录", "额度读取与运行日志", null, null)
        val scroll = ScrollView(this)
        logText = text(logLines.reversed().joinToString("\n"), 13f, ink)
        logText.setPadding(dp(18), dp(10), dp(18), dp(18))
        logText.setLineSpacing(dp(3).toFloat(), 1f)
        scroll.addView(logText)
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun buildSettingsPage() {
        val p = page(4)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        p.addView(column, FrameLayout.LayoutParams(-1, -1))
        header(column, "设置", "自检与说明", null, null)
        val body = StringBuilder()
        body.append("版本：MultiMuse 安卓版 ${UpdateChecker.currentVersionName(this)}\n\n")
        body.append("自检结果\n")
        body.append("· 多账号隔离（MULTI_PROFILE）：${if (multiProfileOk) "支持" else "不支持"}\n")
        body.append("· 页面脚本注入（DOCUMENT_START_SCRIPT）：${if (docStartOk) "支持" else "不支持"}\n")
        body.append("· 额度回传（WEB_MESSAGE_LISTENER）：${if (webMessageOk) "支持" else "不支持"}\n")
        body.append("· WebView 内核：${webViewVersion()}\n\n")
        body.append("说明\n")
        body.append("· 每个账号独立登录容器，互不串号；首次逐个点卡片登录一次，之后免登录切换。\n")
        body.append("· 额度启动查一次、回首页刷新、也可手动刷新；只读页面数据，不扣额度。\n")
        body.append("· 覆盖安装新版 APK 会保留登录态；卸载 App 会清掉全部登录。\n")
        body.append("· 群聊第二版再做。")
        val tv = text(body.toString(), 15f, ink)
        tv.setPadding(dp(18), dp(12), dp(18), dp(12))
        tv.setLineSpacing(dp(4).toFloat(), 1f)
        val updateBtn = Button(this)
        updateBtn.text = "检查更新（当前 ${UpdateChecker.currentVersionName(this)}）"
        updateBtn.setOnClickListener {
            UpdateChecker.check(this, manual = true) { addLog(it) }
        }
        val btnWrap = LinearLayout(this)
        btnWrap.setPadding(dp(18), dp(4), dp(18), dp(4))
        btnWrap.addView(updateBtn, LinearLayout.LayoutParams(-1, -2))
        column.addView(btnWrap)
        val scroll = ScrollView(this)
        scroll.addView(tv)
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    // ---------- chat page ----------

    private fun buildChatPage() {
        val p = page(9)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        p.addView(column, FrameLayout.LayoutParams(-1, -1))

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(Color.WHITE)
        bar.setPadding(dp(8), dp(6), dp(8), dp(6))
        val back = Button(this)
        back.text = "‹ 返回"
        back.setOnClickListener { showTab(0) }
        bar.addView(back)
        chatTitle = text("", 17f, ink, bold = true)
        chatTitle.gravity = Gravity.CENTER
        bar.addView(chatTitle, LinearLayout.LayoutParams(0, -2, 1f))
        val refresh = Button(this)
        refresh.text = "刷新额度"
        refresh.setOnClickListener {
            val a = accounts.firstOrNull { it.id == openAccountId }
            if (a != null) {
                refreshQuota(a, manual = true)
                toast("正在刷新 ${a.name} 的额度…")
            }
        }
        bar.addView(refresh)
        column.addView(bar)

        chatHost = FrameLayout(this)
        column.addView(chatHost, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun openChat(a: Account) {
        if (!multiProfileOk) {
            toast("警告：本机 WebView 不支持多账号隔离，登录态可能串号")
        }
        val wv = ensureWebView(a)
        openAccountId = a.id
        currentTab = 9
        for (i in 0 until pageHost.childCount) {
            val child = pageHost.getChildAt(i)
            child.visibility = if (child.tag == "page9") View.VISIBLE else View.GONE
        }
        chatTitle.text = a.name
        // Move this account's WebView into the chat host; others stay
        // attached to the hidden preload host so they keep their state.
        (wv.parent as? ViewGroup)?.removeView(wv)
        // Re-park the previously open account's WebView hidden in root so
        // it stays attached (detached WebViews can lose JS/login state).
        while (chatHost.childCount > 0) {
            val old = chatHost.getChildAt(0)
            chatHost.removeView(old)
            old.visibility = View.INVISIBLE
            root.addView(old, FrameLayout.LayoutParams(1, 1))
        }
        chatHost.addView(wv, FrameLayout.LayoutParams(-1, -1))
        wv.visibility = View.VISIBLE
        wv.onResume()
        addLog("打开账号：${a.name}")
    }

    // ---------- account management actions ----------

    private fun addAccount() {
        val input = EditText(this)
        input.hint = "账号名字"
        AlertDialog.Builder(this)
            .setTitle("添加账号")
            .setView(input)
            .setPositiveButton("添加") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "新账号" }
                val a = Account(id = UUID.randomUUID().toString(), name = name)
                accounts.add(a)
                saveAccounts()
                rebuildCards()
                rebuildManage()
                ensureWebView(a)
                addLog("添加账号：$name")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renameAccount(a: Account) {
        val input = EditText(this)
        input.setText(a.name)
        AlertDialog.Builder(this)
            .setTitle("重命名")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    a.name = name
                    saveAccounts()
                    rebuildCards()
                    rebuildManage()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteAccount(a: Account) {
        AlertDialog.Builder(this)
            .setTitle("删除账号")
            .setMessage("删除「${a.name}」的卡片？网页登录容器会一并清除。")
            .setPositiveButton("删除") { _, _ ->
                webViews.remove(a.id)?.let { wv ->
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
                if (multiProfileOk) {
                    try {
                        ProfileStore.getInstance().deleteProfile("mm_" + a.id.replace("-", ""))
                    } catch (e: Exception) { /* profile may not exist */ }
                }
                accounts.remove(a)
                saveAccounts()
                rebuildCards()
                rebuildManage()
                addLog("删除账号：${a.name}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- WebView per account ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(a: Account): WebView {
        webViews[a.id]?.let { return it }
        val wv = WebView(this)

        // Bind the isolated profile BEFORE loading anything.
        if (multiProfileOk) {
            try {
                val profileName = "mm_" + a.id.replace("-", "")
                ProfileStore.getInstance().getOrCreateProfile(profileName)
                WebViewCompat.setProfile(wv, profileName)
            } catch (e: Exception) {
                addLog("${a.name} 隔离容器绑定失败：${e.message}")
            }
        }

        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.loadsImagesAutomatically = true
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        if (docStartOk) {
            try {
                WebViewCompat.addDocumentStartJavaScript(
                    wv, QuotaBridge.SCRIPT, setOf("https://muse.ai")
                )
            } catch (e: Exception) {
                addLog("${a.name} 额度脚本注入失败：${e.message}")
            }
        }
        if (webMessageOk) {
            try {
                WebViewCompat.addWebMessageListener(
                    wv, "mmQuota", setOf("https://muse.ai")
                ) { _, message, _, _, _ ->
                    onQuotaMessage(a, message)
                }
            } catch (e: Exception) {
                addLog("${a.name} 额度回传注册失败：${e.message}")
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                val host = request.url.host ?: ""
                val internal = host == "muse.ai" || host.endsWith(".muse.ai") ||
                    host.contains("meta.com") || host.contains("facebook.com") ||
                    host.contains("instagram.com") || host.contains("google.com") ||
                    host.contains("apple.com") || host.contains("microsoft.com")
                if (!internal && (url.startsWith("http://") || url.startsWith("https://"))) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (e: Exception) { /* no browser */ }
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("https://muse.ai")) {
                    val first = pageLoaded.add(a.id)
                    if (first) {
                        handler.postDelayed({ refreshQuota(a, manual = false) }, 3500)
                    }
                }
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    startActivityForResult(params.createIntent(), 1001)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        // Park it in the hidden preload host (keeps JS/login alive).
        wv.visibility = View.INVISIBLE
        root.addView(wv, FrameLayout.LayoutParams(1, 1))
        webViews[a.id] = wv
        wv.loadUrl("https://muse.ai/")
        return wv
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001) {
            val result = if (resultCode == RESULT_OK && data != null)
                WebChromeClient.FileChooserParams.parseResult(resultCode, data) else null
            fileCallback?.onReceiveValue(result)
            fileCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val openId = openAccountId
        if (openId != null) {
            val wv = webViews[openId]
            if (wv != null && wv.canGoBack()) {
                wv.goBack()
                return
            }
            showTab(0)
            return
        }
        if (currentTab != 0) {
            showTab(0)
            return
        }
        super.onBackPressed()
    }

    // ---------- quota ----------

    private fun refreshAllQuota(manual: Boolean) {
        accounts.forEachIndexed { i, a ->
            handler.postDelayed({ refreshQuota(a, manual) }, 1200L * i)
        }
    }

    private fun refreshQuota(a: Account, manual: Boolean) {
        val now = System.currentTimeMillis()
        val last = lastCheckAt[a.id] ?: 0L
        if (!manual && now - last < 60_000) return
        val wv = ensureWebView(a)
        if (!pageLoaded.contains(a.id)) return // onPageFinished will retry
        lastCheckAt[a.id] = now
        if (a.quotaLeft == null) {
            a.status = "读取中"
            rebuildCards()
        }
        val reqId = UUID.randomUUID().toString().replace("-", "")
        pendingQuota[reqId] = a.id
        // The account currently on screen: subscription read only, never
        // pop Settings over the chat. Hidden accounts may briefly open
        // Settings -> Usage in their own view and close it again.
        val allowUi = openAccountId != a.id
        wv.evaluateJavascript(
            "window.__mmQuotaRequest && window.__mmQuotaRequest('$reqId', $allowUi)",
            null
        )
        handler.postDelayed({
            if (pendingQuota.remove(reqId) != null) {
                if (a.quotaLeft == null) a.status = if (a.quotaReadAt == 0L) "待登录 · 点卡片登录" else "读取失败 · 点卡片看看"
                rebuildCards()
                addLog("${a.name} 额度读取超时，保留旧值")
            }
        }, 16_000)
    }

    private fun onQuotaMessage(a: Account, message: WebMessageCompat) {
        val data = message.data ?: return
        val parts = data.split("|", limit = 3)
        if (parts.size < 3 || parts[0] != "mm-quota") return
        pendingQuota.remove(parts[1])
        try {
            val o = JSONObject(parts[2])
            val error = o.optString("error", "")
            if (error.isNotEmpty()) {
                a.status = when {
                    error == "login" || a.quotaReadAt == 0L -> "待登录 · 点卡片登录"
                    a.quotaLeft != null -> "登录正常"
                    else -> "读取失败 · 点卡片看看"
                }
                rebuildCards()
                addLog("${a.name} 额度未读到（$error），保留旧值")
                return
            }
            if (!o.has("left") || o.isNull("left")) {
                addLog("${a.name} 额度回复无百分比，保留旧值")
                return
            }
            val left = o.getDouble("left").toInt().coerceIn(0, 100)
            a.quotaLeft = left
            a.status = "登录正常"
            a.quotaReadAt = System.currentTimeMillis()
            if (o.has("reset") && !o.isNull("reset")) {
                val ts = o.getDouble("reset").toLong()
                if (ts > 1_000_000_000L) {
                    a.quotaReset = SimpleDateFormat("M/d", Locale.CHINA).format(Date(ts * 1000))
                }
            } else if (o.optString("resetLabel", "").isNotEmpty()) {
                a.quotaReset = o.optString("resetLabel")
            }
            saveAccounts()
            rebuildCards()
            addLog("${a.name} 额度剩 $left%${if (a.quotaReset != null) " · ${a.quotaReset} 重置" else ""}（${o.optString("source", "auto")}）")
        } catch (e: Exception) {
            addLog("${a.name} 额度回复解析失败，保留旧值")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}

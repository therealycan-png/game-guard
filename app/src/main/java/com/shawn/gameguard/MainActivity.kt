package com.shawn.gameguard

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: GuardPrefs
    private lateinit var header: HeaderHolder
    private lateinit var appsAdapter: AppsAdapter

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == GuardPrefs.KEY_LOG) header.renderLog()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = GuardPrefs(this)

        val list = findViewById<RecyclerView>(R.id.list)
        val toolbar = findViewById<View>(R.id.toolbar)
        // targetSdk 35 is edge-to-edge: keep content clear of the status / nav bars and keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            toolbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            list.updatePadding(left = bars.left, right = bars.right, bottom = maxOf(bars.bottom, ime.bottom))
            insets
        }

        // The LayoutManager must exist before inflating with `list` as parent, or RecyclerView throws.
        list.layoutManager = LinearLayoutManager(this)
        header = HeaderHolder(layoutInflater.inflate(R.layout.header_settings, list, false))
        appsAdapter = AppsAdapter(packageManager, prefs.protectedGames.toMutableSet()) { selected ->
            prefs.protectedGames = selected
            header.renderCount(selected.size)
        }
        list.adapter = ConcatAdapter(SingleViewAdapter(header.view), appsAdapter)

        header.bind()
        loadApps()
    }

    override fun onResume() {
        super.onResume()
        prefs.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        header.renderStatus()
        header.renderLog()
    }

    override fun onPause() {
        prefs.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun isServiceEnabled(): Boolean {
        val me = ComponentName(this, GuardAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun loadApps() {
        val pm = packageManager
        io.execute {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(launcherIntent, 0)
                .mapNotNull { it.activityInfo?.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != packageName }
                .map { ai ->
                    AppRow(
                        packageName = ai.packageName,
                        label = ai.loadLabel(pm).toString(),
                        isGame = ai.category == ApplicationInfo.CATEGORY_GAME ||
                            @Suppress("DEPRECATION") (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0,
                    )
                }
            main.post {
                if (isDestroyed) return@post
                appsAdapter.setApps(apps)
                header.loading.visibility = View.GONE
            }
        }
    }

    // ---- header (settings) -------------------------------------------------------------------

    private inner class HeaderHolder(val view: View) {
        private val statusCard: MaterialCardView = view.findViewById(R.id.statusCard)
        private val statusText: TextView = view.findViewById(R.id.statusText)
        private val openSettings: Button = view.findViewById(R.id.openSettings)
        private val swBounce: CompoundButton = view.findViewById(R.id.swBounce)
        private val swAdX: CompoundButton = view.findViewById(R.id.swAdX)
        private val swYouTube: CompoundButton = view.findViewById(R.id.swYouTube)
        private val swDebug: CompoundButton = view.findViewById(R.id.swDebug)
        private val adPatterns: EditText = view.findViewById(R.id.adPatterns)
        private val debugLog: TextView = view.findViewById(R.id.debugLog)
        private val selectedCount: TextView = view.findViewById(R.id.selectedCount)
        private val search: EditText = view.findViewById(R.id.search)
        val loading: TextView = view.findViewById(R.id.loading)

        fun bind() {
            openSettings.setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }

            swBounce.isChecked = prefs.bounceBack
            swAdX.isChecked = prefs.adAutoX
            swYouTube.isChecked = prefs.youTubeSkip
            swDebug.isChecked = prefs.debugLogger
            swBounce.setOnCheckedChangeListener { _, on -> prefs.bounceBack = on }
            swAdX.setOnCheckedChangeListener { _, on -> prefs.adAutoX = on }
            swYouTube.setOnCheckedChangeListener { _, on -> prefs.youTubeSkip = on }
            swDebug.setOnCheckedChangeListener { _, on -> prefs.debugLogger = on }

            adPatterns.setText(prefs.adActivityPatterns.joinToString("\n"))
            view.findViewById<Button>(R.id.savePatterns).setOnClickListener {
                prefs.adActivityPatterns = adPatterns.text.toString().lines()
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                adPatterns.setText(prefs.adActivityPatterns.joinToString("\n"))
                Toast.makeText(this@MainActivity, R.string.saved, Toast.LENGTH_SHORT).show()
            }
            view.findViewById<Button>(R.id.resetPatterns).setOnClickListener {
                prefs.adActivityPatterns = GuardStateMachine.DEFAULT_AD_ACTIVITY_PATTERNS
                adPatterns.setText(prefs.adActivityPatterns.joinToString("\n"))
            }
            view.findViewById<Button>(R.id.clearLog).setOnClickListener { prefs.activityLog = emptyList() }

            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = appsAdapter.filter(s?.toString().orEmpty())
            })

            renderCount(prefs.protectedGames.size)
        }

        fun renderStatus() {
            val on = isServiceEnabled()
            statusText.setText(if (on) R.string.status_on else R.string.status_off)
            statusCard.setCardBackgroundColor(
                MaterialColors.getColor(
                    statusCard,
                    if (on) com.google.android.material.R.attr.colorPrimaryContainer
                    else com.google.android.material.R.attr.colorErrorContainer,
                )
            )
            statusText.setTextColor(
                MaterialColors.getColor(
                    statusText,
                    if (on) com.google.android.material.R.attr.colorOnPrimaryContainer
                    else com.google.android.material.R.attr.colorOnErrorContainer,
                )
            )
        }

        fun renderLog() {
            val log = prefs.activityLog
            debugLog.text = if (log.isEmpty()) getString(R.string.log_empty) else log.joinToString("\n")
        }

        fun renderCount(n: Int) {
            selectedCount.text = getString(R.string.selected_count, n)
        }
    }

    /** Wraps the settings header as the first item of the list. Never recycled. */
    private class SingleViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1
        override fun getItemViewType(position: Int) = R.layout.header_settings
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(view) {}.apply { setIsRecyclable(false) }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    }

    // ---- app checklist -----------------------------------------------------------------------

    data class AppRow(val packageName: String, val label: String, val isGame: Boolean)

    private inner class AppsAdapter(
        private val pm: PackageManager,
        private val selected: MutableSet<String>,
        private val onChanged: (Set<String>) -> Unit,
    ) : RecyclerView.Adapter<AppsAdapter.VH>() {

        private var all: List<AppRow> = emptyList()
        private var shown: List<AppRow> = emptyList()
        private var query = ""
        private val icons = LruCache<String, Drawable>(120)

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val label: TextView = v.findViewById(R.id.label)
            val pkg: TextView = v.findViewById(R.id.pkg)
            val gameTag: TextView = v.findViewById(R.id.gameTag)
            val check: MaterialCheckBox = v.findViewById(R.id.check)
        }

        fun setApps(apps: List<AppRow>) {
            // Games first, then already-selected apps, then everything else, alphabetically.
            all = apps.sortedWith(
                compareByDescending<AppRow> { it.isGame || it.packageName in selected }
                    .thenBy { it.label.lowercase() }
            )
            filter(query)
        }

        @SuppressLint("NotifyDataSetChanged")
        fun filter(q: String) {
            query = q.trim()
            shown = if (query.isEmpty()) all else all.filter {
                it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
            }
            notifyDataSetChanged()
        }

        override fun getItemCount() = shown.size
        override fun getItemViewType(position: Int) = R.layout.item_app

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun onBindViewHolder(h: VH, position: Int) {
            val row = shown[position]
            h.label.text = row.label
            h.pkg.text = row.packageName
            h.gameTag.visibility = if (row.isGame) View.VISIBLE else View.GONE
            h.check.isChecked = row.packageName in selected
            h.itemView.setOnClickListener {
                if (!selected.remove(row.packageName)) selected.add(row.packageName)
                h.check.isChecked = row.packageName in selected
                onChanged(selected.toSet())
            }

            h.icon.tag = row.packageName
            val cached = icons.get(row.packageName)
            if (cached != null) {
                h.icon.setImageDrawable(cached)
            } else {
                h.icon.setImageDrawable(null)
                io.execute {
                    val d = try { pm.getApplicationIcon(row.packageName) } catch (e: Exception) { null }
                        ?: return@execute
                    main.post {
                        icons.put(row.packageName, d)
                        if (h.icon.tag == row.packageName) h.icon.setImageDrawable(d)
                    }
                }
            }
        }
    }
}

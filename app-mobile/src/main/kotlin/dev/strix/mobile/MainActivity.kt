package dev.strix.mobile

import android.os.Bundle
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.AspectRatioFrameLayout
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dagger.hilt.android.AndroidEntryPoint
import dev.strix.core.data.TvPreferences
import dev.strix.core.data.AddonFallbackGroups
import dev.strix.core.data.SmartSourceMatches
import dev.strix.core.data.ChannelSources
import dev.strix.core.data.ChannelNumbers
import dev.strix.core.data.sync.ConfigBackup
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.core.data.ChannelGroup
import coil3.load
import coil3.SingletonImageLoader
import dev.strix.core.data.StorageStats
import coil3.request.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import dev.strix.core.data.sync.ConfigSync
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.model.*
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.player.StrixPlayerFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

@UnstableApi
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var repository: ChannelRepository
    @Inject lateinit var credentials: CredentialStore
    @Inject lateinit var config: ConfigSync
    @Inject lateinit var prefs: TvPreferences
    @Inject lateinit var addons: AddonClient
    @Inject lateinit var factory: StrixPlayerFactory
    @Inject lateinit var epg: EpgRepository
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private var liveController: StreamPlaybackController? = null
    private var pictureJob: Job? = null
    private var page = "home"
    private var backAction: () -> Unit = { home() }
    private fun goBack() {
        if (busy && page in listOf("settings", "configuration", "pair")) return
        if (busy) cancelTask()
        if(page == "home" && !fromGroups) finish() else backAction()
    }
    private var job: Job? = null
    private var busy = false
    private var qrField: EditText? = null
    private val camera = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        if (page == "pair" && result.contents != null) {
            qrField?.setText(result.contents); status.text = "QR read. Choose sync direction."
        }
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && page == "pair") task("Reading QR image…") {
            val bitmap = withContext(Dispatchers.IO) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) }
                var sample = 1
                while (maxOf(opts.outWidth,opts.outHeight)/sample > 1600) sample *= 2
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize = sample }) }
            }
            requireNotNull(bitmap)
            readQr(bitmap)
        }
    }
    private fun decodeQr(bitmap: Bitmap) = task("Reading QR…") { readQr(bitmap) }
    private suspend fun readQr(bitmap: Bitmap) {
        val text = withContext(Dispatchers.Default) {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
            MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width,bitmap.height,pixels))),mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)).text
        }
        qrField?.setText(text); status.text = "QR read. Choose sync direction."
    }
    private var favouritesOnly = true
    private var groupKey: String? = null
    private var operation = 0
    private data class CachedSearch(val time: Long, val channels: List<Channel>)
    private val searchCache = object : LinkedHashMap<String, CachedSearch>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>?) = size > 32
    }
    private fun cancelTask() { operation++; job?.cancel(); job = null; busy = false }
    private val accent = 0xFFC6B8FF.toInt()
    private val contentBackground = 0xFF100F16.toInt()
    private val surface = 0xFF1B1924.toInt()
    private val selectedSurface = 0xFF30274A.toInt()
    private val outline = 0xFF353143.toInt()
    private val ink = 0xFFF4F1FA.toInt()
    private val muted = 0xFFB0A9BF.toInt()
    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val uiPrefs by lazy { getSharedPreferences("mobile_ui", MODE_PRIVATE) }
    private var homeQuery = ""
    private var fromGroups = false
    private fun notifyUser(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    private fun openGroup(key: String?) {
        groupKey = key; favouritesOnly = key == null; homeQuery = ""; fromGroups = true; home()
    }
    private fun rounded(color: Int, radius: Int = 14): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun touchBackground(color: Int = surface, radius: Int = 14) = RippleDrawable(
        ColorStateList.valueOf(0x30FFFFFF), rounded(color, radius), rounded(Color.WHITE, radius))
    private fun styleButton(b: Button, primary: Boolean = false) = b.apply {
        isAllCaps = false; textSize = 14f; minHeight = dp(44); minimumHeight = dp(44)
        typeface = mediumTypeface
        setTextColor(if(primary) contentBackground else ink)
        background = touchBackground(if(primary) accent else surface)
        setPadding(dp(12),dp(8),dp(12),dp(8))
    }
    private fun actionRow(parent: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) })
    }
    private fun smallAction(row: LinearLayout, label: String, primary: Boolean = false, action: () -> Unit): Button =
        styleButton(Button(this), primary).apply {
            text = label; setOnClickListener { action() }
            row.addView(this, LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd = dp(3); marginStart = dp(3) })
            setPadding(dp(5),dp(8),dp(5),dp(8)); textSize=13f
        }
    private fun hideKeyboard(view: View) {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }

    private fun section(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = mediumTypeface
            setTextColor(accent)
            setPadding(dp(2), dp(18), dp(2), dp(8))
            ViewCompat.setAccessibilityHeading(this, true)
        })
    }

    private fun settingsLink(parent: LinearLayout, title: String, detail: String? = null, action: () -> Unit) {
        parent.addView(Button(this).apply {
            styleButton(this)
            text = if (detail == null) title else android.text.SpannableString("$title\n$detail").apply {
                val detailStart = title.length + 1
                setSpan(android.text.style.ForegroundColorSpan(muted), detailStart, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.RelativeSizeSpan(.84f), detailStart, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = 16f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
            compoundDrawableTintList = ColorStateList.valueOf(muted)
            compoundDrawablePadding = dp(12)
            setOnClickListener { if (!busy) action() }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })
    }

    private fun showChannels(
        list: ListView,
        channels: List<Channel>,
        move: ((String, String) -> Unit)? = null,
        selected: Set<String>? = null,
        onOptions: ((Channel) -> Unit)? = null,
        discoveryCounts: Map<String, Int> = emptyMap(),
        groupNumbers: Boolean = false,
        click: (Channel) -> Unit,
    ) {
        val favourites = prefs.favourites.toHashSet()
        val sources = prefs.sourceGroups.values.flatMap { ids -> ids.map { it to ids.size } }.toMap()
        list.divider = android.graphics.drawable.ColorDrawable(contentBackground); list.dividerHeight = dp(4)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = channels.size
            override fun getItem(position: Int) = channels[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val row = recycled as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(3),dp(6),dp(3),dp(6)); minimumHeight = dp(62)
                    background = RippleDrawable(
                        ColorStateList.valueOf(0x30FFFFFF),
                        StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_activated), rounded(selectedSurface, 12))
                            addState(intArrayOf(), rounded(surface, 12))
                        },
                        rounded(Color.WHITE, 12),
                    )
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    addView(TextView(this@MainActivity).apply { gravity=Gravity.CENTER; textSize=11f; typeface=Typeface.MONOSPACE; setTextColor(muted) }, LinearLayout.LayoutParams(dp(38),-2))
                    addView(ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER; background=rounded(selectedSurface,10); setPadding(dp(5),dp(5),dp(5),dp(5)) }, LinearLayout.LayoutParams(dp(44),dp(44)))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation=LinearLayout.VERTICAL; setPadding(dp(12),0,dp(6),0)
                        addView(TextView(this@MainActivity).apply { textSize=16f; typeface=mediumTypeface; setTextColor(ink); maxLines=2; ellipsize=TextUtils.TruncateAt.END })
                        addView(TextView(this@MainActivity).apply { textSize=12f; setTextColor(muted); maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END; setPadding(0,dp(4),0,0) })
                    }, LinearLayout.LayoutParams(0,-2,1f))
                    addView(TextView(this@MainActivity).apply { text="⋮"; textSize=26f; gravity=Gravity.CENTER; setTextColor(accent); isFocusable=false; contentDescription="Channel options" }, LinearLayout.LayoutParams(dp(44),dp(48)))
                    addView(TextView(this@MainActivity).apply { text="≡"; textSize=25f; gravity=Gravity.CENTER; setTextColor(muted); isFocusable=false; contentDescription="Drag to reorder channel" }, LinearLayout.LayoutParams(dp(44),dp(48)))
                }
                val item = getItem(position)
                val c = if (groupNumbers) item else prefs.numbered(item)
                val checked = selected?.contains(c.id.value) == true
                row.isActivated = checked
                (row.getChildAt(0) as TextView).apply {
                    text = if(selected != null) if(checked) "✓" else "○" else c.remoteNumber.takeIf{it>0}?.toString().orEmpty()
                    setTextColor(if(checked) accent else muted); contentDescription=if(selected!=null) if(checked) "Selected" else "Not selected" else null
                }
                (row.getChildAt(1) as ImageView).load(c.logoUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }) {
                    placeholder(R.drawable.ic_channel); error(R.drawable.ic_channel); fallback(R.drawable.ic_channel)
                    size(dp(44),dp(44))
                }
                val text = row.getChildAt(2) as LinearLayout
                (text.getChildAt(0) as TextView).text = (if(c.id.value in favourites) "★ " else "") + c.label
                val count = discoveryCounts[c.id.value]?.takeIf { it > 1 } ?: sources[c.id.value] ?: 1
                (text.getChildAt(1) as TextView).apply {
                    this.text = listOfNotNull(
                        "$count sources".takeIf { count > 1 },
                        c.group?.takeIf{it.isNotBlank()} ?: c.qualityLabel
                    ).joinToString(" · ")
                    visibility = if (this.text.isEmpty()) View.GONE else View.VISIBLE
                    setCompoundDrawablesRelativeWithIntrinsicBounds(if(count > 1) R.drawable.ic_source_stack else 0, 0, 0, 0)
                    compoundDrawablePadding = dp(4)
                }
                val menu = row.getChildAt(3)
                menu.visibility=if(onOptions!=null && selected==null) View.VISIBLE else View.GONE
                menu.setOnClickListener(if(onOptions!=null && selected==null) View.OnClickListener{onOptions(c)} else null)
                val handle=row.getChildAt(4)
                val canMove=move!=null && selected==null
                handle.visibility=if(canMove) View.VISIBLE else View.GONE
                handle.setOnTouchListener(if(canMove) View.OnTouchListener { v,event ->
                    if(event.actionMasked==MotionEvent.ACTION_DOWN){
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        val started=row.startDragAndDrop(android.content.ClipData.newPlainText("channel", ""),View.DragShadowBuilder(row),c.id.value,0)
                        v.parent.requestDisallowInterceptTouchEvent(false); started
                    } else true
                } else null)
                row.setOnDragListener(if(canMove && move!=null) View.OnDragListener { _,event ->
                    val from=event.localState as? String
                    when(event.action){
                        android.view.DragEvent.ACTION_DRAG_STARTED -> from!=null
                        android.view.DragEvent.ACTION_DRAG_ENTERED -> {row.alpha=.65f;true}
                        android.view.DragEvent.ACTION_DRAG_EXITED, android.view.DragEvent.ACTION_DRAG_ENDED -> {row.alpha=1f;true}
                        android.view.DragEvent.ACTION_DROP -> {row.alpha=1f;if(from!=null && from!=c.id.value) move(from,c.id.value);true}
                        else -> true
                    }
                } else null)
                row.alpha=1f
                row.setOnClickListener { click(c) }
                row.setOnLongClickListener(if(onOptions!=null && selected==null) View.OnLongClickListener { onOptions(c);true } else null)
                return row
            }
        }
        list.setOnItemClickListener { _,_,pos,_ -> click(channels[pos]) }
        list.onItemLongClickListener=if(onOptions!=null && selected==null) AdapterView.OnItemLongClickListener{_,_,pos,_->onOptions(channels[pos]);true} else null
    }
    private suspend fun groupChannels(ids: List<String>): List<Channel> {
        val library = withContext(Dispatchers.IO) { prefs.library.associateBy { it.id } }
        val requested = ids.map(::ChannelId)
        val imported = repository.channelsByIds(requested.filterNot(library::containsKey))
        return requested.mapNotNull { id -> library[id] ?: imported[id] }.distinctBy { it.id }
    }
    private fun saveAddon(c: Channel): Boolean {
        if (!c.id.value.startsWith("addon:")) return true
        val old = prefs.library
        if (old.none { it.id == c.id } && old.size >= 500) { status.text = "Saved addon library is full"; return false }
        prefs.library = (old.filterNot { it.id == c.id } + c)
        return true
    }
    private fun startupControls(body: LinearLayout, includeFullscreen:Boolean=true, changed:()->Unit) {
        fun title():String = prefs.groups.firstOrNull{it.key==prefs.startupGroup}?.name ?: if(prefs.startFavourites) "Favourites" else "All channels"
        val summary=TextView(this).apply{setTextColor(muted);textSize=13f;setPadding(0,dp(4),0,dp(8))}
        lateinit var choice:Button
        fun refresh(){choice.text="TV startup group: ${title()}";summary.text=if(title()=="All channels") "Fullscreen resumes last watched or first channel. Otherwise opens the library." else "Fullscreen resumes last watched within this group or its first channel. Otherwise opens the group. Empty groups fall back to the library."}
        choice=button(body,"TV startup group") {
            val groups=prefs.groups
            val options=listOf("Favourites","All channels")+groups.map{it.name}
            val index=groups.indexOfFirst{it.key==prefs.startupGroup}.let{if(it>=0)it+2 else if(prefs.startFavourites)0 else 1}
            AlertDialog.Builder(this).setTitle("TV startup group").setSingleChoiceItems(options.toTypedArray(),index){dialog,i->
                prefs.startupGroup=groups.getOrNull(i-2)?.key
                if(i<2)prefs.startFavourites=i==0
                dialog.dismiss();refresh();changed();notifyUser("Startup group saved · sync to TV")
            }.setNegativeButton("Cancel",null).show()
        }
        body.addView(summary);refresh()
        if(includeFullscreen)toggle(body,"Start TV directly in fullscreen",prefs.startupFullscreen).setOnCheckedChangeListener{_,v->prefs.startupFullscreen=v}
    }

    private fun smartSources(key:String?) {
        val group=prefs.groups.firstOrNull{it.key==key}
        val title=group?.name ?: "Favourites"
        val body=screen("smartSources","Find alternatives · $title",false);backAction={groups()}
        val remote=toggle(body,"Search enabled addons as well as saved channels",true)
        val deep=toggle(body,"Deep addon search (slower)",false)
        val missing=toggle(body,"Only channels without saved alternatives",false)
        val list=ListView(this).apply{choiceMode=ListView.CHOICE_MODE_MULTIPLE}
        var matches=emptyList<SmartSourceMatches.Match>()
        var undo:Pair<Map<String,List<String>>,List<Channel>>?=null
        button(body,"Find matches"){
            task("Finding alternatives…"){
                matches=emptyList();list.adapter=null
                val old=prefs.sourceGroups;val library=prefs.library
                val members=groupChannels(group?.ids ?: prefs.favourites)
                val anchors=members.filter{!missing.isChecked || it.id.value !in old}
                if(anchors.isEmpty()){status.text="No channels to scan";matches=emptyList();list.adapter=null;return@task}
                val local=(repository.observeChannels().first()+library).distinctBy{it.id}
                val numbers=prefs.channelNumbers
                val protected=(prefs.groups.flatMap{it.ids}+prefs.favourites+old.values.flatten()+members.map{it.id.value}+listOfNotNull(prefs.lastId)+local.filter{ChannelNumbers.key(it) in numbers}.map{it.id.value}).toSet()
                val found=linkedMapOf<ChannelId,Channel>();local.forEach{found[it.id]=it}
                val queries=anchors.groupBy(SmartSourceMatches::key).values.filter{it.size==1}.map{it.single()}.filter{SmartSourceMatches.name(it).isNotBlank()}
                val urls=if(remote.isChecked)(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty().filter{ChannelSources.enabled(it,prefs.disabledAddons,addons)} else emptyList()
                val useDeep=deep.isChecked
                var done=0
                // Only three concurrent addon requests, no playback or stream probing.
                for(anchor in queries) {
                    val query=SmartSourceMatches.name(anchor)
                    if(urls.isEmpty())break
                    coroutineScope { urls.withIndex().toList().chunked(3).forEach{ batch ->
                        batch.map{(i,url)->async {
                            val cacheKey="$url|live|$useDeep|${query.lowercase(java.util.Locale.ROOT)}"
                            val cached=searchCache[cacheKey]?.takeIf{android.os.SystemClock.elapsedRealtime()-it.time<120_000}
                            val rows=cached?.channels ?: try{addons.search(url,i,query,deepFallback=useDeep,mediaKind=null,cacheManifest=true)}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
                            if(rows.isNotEmpty())searchCache[cacheKey]=CachedSearch(android.os.SystemClock.elapsedRealtime(),rows)
                            rows
                        }}.awaitAll().flatten().filter{SmartSourceMatches.possible(anchor,it) && "i:${it.id.value}" !in numbers}.forEach{found[it.id]=it}
                    } }
                    currentCoroutineContext().ensureActive();done++;status.text="Searched $done/${queries.size} channel names · Cancel to stop"
                }
                matches=withContext(Dispatchers.Default){SmartSourceMatches.find(anchors,found.values.toList(),protected)}
                val labels=matches.map{m->"${m.anchor.label} ← ${m.entries.first().group ?: "IPTV"} · ${m.entries.size} entries${if(m.confident)"" else " · REVIEW: name/EPG or ambiguity"}\n${m.entries.joinToString(" / "){it.name}}"}
                list.adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_list_item_multiple_choice,labels)
                list.clearChoices();matches.forEachIndexed{i,m->list.setItemChecked(i,m.confident)}
                status.text="${matches.count{it.confident}} exact-name groups · ${matches.count{!it.confident}} review · already assigned and ambiguous anchors skipped"
            }
        }
        val row=actionRow(body)
        smallAction(row,"Cancel scan"){cancelTask();status.text="Scan cancelled"}
        smallAction(row,"Merge selected",true){
            if(busy)return@smallAction
            val picked=matches.filterIndexed{i,_->list.isItemChecked(i)}
            if(picked.isEmpty()){notifyUser("Select matching sources first");return@smallAction}
            val old=prefs.sourceGroups;val library=prefs.library
            val plan=SmartSourceMatches.plan(old,library,picked)
            if(plan.added==0){notifyUser("No new sources within existing limits");return@smallAction}
            AlertDialog.Builder(this).setTitle("Merge ${plan.added} fallback entries?").setMessage("Primary channels, group membership and remote numbers stay unchanged. ${plan.skipped} entries skipped (already assigned or storage limits). Review all selected matches first.").setNegativeButton("Cancel",null).setPositiveButton("Merge"){_,_->
                prefs.saveSourcesAndLibrary(plan.groups,plan.library);undo=old to library;matches=emptyList();list.adapter=null;status.text="Added ${plan.added} fallback entries · sync to TV when ready"
            }.show()
        }
        button(body,"Undo last merge on this screen"){
            val previous=undo
            if(previous==null)notifyUser("No merge to undo") else {prefs.saveSourcesAndLibrary(previous.first,previous.second);undo=null;matches=emptyList();list.adapter=null;status.text="Merge undone"}
        }
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        status.text="Scan only when requested. Existing numbered/grouped channels are protected. No streams are opened."
    }

    private fun groups() {
        val body = screen("groups", "Manage channel groups")
        fun saveName(group: ChannelGroup?) {
            val input = EditText(this).apply { setSingleLine(); setText(group?.name.orEmpty()); hint = "Group name" }
            val dialog = AlertDialog.Builder(this).setTitle(if(group == null) "Create group" else "Rename group").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
            dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                val next = ChannelGroup(name, group?.ids.orEmpty())
                val all = if (group == null) prefs.groups + next else prefs.groups.map { if(it.key == group.key) next else it }
                try { prefs.groups = all; if(group != null && prefs.startupGroup == group.key) prefs.startupGroup = next.key; if(group != null && groupKey == group.key) groupKey = next.key; dialog.dismiss(); groups() }
                catch (_: Exception) { input.error = "Use a unique name of 1–80 characters (max 50 groups)" }
            } }; dialog.show()
        }
        button(body,"+ Create group") { saveName(null) }
        toggle(body,"Hide imported category tabs on TV (All channels remains)",prefs.hideImportedCategories).setOnCheckedChangeListener { _, checked -> prefs.hideImportedCategories=checked }
        startupControls(body) { groups() }
        val fav = actionRow(body)
        fun favouriteOptions(){AlertDialog.Builder(this).setTitle("Favourites").setItems(arrayOf("Add channels","Set as TV startup group","Open to reorder or remove channels","Find & merge alternatives")){_,i ->
            when(i){0->groupPicker(null){openGroup(null)};1->{prefs.startupGroup=null;prefs.startFavourites=true;groups();notifyUser("TV startup: Favourites")};2->openGroup(null);3->smartSources(null)}
        }.show()}
        smallAction(fav,"Favourites · ${prefs.favourites.size}"){openGroup(null)}.setOnLongClickListener{favouriteOptions();true}
        fav.addView(styleButton(Button(this)).apply{text="⋮";contentDescription="Favourites options";setOnClickListener{favouriteOptions()}},LinearLayout.LayoutParams(dp(48),-2))
        for (group in prefs.groups) {
            fun options() {
                AlertDialog.Builder(this).setTitle(group.name).setItems(arrayOf("Add channels","Rename","Set as TV startup group","Open to reorder or remove channels","Move group up","Move group down","Delete group","Find & merge alternatives")) { _, choice ->
                    when(choice) {
                        0 -> groupPicker(group.key){openGroup(group.key)}
                        1 -> saveName(group)
                        2 -> { prefs.startupGroup = group.key; groups() }
                        3 -> openGroup(group.key)
                        4,5 -> { val all=prefs.groups.toMutableList(); val i=all.indexOf(group); val j=i+if(choice==4) -1 else 1; if(j in all.indices){java.util.Collections.swap(all,i,j); prefs.groups=all}; groups() }
                        7 -> smartSources(group.key)
                        6 -> AlertDialog.Builder(this).setMessage("Delete ${group.name}? Channels remain in your library.").setNegativeButton("Cancel",null).setPositiveButton("Delete") { _,_ -> prefs.groups=prefs.groups.filterNot{it.key==group.key}; if(prefs.startupGroup==group.key)prefs.startupGroup=null; if(groupKey==group.key)groupKey=null; groups() }.show()
                    }
                }.show()
            }
            val row=actionRow(body)
            smallAction(row,"${group.name} · ${group.ids.size}" + if(prefs.startupGroup==group.key) " · TV startup" else ""){openGroup(group.key)}.setOnLongClickListener{options();true}
            row.addView(styleButton(Button(this)).apply{text="⋮";contentDescription="Group options";setOnClickListener{options()}},LinearLayout.LayoutParams(dp(48),-2))
        }
        status.text = "Tap a group to open it. Hold or tap ⋮ for options."
    }
    private fun addMembers(key:String?, channels:List<Channel>, remove:Boolean=false):Boolean {
        val current=prefs.groups
        val group=current.firstOrNull{it.key==key}
        if(key!=null && group==null){notifyUser("Group no longer exists");return false}
        val old=group?.ids ?: prefs.favourites
        val ids=channels.map{it.id.value}.toSet()
        val next=if(remove)old.filterNot{it in ids}else(old+ids).distinct()
        val updated=current.map{if(it.key==key)it.copy(ids=next)else it}
        val library=(prefs.library+channels.filter{it.id.value.startsWith("addon:")}).distinctBy{it.id}
        if(runCatching{if(key==null)require(next.size<=5000)else dev.strix.core.data.ChannelGroupRules.validate(updated);if(!remove)require(library.size<=500)}.isFailure){notifyUser("Group or saved addon capacity reached");return false}
        if(!remove)prefs.library=library
        if(key==null)prefs.favourites=next else prefs.groups=updated
        return true
    }
    private fun groupPicker(key:String?, returnTo:()->Unit){
        val title=prefs.groups.firstOrNull{it.key==key}?.name ?: "Favourites"
        val body=screen("groupPicker","Add to $title",false);backAction=returnTo
        val query=field(body,"Search saved channels")
        val controls=actionRow(body)
        val list=ListView(this);body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        val picked=linkedMapOf<String,Channel>();var rows=emptyList<Channel>()
        fun draw(){
            val first=list.firstVisiblePosition;val top=list.getChildAt(0)?.top?:0
            showChannels(list,rows,selected=picked.keys){c->if(picked.remove(c.id.value)==null)picked[c.id.value]=c;draw()}
            list.setSelectionFromTop(first,top)
            status.text="${picked.size} selected · ${rows.size} available"
        }
        fun load(){hideKeyboard(query);task("Loading channels…"){
            val q=query.text.toString().trim();val memberIds=(if(key==null)prefs.favourites else prefs.groups.firstOrNull{it.key==key}?.ids.orEmpty()).toSet()
            rows=(repository.observeChannels(q.takeIf{it.isNotBlank()}).first()+prefs.library.filter{q.isBlank()||it.label.contains(q,true)}).distinctBy{it.id}.filterNot{it.id.value in memberIds};draw()
        }}
        smallAction(controls,"Search"){load()};smallAction(controls,"All shown"){rows.forEach{picked[it.id.value]=it};draw()};smallAction(controls,"Clear"){picked.clear();draw()}
        val actions=actionRow(body)
        smallAction(actions,"Discover addons"){
            if(picked.isNotEmpty()){notifyUser("Add or clear your selected saved channels first");return@smallAction}
            addonSearch(initialQuery=query.text.toString(),repeatSearch=query.text.isNotBlank(),pickTitle="Add to $title",pickReturn={groupPicker(key,returnTo)},onPick={if(addMembers(key,it))returnTo()})
        }
        smallAction(actions,"Add selected",true){if(picked.isEmpty())notifyUser("Select channels first")else if(addMembers(key,picked.values.toList()))returnTo()}
        query.setOnEditorActionListener{_,id,_->if(id==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){load();true}else false};load()
    }
    private fun chooseGroups(c: Channel, returnTo: () -> Unit) {
        val groups = prefs.groups
        if(groups.isEmpty()) { notifyUser("Create a group first in Groups"); return }
        val selected = groups.map { c.id.value in it.ids }.toBooleanArray()
        AlertDialog.Builder(this).setTitle("Add to groups").setMultiChoiceItems(groups.map{it.name}.toTypedArray(),selected) { _,i,checked -> selected[i]=checked }
            .setNegativeButton("Cancel",null).setPositiveButton("Save") { _,_ ->
                val updated = groups.mapIndexed { i,g -> g.copy(ids=if(selected[i]) (g.ids+c.id.value).distinct() else g.ids-c.id.value) }
                if(updated.any{it.ids.size>500}) { notifyUser("Group limit: 500 channels"); return@setPositiveButton }
                if(runCatching { dev.strix.core.data.ChannelGroupRules.validate(updated) }.isFailure) { notifyUser("Group membership limit reached"); return@setPositiveButton }
                if(selected.any{it} && !saveAddon(c)) return@setPositiveButton
                prefs.groups=updated; returnTo()
            }.show()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { goBack() }
        })
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { prefs.migratePlaylistIds() }
            home()
        }
    }
    private fun screen(name: String, title: String, scroll: Boolean = true): LinearLayout {
        cancelTask(); release(); if(page=="player" && name!="player")exitPlayerLayout(); page = name; backAction = { home() }
        window.statusBarColor=contentBackground; window.navigationBarColor=contentBackground
        window.decorView.systemUiVisibility=0
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16),dp(12),dp(16),dp(12)); setBackgroundColor(contentBackground); isFocusableInTouchMode=true }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(16)+bars.left, dp(12)+bars.top, dp(16)+bars.right, dp(12)+bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        val header=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; setPadding(0,0,0,dp(12)) }
        val topLevel = name in setOf("home", "addons", "groups", "settings") && !(name == "home" && fromGroups)
        if (topLevel) header.addView(ImageView(this).apply { setImageResource(R.drawable.ic_strix); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(34),dp(34)).apply { marginEnd=dp(11) })
        else header.addView(styleButton(Button(this)).apply{text="‹";textSize=24f;contentDescription="Back";setOnClickListener{goBack()}},LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(10)})
        header.addView(TextView(this).apply { text = title; textSize = 27f; setTextColor(ink); setTypeface(null,Typeface.BOLD); maxLines=2; ViewCompat.setAccessibilityHeading(this, true) },LinearLayout.LayoutParams(0,-2,1f))
        if(name=="home") header.addView(styleButton(Button(this)).apply{text="Sync TV";setOnClickListener{if(!busy)pairing()}},LinearLayout.LayoutParams(-2,-2))
        root.addView(header)
        status = TextView(this).apply { setTextColor(muted); textSize = 13f; setPadding(dp(2),0,dp(2),dp(10)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        root.addView(status)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (scroll) root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1,0,1f)) else root.addView(body, LinearLayout.LayoutParams(-1,0,1f))
        if(name in setOf("home","addons","groups","settings")) {
            val nav = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(surface, 18)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            root.addView(nav, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8) })
            navigationTab(nav, "Live TV", R.drawable.ic_nav_live, name=="home" && !fromGroups) { if(!busy || name=="addons"){fromGroups=false;home()} }
            navigationTab(nav, "Discover", R.drawable.ic_nav_discover, name=="addons") { if(!busy || name=="addons")addonSearch() }
            navigationTab(nav, "Groups", R.drawable.ic_nav_groups, name=="groups" || (name=="home" && fromGroups)) { if(!busy || name=="addons")groups() }
            navigationTab(nav, "Settings", R.drawable.ic_nav_settings, name=="settings") { if(!busy || name=="addons")settings() }
        }
        root.requestFocus()
        return body
    }
    private fun navigationTab(row: LinearLayout, title: String, icon: Int, selected: Boolean, action: () -> Unit) {
        val tint = if (selected) accent else muted
        row.addView(Button(this).apply {
            text = title
            textSize = 11f
            typeface = mediumTypeface
            isAllCaps = false
            isSelected = selected
            gravity = Gravity.CENTER
            setTextColor(tint)
            background = touchBackground(if (selected) selectedSurface else Color.TRANSPARENT, 14)
            setPadding(dp(3), dp(7), dp(3), dp(7))
            minimumHeight = dp(52)
            minHeight = dp(52)
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(tint)
            compoundDrawablePadding = dp(2)
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun button(parent: LinearLayout, title: String, primary: Boolean = false, action: () -> Unit): Button = styleButton(Button(this), primary).apply {
        text = title; setOnClickListener { if (!busy) action() }; parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4);bottomMargin=dp(4)})
    }
    private fun field(parent: LinearLayout, label: String, initial: String = "", secret: Boolean = false, multi: Boolean = false, showLabel: Boolean = !label.startsWith("Search")): EditText {
        if (showLabel) parent.addView(TextView(this).apply { text = label; setTextColor(muted); textSize=13f; setPadding(0,dp(10),0,dp(4)) })
        return EditText(this).apply {
            setText(initial); setTextColor(ink); setHintTextColor(muted); textSize=16f
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_CLASS_TEXT
            setSingleLine(!multi); background=rounded(surface).apply { setStroke(dp(1), outline) }; setPadding(dp(14),dp(12),dp(14),dp(12)); hint=label
            parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        }
    }
    private fun toggle(parent: LinearLayout, title: String, initial: Boolean): CheckBox = CheckBox(this).apply { text = title; isChecked = initial; setTextColor(ink); buttonTintList=ColorStateList.valueOf(accent); setPadding(0,dp(6),0,dp(6)); parent.addView(this) }
    private fun task(message: String, block: suspend () -> Unit) {
        cancelTask(); val ticket = operation; busy = true; status.text = message
        job = lifecycleScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { if(ticket==operation) status.text = if(page in listOf("pair","backup")) dev.strix.core.data.sync.SyncFailure.describe(e) else "Operation failed. Check source/network and retry." }
            finally { if(ticket==operation) busy = false }
        }
    }
    private fun home() {
        data class Choice(val label: String, val key: String? = null, val favourites: Boolean = false)
        val groups = prefs.groups
        val visibility = prefs.homeListVisibility
        val choices = buildList {
            if (visibility.allChannels) add(Choice("All channels"))
            if (visibility.favourites || (fromGroups && favouritesOnly)) add(Choice("Favourites", favourites = true))
            groups.forEach { add(Choice(it.name, it.key)) }
        }
        val current = choices.firstOrNull { it.key == groupKey && it.favourites == favouritesOnly } ?: choices.firstOrNull()
        if (current != null) {
            if (current.key != groupKey || current.favourites != favouritesOnly) homeQuery = ""
            groupKey = current.key
            favouritesOnly = current.favourites
        }
        val body = screen("home", if (fromGroups) current?.label ?: "Channels" else "Live TV", false)
        if(fromGroups)backAction={fromGroups=false;groups()}
        if (current == null) {
            status.text = "Show a home list in Settings or create a group."
            return
        }
        val groupBar = actionRow(body).apply { background = rounded(surface) }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, choices.map { it.label })
            backgroundTintList = ColorStateList.valueOf(accent)
            setPadding(dp(10), 0, dp(10), 0)
            contentDescription = "Channel list"
            setSelection(choices.indexOf(current))
        }
        groupBar.addView(spinner, LinearLayout.LayoutParams(-1, dp(44)))
        val searchRow = actionRow(body)
        val query = field(searchRow, "Search channels", homeQuery).apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
        }
        val controls=actionRow(body)
        val list = ListView(this); body.addView(list, LinearLayout.LayoutParams(-1,0,1f))
        val pagination = actionRow(body)
        val pageSize = 80
        var offset = 0
        var total = 0
        var loadedQuery = ""
        var displayed = emptyList<Channel>()
        var selecting=false
        val selected = mutableMapOf<String, Pair<Int, Channel>>()
        var changingPage = false
        lateinit var draw: () -> Unit
        lateinit var load: () -> Unit
        fun setOrder(from:String,to:String){
            if(busy || selecting || query.text.isNotBlank())return
            val chosen=prefs.groups.firstOrNull{it.key==groupKey}
            val order=chosen?.ids ?: prefs.favourites
            val a=order.indexOf(from);val b=order.indexOf(to)
            if(a<0 || b<0)return
            val next=order.toMutableList();next.add(b,next.removeAt(a))
            if(chosen==null)prefs.favourites=next else prefs.groups=prefs.groups.map{if(it.key==chosen.key)it.copy(ids=next)else it}
            val byId=displayed.associateBy{it.id.value};displayed=next.mapNotNull{byId[it]}
            draw(); status.text="Order saved · sync to TV when ready"
        }
        draw = {
            controls.removeAllViews()
            pagination.removeAllViews()
            pagination.visibility = View.GONE
            if (!favouritesOnly && groupKey == null && total > pageSize) {
                pagination.visibility = View.VISIBLE
                smallAction(pagination, "Previous") { if (!busy && offset > 0) { offset -= pageSize; changingPage = true; load() } }
                    .isEnabled = offset > 0
                smallAction(pagination, "Next") { if (!busy && offset + pageSize < total) { offset += pageSize; changingPage = true; load() } }
                    .isEnabled = offset + pageSize < total
            }
            if(selecting){
                val allSelected = selected.size == if (groupKey == null && !favouritesOnly) total else displayed.size
                smallAction(controls, if (allSelected) "Clear" else "All") {
                    if (!busy && allSelected) {
                        selected.clear()
                        draw()
                    } else if (!busy) {
                        task("Selecting channels…") {
                            val rows = if (groupKey == null && !favouritesOnly && total > displayed.size) {
                                val imported = repository.observeChannels(loadedQuery).first()
                                val addons = prefs.library.filter { loadedQuery.isBlank() || it.label.contains(loadedQuery, true) }
                                (imported + addons).distinctBy { it.id }
                            } else displayed
                            rows.forEachIndexed { index, channel -> selected[channel.id.value] = index to channel }
                            draw()
                        }
                    }
                }
                smallAction(controls, "Edit (${selected.size})", true) {
                    if (!busy && selected.isNotEmpty()) bulkDestination(selected.values.sortedBy { it.first }.map { it.second })
                }
                if(groupKey!=null || favouritesOnly)smallAction(controls,"Remove"){if(selected.isNotEmpty())AlertDialog.Builder(this).setMessage("Remove ${selected.size} selected channels from this group?").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->if(addMembers(groupKey,displayed.filter{it.id.value in selected},true))load()}.show()}
                smallAction(controls,"Done"){selecting=false;selected.clear();load()}
            }else{
                if (displayed.isNotEmpty()) smallAction(controls,"Select") {
                    if (!busy) { selecting = true; draw() }
                }
                if(groupKey!=null || favouritesOnly)smallAction(controls,"+ Add channels",true){groupPicker(groupKey){home()}}
            }
            controls.visibility = if (controls.childCount == 0) View.GONE else View.VISIBLE
            val saved=groupKey!=null || favouritesOnly
            val move:((String,String)->Unit)?=if(saved && query.text.isBlank() && !selecting) ::setOrder else null
            val options:((Channel)->Unit)?=if(selecting)null else {c -> if(!busy)channelOptions(c,{home()},{load()})}
            val first=list.firstVisiblePosition;val top=list.getChildAt(0)?.top ?: 0
            showChannels(list, displayed, move, if (selecting) selected.keys else null, options, groupNumbers = saved) { c ->
                if(!busy){if(selecting){if (selected.remove(c.id.value) == null) selected[c.id.value] = (offset + displayed.indexOf(c)) to c; draw()}else play(c,false,{home()})}
            }
            list.setSelectionFromTop(first,top)
            if(selecting)status.text="${selected.size} selected · tap rows to select"
        }
        load = {
            homeQuery = query.text.toString().trim()
            if (!changingPage || loadedQuery != homeQuery) {
                selecting = false
                selected.clear()
            }
            changingPage = false
            task("Loading channels…") {
                val q=homeQuery;val chosen=prefs.groups.firstOrNull{it.key==groupKey}
                if (q != loadedQuery || chosen != null || favouritesOnly) offset = 0
                loadedQuery = q
                displayed =
                    if (chosen != null || favouritesOnly) {
                        val members = groupChannels(chosen?.ids ?: prefs.favourites)
                        ChannelNumbers.forGroup(members.asSequence()).filter {
                            q.isBlank() || it.label.contains(q, true)
                        }
                    } else {
                        val window = repository.catalogueWindow(q, offset, pageSize)
                        offset = window.offset
                        total = window.total
                        window.channels
                    }
                draw()
                list.setSelection(0)
                status.text = when {
                    selecting -> "${selected.size} selected · tap rows to select"
                    credentials.current() == null -> "Add a source in Settings or sync with your TV."
                    displayed.isEmpty() -> "No channels in this list."
                    chosen == null && !favouritesOnly && total > pageSize -> "${offset + 1}–${offset + displayed.size} of $total channels"
                    else -> resources.getQuantityString(R.plurals.channel_count, displayed.size, displayed.size) +
                        if ((chosen != null || favouritesOnly) && q.isBlank()) " · drag ≡ to reorder" else ""
                }
            }
        }
        searchRow.addView(styleButton(Button(this)).apply {
            text = "Search"
            setOnClickListener { hideKeyboard(query); load() }
        }, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(8) })
        query.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER
            if (action == EditorInfo.IME_ACTION_SEARCH || enter) {
                if (!enter || event?.action == android.view.KeyEvent.ACTION_DOWN) { hideKeyboard(query); load() }
                true
            } else false
        }
        query.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){homeQuery=s?.toString().orEmpty()}
            override fun afterTextChanged(s:Editable?)=Unit
        })
        spinner.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,pos:Int,id:Long){
                val choice = choices[pos]
                if(choice.key!=groupKey || choice.favourites!=favouritesOnly){groupKey=choice.key;favouritesOnly=choice.favourites;homeQuery="";query.setText("");load()}
            }
        }
        load()
    }
    private fun bulkDestination(channels: List<Channel>) {
        val groups=prefs.groups
        val names=listOf("Favourites")+groups.map{it.name}
        AlertDialog.Builder(this).setTitle("Choose destination group").setItems(names.toTypedArray()){_,i->
            val key=groups.getOrNull(i-1)?.key
            AlertDialog.Builder(this).setTitle(names[i]).setItems(arrayOf("Add selected channels","Remove selected channels")){_,action->
                val ids=channels.map{it.id.value}.toSet()
                val old=if(key==null)prefs.favourites else groups.first{it.key==key}.ids
                val next=if(action==0)(old+ids).distinct() else old.filterNot{it in ids}
                val success=runCatching{
                    val updatedGroups=groups.map{if(it.key==key)it.copy(ids=next)else it}
                    if(key==null)require(next.size<=5000) else dev.strix.core.data.ChannelGroupRules.validate(updatedGroups)
                    if(action==0){
                        val library=(prefs.library+channels.filter{it.id.value.startsWith("addon:")}).distinctBy{it.id}
                        require(library.size<=500);prefs.library=library
                    }
                    if(key==null)prefs.favourites=next else prefs.groups=updatedGroups
                }.isSuccess
                if(success)home() else status.text="Group capacity reached; nothing changed"
            }.show()
        }.show()
    }
    private fun settings() {
        val body = screen("settings", "Settings")
        section(body, "Sources and playback")
        settingsLink(body, "Configuration", "Playlists, addons, programme guide and TV startup") { configuration() }
        settingsLink(body, "Manage addons") { manageAddons() }
        section(body, "Home lists")
        val visible = prefs.homeListVisibility
        toggle(body, "Show All channels", visible.allChannels).setOnCheckedChangeListener { _, checked ->
            prefs.homeListVisibility = prefs.homeListVisibility.copy(allChannels = checked)
        }
        toggle(body, "Show Favourites", visible.favourites).setOnCheckedChangeListener { _, checked ->
            prefs.homeListVisibility = prefs.homeListVisibility.copy(favourites = checked)
        }
        section(body, "Channel numbers and storage")
        settingsLink(body, "Import existing playlist channel numbers") { task("Importing existing numbers…") {
            val oldNumbers = prefs.channelNumbers
            val next = ChannelNumbers.importExisting(oldNumbers, repository.observeChannels().first())
            prefs.channelNumbers = next
            status.text = "Imported ${next.size-oldNumbers.size} numbers. Sync to TV to apply."
        } }
        settingsLink(body, "Backup / restore configuration", "Encrypted settings files") { backups() }
        settingsLink(body, "Storage management") { storage() }
        body.addView(TextView(this).apply {
            text = "${getString(R.string.app_name)} · v${packageManager.getPackageInfo(packageName, 0).versionName}"
            setTextColor(muted)
            textSize = 12f
            setPadding(dp(2), dp(20), dp(2), dp(8))
        })
    }

    private fun configuration() {
        val body = screen("configuration", "Configuration")
        backAction = { settings() }
        task("Loading settings…") {
            val old = credentials.current()
            section(body, "IPTV and addons")
            val playlists = field(body,"M3U playlist URLs (one per line)", when(old){ is StreamSourceConfig.M3u -> old.url; is StreamSourceConfig.Combined -> old.playlistUrls.joinToString("\n"); else -> "" },multi=true)
            val manifests = field(body,"Stremio live addon manifest URLs (one per line)",(old as? StreamSourceConfig.Combined)?.addonUrls.orEmpty().joinToString("\n"),multi=true)
            val host = field(body,"Xtream host (alternative to M3U/addons)",(old as? StreamSourceConfig.Xtream)?.host.orEmpty())
            val user = field(body,"Xtream username",(old as? StreamSourceConfig.Xtream)?.username.orEmpty(),true)
            val pass = field(body,"Xtream password",(old as? StreamSourceConfig.Xtream)?.password.orEmpty(),true)
            section(body, "Programme guide")
            val guideEnabled = toggle(body, "Enable programme guide", prefs.epgEnabled)
            val epgUrl = field(body,"XMLTV EPG URL",prefs.epgUrl)
            button(body,"Refresh saved programme guide") {
                if (prefs.epgEnabled) task("Refreshing guide…") { status.text = if (epg.refresh()) "Guide updated" else "Could not refresh the guide. Check the URL and provider." }
                else status.text = "Programme guide is off. Enable it and save settings to refresh."
            }
            section(body, "TV startup and playback")
            val full = toggle(body,"TV direct fullscreen startup",prefs.startupFullscreen)
            startupControls(body, includeFullscreen=false) { }
            val cycle = toggle(body,"TV cycle navigation",prefs.cycle)
            val auto = toggle(body,"Auto-play first compatible stream",prefs.autoStream)
            toggle(body,"Prefer last working source on this device",prefs.preferLastWorking).setOnCheckedChangeListener{_,checked->prefs.preferLastWorking=checked}
            button(body,"Save configuration", primary = true) { task("Saving and importing if needed…") {
                fun lines(edit: EditText) = edit.text.toString().lines().map(String::trim).filter(String::isNotEmpty)
                val source = if (host.text.isNotBlank()) {
                    require(lines(playlists).isEmpty() && lines(manifests).isEmpty())
                    JSONObject().put("type","xtream").put("host",host.text.toString().trim()).put("username",user.text.toString()).put("password",pass.text.toString())
                } else JSONObject().put("type","combined").put("playlists",JSONArray(lines(playlists))).put("addons",JSONArray(lines(manifests)))
                val parsed = ConfigSync.parseSource(source)
                val newSource = when {
                    old is StreamSourceConfig.M3u && parsed is StreamSourceConfig.Combined && parsed.playlistUrls == listOf(old.url) && parsed.addonUrls.isEmpty() -> old
                    old is StreamSourceConfig.Combined && parsed is StreamSourceConfig.Combined -> parsed.copy(bufferSeconds = old.bufferSeconds, lowRam = old.lowRam)
                    else -> parsed
                }
                val e = epgUrl.text.toString().trim(); if(e.isNotBlank()) ConfigSync.validateUrl(e)
                if (newSource != old || repository.channelCount() == 0) config.saveSource(newSource)
                prefs.epgUrl = e; prefs.epgEnabled = guideEnabled.isChecked
                prefs.startupFullscreen = full.isChecked; prefs.cycle = cycle.isChecked; prefs.autoStream = auto.isChecked
                status.text = "Saved. Use Sync TV to send settings."
            } }
            status.text = "Changes are local until you sync."
        }
    }
    private fun storage() {
        val body = screen("storage", "Storage management"); backAction = { settings() }
        val details = TextView(this).apply { setTextColor(Color.WHITE) }; body.addView(details)
        body.addView(TextView(this).apply { text = "Caches can be cleared without deleting your settings. SQLite may reuse freed pages instead of shrinking the database immediately."; setTextColor(Color.LTGRAY) })
        suspend fun summary() {
            details.text = withContext(Dispatchers.IO) {
                val disk = SingletonImageLoader.get(this@MainActivity).diskCache
                "Channels: ${repository.channelCount()}\nEPG entries: ${epg.cachedProgrammeCount()}\nDatabase + journal: ${StorageStats.format(StorageStats.catalogueBytes(this@MainActivity))}\nImage disk cache: ${StorageStats.format(disk?.size ?: 0L)} / ${StorageStats.format(disk?.maxSize ?: 0L)}"
            }
            status.text = "Storage information"
        }
        fun confirm(label: String, action: suspend () -> Unit) {
            AlertDialog.Builder(this).setTitle(label).setMessage("This removes cached data only, not your configuration.")
                .setNegativeButton("Cancel", null).setPositiveButton("Clear") { _, _ -> task("Clearing cache…") { action(); summary() } }.show()
        }
        button(body,"Refresh storage info") { task("Checking storage…") { summary() } }
        button(body,"Clear image cache") { confirm("Clear cached images?") {
            val loader = SingletonImageLoader.get(this@MainActivity); loader.memoryCache?.clear()
            withContext(Dispatchers.IO) { loader.diskCache?.clear() }
        } }
        button(body,"Clear EPG cache") { confirm("Clear cached programme guide?") { epg.clearCache() } }
        button(body,"Backup / restore configuration") { backups() }
        task("Checking storage…") { summary() }
    }
    private fun pairing() {
        val body = screen("pair", "Sync with Strix Live TV")
        val link = field(body,"Paste full QR link (including #key)",secret=true)
        qrField = link
        button(body,"Scan TV QR") { try { camera.launch(com.journeyapps.barcodescanner.ScanOptions().apply { setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE); setPrompt("Point at the TV pairing QR"); setBeepEnabled(false); setOrientationLocked(false) }) } catch (_: Exception) { status.text = "Camera unavailable. Use Lens or choose QR image." } }
        button(body,"Read QR from image") { gallery.launch("image/*") }
        fun confirm(title: String, message: String, action: () -> Unit) { android.app.AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel",null).setPositiveButton("Continue") { _,_ -> action() }.show() }
        button(body,"Pull settings from TV") { confirm("Replace phone settings?", "TV configuration replaces phone configuration.") { task("Receiving settings…") {
            val data = PairingClient.exchange(link.text.toString(),"pull","PULL".toByteArray()); config.apply(JSONObject(data.toString(Charsets.UTF_8))); link.text.clear(); status.text = "Received. Return to channels."
        } } }
        button(body,"Send settings to TV") { confirm("Replace TV settings?", "Phone configuration replaces TV configuration. Open a new pairing QR for each transfer.") { task("Sending settings…") {
            val data = PairingClient.exchange(link.text.toString(),"push",config.snapshot().toString().toByteArray(Charsets.UTF_8)); check(data.toString(Charsets.UTF_8)=="OK"); link.text.clear(); status.text = "TV accepted settings. Select Apply and return on TV."
        } } }
        status.text = "Same Wi-Fi. Scan the TV QR or paste the full link from Lens. Do not share the link."
    }
    private fun retainMatching(entries: List<Channel>): Channel? {
        val first = entries.firstOrNull() ?: return null
        if (entries.size == 1) return first
        val old = prefs.sourceGroups
        val owners = entries.map { ChannelSources.owner(it.id.value,old) }.distinct()
        val existing = owners.filter { it in old }
        val anchor = existing.singleOrNull() ?: first.id.value
        val anchorRow = (entries + prefs.library).firstOrNull { it.id.value == anchor } ?: first
        if (existing.size > 1 || anchorRow.id.value != anchor) {
            notifyUser("Matching entries belong to different saved channels; use Manage sources to merge them")
            return null
        }
        val protected = (prefs.favourites + prefs.groups.flatMap { it.ids } + listOfNotNull(prefs.lastId)).toSet()
        val extra = entries.filter { it.id.value != anchor && it.id.value !in ChannelSources.members(anchor,old) }
        if(extra.any { it.id.value in protected || ChannelNumbers.key(it) in prefs.channelNumbers }) {
            notifyUser("A matching channel already has a group or number; merge it manually")
            return null
        }
        val ids = (ChannelSources.members(anchor,old) + extra.map { it.id.value }).distinct()
        val library = (prefs.library + entries.filter { it.id.value.startsWith("addon:") }).distinctBy { it.id }
        val updated = old + (anchor to ids)
        if(runCatching { ChannelSources.validate(updated); require(library.size <= 500) }.isFailure) {
            notifyUser("Source or library limit reached"); return null
        }
        prefs.saveSourcesAndLibrary(updated,library)
        return anchorRow
    }
    private fun addonSearch(initialQuery: String = "", repeatSearch: Boolean = false, deepSearch: Boolean = false,
        pickTitle:String?=null,pickReturn:(()->Unit)?=null,singlePick:Boolean=false,onPick:((List<Channel>)->Unit)?=null) {
        val body = screen(if(onPick==null)"addons" else "addonPicker", pickTitle ?: "Discover live TV",false)
        if(pickReturn!=null)backAction=pickReturn
        val q = field(body,"Channel name",initialQuery).apply { inputType=InputType.TYPE_CLASS_TEXT; imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH }
        val list = ListView(this)
        val selectionBar=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val selected=linkedSetOf<String>()
        var selecting=onPick!=null && !singlePick
        var displayed=emptyList<Channel>()
        var lastQuery=initialQuery
        var lastDeep=deepSearch
        var hideDuplicates=true
        var providerFilter:String?=null
        var visibleRows=emptyList<Channel>()
        fun drawResults(){
            selectionBar.removeAllViews()
            val back={addonSearch(lastQuery,true,lastDeep)}
            val filtered=displayed.filter{providerFilter==null || it.group==providerFilter}
            val grouped = if(hideDuplicates) AddonFallbackGroups.matches(filtered) else filtered.map{listOf(it)}
            val byId=grouped.associateBy{it.first().id}
            val visible=grouped.map { it.first() }
            visibleRows=visible
            selected.retainAll(visible.map{it.id.value}.toSet())
            if(!singlePick){
                if(selecting){
                    smallAction(selectionBar,if(selected.size==visible.size && visible.isNotEmpty())"Clear" else "All"){if(selected.size==visible.size)selected.clear()else selected.addAll(visible.map{it.id.value});drawResults()}
                    smallAction(selectionBar,if(onPick==null)"Edit (${selected.size})" else "Add (${selected.size})",true){if(selected.isNotEmpty()){val chosen=visible.filter{it.id.value in selected}.flatMap{byId[it.id].orEmpty()};if(onPick!=null){cancelTask();onPick(chosen)}else bulkDestination(AddonFallbackGroups.matches(chosen).mapNotNull(::retainMatching))}}
                    smallAction(selectionBar,if(onPick==null)"Done" else "Clear"){selecting=onPick!=null;selected.clear();drawResults()}
                }else smallAction(selectionBar,"Select channels"){if(displayed.isNotEmpty()){cancelTask();selecting=true;drawResults()}}
            }
            val options:((Channel)->Unit)?=if(!selecting && onPick==null){c->cancelTask();retainMatching(byId[c.id].orEmpty())?.let{channelOptions(it,back,{drawResults()})}}else null
            val first=list.firstVisiblePosition; val top=list.getChildAt(0)?.top ?: 0
            showChannels(list,visible,selected=if(selecting)selected else null,onOptions=options,discoveryCounts=byId.mapKeys{it.key.value}.mapValues{it.value.size}){c->
                if(singlePick && onPick!=null){cancelTask();onPick(byId[c.id].orEmpty())}
                else if(selecting){if(!selected.add(c.id.value))selected.remove(c.id.value);drawResults()}
                else{cancelTask();val entries=byId[c.id].orEmpty();retainMatching(entries)?.let{play(it,false,back)}}
            }
            list.setSelectionFromTop(first,top)
            if(selecting)status.text="${selected.size} selected · tap rows to select"
        }
        fun search(deep: Boolean) {
            val query = q.text.toString().trim()
            if(query.isBlank()) { status.text="Enter a channel name"; return }
            selecting=onPick!=null && !singlePick;selected.clear();displayed=emptyList();lastQuery=query;lastDeep=deep;providerFilter=null;drawResults()
            task("Searching…") {
                val source = credentials.current() as? StreamSourceConfig.Combined
                val urls = source?.addonUrls.orEmpty().filter { ChannelSources.enabled(it,prefs.disabledAddons,addons) }
                if(urls.isEmpty()) { status.text="Add a live catalogue addon in Settings"; return@task }
                val found = linkedMapOf<ChannelId,Channel>()
                val gate = Semaphore(3)
                var done = 0
                coroutineScope {
                    urls.forEachIndexed { i,url -> launch {
                        val key = "$url|live|$deep|${query.lowercase(java.util.Locale.ROOT)}"
                        val cached = searchCache[key]?.takeIf { android.os.SystemClock.elapsedRealtime()-it.time < 120_000 }
                        val result = cached?.channels ?: gate.withPermit {
                            try { addons.search(url,i,query,deepFallback=deep,mediaKind=null,cacheManifest=true) }
                            catch(e: CancellationException){throw e} catch(_:Exception){emptyList()}
                        }
                        ensureActive()
                        if(result.isNotEmpty()) searchCache[key] = CachedSearch(android.os.SystemClock.elapsedRealtime(),result)
                        result.forEach { found[it.id]=it }; done++
                        displayed=found.values.toList();drawResults()
                        status.text=("${list.count} results · ${found.size} entries") + " · $done/${urls.size} addons" + if(done==urls.size && found.isEmpty() && !deep) " · Try deep search" else ""
                    } }
                }
            }
        }
        val actions=actionRow(body)
        smallAction(actions,"Search",true){hideKeyboard(q);search(false)}
        smallAction(actions,"Deep search"){hideKeyboard(q);search(true)}
        val options=actionRow(body)
        smallAction(options,"Cancel"){cancelTask();status.text="Search cancelled"}
        smallAction(options,"Filters"){
            val providers=listOf("All addons")+displayed.mapNotNull{it.group}.distinct().sorted()
            val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),0,dp(16),0)}
            val hide=toggle(content,"Group duplicate addon entries",hideDuplicates)
            val spinner=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,providers);setSelection(providers.indexOfFirst{it==providerFilter}.coerceAtLeast(0))}
            content.addView(spinner)
            AlertDialog.Builder(this).setTitle("Discover filters").setView(content).setNegativeButton("Cancel",null).setPositiveButton("Apply"){_,_->
                hideDuplicates=hide.isChecked;providerFilter=providers.getOrNull(spinner.selectedItemPosition)?.takeIf{spinner.selectedItemPosition>0};selected.clear();drawResults();status.text="${visibleRows.size} results · ${displayed.size} total entries"
            }.show()
        }
        q.setOnEditorActionListener { _,actionId,_ -> if(actionId==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){search(false);true}else false }
        body.addView(selectionBar,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        drawResults()
        if(repeatSearch) search(deepSearch)
    }
    private fun manageAddons() {
        val body=screen("manageAddons","Manage addons"); backAction={settings()}
        task("Loading addons…") {
            val urls=(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty()
            urls.forEachIndexed { i,url ->
                val key=addons.providerKey(url)
                val label="Addon ${i+1} · ${runCatching { java.net.URI(url).host }.getOrNull().orEmpty()}"
                toggle(body,label,key !in prefs.disabledAddons).setOnCheckedChangeListener { _, enabled ->
                    prefs.disabledAddons=if(enabled) prefs.disabledAddons-key else prefs.disabledAddons+key
                    searchCache.clear(); status.text="Saved · sync to TV when ready"
                }
            }
            status.text=if(urls.isEmpty()) "Add manifest URLs in Settings first" else "Disabled addons are skipped in search and stream resolution."
        }
    }
    private fun mergeInto(source: Channel, returnTo: () -> Unit) {
        val body=screen("merge","Merge ${source.label} into channel",false); backAction=returnTo
        val q=field(body,"Find primary channel",source.label)
        val list=ListView(this)
        fun load()=task("Finding channels…") {
            val query=q.text.toString().trim()
            val rows=(repository.observeChannels(query.takeIf{it.isNotBlank()}).first()+prefs.library.filter{query.isBlank() || it.label.contains(query,true)})
                .distinctBy{it.id}.filter{it.id!=source.id}
            showChannels(list,rows){target ->
                addSource(target,source){sourceEditor(target,returnTo)}
            }
            status.text="${rows.size} matching channels"
        }
        button(body,"Find channel"){load()};body.addView(list,LinearLayout.LayoutParams(-1,0,1f));load()
    }
    private fun addSource(anchor:Channel, source:Channel, returnTo:()->Unit) = addSources(anchor,listOf(source),returnTo)
    private fun addSources(anchor:Channel, sources:List<Channel>, returnTo:()->Unit){
        val old=prefs.sourceGroups;val a=anchor.id.value
        if(ChannelSources.owner(a,old)!=a){notifyUser("Open the combined channel to add sources");return}
        val current=old[a]?:listOf(a)
        val added=sources.distinctBy{it.id}.filterNot{it.id.value in current}
        if(added.isEmpty()){notifyUser("Source already included");return}
        val incoming=added.map{ChannelSources.owner(it.id.value,old)}.toSet()-a
        val replaced=incoming.flatMap{ChannelSources.members(it,old)}.distinct()
        val library=(prefs.library+(listOf(anchor)+added).filter{it.id.value.startsWith("addon:")}).distinctBy{it.id}
        val ids=(current+replaced).distinct()
        val updated=(old-incoming)+(a to ids)
        if(runCatching{ChannelSources.validate(updated);require(library.size<=500)}.isFailure){notifyUser("Source is merged elsewhere or source limit reached");return}
        val name=added.first().group?.takeIf{added.first().id.value.startsWith("addon:")}?:added.first().label
        AlertDialog.Builder(this).setTitle("Add $name as fallback?").setMessage("${added.joinToString("\n"){it.name}}\n\nReview original names, languages and quality. ${ids.size} total sources. ${anchor.label} retains its group entry and number. Existing fallback group memberships move to the primary channel.")
            .setNegativeButton("Cancel",null).setPositiveButton("Add source"){_,_->
                fun remap(values:List<String>)=values.map{if(it in replaced)a else it}.distinct()
                prefs.saveSourcesAndLibrary(updated,library)
                val numbers=prefs.channelNumbers;val anchorKey=ChannelNumbers.key(anchor)
                val keys=(added.map(ChannelNumbers::key)+replaced.filter{it.startsWith("addon:")}.map{"i:$it"}).toSet()-anchorKey
                val inherited=keys.firstNotNullOfOrNull{numbers[it]}
                prefs.channelNumbers=(numbers-keys).let{if(anchorKey in it || inherited==null || prefs.numbered(anchor).remoteNumber>0)it else it+(anchorKey to inherited)}
                prefs.favourites=remap(prefs.favourites);prefs.groups=prefs.groups.map{it.copy(ids=remap(it.ids))}
                if(prefs.lastId?.let{it in replaced}==true)prefs.lastId=a
                returnTo()
            }.show()
    }
    private fun sourcePicker(c:Channel,returnTo:()->Unit){
        val body=screen("sourcePicker","Add source · ${c.label}",false);backAction=returnTo
        val q=field(body,"Search saved channels",c.label);val list=ListView(this)
        fun load(){hideKeyboard(q);task("Finding channels…"){
            val query=q.text.toString().trim();val excluded=(prefs.sourceGroups[c.id.value]?:listOf(c.id.value)).toSet()
            val rows=(repository.observeChannels(query.takeIf{it.isNotBlank()}).first()+prefs.library.filter{query.isBlank()||it.label.contains(query,true)}).distinctBy{it.id}.filterNot{it.id.value in excluded}
            val grouped=AddonFallbackGroups.matches(rows);val byId=grouped.associateBy{it.first().id}
            val visible=grouped.map { it.first() }
            showChannels(list,visible,discoveryCounts=byId.mapKeys{it.key.value}.mapValues{it.value.size}){addSources(c,byId[it.id].orEmpty(),returnTo)};status.text="${grouped.size} candidates · select a matching channel"
        }}
        val row=actionRow(body);smallAction(row,"Search"){load()};smallAction(row,"Discover addons"){addonSearch(initialQuery=q.text.toString(),repeatSearch=q.text.isNotBlank(),pickTitle="Find fallback source",pickReturn={sourcePicker(c,returnTo)},singlePick=false,onPick={addSources(c,it,returnTo)})}
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f));q.setOnEditorActionListener{_,id,_->if(id==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){load();true}else false};load()
    }
    private fun sourceEditor(c:Channel,returnTo:()->Unit){
        val body=screen("sources","Sources · ${c.label}");backAction=returnTo
        button(body,"+ Add another source"){sourcePicker(c){sourceEditor(c,returnTo)}}
        toggle(body,"Prefer last working source on this device",prefs.preferLastWorking).setOnCheckedChangeListener{_,v->prefs.preferLastWorking=v}
        toggle(body,"Automatic stream fallback",prefs.autoStream).setOnCheckedChangeListener{_,v->prefs.autoStream=v}
        task("Loading sources…"){
            val anchor=ChannelSources.owner(c.id.value,prefs.sourceGroups);val ids=ChannelSources.members(anchor,prefs.sourceGroups)
            val rows=(groupChannels(ids)+c).associateBy{it.id.value}
            fun save(next:List<String>){prefs.sourceGroups=if(next.size<2)prefs.sourceGroups-anchor else prefs.sourceGroups+(anchor to next);sourceEditor(c,returnTo)}
            val grouped=AddonFallbackGroups.saved(ids,anchor,rows)
            grouped.forEachIndexed{i,members ->
                val channels=members.mapNotNull{rows[it]}
                val channel=channels.firstOrNull();val provider=channel?.let{if(it.streamUrl.startsWith("addon:"))it.group?:"Addon" else runCatching{java.net.URI(it.streamUrl).host}.getOrNull()?:"IPTV"}?:"Unavailable"
                val title="${channel?.name?:"Unavailable channel"} · $provider"
                body.addView(TextView(this@MainActivity).apply{setTextColor(Color.WHITE);text="${i+1}. $title";setPadding(0,dp(12),0,dp(4))})
                val row=actionRow(body)
                fun move(to:Int){val next=grouped.toMutableList();java.util.Collections.swap(next,i,to);save(next.flatten())}
                if(i>0)smallAction(row,"↑ Up"){move(i-1)}
                if(i<grouped.lastIndex)smallAction(row,"↓ Down"){move(i+1)}
                if(members.size>1)smallAction(row,"Entries"){AlertDialog.Builder(this@MainActivity).setTitle(provider).setItems(channels.map{it.label}.toTypedArray()){_,index->
                    val entry=channels[index];streamDialog(entry,false,onlyReference=entry.streamUrl){choice->play(c,false,{sourceEditor(c,returnTo)},choice)}
                }.setNegativeButton("Close",null).show()}
                if(channel!=null)smallAction(row,"Streams"){streamDialog(channel,false,onlyReferences=channels.map{it.streamUrl}){choice->play(c,false,{sourceEditor(c,returnTo)},choice)}}
                if(anchor !in members)smallAction(row,"Remove"){AlertDialog.Builder(this@MainActivity).setMessage("Remove this fallback source and its ${members.size} matching entries?").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->save(ids-members.toSet())}.show()}
            }
            status.text="Top source first, unless last-working preference is enabled. Playlist variants and matching addon links may also be tried."
        }
    }
    private fun channelOptions(c:Channel,returnTo:()->Unit,onChanged:()->Unit=returnTo){
        val fav=c.id.value in prefs.favourites
        val labels=listOf("Play channel","Playback sources",if(fav)"Remove from Favourites" else "Add to Favourites","Add / remove groups","Change channel number","Manage playback sources","Merge into another channel","Programme guide","Set as TV startup channel") + if(c.id.value.startsWith("addon:"))listOf("Save to addon library")else emptyList()
        AlertDialog.Builder(this).setTitle(c.label).setItems(labels.toTypedArray()){_,i->when(i){
            0->play(c,false,returnTo)
            1->streamDialog(c,false){choice->play(c,false,returnTo,choice)}
            2->{if(addMembers(null,listOf(c),fav)){onChanged();notifyUser(if(fav)"Removed from Favourites" else "Added to Favourites")}}
            3->chooseGroups(c,onChanged)
            4->editNumber(c,onChanged)
            5->sourceEditor(c,returnTo)
            6->mergeInto(c,returnTo)
            7->programmeGuide(c)
            8->{if(saveAddon(c)){prefs.lastId=c.id.value;notifyUser("TV startup channel saved")}}
            9->{if(saveAddon(c))notifyUser("Saved to library")}
        }}.setNegativeButton("Close",null).show()
    }
    private fun programmeGuide(c:Channel){task("Loading programme guide…"){
        val now=System.currentTimeMillis()/1000;val items=epg.timeline(c,now,now+86400)
        val format=java.text.SimpleDateFormat("HH:mm",java.util.Locale.getDefault())
        val lines=items.map{"${format.format(java.util.Date(it.startEpochSec*1000))}  ${it.title}"}
        AlertDialog.Builder(this@MainActivity).setTitle("Next 24 hours").setMessage(lines.joinToString("\n").ifBlank{"No programme information"}).setPositiveButton("Close",null).show();status.text="Programme guide"
    }}
    private fun editNumber(c: Channel, returnTo: () -> Unit) {
        if (!saveAddon(c)) return
        val key = ChannelNumbers.key(c)
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.numbered(c).remoteNumber.takeIf{it>0}?.toString().orEmpty()); hint="1–99999" }
        val dialog = AlertDialog.Builder(this).setTitle("Remote number · ${c.label}").setView(input)
            .setMessage(
                "Custom numbers take priority in All channels. Favourites and custom groups use their saved order.",
            )
            .setNegativeButton("Cancel",null).setNeutralButton("Reset"){_,_->prefs.channelNumbers=prefs.channelNumbers-key;returnTo()}.setPositiveButton("Save",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = input.text.toString().toIntOrNull()
            if(n == null || n !in 1..99999) { input.error="Enter 1–99999";return@setOnClickListener }
            val result = runCatching { ChannelNumbers.assign(prefs.channelNumbers,key,n) }
            if(result.isFailure) { input.error="Number already assigned; reset that channel first";return@setOnClickListener }
            prefs.channelNumbers=result.getOrThrow();dialog.dismiss();returnTo()
        } };dialog.show()
    }
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) showBackupPassword(uri, restoring = false)
    }
    private val readBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) showBackupPassword(uri, restoring = true)
    }
    private fun showBackupPassword(uri: Uri, restoring: Boolean) {
        if (page != "backup") backups()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val autofillHint = if (restoring) View.AUTOFILL_HINT_PASSWORD else "newPassword"
        val passwordField = field(form, "Backup password", secret = true, showLabel = false).apply {
            id = R.id.backup_password
            isSaveEnabled = false
            setAutofillHints(autofillHint)
            transformationMethod = PasswordTransformationMethod.getInstance()
            imeOptions = if (restoring) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
        }
        val confirmation = if (restoring) null else field(form, "Confirm password", secret = true, showLabel = false).apply {
            id = R.id.backup_confirm_password
            isSaveEnabled = false
            setAutofillHints(autofillHint)
            transformationMethod = PasswordTransformationMethod.getInstance()
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        toggle(form, "Show password", false).setOnCheckedChangeListener { _, shown ->
            for (input in listOfNotNull(passwordField, confirmation)) {
                val cursor = input.selectionEnd.coerceIn(0, input.length())
                input.transformationMethod = if (shown) null else PasswordTransformationMethod.getInstance()
                input.setSelection(cursor)
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (restoring) "Unlock backup" else "Protect backup")
            .setMessage(if (restoring) "Restoring replaces the settings on this phone." else "Use at least 8 characters. You’ll need this password to restore the backup.")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (restoring) "Restore" else "Save backup", null)
            .create()
        var submitted = false
        dialog.setOnDismissListener {
            passwordField.text.clear()
            confirmation?.text?.clear()
            if (!submitted && !restoring) lifecycleScope.launch { discardBackup(uri) }
        }
        dialog.setOnShowListener {
            val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            submit.setOnClickListener {
                if (passwordField.length() < 8) {
                    passwordField.error = "Use at least 8 characters"
                    passwordField.requestFocus()
                    return@setOnClickListener
                }
                if (confirmation != null && !TextUtils.equals(passwordField.text, confirmation.text)) {
                    confirmation.error = "Passwords don’t match"
                    confirmation.requestFocus()
                    return@setOnClickListener
                }
                val password = CharArray(passwordField.length()) { passwordField.text[it] }
                submitted = true
                if (!restoring) getSystemService(AutofillManager::class.java)?.commit()
                dialog.dismiss()
                if (restoring) restoreBackup(uri, password) else writeBackup(uri, password)
            }
            (confirmation ?: passwordField).setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
                submit.performClick()
                true
            }
            passwordField.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.show()
    }

    private fun writeBackup(uri: Uri, password: CharArray) = task("Writing encrypted backup…") {
        var written = false
        try {
            val snapshot = config.snapshot()
            withContext(Dispatchers.IO) {
                val bytes = ConfigBackup.encrypt(password, snapshot.toString().toByteArray(Charsets.UTF_8))
                requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                written = true
            }
            status.text = "Backup saved"
        } finally {
            password.fill('\u0000')
            if (!written) withContext(NonCancellable) { discardBackup(uri) }
        }
    }

    private suspend fun discardBackup(uri: Uri) = withContext(Dispatchers.IO) {
        // CreateDocument provides a new file. Remove it if the export never completed.
        runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
    }

    private fun restoreBackup(uri: Uri, password: CharArray) = task("Restoring configuration…") {
        try {
            val snapshot = withContext(Dispatchers.IO) {
                val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { stream ->
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val count = stream.read(chunk)
                        if (count < 0) break
                        require(buffer.size() + count <= ConfigBackup.MAX_FILE)
                        buffer.write(chunk, 0, count)
                    }
                    buffer.toByteArray()
                }
                JSONObject(ConfigBackup.decrypt(password, bytes).toString(Charsets.UTF_8))
            }
            config.apply(snapshot)
            status.text = "Restored. Sync to TV when ready."
        } finally {
            password.fill('\u0000')
        }
    }

    private fun backups() {
        val body = screen("backup", "Configuration backup")
        backAction = { settings() }
        status.text = "Save or restore your sources, groups, favourites and settings in an encrypted file."
        button(body, "Export backup") { createBackup.launch("strix-settings.strixbackup") }
        button(body, "Restore backup") { readBackup.launch(arrayOf("*/*")) }
    }
    private var vodId: String? = null
    private val history by lazy { getSharedPreferences("mobile_watch_positions",MODE_PRIVATE) }
    private data class StreamChoice(val ref:String,val option:PlaybackOption,val alternatives:List<PlaybackOption>)
    private var streamJob:Job?=null
    private var streamPickerDialog:AlertDialog?=null
    private var playerView:PlayerView?=null
    private var playerTop:LinearLayout?=null
    private var playerBottom:LinearLayout?=null
    private var previousOrientation:Int?=null
    private var controlsHideJob:Job?=null
    private var playerOrientation:String
        get()=uiPrefs.getString("player_orientation","Auto")?:"Auto"
        set(value){uiPrefs.edit().putString("player_orientation",value).apply()}
    private var playerSize:String
        get()=uiPrefs.getString("player_size","Fit")?:"Fit"
        set(value){uiPrefs.edit().putString("player_size",value).apply()}
    private fun applyOrientation(){requestedOrientation=when(playerOrientation){"Portrait"->ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;"Landscape"->ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;else->ActivityInfo.SCREEN_ORIENTATION_USER}}
    private fun applyPlayerLayout(){
        val landscape=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
        val bars=WindowInsetsControllerCompat(window,window.decorView)
        bars.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if(landscape)bars.hide(WindowInsetsCompat.Type.systemBars())else bars.show(WindowInsetsCompat.Type.systemBars())
        playerView?.resizeMode=when(playerSize){"Zoom"->AspectRatioFrameLayout.RESIZE_MODE_ZOOM;"Stretch"->AspectRatioFrameLayout.RESIZE_MODE_FILL;else->AspectRatioFrameLayout.RESIZE_MODE_FIT}
        ViewCompat.requestApplyInsets(root)
    }
    private fun exitPlayerLayout(){
        controlsHideJob?.cancel();controlsHideJob=null;playerView=null;playerTop=null;playerBottom=null
        WindowInsetsControllerCompat(window,window.decorView).show(WindowInsetsCompat.Type.systemBars())
        previousOrientation?.let{requestedOrientation=it};previousOrientation=null
    }
    override fun onConfigurationChanged(newConfig:Configuration){super.onConfigurationChanged(newConfig);if(page=="player"){applyPlayerLayout();showPlayerControls()}}
    private fun showPlayerControls(show:Boolean=true){
        controlsHideJob?.cancel();controlsHideJob=null
        playerTop?.visibility=if(show)View.VISIBLE else View.GONE;playerBottom?.visibility=if(show)View.VISIBLE else View.GONE
        if(show && resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE){controlsHideJob=lifecycleScope.launch{delay(4500);if(page=="player" && streamPickerDialog==null && player?.isPlaying==true)showPlayerControls(false)}}
    }
    private suspend fun playerRefs(c:Channel,vod:Boolean):List<String>{
        val urls=(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty()
        return (if(vod)(listOf(c.streamUrl)+addons.alternateReferences(c.streamUrl,urls)).filter{ChannelSources.allowed(it,urls,prefs.disabledAddons,addons)}
            else prefs.prioritise(c,ChannelSources.references(c,prefs.sourceGroups,prefs.library,repository,urls,prefs.disabledAddons,addons)))
    }
    private suspend fun resolveOptions(ref:String,vod:Boolean):List<PlaybackOption>{
        val urls=(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty()
        return if(ref.startsWith("addon:")){
            if(ChannelSources.allowed(ref,urls,prefs.disabledAddons,addons))addons.streams(ref,urls,allowMetadataFallback=!vod)else emptyList()
        }else listOf(ChannelSources.iptvOption(ref,null,repository,"IPTV · ${runCatching{java.net.URI(ref).host}.getOrNull().orEmpty()}"))
    }
    private fun streamDialog(c:Channel,vod:Boolean,onlyReference:String?=null,onlyReferences:List<String>?=null,onPick:(StreamChoice)->Unit){
        if(!vod && onlyReference==null && onlyReferences==null){
            streamPickerDialog?.dismiss();streamJob?.cancel();controlsHideJob?.cancel()
            val adapter=ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,mutableListOf())
            val list=ListView(this);list.adapter=adapter
            val dialog=AlertDialog.Builder(this).setTitle("Playback sources · ${c.label}").setView(list).setNegativeButton("Close",null).create()
            var sources=emptyList<ChannelSources.Source>()
            list.setOnItemClickListener{_,_,i,_->sources.getOrNull(i)?.let{source->dialog.dismiss();streamDialog(c,false,onlyReference=source.reference,onPick=onPick)}}
            dialog.setOnDismissListener{if(streamPickerDialog===dialog){streamJob?.cancel();streamPickerDialog=null;streamJob=null;if(page=="player")showPlayerControls()}}
            streamPickerDialog=dialog;dialog.show()
            streamJob=lifecycleScope.launch{
                val urls=(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty()
                sources=ChannelSources.sources(c,prefs.sourceGroups,prefs.library,repository,urls,prefs.disabledAddons,addons)
                adapter.addAll(sources.mapIndexed{i,source->"${i+1}. ${source.label}"});adapter.notifyDataSetChanged()
                if(sources.isEmpty())adapter.add("No enabled sources")
            }
            return
        }
        streamPickerDialog?.dismiss();streamJob?.cancel();controlsHideJob?.cancel()
        val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        val message=TextView(this).apply{text="Finding streams…";setTextColor(muted)};content.addView(message)
        val list=ListView(this);content.addView(list,LinearLayout.LayoutParams(-1,dp(240)))
        val dialog=AlertDialog.Builder(this).setTitle("Streams · ${c.label}").setView(content).setNegativeButton("Close",null).create()
        val found=linkedMapOf<Pair<String,Map<String,String>>,StreamChoice>()
        val adapter=ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,mutableListOf());list.adapter=adapter
        var visible=emptyList<StreamChoice>()
        list.setOnItemClickListener{_,_,pos,_->visible.getOrNull(pos)?.let{choice->dialog.dismiss();onPick(choice)}}
        if(!vod && onlyReference!=null) button(content,"Play first available stream"){visible.firstOrNull()?.let{choice->dialog.dismiss();onPick(choice)}?:notifyUser("Loading or no streams available")}
        dialog.setOnDismissListener{if(streamPickerDialog===dialog){streamJob?.cancel();streamJob=null;streamPickerDialog=null;if(page=="player")showPlayerControls()}}
        streamPickerDialog=dialog;dialog.show()
        streamJob=lifecycleScope.launch{
            try{
                val refs=onlyReferences?:onlyReference?.let{listOf(it)}?:playerRefs(c,vod)
                for((index,ref) in refs.withIndex()){
                    val options=try{resolveOptions(ref,vod).distinctBy{it.url to it.headers}.take(12)}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
                    currentCoroutineContext().ensureActive()
                    options.forEach{if(found.size<120)found.putIfAbsent(it.url to it.headers,StreamChoice(ref,it,options))}
                    visible=found.values.toList();adapter.clear();adapter.addAll(visible.mapIndexed{i,choice->choice.option.title?.takeIf{it.isNotBlank()}?:"Stream ${i+1}"});adapter.notifyDataSetChanged()
                    message.text="${visible.size} streams · ${index+1}/${refs.size} sources checked"
                }
                message.text=if(visible.isEmpty())"No compatible streams found" else "${visible.size} streams · select one to play"
            }catch(e:CancellationException){throw e}catch(_:Exception){message.text="Could not load streams. Close and retry."}
        }
    }
    private fun play(c: Channel, vod: Boolean = false, returnTo: () -> Unit = { home() }, initial:StreamChoice?=null) {
        screen("player",c.label,false);backAction=returnTo
        if(previousOrientation==null)previousOrientation=requestedOrientation
        root.removeAllViews();root.setPadding(0,0,0,0)
        val frame=FrameLayout(this);root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        val view=PlayerView(this).apply{useController=false;setBackgroundColor(Color.BLACK)};playerView=view
        frame.addView(view,FrameLayout.LayoutParams(-1,-1))
        val touchSurface=View(this).apply{contentDescription="Show or hide playback controls";isClickable=true}
        frame.addView(touchSurface,FrameLayout.LayoutParams(-1,-1))
        val top=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xB3000000.toInt())};playerTop=top
        val heading=actionRow(top)
        smallAction(heading,"‹ Back"){goBack()}
        heading.addView(TextView(this).apply{text=c.label;setTextColor(Color.WHITE);textSize=17f;maxLines=2},LinearLayout.LayoutParams(0,-2,2f))
        top.addView(status,LinearLayout.LayoutParams(-1,-2))
        frame.addView(top,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        val bottom=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xB3000000.toInt())};playerBottom=bottom
        frame.addView(bottom,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
        val row=actionRow(bottom)
        var selectStream:((StreamChoice)->Unit)?=null
        fun openStreams(){if(selectStream!=null && !busy)streamDialog(c,vod){choice->selectStream?.invoke(choice)}else notifyUser("Connecting — try again shortly")}
        val pause=smallAction(row,"Play / pause",true){val live=liveController;if(live!=null)live.togglePlayPause()else player?.let{if(it.playWhenReady)it.pause()else it.play()};showPlayerControls()}
        pause.setOnLongClickListener{openStreams();true}
        smallAction(row,"Sources"){openStreams()}
        val seek=if(vod)SeekBar(this).apply{max=1000;isEnabled=false;bottom.addView(this,LinearLayout.LayoutParams(-1,-2))}else null
        val layoutRow=actionRow(bottom)
        val rotate=smallAction(layoutRow,"Orientation: $playerOrientation"){}
        val size=smallAction(layoutRow,"Size: $playerSize"){}
        rotate.setOnClickListener{
            val choices=arrayOf("Auto","Portrait","Landscape")
            AlertDialog.Builder(this).setTitle("Video orientation").setSingleChoiceItems(choices,choices.indexOf(playerOrientation)){d,i->playerOrientation=choices[i];rotate.text="Orientation: $playerOrientation";d.dismiss();applyOrientation();applyPlayerLayout();showPlayerControls()}.setNegativeButton("Cancel",null).show()
        }
        size.setOnClickListener{
            val choices=arrayOf("Fit","Zoom","Stretch")
            AlertDialog.Builder(this).setTitle("Video size").setSingleChoiceItems(arrayOf("Fit (no crop)","Zoom (fill, may crop)","Stretch (fill, may distort)"),choices.indexOf(playerSize)){d,i->playerSize=choices[i];size.text="Size: $playerSize";d.dismiss();applyPlayerLayout();showPlayerControls()}.setNegativeButton("Cancel",null).show()
        }
        touchSurface.setOnClickListener{showPlayerControls(top.visibility!=View.VISIBLE)}
        ViewCompat.setOnApplyWindowInsetsListener(root){_,insets->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            top.setPadding(dp(6)+bars.left,dp(6)+bars.top,dp(6)+bars.right,0)
            bottom.setPadding(dp(6)+bars.left,0,dp(6)+bars.right,dp(6)+bars.bottom);insets
        }
        applyOrientation();applyPlayerLayout();showPlayerControls()
        task("Resolving stream…") {
            val source=credentials.current() as? StreamSourceConfig.Combined
            val automaticLive = !vod && prefs.autoStream
            val refs=if (automaticLive) emptyList() else playerRefs(c,vod)
            val p=if(vod)factory.create()else factory.createPreview();player=p;view.player=p;vodId=if(vod)c.id.value else null
            var manual=false;var queue=emptyList<PlaybackOption>();var index=0
            if(seek!=null){
                var dragging=false
                seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                    override fun onStartTrackingTouch(bar:SeekBar){dragging=true;controlsHideJob?.cancel()}
                    override fun onProgressChanged(bar:SeekBar,progress:Int,fromUser:Boolean)=Unit
                    override fun onStopTrackingTouch(bar:SeekBar){if(player===p && p.duration>0 && p.isCurrentMediaItemSeekable)p.seekTo((p.duration.toDouble()*bar.progress/bar.max).toLong());dragging=false;showPlayerControls()}
                })
                pictureJob=lifecycleScope.launch{while(isActive){if(player!==p)break;val duration=p.duration;seek.isEnabled=duration>0&&p.isCurrentMediaItemSeekable;if(!dragging)seek.progress=if(duration>0)(p.currentPosition.toDouble()*seek.max/duration).toInt().coerceIn(0,seek.max)else 0;delay(1000)}}
            }
            fun start(i:Int,resume:Long=0L){
                if(player!==p || i !in queue.indices)return
                index=i;p.setMediaSource(factory.mediaSource(queue[i]));p.prepare();if(vod&&resume>0)p.seekTo(resume);p.play();status.text="Stream ${i+1}/${queue.size}"
            }
            p.addListener(object:Player.Listener{
                override fun onPlayerError(error:PlaybackException){if(player!==p || liveController!=null)return;if(!manual && prefs.autoStream && index+1<queue.size)start(index+1)else status.text="Playback failed · choose another stream"}
                override fun onPlaybackStateChanged(state:Int){if(player!==p)return;if(vod&&state==Player.STATE_ENDED)history.edit().remove(c.id.value).apply()}
                override fun onIsPlayingChanged(isPlaying:Boolean){if(player===p && isPlaying)showPlayerControls()}
                override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int){if(player===p)pause.text=if(playWhenReady)"Pause"else "Play"}
            })
            if(automaticLive){
                val controller=StreamPlaybackController(p,lifecycleScope,factory::mediaSource,network=dev.strix.core.player.playback.NetworkGate(this));liveController=controller
                controller.configureBuffer(source?.bufferSeconds?:10,source?.lowRam?:true)
                // "Playing · Source 2 of 3 · IPTV · host": the same source the TV banner shows.
                pictureJob=lifecycleScope.launch{kotlinx.coroutines.flow.combine(controller.picture,controller.currentSource){picture,source->picture to source}.collect{(picture,source)->
                    val playing=listOfNotNull("Playing",source?.let{s->if(s.total!=null)"Source ${s.number} of ${s.total}" else "Source ${s.number}"},source?.title).joinToString(" · ")
                    status.text=when(picture){StreamPlaybackController.Picture.Connecting->"Connecting…";StreamPlaybackController.Picture.Playing->playing;StreamPlaybackController.Picture.Unavailable->"No working stream · choose Streams"}}}
                var generation=0
                fun startLive(choice:StreamChoice?){
                    controller.play("${c.id.value}:${++generation}",{
                        if (choice == null) withContext(Dispatchers.IO) {
                            ChannelSources.playback(c, prefs, prefs.library, repository, source?.addonUrls.orEmpty(), addons)
                        } else dev.strix.core.model.PlaybackReferences(listOf(choice.ref)) { playerRefs(c, false) }
                    },{ref->if(choice!=null && ref==choice.ref)listOf(choice.option)+choice.alternatives.filterNot{it==choice.option}else resolveOptions(ref,false)},onWorking={prefs.remember(c,it)})
                }
                selectStream={startLive(it)};startLive(initial);return@task
            }
            selectStream={choice->manual=true;val position=if(vod)p.currentPosition else 0L;queue=listOf(choice.option);start(0,position)}
            if(initial!=null){manual=true;queue=listOf(initial.option);start(0,if(vod)history.getLong(c.id.value,0L)else 0L);return@task}
            val opts=refs.flatMap{ref->try{resolveOptions(ref,vod)}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}}.distinctBy{it.url to it.headers}.take(60)
            if(opts.isEmpty()){status.text="No compatible stream · choose Streams";return@task}
            queue=opts
            if(prefs.autoStream || opts.size==1)start(0,if(vod)history.getLong(c.id.value,0L)else 0L)
            else AlertDialog.Builder(this@MainActivity).setTitle("Choose stream").setItems(opts.mapIndexed{i,o->o.title?:"Stream ${i+1}"}.toTypedArray()){_,i->manual=true;start(i,if(vod)history.getLong(c.id.value,0L)else 0L)}.setNegativeButton("Cancel",null).show()
        }
    }
    private fun savePosition(){ val id=vodId ?: return; val p=player ?: return; if(p.playbackState != Player.STATE_ENDED && p.currentPosition>0) history.edit().putLong(id,p.currentPosition).apply() }
    private fun release(){val dialog=streamPickerDialog;streamPickerDialog=null;dialog?.dismiss();streamJob?.cancel();streamJob=null;controlsHideJob?.cancel();controlsHideJob=null;savePosition();pictureJob?.cancel();pictureJob=null;val live=liveController;if(live!=null)live.release() else player?.release();liveController=null;player=null;vodId=null}
    private var resumePlayer = false
    override fun onStop() {
        super.onStop()
        savePosition()
        val live = liveController
        resumePlayer = live == null && player?.playWhenReady == true
        if (live != null) live.pause() else player?.pause()
    }
    override fun onStart() {
        super.onStart()
        liveController?.resume()
        if (resumePlayer) player?.play()
        resumePlayer = false
    }
    override fun onDestroy(){job?.cancel();release();super.onDestroy()}
}

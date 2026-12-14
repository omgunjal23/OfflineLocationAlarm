package com.example.locationalarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Point
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.preference.PreferenceManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var mapView: MapView
    private lateinit var tvSelectedCoords: TextView
    private lateinit var tvRadiusLabel: TextView
    private lateinit var seekBarRadius: SeekBar
    private lateinit var tvStatus: TextView
    private lateinit var btnStartAlarm: Button
    private lateinit var btnMyLocation: FloatingActionButton
    private lateinit var etSearchPlace: AutoCompleteTextView
    private lateinit var bottomPanel: View
    private lateinit var collapsedContent: View
    private lateinit var searchBarContainer: View
    private lateinit var tvSelectedRingtone: TextView
    private lateinit var switchVibrate: SwitchMaterial
    private lateinit var etAlarmLabel: EditText
    private lateinit var switchLoopAlarm: SwitchMaterial
    private lateinit var switchMaxVolume: SwitchMaterial
    private lateinit var bottomSheetBehavior: BottomSheetBehavior<View>

    private var bottomSystemInset: Int = 0
    private var selectedPoint: GeoPoint? = null
    private var selectedTargetName: String = ""
    private var selectedRadiusMeters: Float = 500f

    private var targetMarker: Marker? = null
    private var radiusCircle: Polygon? = null
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var centerOnNextFix: Boolean = false
    private var previewRingtone: Ringtone? = null

    data class PlaceSuggestion(val displayName: String, val lat: Double, val lon: Double)

    private var searchJob: Job? = null
    private var currentSuggestions: List<PlaceSuggestion> = emptyList()

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri: Uri? = result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                ?: result.data?.data
            val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
            if (uri != null) {
                val ringtone = RingtoneManager.getRingtone(this, uri)
                val title = ringtone?.getTitle(this) ?: "Custom Ringtone"
                prefs.edit()
                    .putString("RINGTONE_URI", uri.toString())
                    .putString("RINGTONE_TITLE", title)
                    .apply()
                tvSelectedRingtone.text = title
            } else {
                prefs.edit()
                    .remove("RINGTONE_URI")
                    .putString("RINGTONE_TITLE", "Silent (No Sound)")
                    .apply()
                tvSelectedRingtone.text = "Silent (No Sound)"
            }
        }
    }

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = matches?.firstOrNull()?.trim()
            if (!spokenText.isNullOrEmpty()) {
                etSearchPlace.setText(spokenText)
                etSearchPlace.setSelection(spokenText.length)
                runPlaceLookup(spokenText)
            }
        }
    }

    private val distanceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LocationAlarmService.ACTION_DISTANCE_UPDATE) {
                val stopped = intent.getBooleanExtra(LocationAlarmService.EXTRA_ALARM_STOPPED, false)
                if (stopped) {
                    tvStatus.text = "Status: Idle"
                    btnStartAlarm.text = "Start Alarm"
                    updateBottomSheetPeekHeight()
                } else {
                    val meters = intent.getFloatExtra(LocationAlarmService.EXTRA_DISTANCE_METERS, -1f)
                    if (meters >= 0f) {
                        updateActiveStatusText(meters)
                    }
                }
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        if (fineGranted) {
            enableUserLocationOnMap()
            if (centerOnNextFix) {
                centerOnNextFix = false
                locateUserOfflineNow()
            } else if (selectedPoint != null) {
                checkBackgroundPermissionAndStart()
            }
        } else {
            centerOnNextFix = false
            Toast.makeText(this, "Fine Location permission is required!", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val osmConfig = Configuration.getInstance()
        osmConfig.load(
            applicationContext,
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
        )
        osmConfig.userAgentValue = "OfflineLocationAlarmAndroid/1.0"

        setContentView(R.layout.activity_main)

        searchBarContainer = findViewById(R.id.searchBarContainer)
        bottomPanel = findViewById(R.id.bottomPanel)
        collapsedContent = findViewById(R.id.collapsedContent)
        bottomSheetBehavior = BottomSheetBehavior.from(bottomPanel)
        bottomSheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED

        val baseTopMargin = (12 * resources.displayMetrics.density).toInt()
        val baseBottomPadding = (16 * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootLayout)) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            bottomSystemInset = systemBars.bottom

            val searchParams = searchBarContainer.layoutParams as ViewGroup.MarginLayoutParams
            searchParams.topMargin = systemBars.top + baseTopMargin
            searchBarContainer.layoutParams = searchParams

            bottomPanel.setPadding(
                bottomPanel.paddingLeft,
                bottomPanel.paddingTop,
                bottomPanel.paddingRight,
                baseBottomPadding + systemBars.bottom
            )
            updateBottomSheetPeekHeight()
            insets
        }

        mapView = findViewById(R.id.mapView)
        tvSelectedCoords = findViewById(R.id.tvSelectedCoords)
        tvRadiusLabel = findViewById(R.id.tvRadiusLabel)
        seekBarRadius = findViewById(R.id.seekBarRadius)
        tvStatus = findViewById(R.id.tvStatus)
        btnStartAlarm = findViewById(R.id.btnStartAlarm)
        btnMyLocation = findViewById(R.id.btnMyLocation)
        etSearchPlace = findViewById(R.id.etSearchPlace)
        tvSelectedRingtone = findViewById(R.id.tvSelectedRingtone)
        switchVibrate = findViewById(R.id.switchVibrate)
        etAlarmLabel = findViewById(R.id.etAlarmLabel)
        switchLoopAlarm = findViewById(R.id.switchLoopAlarm)
        switchMaxVolume = findViewById(R.id.switchMaxVolume)

        setupMap()
        setupRadiusSlider()
        setupSearchBarWithAutocomplete()
        setupMyLocationButton()
        setupAlarmSettingsControls()

        btnStartAlarm.setOnClickListener {
            saveAlarmSettingsNow()
            validateAndStart()
        }

        findViewById<Button>(R.id.btnStopAlarm).setOnClickListener {
            val stopIntent = Intent(this, LocationAlarmService::class.java).apply {
                action = LocationAlarmService.ACTION_STOP
            }
            startService(stopIntent)
            tvStatus.text = "Status: Alarm Stopped"
            btnStartAlarm.text = "Start Alarm"
            updateBottomSheetPeekHeight()
        }

        restoreSavedAlarmState()
        updateBottomSheetPeekHeight()
        requestInitialPermissions()
    }

    private fun updateBottomSheetPeekHeight() {
        collapsedContent.post {
            val exactHeight = collapsedContent.height + bottomSystemInset
            if (exactHeight > 0) {
                bottomSheetBehavior.peekHeight = exactHeight
            }
        }
    }

    private fun setupAlarmSettingsControls() {
        val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)

        tvSelectedRingtone.text = prefs.getString("RINGTONE_TITLE", "Default Alarm Sound")
        switchVibrate.isChecked = prefs.getBoolean("VIBRATE_ENABLED", true)
        etAlarmLabel.setText(prefs.getString("ALARM_LABEL", "") ?: "")
        switchLoopAlarm.isChecked = prefs.getBoolean("LOOP_ALARM", true)
        switchMaxVolume.isChecked = prefs.getBoolean("MAX_VOLUME", true)

        findViewById<View>(R.id.rowRingtone).setOnClickListener {
            showRingtoneSelectionDialog()
        }

        switchVibrate.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("VIBRATE_ENABLED", isChecked).apply()
        }

        switchLoopAlarm.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("LOOP_ALARM", isChecked).apply()
        }

        switchMaxVolume.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("MAX_VOLUME", isChecked).apply()
        }

        etAlarmLabel.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString("ALARM_LABEL", s?.toString() ?: "").apply()
            }
        })
    }

    private fun stopPreviewRingtone() {
        try {
            previewRingtone?.stop()
        } catch (_: Exception) {
        }
        previewRingtone = null
    }

    private fun showRingtoneSelectionDialog() {
        val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
        val currentUriStr = prefs.getString("RINGTONE_URI", null)
        val currentTitle = prefs.getString("RINGTONE_TITLE", "Default Alarm Sound")

        val titles = mutableListOf<String>()
        val uris = mutableListOf<Uri?>()

        val defaultAlarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        titles.add("Default Alarm Sound")
        uris.add(defaultAlarmUri)

        titles.add("Silent (No Sound)")
        uris.add(null)

        try {
            val manager = RingtoneManager(this).apply {
                setType(RingtoneManager.TYPE_ALARM)
            }
            val cursor = manager.cursor
            while (cursor.moveToNext()) {
                val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)
                val uri = manager.getRingtoneUri(cursor.position)
                if (!title.isNullOrBlank() && uri != null && titles.none { it.equals(title, ignoreCase = true) }) {
                    titles.add(title)
                    uris.add(uri)
                }
            }
        } catch (_: Exception) {
        }

        var selectedIndex = 0
        if (currentTitle == "Silent (No Sound)" && currentUriStr.isNullOrEmpty()) {
            selectedIndex = 1
        } else if (!currentUriStr.isNullOrEmpty()) {
            val foundIdx = uris.indexOfFirst { it?.toString() == currentUriStr }
            if (foundIdx >= 0) {
                selectedIndex = foundIdx
            } else if (!currentTitle.isNullOrEmpty()) {
                titles.add(2, currentTitle)
                uris.add(2, Uri.parse(currentUriStr))
                selectedIndex = 2
            }
        }

        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(12))
        }

        val titleView = TextView(this).apply {
            text = "Select Alarm Ringtone"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), 0, dp(6), dp(12))
        }
        dialogView.addView(titleView)

        val maxListHeight = (resources.displayMetrics.heightPixels * 0.48f).toInt()
        val listView = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_list_item_single_choice,
                titles
            )
            setItemChecked(selectedIndex, true)
            setSelection(selectedIndex)
            setOnItemClickListener { _, _, position, _ ->
                selectedIndex = position
                stopPreviewRingtone()
                val chosenUri = uris[position]
                if (chosenUri != null) {
                    try {
                        previewRingtone = RingtoneManager.getRingtone(this@MainActivity, chosenUri)?.apply {
                            play()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
        dialogView.addView(
            listView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxListHeight)
        )

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }

        val btnCancel = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Cancel"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        val btnMore = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "All ringtones / more..."
            isAllCaps = false
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        val btnOk = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "OK"
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        // Exact order: 1. Cancel  2. All ringtones / more...  3. OK
        buttonRow.addView(btnCancel)
        buttonRow.addView(btnMore)
        buttonRow.addView(btnOk)
        dialogView.addView(
            buttonRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setOnDismissListener {
                stopPreviewRingtone()
            }
            .create()

        btnCancel.setOnClickListener {
            stopPreviewRingtone()
            dialog.dismiss()
        }

        btnMore.setOnClickListener {
            stopPreviewRingtone()
            dialog.dismiss()
            openExternalRingtonePicker()
        }

        btnOk.setOnClickListener {
            stopPreviewRingtone()
            val chosenTitle = titles[selectedIndex]
            val chosenUri = uris[selectedIndex]
            if (chosenUri != null) {
                prefs.edit()
                    .putString("RINGTONE_URI", chosenUri.toString())
                    .putString("RINGTONE_TITLE", chosenTitle)
                    .apply()
            } else {
                prefs.edit()
                    .remove("RINGTONE_URI")
                    .putString("RINGTONE_TITLE", "Silent (No Sound)")
                    .apply()
            }
            tvSelectedRingtone.text = chosenTitle
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun openExternalRingtonePicker() {
        val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
        val existingUriStr = prefs.getString("RINGTONE_URI", null)
        val existingUri = if (!existingUriStr.isNullOrEmpty()) {
            Uri.parse(existingUriStr)
        } else {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        }

        val pickerIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Alarm Ringtone")
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        try {
            ringtonePickerLauncher.launch(pickerIntent)
        } catch (_: Exception) {
            Toast.makeText(this, "No external ringtone picker found.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveAlarmSettingsNow() {
        val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("VIBRATE_ENABLED", switchVibrate.isChecked)
            .putString("ALARM_LABEL", etAlarmLabel.text?.toString() ?: "")
            .putBoolean("LOOP_ALARM", switchLoopAlarm.isChecked)
            .putBoolean("MAX_VOLUME", switchMaxVolume.isChecked)
            .apply()
    }

    private fun isPointInVisibleMapArea(geoPoint: GeoPoint): Boolean {
        val screenPoint = Point()
        mapView.projection.toPixels(geoPoint, screenPoint)
        val tapY = screenPoint.y

        if (bottomPanel.height > 0 && tapY >= bottomPanel.top) {
            return false
        }
        if (searchBarContainer.height > 0 && tapY <= searchBarContainer.bottom) {
            return false
        }
        return true
    }

    private fun startVoiceRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak city, station, or area...")
        }
        try {
            voiceSearchLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Voice input is not available on this device.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun setupMyLocationButton() {
        btnMyLocation.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
            ) {
                centerOnNextFix = true
                requestInitialPermissions()
                return@setOnClickListener
            }

            val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                Toast.makeText(this, "Turn ON GPS/Location to find your position", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                return@setOnClickListener
            }

            locateUserOfflineNow()
        }
    }

    @SuppressLint("MissingPermission")
    private fun locateUserOfflineNow() {
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        enableUserLocationOnMap()
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val lastGps = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        if (lastGps != null) {
            val gp = GeoPoint(lastGps.latitude, lastGps.longitude)
            myLocationOverlay?.enableFollowLocation()
            mapView.controller.animateTo(gp, 16.0, 800L)
            selectedPoint?.let { showEstimatedDistanceImmediately(it) }
        } else {
            Toast.makeText(
                this,
                "Searching GPS satellites offline... move near open sky if indoors.",
                Toast.LENGTH_LONG
            ).show()
        }

        val singleFixListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val gp = GeoPoint(location.latitude, location.longitude)
                myLocationOverlay?.enableFollowLocation()
                mapView.controller.animateTo(gp, 16.0, 800L)
                selectedPoint?.let { showEstimatedDistanceImmediately(it) }
                locationManager.removeUpdates(this)
            }

            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }

        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            1000L,
            0f,
            singleFixListener
        )

        seekBarRadius.postDelayed({
            try {
                locationManager.removeUpdates(singleFixListener)
            } catch (_: Exception) {
            }
        }, 12000L)
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun restoreSavedAlarmState() {
        val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
        val isActive = prefs.getBoolean("IS_ACTIVE", false)

        if (isActive) {
            val lat = prefs.getFloat("LAT", 0f).toDouble()
            val lng = prefs.getFloat("LNG", 0f).toDouble()
            val radius = prefs.getFloat("RADIUS", 500f)
            val name = prefs.getString("NAME", "") ?: ""
            val lastDistance = prefs.getFloat("LAST_DISTANCE", -1f)

            selectedRadiusMeters = radius
            seekBarRadius.progress = (radius.toInt() - 100).coerceIn(0, 1900)
            tvRadiusLabel.text = "Alarm Radius: ${radius.toInt()} meters"

            val savedPoint = GeoPoint(lat, lng)
            updateTargetLocation(savedPoint, name)

            mapView.controller.setCenter(savedPoint)
            mapView.controller.setZoom(15.0)

            btnStartAlarm.text = "Update Alarm"
            updateActiveStatusText(if (lastDistance >= 0f) lastDistance else null)
        }
    }

    private fun updateActiveStatusText(remainingMeters: Float?) {
        val point = selectedPoint ?: return
        val distStr = if (remainingMeters != null) {
            if (remainingMeters >= 1000f) {
                val km = String.format("%.2f", remainingMeters / 1000f)
                "$km km (${remainingMeters.toInt()} m)"
            } else {
                "${remainingMeters.toInt()} meters"
            }
        } else {
            "Calculating GPS..."
        }

        val latStr = String.format("%.4f", point.latitude)
        val lngStr = String.format("%.4f", point.longitude)
        tvStatus.text = "Status: Active | Remaining: $distStr\nTarget: $latStr, $lngStr (${selectedRadiusMeters.toInt()}m)"
        updateBottomSheetPeekHeight()
    }

    private fun setupMap() {
        val esriStreetMap = object : OnlineTileSourceBase(
            "EsriWorldStreetMap",
            0, 19, 256, ".jpg",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }

        mapView.setTileSource(esriStreetMap)
        mapView.setMultiTouchControls(true)
        mapView.controller.setZoom(15.0)
        mapView.controller.setCenter(GeoPoint(18.5204, 73.8567))

        val mapEventsReceiver = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                if (!isPointInVisibleMapArea(p)) return false
                updateTargetLocation(p, "")
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean {
                if (!isPointInVisibleMapArea(p)) return false
                updateTargetLocation(p, "")
                return true
            }
        }
        mapView.overlays.add(MapEventsOverlay(mapEventsReceiver))
    }

    private fun setupSearchBarWithAutocomplete() {
        val btnSearch = findViewById<ImageButton>(R.id.btnSearch)
        val btnVoiceSearch = findViewById<ImageButton>(R.id.btnVoiceSearch)

        val adapter = ArrayAdapter<String>(
            this,
            android.R.layout.simple_dropdown_item_1line,
            mutableListOf<String>()
        )
        etSearchPlace.setAdapter(adapter)

        etSearchPlace.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString()?.trim() ?: ""
                searchJob?.cancel()

                if (query.length < 3 || !isNetworkAvailable()) return

                searchJob = lifecycleScope.launch {
                    delay(450L)
                    val results = fetchPlacesFromNominatim(query, 5)
                    if (results.isNotEmpty()) {
                        currentSuggestions = results
                        adapter.clear()
                        adapter.addAll(results.map { it.displayName })
                        adapter.notifyDataSetChanged()
                        if (etSearchPlace.hasFocus()) {
                            etSearchPlace.showDropDown()
                        }
                    }
                }
            }
        })

        etSearchPlace.setOnItemClickListener { _, _, position, _ ->
            if (position in currentSuggestions.indices) {
                val chosen = currentSuggestions[position]
                hideKeyboard(etSearchPlace)
                jumpToPlace(chosen)
            }
        }

        btnVoiceSearch.setOnClickListener {
            hideKeyboard(etSearchPlace)
            startVoiceRecognition()
        }

        btnSearch.setOnClickListener {
            val query = etSearchPlace.text.toString().trim()
            if (query.isNotEmpty()) {
                hideKeyboard(etSearchPlace)
                runPlaceLookup(query)
            }
        }

        etSearchPlace.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                btnSearch.performClick()
                true
            } else {
                false
            }
        }
    }

    private fun runPlaceLookup(query: String) {
        if (!isNetworkAvailable()) {
            Toast.makeText(
                this,
                "Offline: Place search needs internet. Tap cached map or use My Location button.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        lifecycleScope.launch {
            Toast.makeText(this@MainActivity, "Searching...", Toast.LENGTH_SHORT).show()
            val results = fetchPlacesFromNominatim(query, 1)
            if (results.isNotEmpty()) {
                jumpToPlace(results[0])
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Place not found. Try adding city name.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private suspend fun fetchPlacesFromNominatim(query: String, limit: Int): List<PlaceSuggestion> =
        withContext(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val encodedQuery = URLEncoder.encode(query, "UTF-8")
                val endpoint = "https://nominatim.openstreetmap.org/search?q=$encodedQuery&format=json&limit=$limit"
                val url = URL(endpoint)

                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "OfflineLocationAlarmAndroid/1.0")
                    connectTimeout = 8000
                    readTimeout = 8000
                }

                val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                val jsonArray = JSONArray(responseText)

                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    val displayName = obj.optString("display_name", query)
                    val lat = obj.getDouble("lat")
                    val lon = obj.getDouble("lon")
                    list.add(PlaceSuggestion(displayName, lat, lon))
                }
            } catch (_: Exception) {
            }
            list
        }

    private fun jumpToPlace(place: PlaceSuggestion) {
        val foundPoint = GeoPoint(place.lat, place.lon)
        myLocationOverlay?.disableFollowLocation()
        mapView.controller.animateTo(foundPoint, 15.5, 1000L)

        val shortName = place.displayName.split(",").take(2).joinToString(",")
        updateTargetLocation(foundPoint, shortName)
    }

    private fun hideKeyboard(view: AutoCompleteTextView) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun enableUserLocationOnMap() {
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
        val isAlarmActive = prefs.getBoolean("IS_ACTIVE", false)

        if (myLocationOverlay == null) {
            myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(this), mapView).apply {
                enableMyLocation()
                if (!isAlarmActive) {
                    enableFollowLocation()
                }
            }
            mapView.overlays.add(myLocationOverlay)
        }
    }

    private fun updateTargetLocation(point: GeoPoint, placeName: String) {
        selectedPoint = point
        selectedTargetName = placeName

        val latStr = String.format("%.4f", point.latitude)
        val lngStr = String.format("%.4f", point.longitude)
        tvSelectedCoords.text = if (placeName.isNotEmpty()) {
            "$placeName ($latStr, $lngStr)"
        } else {
            "Target: $latStr, $lngStr"
        }

        if (targetMarker == null) {
            targetMarker = Marker(mapView).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = placeName.ifEmpty { "Alarm Destination" }
            }
            mapView.overlays.add(targetMarker)
        }
        targetMarker?.position = point
        targetMarker?.title = placeName.ifEmpty { "Alarm Destination" }

        drawRadiusCircle(point, selectedRadiusMeters.toDouble())
        showEstimatedDistanceImmediately(point)
        updateBottomSheetPeekHeight()
        mapView.invalidate()
    }

    @SuppressLint("MissingPermission")
    private fun showEstimatedDistanceImmediately(targetPoint: GeoPoint) {
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val lastLoc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)

        if (lastLoc != null) {
            val targetLoc = Location("").apply {
                latitude = targetPoint.latitude
                longitude = targetPoint.longitude
            }
            val meters = lastLoc.distanceTo(targetLoc)
            val prefs = getSharedPreferences(LocationAlarmService.PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean("IS_ACTIVE", false)) {
                updateActiveStatusText(meters)
            } else {
                val distStr = if (meters >= 1000f) {
                    val km = String.format("%.2f", meters / 1000f)
                    "$km km (${meters.toInt()} m)"
                } else {
                    "${meters.toInt()} meters"
                }
                tvStatus.text = "Status: Ready | Distance from you: $distStr"
                updateBottomSheetPeekHeight()
            }
        }
    }

    private fun drawRadiusCircle(center: GeoPoint, radiusInMeters: Double) {
        radiusCircle?.let { mapView.overlays.remove(it) }

        radiusCircle = Polygon().apply {
            points = Polygon.pointsAsCircle(center, radiusInMeters)
            fillPaint.color = Color.argb(50, 33, 150, 243)
            outlinePaint.color = Color.rgb(33, 150, 243)
            outlinePaint.strokeWidth = 4f
        }
        mapView.overlays.add(radiusCircle)
        mapView.invalidate()
    }

    private fun setupRadiusSlider() {
        seekBarRadius.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                selectedRadiusMeters = (progress + 100).toFloat()
                tvRadiusLabel.text = "Alarm Radius: ${selectedRadiusMeters.toInt()} meters"

                selectedPoint?.let { point ->
                    drawRadiusCircle(point, selectedRadiusMeters.toDouble())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun requestInitialPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun validateAndStart() {
        if (selectedPoint == null) {
            Toast.makeText(this, "Tap on the map to pick a destination first!", Toast.LENGTH_SHORT).show()
            return
        }

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Toast.makeText(this, "Please turn ON Location/GPS", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestInitialPermissions()
            return
        }

        checkBackgroundPermissionAndStart()
    }

    private fun checkBackgroundPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bgGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            if (!bgGranted) {
                AlertDialog.Builder(this)
                    .setTitle("Background Location Needed")
                    .setMessage("Select 'Allow all the time' on the next screen so the alarm triggers while your screen is locked.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 200)
                    }
                    .setNegativeButton("Start Anyway") { _, _ ->
                        startAlarmService()
                    }
                    .show()
                return
            }
        }
        startAlarmService()
    }

    private fun startAlarmService() {
        val point = selectedPoint ?: return
        val latStr = String.format("%.4f", point.latitude)
        val lngStr = String.format("%.4f", point.longitude)

        val serviceIntent = Intent(this, LocationAlarmService::class.java).apply {
            putExtra("LAT", point.latitude)
            putExtra("LNG", point.longitude)
            putExtra("RADIUS", selectedRadiusMeters)
            putExtra("NAME", selectedTargetName.ifEmpty { "$latStr, $lngStr" })
        }

        ContextCompat.startForegroundService(this, serviceIntent)
        btnStartAlarm.text = "Update Alarm"
        showEstimatedDistanceImmediately(point)
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        restoreSavedAlarmState()

        val filter = IntentFilter(LocationAlarmService.ACTION_DISTANCE_UPDATE)
        ContextCompat.registerReceiver(
            this,
            distanceReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onPause() {
        super.onPause()
        stopPreviewRingtone()
        mapView.onPause()
        try {
            unregisterReceiver(distanceReceiver)
        } catch (_: Exception) {
        }
    }
}

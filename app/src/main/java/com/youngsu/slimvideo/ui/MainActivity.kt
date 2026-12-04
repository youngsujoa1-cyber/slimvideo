package com.youngsu.slimvideo.ui

import android.Manifest
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youngsu.slimvideo.BuildConfig
import com.youngsu.slimvideo.R
import com.youngsu.slimvideo.ads.AdManager
import com.youngsu.slimvideo.compress.CompressManager
import com.youngsu.slimvideo.compress.CompressRequest
import com.youngsu.slimvideo.compress.CompressService
import com.youngsu.slimvideo.compress.SourceCleanup
import com.youngsu.slimvideo.data.AppLanguage
import com.youngsu.slimvideo.data.AppPrefs
import com.youngsu.slimvideo.data.Session
import com.youngsu.slimvideo.review.InAppReview
import com.youngsu.slimvideo.review.ReviewPrompt
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var rootFrame: FrameLayout
    private lateinit var root: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var adContainer: FrameLayout

    private val screens = HashMap<Int, Screen>()
    private var currentTab = R.id.nav_home
    private var topInset = 0
    private var appliedTopInset = -1
    private var bottomInset = 0

    /** 첫 실행 언어 선택 화면 (고르기 전까지만 떠 있다) */
    private var languagePicker: LanguagePicker? = null

    /** 압축이 끝나 전면 광고를 아직 보여 주지 않았는지 */
    private var interstitialDue = false

    /** 이번 실행에서 별점 팝업을 이미 요청했는지 (같은 versionCode 는 prefs 로도 막는다) */
    private var reviewAsked = false

    private var wasRunning = false

    /** 저장소 권한(Android 9 이하)을 허용받은 뒤 실행할 동작 */
    private var pendingAfterStoragePermission: (() -> Unit)? = null

    private val pickVideo = registerForActivityResult(PickVideosContract()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        uris.forEach { uri ->
            // 원본 삭제까지 할 수 있도록 쓰기 권한도 함께 보관한다 (제공자에 따라 읽기만 될 수 있다)
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.onFailure {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
        handlePickedUris(uris)
    }

    private val requestStoragePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingAfterStoragePermission
        pendingAfterStoragePermission = null
        if (granted) {
            action?.invoke()
        } else {
            toast(getString(R.string.error_storage))
        }
    }

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 거절해도 압축은 그대로 진행한다 */ }

    /** 시스템 원본 삭제 확인 창의 결과 */
    private val deleteOriginalsLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            toast(getString(R.string.originals_deleted))
            screens[currentTab]?.refresh()
        } else {
            toast(getString(R.string.originals_delete_cancelled))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        AdManager.initialize(this)
        AdManager.preloadInterstitial(this)

        // 첫 실행 언어 선택 화면을 콘텐츠 위에 겹쳐 놓을 수 있도록 한 겹 더 둔다
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.bg))
        }
        setContentView(rootFrame)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
        }
        rootFrame.addView(
            root,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        content = FrameLayout(this)
        root.addView(
            content,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply { weight = 1f }
        )

        bottomNav = BottomNavigationView(this).apply {
            inflateMenu(R.menu.nav_menu)
            background = GradientDrawable().apply {
                setColor(getColor(R.color.nav_bg))
                setStroke(dp(1f), getColor(R.color.divider))
            }
            elevation = 0f
            itemIconTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(getColor(R.color.accent), getColor(R.color.text_tertiary))
            )
            itemTextColor = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(getColor(R.color.accent), getColor(R.color.text_tertiary))
            )
            itemActiveIndicatorColor = ColorStateList.valueOf(getColor(R.color.accent_dim))
            itemIconSize = dp(21f)
            labelVisibilityMode = BottomNavigationView.LABEL_VISIBILITY_LABELED
            setOnItemSelectedListener { item ->
                selectTab(item.itemId)
                true
            }
        }
        root.addView(bottomNav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64f)))

        // 배너 광고는 하단 탭 바보다 더 아래 — 화면 맨 끝(최하단)에 둔다
        adContainer = FrameLayout(this)
        root.addView(
            adContainer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        hideSystemNavBar()

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            topInset = bars.top
            bottomInset = bars.bottom
            applyInsets()
            insets
        }

        val startTab = savedTab(savedInstanceState)
        bottomNav.selectedItemId = startTab
        selectTab(startTab)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (languagePicker != null) {
                    // 첫 실행 언어 선택 전에는 뒤로 가기로 빠져나가지 않는다
                    if (languagePicker?.onClose != null) dismissLanguagePicker() else return
                    return
                }
                if (CompressManager.isRunning) {
                    toast(getString(R.string.compressing))
                } else if (currentTab != R.id.nav_home) {
                    bottomNav.selectedItemId = R.id.nav_home
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        // 배너가 붙어 높이가 바뀌면 인셋을 다시 계산한다.
        adContainer.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val sizeChanged = (right - left != oldRight - oldLeft) || (bottom - top != oldBottom - oldTop)
            if (sizeChanged) adContainer.post { applyInsets() }
        }
        AdManager.attachBanner(this, adContainer)

        observeCompression()
        handleIncoming(intent)
        showLanguagePickerIfNeeded()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    override fun onResume() {
        super.onResume()
        hideSystemNavBar()
        updateKeepScreenOn()
        screens[currentTab]?.refresh()
        maybeShowInterstitial()
    }

    // ------------------------------------------------------------- insets

    private fun hideSystemNavBar() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }
    }

    /**
     * 인셋 반영 — 화면을 다시 만들지 않고 **여백과 탭 바 높이만** 바꾼다.
     */
    private fun applyInsets() {
        val adVisible = adContainer.childCount > 0 && adContainer.visibility == View.VISIBLE
        if (adVisible) {
            applyTabBarBottomInset(0)
            adContainer.updatePadding(bottom = bottomInset)
        } else {
            applyTabBarBottomInset(bottomInset)
            adContainer.updatePadding(bottom = 0)
        }
        languagePicker?.applyInsets(topInset, bottomInset)
        if (topInset != appliedTopInset) {
            appliedTopInset = topInset
            screens.values.forEach { it.setSystemInsets(topInset) }
        }
    }

    private fun applyTabBarBottomInset(inset: Int) {
        val params = bottomNav.layoutParams
        val target = dp(64f) + inset
        if (params.height != target) {
            params.height = target
            bottomNav.layoutParams = params
        }
        bottomNav.updatePadding(bottom = inset)
    }

    private fun updateKeepScreenOn() {
        if (CompressManager.isRunning) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // --------------------------------------------------------------- tabs

    private fun selectTab(itemId: Int) {
        screens[currentTab]?.onHidden()
        currentTab = itemId
        val screen = screens.getOrPut(itemId) { createScreen(itemId) }
        content.removeAllViews()
        content.addView(
            screen.view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        screen.setSystemInsets(topInset)
        screen.refresh()
        if (itemId != R.id.nav_home) {
            AdManager.preloadInterstitial(this)
        }
    }

    private fun createScreen(itemId: Int): Screen = when (itemId) {
        R.id.nav_tools -> ToolsScreen(this)
        R.id.nav_library -> LibraryScreen(this)
        R.id.nav_settings -> SettingsScreen(this)
        else -> HomeScreen(this)
    }

    private fun savedTab(savedInstanceState: Bundle?): Int {
        val tab = savedInstanceState?.getInt(STATE_TAB) ?: R.id.nav_home
        return if (tab == R.id.nav_tools || tab == R.id.nav_library || tab == R.id.nav_settings) {
            tab
        } else {
            R.id.nav_home
        }
    }

    fun openTab(itemId: Int) {
        runOnUiThread { bottomNav.selectedItemId = itemId }
    }

    fun currentTabId(): Int = currentTab

    // ------------------------------------------- 언어 선택 (첫 실행·설정)

    private fun showLanguagePickerIfNeeded() {
        if (AppPrefs.get(this).languageChosen) return
        showLanguagePicker(firstRun = true)
    }

    /** 설정에서도 같은 화면을 쓴다 (원형 국기 목록) */
    fun showLanguagePicker(firstRun: Boolean = false) {
        dismissLanguagePicker()
        val picker = LanguagePicker(this, canClose = !firstRun) { tag -> onLanguagePicked(tag, firstRun) }
        if (!firstRun) {
            picker.onClose = { dismissLanguagePicker() }
        }
        languagePicker = picker
        rootFrame.addView(
            picker.view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        picker.applyInsets(topInset, bottomInset)
    }

    private fun onLanguagePicked(tag: String, firstRun: Boolean) {
        if (firstRun) {
            // 다시 만들어져도 선택 화면이 또 뜨지 않도록 먼저 저장한다
            AppPrefs.get(this).languageChosen = true
        }
        dismissLanguagePicker()
        if (tag != AppLanguage.currentTag()) {
            AppLanguage.apply(tag)
        }
    }

    private fun dismissLanguagePicker() {
        languagePicker?.let { rootFrame.removeView(it.view) }
        languagePicker = null
    }

    // ------------------------------------------------------------ actions

    /** 동영상 고르기 — 여러 개도 고를 수 있다 (일괄 압축) */
    fun pickVideos() {
        runCatching { pickVideo.launch(Unit) }
            .onFailure { toast(getString(R.string.error_read)) }
    }

    fun pickVideo() = pickVideos()

    private fun handlePickedUris(uris: List<Uri>) {
        val home = homeScreen()
        if (currentTab == R.id.nav_tools) {
            // 도구는 한 영상씩 — 첫 번째만 쓰고 알려 준다
            if (uris.size > 1) toast(getString(R.string.tool_single_video))
            home.loadVideos(uris.take(1)) { screens[R.id.nav_tools]?.refresh() }
            return
        }
        bottomNav.selectedItemId = R.id.nav_home
        home.loadVideos(uris)
    }

    /** 홈 화면을 아직 만들지 않았어도(다른 탭에서 시작) 고른 영상을 넘길 수 있게 */
    private fun homeScreen(): HomeScreen =
        (screens[R.id.nav_home] as? HomeScreen) ?: HomeScreen(this).also { screens[R.id.nav_home] = it }

    /** 도구(GIF·오디오)도 Android 9 이하에서는 저장소 권한이 필요하다 */
    fun beginTool(action: () -> Unit) {
        val needsStorage = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsStorage) {
            pendingAfterStoragePermission = action
            requestStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            action()
        }
    }

    /** 압축 시작 — 권한 확인, 알림 서비스, 실제 작업 순서 */
    fun beginCompression(requests: List<CompressRequest>) {
        if (requests.isEmpty()) return
        val needsStorage = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsStorage) {
            pendingAfterStoragePermission = { startCompressionNow(requests) }
            requestStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            startCompressionNow(requests)
        }
    }

    private fun startCompressionNow(requests: List<CompressRequest>) {
        requestNotificationPermissionIfNeeded()
        // 상태를 먼저 Running 으로 만든 뒤 서비스를 띄운다 — 서비스가 Idle 을 보고 곧바로 내려가지 않게
        val started = CompressManager.start(this, requests)
        if (started) {
            CompressService.start(this)
        } else {
            toast(getString(R.string.compressing))
        }
        updateKeepScreenOn()
    }

    fun cancelCompression() {
        CompressManager.cancel()
    }

    fun playVideo(uri: Uri) {
        startActivity(PlayerActivity.intent(this, uri))
    }

    fun shareVideo(uri: Uri) = shareFile(uri, "video/mp4")

    fun shareFile(uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(intent, getString(R.string.share)))
        }.onFailure { toast(getString(R.string.share_failed)) }
    }

    /** 시스템 앱으로 열기 (GIF 등) */
    fun openFile(uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
            .onFailure { toast(getString(R.string.open_failed)) }
    }

    /**
     * 원본 삭제 — 먼저 한 번 더 물어보고, Android 11 이상은 시스템 확인 창을 띄운다.
     * 사용자가 확인해야만 지워진다.
     */
    fun confirmDeleteOriginals(uris: List<Uri>) {
        if (uris.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_originals_title, uris.size))
            .setMessage(getString(R.string.delete_originals_body))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> deleteOriginals(uris) }
            .show()
    }

    private fun deleteOriginals(uris: List<Uri>) {
        // 갤러리에서 고른 문서 URI 는 MediaStore URI 로 바꿔야 시스템 확인 창을 쓸 수 있다
        val mapped = SourceCleanup.toMediaStoreUris(this, uris)
        val sender: IntentSender? = mapped?.let { SourceCleanup.createDeleteRequest(this, it) }
        if (sender != null) {
            runCatching {
                deleteOriginalsLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }.onFailure {
                fallbackDelete(uris)
            }
            return
        }
        fallbackDelete(uris)
    }

    private fun fallbackDelete(uris: List<Uri>) {
        val deleted = SourceCleanup.deleteDirect(this, uris)
        if (deleted == uris.size) {
            toast(getString(R.string.originals_deleted))
        } else if (deleted > 0) {
            toast(getString(R.string.originals_delete_partial, deleted, uris.size))
        } else {
            toast(getString(R.string.originals_delete_failed))
        }
        screens[currentTab]?.refresh()
    }

    fun toast(message: String) {
        runCatching { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    fun setScreenTopPadding(view: View) {
        view.updatePadding(top = topInset)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    // ------------------------------------------------------ compression state

    private fun observeCompression() {
        lifecycleScope.launch {
            CompressManager.state.collect { state ->
                val running = state is CompressManager.State.Running
                if (wasRunning && !running) {
                    CompressService.stop(this@MainActivity)
                }
                if (wasRunning && state is CompressManager.State.Success) {
                    interstitialDue = true
                }
                wasRunning = running
                updateKeepScreenOn()
                maybeShowInterstitial()
                if (!running) {
                    screens[currentTab]?.refresh()
                }
            }
        }
    }

    /** 압축이 끝난 뒤 결과 화면이 보일 때 전면 광고를 한 번 띄운다 (앱이 보일 때만) */
    private fun maybeShowInterstitial() {
        if (!interstitialDue) return
        if (CompressManager.state.value !is CompressManager.State.Success) return
        if (currentTab != R.id.nav_home) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (isFinishing || isDestroyed) return
        interstitialDue = false
        // 결과가 먼저 보이도록 한 박자 뒤에
        window.decorView.postDelayed({
            if (!isFinishing && !isDestroyed) {
                AdManager.showInterstitialIfReady(this) { maybeAskForReview() }
            }
        }, 700)
    }

    // ------------------------------------------------------ 인앱 리뷰 (v1.1.2)

    /**
     * Google Play 인앱 리뷰(별점 팝업) — 압축을 한 번 끝낸 뒤 **versionCode 마다 한 번만** 요청한다.
     * PlayCore 가 없는 기기·에뮬레이터에서는 [InAppReview] 가 조용히 넘어가므로 결과 화면은 그대로다.
     */
    private fun maybeAskForReview() {
        if (reviewAsked) return
        runCatching {
            val prefs = AppPrefs.get(this)
            val finished = CompressManager.state.value is CompressManager.State.Success
            if (!ReviewPrompt.shouldAsk(
                    askedVersion = prefs.reviewAskedVersion,
                    currentVersion = BuildConfig.VERSION_CODE,
                    hasFinishedWork = finished,
                    onboarded = prefs.languageChosen
                )
            ) {
                return
            }
            reviewAsked = true
            prefs.reviewAskedVersion = BuildConfig.VERSION_CODE
            InAppReview.request(this)
        }
    }

    private fun handleIncoming(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        }
        if (uri == null) return
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        bottomNav.selectedItemId = R.id.nav_home
        homeScreen().loadVideo(uri)
    }

    companion object {
        private const val STATE_TAB = "slim_tab"
    }
}

package com.example.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.browser.*
import com.example.data.model.*
import com.example.media.MediaSessionManager
import com.example.ui.components.*
import kotlinx.coroutines.delay

@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    modifier: Modifier = Modifier
) {
    val activeTabState by viewModel.activeTabState.collectAsStateWithLifecycle()
    val currentProfile by viewModel.currentProfile.collectAsStateWithLifecycle()
    val isPrivateMode by viewModel.isPrivateMode.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val currentTabs by viewModel.currentTabs.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val isBookmarked by viewModel.isCurrentUrlBookmarked.collectAsStateWithLifecycle()
    val activeSheet by viewModel.activeSheet.collectAsStateWithLifecycle()
    val isFindInPageActive by viewModel.isFindInPageActive.collectAsStateWithLifecycle()
    val findQuery by viewModel.findQuery.collectAsStateWithLifecycle()
    val isBarsVisible by viewModel.isBarsVisible.collectAsStateWithLifecycle()
    val contextMenuData by viewModel.contextMenuData.collectAsStateWithLifecycle()
    val toolbarPosition by viewModel.toolbarPosition.collectAsStateWithLifecycle()
    val readerArticle by viewModel.readerArticle.collectAsStateWithLifecycle()
    val readerTheme by viewModel.readerTheme.collectAsStateWithLifecycle()
    val readerFontSize by viewModel.readerFontSize.collectAsStateWithLifecycle()
    val readerIsSerif by viewModel.readerIsSerif.collectAsStateWithLifecycle()
    var isAddressBarEditing by remember { mutableStateOf(false) }

    // Settings
    val searchEngine by viewModel.searchEngine.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val useMaterialYou by viewModel.useMaterialYou.collectAsStateWithLifecycle()
    val newTabStyle by viewModel.newTabStyle.collectAsStateWithLifecycle()
    val isAdBlockEnabled by viewModel.isAdBlockEnabled.collectAsStateWithLifecycle()
    val blockThirdPartyCookies by viewModel.blockThirdPartyCookies.collectAsStateWithLifecycle()
    val httpsMode by viewModel.httpsMode.collectAsStateWithLifecycle()
    val enableBackgroundPlay by viewModel.enableBackgroundPlay.collectAsStateWithLifecycle()
    val profileIdentityVersion by viewModel.profileIdentityVersion.collectAsStateWithLifecycle()
    val downloadProvider by viewModel.downloadProvider.collectAsStateWithLifecycle()
    val isWeatherEnabled by viewModel.isWeatherOnNewTab.collectAsStateWithLifecycle()
    val isWeatherFahrenheit by viewModel.isWeatherFahrenheit.collectAsStateWithLifecycle()
    val weatherUiState by viewModel.weatherUiState.collectAsStateWithLifecycle()
    val adBlockExceptions by viewModel.adBlockExceptions.collectAsStateWithLifecycle()
    val quickShortcuts by viewModel.quickShortcuts.collectAsStateWithLifecycle()
    val stripTrackingParams by viewModel.stripTrackingParams.collectAsStateWithLifecycle()
    val sendPrivacySignals by viewModel.sendPrivacySignals.collectAsStateWithLifecycle()
    val hideCookieBanners by viewModel.hideCookieBanners.collectAsStateWithLifecycle()
    val pageTextZoom by viewModel.pageTextZoom.collectAsStateWithLifecycle()
    val canReopenClosedTab by viewModel.canReopenClosedTab.collectAsStateWithLifecycle()
    val pendingUnlockProfile by viewModel.pendingUnlockProfile.collectAsStateWithLifecycle()
    val activeMediaTabId by MediaSessionManager.activeMediaTabId.collectAsStateWithLifecycle()

    var showMenuSheet by remember { mutableStateOf(false) }
    var showClearDataDialog by remember { mutableStateOf(false) }
    var qrCodePayload by remember { mutableStateOf<Pair<String, String>?>(null) }

    val authContext = LocalContext.current
    val pendingProfileRef by rememberUpdatedState(pendingUnlockProfile)
    val deviceAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val target = pendingProfileRef ?: return@rememberLauncherForActivityResult
        viewModel.onProfileUnlockResult(target.id, result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(pendingUnlockProfile?.id) {
        val target = pendingUnlockProfile ?: return@LaunchedEffect
        val keyguard = authContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard == null || !keyguard.isDeviceSecure) {
            // If user removed their Android screen lock after locking a profile, unlock gracefully
            viewModel.onProfileUnlockResult(target.id, true)
            return@LaunchedEffect
        }
        @Suppress("DEPRECATION")
        val confirmIntent = keyguard.createConfirmDeviceCredentialIntent(
            "Unlock ${target.displayName}",
            "Authenticate with your device PIN, pattern, or biometric to open this isolated profile."
        )
        if (confirmIntent != null) {
            try {
                deviceAuthLauncher.launch(confirmIntent)
            } catch (_: Exception) {
                viewModel.onProfileUnlockResult(target.id, false)
            }
        } else {
            viewModel.onProfileUnlockResult(target.id, true)
        }
    }

    LaunchedEffect(activeSheet == ActiveSheet.DOWNLOADS) {
        if (activeSheet == ActiveSheet.DOWNLOADS) {
            while (true) {
                viewModel.refreshDownloadStates()
                delay(1500)
            }
        }
    }

    val whitelistedDomains = remember(adBlockExceptions) {
        adBlockExceptions.filter { it.isAdBlockDisabled }.map { it.domain }.toSet()
    }

    val currentUrl = activeTabState?.url ?: ""
    val isHome = currentUrl.isBlank() || currentUrl == "about:blank"
    val isSiteWhitelisted = remember(currentUrl, whitelistedDomains) {
        val domain = UrlUtils.extractDomain(currentUrl)
        whitelistedDomains.any { UrlUtils.isSameOrSubdomain(domain, it) }
    }

    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val dismissAddressBar: () -> Unit = {
        if (isAddressBarEditing) {
            isAddressBarEditing = false
            focusManager.clearFocus(force = true)
        }
    }

    LaunchedEffect(activeSheet) {
        if (activeSheet != ActiveSheet.NONE) {
            dismissAddressBar()
        }
    }

    val systemInDark = isSystemInDarkTheme()
    val isDarkTheme = when (themeMode) {
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK, AppThemeMode.AMOLED -> true
        AppThemeMode.SYSTEM -> systemInDark
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Hardware back press handling for main browser
        BackHandler(enabled = activeSheet == ActiveSheet.NONE) {
            if (isAddressBarEditing) {
                dismissAddressBar()
            } else if (isFindInPageActive) {
                viewModel.closeFindInPage()
            } else if (activeTabState?.canGoBack == true) {
                viewModel.goBack()
            } else if (!isHome) {
                viewModel.goHome()
            } else {
                // An empty/new-tab browser should still obey Android back
                // instead of consuming the gesture with no visible effect.
                (context as? android.app.Activity)?.finish()
            }
        }

        Scaffold(
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    // Persistent Status Bar protection area: Keeps phone status bar visible at all times
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsTopHeight(WindowInsets.statusBars)
                    )

                    if (toolbarPosition == ToolbarPosition.TOP) {
                        AnimatedVisibility(
                            visible = isBarsVisible || isHome || isFindInPageActive || isAddressBarEditing,
                            enter = slideInVertically(
                                initialOffsetY = { -it },
                                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                            ),
                            exit = slideOutVertically(
                                targetOffsetY = { -it },
                                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                            )
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 2.dp,
                                shadowElevation = 3.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (isFindInPageActive) {
                                    FindInPageBar(
                                        query = findQuery,
                                        matchCurrent = activeTabState?.searchMatchCurrent ?: 0,
                                        matchTotal = activeTabState?.searchMatchCount ?: 0,
                                        onQueryChange = { viewModel.setFindQuery(it) },
                                        onFindNext = { forward -> viewModel.findNext(forward) },
                                        onClose = { viewModel.closeFindInPage() }
                                    )
                                } else {
                                    // Top URL Bar
                                    AddressBar(
                                        activeTab = activeTabState,
                                        currentProfile = currentProfile,
                                        isPrivateMode = isPrivateMode,
                                        tabCount = currentTabs.size,
                                        isBookmarked = isBookmarked,
                                        searchEngine = searchEngine,
                                        isEditingExternally = isAddressBarEditing,
                                        isBottomPosition = false,
                                        onOpenReaderMode = { viewModel.openReaderMode() },
                                        onEditingChanged = { isAddressBarEditing = it },
                                        onNavigate = {
                                            focusManager.clearFocus(force = true)
                                            viewModel.navigateTo(it)
                                        },
                                        onReload = { viewModel.reload() },
                                        onStop = { viewModel.stopLoading() },
                                        onToggleBookmark = { viewModel.toggleBookmarkCurrentUrl() },
                                        onOpenTabs = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.TABS) },
                                        onOpenProfiles = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PROFILES) },
                                        onOpenPrivacyShield = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PRIVACY_SHIELD) },
                                        onOpenMenu = { dismissAddressBar(); showMenuSheet = true },
                                        onGoHome = { dismissAddressBar(); viewModel.goHome() },
                                        onSwipeTab = { next -> viewModel.switchAdjacentTab(next) },
                                        stripTrackingParams = stripTrackingParams,
                                        localBookmarks = bookmarks,
                                        localHistory = history
                                    )
                                }
                            }
                        }
                    } else {
                        // Bottom toolbar mode: topBar hosts status bar, plus FindInPage if active
                        AnimatedVisibility(
                            visible = isFindInPageActive,
                            enter = slideInVertically(
                                initialOffsetY = { -it },
                                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                            ),
                            exit = slideOutVertically(
                                targetOffsetY = { -it },
                                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                            )
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 2.dp,
                                shadowElevation = 3.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                FindInPageBar(
                                    query = findQuery,
                                    matchCurrent = activeTabState?.searchMatchCurrent ?: 0,
                                    matchTotal = activeTabState?.searchMatchCount ?: 0,
                                    onQueryChange = { viewModel.setFindQuery(it) },
                                    onFindNext = { forward -> viewModel.findNext(forward) },
                                    onClose = { viewModel.closeFindInPage() }
                                )
                            }
                        }
                    }
                }
            },
            bottomBar = {
                AnimatedVisibility(
                    visible = !isFindInPageActive && (isBarsVisible || isHome || isAddressBarEditing),
                    enter = slideInVertically(
                        initialOffsetY = { it },
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    ),
                    exit = slideOutVertically(
                        targetOffsetY = { it },
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    )
                ) {
                    if (toolbarPosition == ToolbarPosition.BOTTOM) {
                        UnifiedBottomCommandBar(
                            activeTab = activeTabState,
                            currentProfile = currentProfile,
                            isPrivateMode = isPrivateMode,
                            tabCount = currentTabs.size,
                            canGoBack = activeTabState?.canGoBack == true,
                            canGoForward = activeTabState?.canGoForward == true,
                            isBookmarked = isBookmarked,
                            searchEngine = searchEngine,
                            isEditingExternally = isAddressBarEditing,
                            onGoBack = { viewModel.goBack() },
                            onGoForward = { viewModel.goForward() },
                            onGoHome = { dismissAddressBar(); viewModel.goHome() },
                            onOpenTabs = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.TABS) },
                            onOpenMenu = { dismissAddressBar(); showMenuSheet = true },
                            onOpenPrivacyShield = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PRIVACY_SHIELD) },
                            onOpenProfiles = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PROFILES) },
                            onNavigate = {
                                focusManager.clearFocus(force = true)
                                viewModel.navigateTo(it)
                            },
                            onReload = { viewModel.reload() },
                            onStop = { viewModel.stopLoading() },
                            onToggleBookmark = { viewModel.toggleBookmarkCurrentUrl() },
                            onEditingChanged = { isAddressBarEditing = it },
                            onOpenReaderMode = { viewModel.openReaderMode() },
                            onSwipeTab = { next -> viewModel.switchAdjacentTab(next) },
                            stripTrackingParams = stripTrackingParams,
                            localBookmarks = bookmarks,
                            localHistory = history
                        )
                    } else {
                        BrowserBottomBar(
                            canGoBack = activeTabState?.canGoBack == true,
                            canGoForward = activeTabState?.canGoForward == true,
                            tabCount = currentTabs.size,
                            isPrivateMode = isPrivateMode,
                            currentProfile = currentProfile,
                            onGoBack = { viewModel.goBack() },
                            onGoForward = { viewModel.goForward() },
                            onGoHome = { dismissAddressBar(); viewModel.goHome() },
                            onOpenTabs = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.TABS) },
                            onOpenProfiles = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PROFILES) },
                            onNextProfile = { viewModel.switchToNextProfile() },
                            onPrevProfile = { viewModel.switchToPrevProfile() },
                            onOpenMenu = { dismissAddressBar(); showMenuSheet = true }
                        )
                    }
                }
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
            val activeTabId = activeTabState?.id ?: ""
            val activeTabProfileId = activeTabState?.profileId
            val activeTabUrl = activeTabState?.url
            val activeTabTitle = activeTabState?.title
            val activeTabIsDesktop = activeTabState?.isDesktopMode
            val activeTabIsPrivate = activeTabState?.isPrivate

            val openTabs = remember(
                currentTabs,
                activeTabId,
                activeTabUrl,
                activeTabTitle,
                activeTabIsDesktop,
                activeTabIsPrivate
            ) {
                val map = linkedMapOf<String, BrowserTab>()
                currentTabs.forEach { tab ->
                    if (tab.id == activeTabId && activeTabUrl != null) {
                        map[tab.id] = tab.copy(
                            url = activeTabUrl,
                            title = activeTabTitle ?: tab.title,
                            isDesktopMode = activeTabIsDesktop ?: tab.isDesktopMode,
                            isPrivate = activeTabIsPrivate ?: tab.isPrivate
                        )
                    } else {
                        map[tab.id] = tab
                    }
                }
                if (activeTabId.isNotBlank() && !map.containsKey(activeTabId)) {
                    map[activeTabId] = BrowserTab(
                        id = activeTabId,
                        profileId = activeTabProfileId ?: "default",
                        url = activeTabUrl ?: "",
                        title = activeTabTitle ?: "New Tab",
                        isDesktopMode = activeTabIsDesktop ?: false,
                        isPrivate = activeTabIsPrivate ?: false
                    )
                }
                map.values.toList()
            }

            // Keep status bar and navigation bar insets cleanly separated from web content
            // so web page elements (like YouTube's bottom navigation menu) never collide with browser toolbars.
            // Decoupled from intermediate frame-by-frame innerPadding animations so WebView does NOT thrash layout
            // or trigger progressive space reclamation during scroll or address bar dismiss.
            val density = androidx.compose.ui.platform.LocalDensity.current
            val statusBarTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
            val navBarBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
            val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
            val areBarsVisible = isBarsVisible || isHome || isFindInPageActive || isAddressBarEditing

            val effectiveTopPadding = when {
                isFindInPageActive -> statusBarTopDp + 56.dp
                toolbarPosition == ToolbarPosition.TOP -> if (areBarsVisible) statusBarTopDp + 56.dp else statusBarTopDp
                else -> statusBarTopDp
            }
            val barBottomPadding = when {
                toolbarPosition == ToolbarPosition.BOTTOM -> if (areBarsVisible && !isFindInPageActive) navBarBottomDp + 56.dp else 0.dp
                toolbarPosition == ToolbarPosition.TOP -> if (areBarsVisible) navBarBottomDp + 48.dp else 0.dp
                else -> 0.dp
            }
            // Edge-to-edge + adjustResize does not resize Compose content, so
            // without this the soft keyboard draws over the WebView and hides
            // bottom-anchored page inputs (position: fixed; bottom: 0).
            // Padding the content by the IME height shrinks the WebView
            // viewport above the keyboard, so fixed bottom elements move up
            // with it. The browser bottom bar itself stays in place (behind
            // the keyboard) while typing into a page; in bottom-toolbar mode
            // it already floats above the IME while the address bar is edited.
            val effectiveBottomPadding = maxOf(barBottomPadding, imeBottomDp)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = effectiveTopPadding, bottom = effectiveBottomPadding)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                // Retain all open tabs in memory with View.GONE when inactive so page state,
                // video playback, and scroll positions are never lost or refreshed on tab switch.
                for (tab in openTabs) {
                    val isActive = (tab.id == activeTabId && !isHome)
                    key(tab.id) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(if (isActive) 1f else 0f)
                                .then(
                                    if (!isActive) Modifier.pointerInput(Unit) {} else Modifier
                                )
                        ) {
                                WebViewContainer(
                                    tabId = tab.id,
                                    initialUrl = tab.url,
                                    isDesktopMode = tab.isDesktopMode,
                                    isAdBlockEnabled = isAdBlockEnabled,
                                    whitelistedDomains = whitelistedDomains,
                                    blockThirdPartyCookies = blockThirdPartyCookies,
                                    enableBackgroundPlay = enableBackgroundPlay,
                                    httpsMode = httpsMode,
                                    isDarkTheme = isDarkTheme,
                                    currentProfile = currentProfile,
                                    viewModel = viewModel,
                                    actions = viewModel.webViewActionEvent,
                                    isActive = isActive,
                                    isPrivate = tab.isPrivate,
                                    profileIdentityVersion = profileIdentityVersion,
                                    stripTrackingParams = stripTrackingParams,
                                    sendPrivacySignals = sendPrivacySignals,
                                    hideCookieBanners = hideCookieBanners,
                                    pageTextZoom = pageTextZoom,
                                    isAddressBarEditing = isAddressBarEditing,
                                    onDismissAddressBar = {
                                        if (isAddressBarEditing) {
                                            isAddressBarEditing = false
                                            focusManager.clearFocus(force = true)
                                        }
                                    }
                            )
                        }
                    }
                }

                if (isHome) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(10f)
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        NewTabPage(
                            currentProfile = currentProfile,
                            isPrivateMode = isPrivateMode,
                            searchEngine = searchEngine,
                            bookmarks = bookmarks,
                            shortcuts = quickShortcuts,
                            newTabStyle = newTabStyle,
                            weatherState = weatherUiState,
                            isWeatherEnabled = isWeatherEnabled,
                            isWeatherFahrenheit = isWeatherFahrenheit,
                            onRefreshWeather = { viewModel.refreshWeather(forceNetwork = true) },
                            onNavigate = { viewModel.navigateTo(it) },
                            onAddShortcut = { title, url -> viewModel.addQuickShortcut(title, url) },
                            onEditShortcut = { id, title, url -> viewModel.editQuickShortcut(id, title, url) },
                            onRemoveShortcut = { id -> viewModel.removeQuickShortcut(id) },
                            onOpenProfiles = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PROFILES) },
                            onOpenPrivacyShield = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PRIVACY_SHIELD) },
                            onOpenBookmarks = { viewModel.openSheet(ActiveSheet.BOOKMARKS) },
                            onOpenHistory = { viewModel.openSheet(ActiveSheet.HISTORY) },
                            onOpenDownloads = { viewModel.openSheet(ActiveSheet.DOWNLOADS) }
                        )
                    }
                }
            }
        }

        // Full Screen Overlay Sheets (Keeps underlying WebViews alive and unpaused)
        AnimatedVisibility(
            visible = activeSheet == ActiveSheet.TABS,
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 4 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 }
        ) {
            BackHandler(enabled = true) {
                viewModel.dismissSheet()
            }
            TabsManagerScreen(
                tabs = currentTabs,
                activeTabId = activeTabState?.id ?: "",
                currentProfile = currentProfile,
                isPrivateMode = isPrivateMode,
                profiles = profiles,
                onSelectProfile = { viewModel.switchProfile(it) },
                onSelectTab = { viewModel.selectTab(it) },
                onCloseTab = { viewModel.closeTab(it) },
                onNewTab = { viewModel.createNewTab() },
                onCloseAllTabs = { viewModel.closeAllTabs() },
                onTogglePrivateMode = { viewModel.togglePrivateMode() },
                canReopenClosedTab = canReopenClosedTab,
                onReopenClosedTab = { viewModel.reopenLastClosedTab() },
                onDismiss = { viewModel.dismissSheet() },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = activeSheet == ActiveSheet.SETTINGS,
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 4 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 }
        ) {
            BackHandler(enabled = true) {
                viewModel.dismissSheet()
            }
            SettingsScreen(
                searchEngine = searchEngine,
                onSearchEngineChange = { viewModel.setSearchEngine(it) },
                themeMode = themeMode,
                onThemeModeChange = { viewModel.setThemeMode(it) },
                useMaterialYou = useMaterialYou,
                onToggleMaterialYou = { viewModel.setUseMaterialYou(it) },
                newTabStyle = newTabStyle,
                onNewTabStyleChange = { viewModel.setNewTabStyle(it) },
                toolbarPosition = toolbarPosition,
                onToolbarPositionChange = { viewModel.setToolbarPosition(it) },
                isWeatherEnabled = isWeatherEnabled,
                onToggleWeather = { viewModel.setWeatherOnNewTab(it) },
                isWeatherFahrenheit = isWeatherFahrenheit,
                onToggleWeatherFahrenheit = { viewModel.setWeatherFahrenheit(it) },
                isAdBlockEnabled = isAdBlockEnabled,
                onToggleAdBlock = { viewModel.setAdBlockEnabled(it) },
                blockThirdPartyCookies = blockThirdPartyCookies,
                onToggleBlockThirdPartyCookies = { viewModel.setBlockThirdPartyCookies(it) },
                httpsMode = httpsMode,
                onHttpsModeChange = { viewModel.setHttpsMode(it) },
                enableBackgroundPlay = enableBackgroundPlay,
                onToggleBackgroundPlay = { viewModel.setBackgroundPlay(it) },
                downloadProvider = downloadProvider,
                onDownloadProviderChange = { viewModel.setDownloadProvider(it) },
                stripTrackingParams = stripTrackingParams,
                onToggleStripTrackingParams = { viewModel.setStripTrackingParams(it) },
                sendPrivacySignals = sendPrivacySignals,
                onToggleSendPrivacySignals = { viewModel.setSendPrivacySignals(it) },
                hideCookieBanners = hideCookieBanners,
                onToggleHideCookieBanners = { viewModel.setHideCookieBanners(it) },
                pageTextZoom = pageTextZoom,
                onPageTextZoomChange = { viewModel.setPageTextZoom(it) },
                onOpenRepository = {
                    val repoUrl = "https://github.com/aanneion/feather_browser"
                    viewModel.dismissSheet()
                    if (activeTabState?.url.isNullOrBlank() || activeTabState?.url == "about:blank") {
                        viewModel.navigateTo(repoUrl)
                    } else {
                        viewModel.openLinkInNewTab(url = repoUrl, openInBackground = false, isPrivate = isPrivateMode)
                    }
                },
                onOpenClearData = { showClearDataDialog = true },
                onDismiss = { viewModel.dismissSheet() },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = activeSheet == ActiveSheet.BOOKMARKS,
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 4 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 }
        ) {
            BackHandler(enabled = true) {
                viewModel.dismissSheet()
            }
            BookmarksScreen(
                bookmarks = bookmarks,
                profileName = currentProfile?.displayName ?: "Personal",
                onNavigate = {
                    viewModel.navigateTo(it)
                    viewModel.dismissSheet()
                },
                onDeleteBookmark = { viewModel.deleteBookmark(it) },
                onUpdateBookmark = { viewModel.updateBookmark(it) },
                onExportBookmarks = {
                    viewModel.exportBookmarksHtml(currentProfile?.displayName ?: "Feather")
                },
                onImportBookmarks = { content ->
                    viewModel.importBookmarks(content) { count ->
                        Toast.makeText(context, "Imported $count bookmarks successfully", Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { viewModel.dismissSheet() },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = activeSheet == ActiveSheet.HISTORY,
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 4 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 }
        ) {
            BackHandler(enabled = true) {
                viewModel.dismissSheet()
            }
            HistoryScreen(
                history = history,
                profileName = currentProfile?.displayName ?: "Personal",
                onNavigate = {
                    viewModel.navigateTo(it)
                    viewModel.dismissSheet()
                },
                onDeleteHistoryItem = { viewModel.deleteHistoryItem(it) },
                onClearAllHistory = { viewModel.clearAllHistory() },
                onDismiss = { viewModel.dismissSheet() },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = activeSheet == ActiveSheet.DOWNLOADS,
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 4 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 }
        ) {
            BackHandler(enabled = true) {
                viewModel.dismissSheet()
            }
            DownloadsScreen(
                downloads = downloads,
                onOpenFile = { viewModel.openDownloadedFile(it) },
                onDeleteDownload = { viewModel.deleteDownloadItem(it) },
                onDismiss = { viewModel.dismissSheet() },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = activeSheet == ActiveSheet.READER_MODE,
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 4 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 4 }
        ) {
            BackHandler(enabled = true) {
                viewModel.dismissSheet()
            }
            ReaderModeSheet(
                article = readerArticle,
                theme = readerTheme,
                fontSize = readerFontSize,
                isSerif = readerIsSerif,
                onThemeChange = { viewModel.setReaderTheme(it) },
                onFontSizeChange = { viewModel.setReaderFontSize(it) },
                onSerifChange = { viewModel.setReaderIsSerif(it) },
                onDismiss = { viewModel.dismissSheet() },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Bottom Dialogs
        if (activeSheet == ActiveSheet.PROFILES) {
            ProfileManagerDialog(
                profiles = profiles,
                currentProfileId = viewModel.currentProfileId.collectAsStateWithLifecycle().value,
                onSelectProfile = { viewModel.switchProfile(it) },
                onCreateProfile = { name, icon, color, preset -> viewModel.createNewProfile(name, icon, color, preset) },
                onUpdateProfile = { viewModel.updateProfile(it) },
                onDeleteProfile = { viewModel.deleteProfile(it) },
                onClearProfileData = { viewModel.clearProfileData(it) },
                onRotateFingerprintSeed = { viewModel.rotateProfileFingerprintSeed(it) },
                onDismiss = { viewModel.dismissSheet() }
            )
        } else if (activeSheet == ActiveSheet.PRIVACY_SHIELD) {
            PrivacyShieldDialog(
                activeTab = activeTabState,
                isGlobalBlockerEnabled = isAdBlockEnabled,
                isSiteWhitelisted = isSiteWhitelisted,
                stripTrackingParams = stripTrackingParams,
                onToggleStripTrackingParams = { viewModel.setStripTrackingParams(it) },
                hideCookieBanners = hideCookieBanners,
                onToggleHideCookieBanners = { viewModel.setHideCookieBanners(it) },
                onToggleGlobalBlocker = { viewModel.setAdBlockEnabled(it) },
                onToggleSiteException = { viewModel.toggleCurrentSiteAdBlockException() },
                onDismiss = { viewModel.dismissSheet() }
            )
        }
    }

    // Context Menu for Link / Image Long-Press
    contextMenuData?.let { menuData ->
        ContextMenuSheet(
            data = menuData,
            onOpenInNewTab = { url ->
                viewModel.openLinkInNewTab(url = url, openInBackground = false)
            },
            onOpenInBackground = { url ->
                viewModel.openLinkInNewTab(url = url, openInBackground = true)
                android.widget.Toast.makeText(context, "Opened in background tab", android.widget.Toast.LENGTH_SHORT).show()
            },
            onOpenInPrivateTab = { url ->
                viewModel.openLinkInNewTab(url = url, openInBackground = false, isPrivate = true)
            },
            onCopyLinkAddress = { url ->
                val cleanUrl = com.example.privacy.UrlSanitizer.sanitize(url, stripTrackingParams)
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("URL", cleanUrl))
                android.widget.Toast.makeText(context, "Link address copied", android.widget.Toast.LENGTH_SHORT).show()
            },
            onCopyLinkText = { text ->
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Link Text", text))
                android.widget.Toast.makeText(context, "Link text copied", android.widget.Toast.LENGTH_SHORT).show()
            },
            onShareLink = { url ->
                val cleanUrl = com.example.privacy.UrlSanitizer.sanitize(url, stripTrackingParams)
                val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, cleanUrl)
                }
                context.startActivity(android.content.Intent.createChooser(shareIntent, "Share link"))
            },
            onShowQrCode = { url, title ->
                val cleanUrl = com.example.privacy.UrlSanitizer.sanitize(url, stripTrackingParams)
                qrCodePayload = cleanUrl to title
            },
            onOpenImageInNewTab = { imageUrl ->
                viewModel.openLinkInNewTab(url = imageUrl, openInBackground = false)
            },
            onDownloadImage = { imageUrl ->
                viewModel.handleDownloadRequest(
                    url = imageUrl,
                    userAgent = "",
                    contentDisposition = "",
                    mimetype = "image/*",
                    contentLength = 0L
                )
            },
            onCopyImageAddress = { imageUrl ->
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Image URL", imageUrl))
                android.widget.Toast.makeText(context, "Image address copied", android.widget.Toast.LENGTH_SHORT).show()
            },
            onShareImage = { imageUrl ->
                val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, imageUrl)
                }
                context.startActivity(android.content.Intent.createChooser(shareIntent, "Share image"))
            },
            onDismiss = { viewModel.dismissContextMenu() }
        )
    }

    // Overlays / Sheets
    if (showMenuSheet) {
        BrowserMenuSheet(
            isDesktopMode = activeTabState?.isDesktopMode == true,
            isBookmarked = isBookmarked,
            isPrivateMode = isPrivateMode,
            hasActiveUrl = !isHome,
            canReopenClosedTab = canReopenClosedTab,
            onNewTab = { viewModel.createNewTab() },
            onNewPrivateTab = { viewModel.togglePrivateMode() },
            onReopenClosedTab = { viewModel.reopenLastClosedTab() },
            onOpenProfiles = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PROFILES) },
            onOpenReaderMode = { viewModel.openReaderMode() },
            onToggleBookmark = { viewModel.toggleBookmarkCurrentUrl() },
            onOpenBookmarks = { viewModel.openSheet(ActiveSheet.BOOKMARKS) },
            onOpenHistory = { viewModel.openSheet(ActiveSheet.HISTORY) },
            onOpenDownloads = { viewModel.openSheet(ActiveSheet.DOWNLOADS) },
            onStartFindInPage = { viewModel.startFindInPage() },
            onToggleDesktopMode = { viewModel.toggleDesktopMode() },
            onSharePage = { viewModel.shareCurrentPage() },
            onShowQrCode = {
                val cleanUrl = com.example.privacy.UrlSanitizer.sanitize(currentUrl, stripTrackingParams)
                if (cleanUrl.isNotBlank()) {
                    qrCodePayload = cleanUrl to (activeTabState?.title ?: "")
                }
            },
            onPrintPage = { viewModel.printCurrentPage() },
            onSaveOfflinePage = { viewModel.saveCurrentPageOffline() },
            onAddToHomeScreen = { viewModel.addCurrentPageToHomeScreen() },
            pageTextZoom = pageTextZoom,
            onPageTextZoomChange = { viewModel.setPageTextZoom(it) },
            onOpenPrivacyShield = { dismissAddressBar(); viewModel.openSheet(ActiveSheet.PRIVACY_SHIELD) },
            onOpenClearData = { showClearDataDialog = true },
            onOpenSettings = { viewModel.openSheet(ActiveSheet.SETTINGS) },
            onExitBrowser = {
                MediaSessionManager.stopPlayback(context)
                val activity = context as? android.app.Activity
                activity?.finishAndRemoveTask()
            },
            onDismiss = { showMenuSheet = false }
        )
    }

    qrCodePayload?.let { (qrUrl, qrTitle) ->
        QrCodeDialog(
            url = qrUrl,
            title = qrTitle,
            onDismiss = { qrCodePayload = null }
        )
    }

    if (showClearDataDialog) {
        ClearBrowsingDataDialog(
            activeProfileName = currentProfile?.displayName ?: "Active Profile",
            onConfirm = { history, cookies, cache, siteData, downloads, currentProfileOnly ->
                viewModel.executeClearData(history, cookies, cache, siteData, downloads, currentProfileOnly)
                showClearDataDialog = false
            },
            onDismiss = { showClearDataDialog = false }
        )
    }
}

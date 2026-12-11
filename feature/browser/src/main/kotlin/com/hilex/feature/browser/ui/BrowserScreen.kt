package com.hilex.feature.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.feature.browser.BrowserController
import com.hilex.feature.browser.BrowserEngineState
import com.hilex.feature.browser.BrowserTab
import com.hilex.feature.browser.BrowserTabController
import com.hilex.feature.browser.ContextMenuData
import com.hilex.feature.browser.DownloadItem
import com.hilex.feature.browser.DownloadRequest
import com.hilex.feature.browser.DownloadStatus
import com.hilex.feature.browser.LoadError
import com.hilex.feature.browser.R
import com.hilex.tools.browser.SearchEngines
import kotlinx.coroutines.launch

/** Browser navigation and page surface; data maintenance stays in the menu settings. */
@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod")
fun BrowserScreen(
    controller: BrowserController,
    onExitBrowser: () -> Unit = {},
    onOpenSession: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val urlCopiedMessage = stringResource(R.string.browser_url_copied)
    val state by controller.state.collectAsStateWithLifecycle()
    val downloads by controller.downloads.collectAsStateWithLifecycle()
    val preferences by controller.preferences.collectAsStateWithLifecycle()
    val bookmarks by controller.bookmarks.collectAsStateWithLifecycle()
    val history by controller.history.collectAsStateWithLifecycle()
    val speedDials by controller.speedDials.collectAsStateWithLifecycle()
    val scripts by controller.scripts.collectAsStateWithLifecycle()
    val findState by controller.findState.collectAsStateWithLifecycle()
    val blockedAdsCount by controller.adBlockedCount.collectAsStateWithLifecycle()

    val selected = state.selectedTab
    val isHomeVisible =
        state.isHomeVisible || selected == null ||
            (selected.url == BrowserTabController.ABOUT_BLANK && selected.error == null)
    val engineState by controller.engineState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var ready by remember(controller) { mutableStateOf(controller.sessionReady.isCompleted) }
    LaunchedEffect(controller) {
        controller.sessionReady.await()
        controller.enterBrowser()
        ready = true
    }

    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var addressFocused by remember { mutableStateOf(false) }
    var homeSearchFocused by remember(isHomeVisible) { mutableStateOf(false) }

    var urlText by remember(selected?.id, selected?.url, isHomeVisible) {
        mutableStateOf(if (isHomeVisible) "" else selected?.url.orEmpty())
    }

    var homeQuery by remember(selected?.id, isHomeVisible) { mutableStateOf("") }

    val submitAddress = { text: String ->
        val tabId = selected?.id ?: controller.tryNewTab()
        tabId?.let { controller.smartNavigate(it, text) }
        Unit
    }

    // Modal Sheet & Dialog States
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showMenuSheet by remember { mutableStateOf(false) }
    var showCloseConfirmation by remember { mutableStateOf(false) }
    var clearAction by remember { mutableStateOf<BrowserDataClear?>(null) }
    var showBookmarksHistory by remember { mutableStateOf(false) }
    var bookmarksHistoryInitialTab by remember { mutableIntStateOf(0) }
    var showDownloads by remember { mutableStateOf(false) }
    var showUserScripts by remember { mutableStateOf(false) }
    var sourceDialogContent by remember { mutableStateOf<String?>(null) }
    var readerDialogContent by remember { mutableStateOf<Pair<String, String>?>(null) }
    val contextMenu by controller.contextMenu.collectAsStateWithLifecycle()
    val storageFailure by controller.storageFailure.collectAsStateWithLifecycle()
    LaunchedEffect(storageFailure) {
        if (storageFailure) {
            Toast.makeText(context, R.string.browser_storage_failed, Toast.LENGTH_LONG).show()
            controller.dismissStorageFailure()
        }
    }

    // SAF Destination Picker for Downloads
    val onChooseSaveLocation = rememberDownloadSaveLauncher(controller)

    // BackHandler: priority back stack
    val canGoBackInTab = !isHomeVisible && selected != null && selected.canGoBack
    val hasSelectedPage = selected != null && selected.url != BrowserTabController.ABOUT_BLANK

    BackHandler(
        enabled = ready && !state.isClosed,
    ) {
        when {
            contextMenu != null -> controller.clearContextMenu()
            showTabSwitcher -> showTabSwitcher = false
            showMenuSheet -> showMenuSheet = false
            showCloseConfirmation -> showCloseConfirmation = false
            showBookmarksHistory -> showBookmarksHistory = false
            showDownloads -> showDownloads = false
            showUserScripts -> showUserScripts = false
            sourceDialogContent != null -> sourceDialogContent = null
            readerDialogContent != null -> readerDialogContent = null
            findState.isSearching -> selected?.let { controller.closeFindInPage(it.id) }
            isHomeVisible && hasSelectedPage -> controller.showSelectedPage()
            canGoBackInTab -> controller.goBack(checkNotNull(selected).id)
            else -> onExitBrowser()
        }
    }

    val suggestionText =
        when {
            addressFocused -> urlText
            isHomeVisible && homeSearchFocused -> homeQuery
            else -> ""
        }
    val isTyping =
        suggestionText.isNotBlank() && suggestionText != selected?.url &&
            suggestionText != BrowserTabController.ABOUT_BLANK
    val suggestions =
        remember(suggestionText, bookmarks, history, isTyping) {
            if (!isTyping) {
                emptyList()
            } else {
                val q = suggestionText.trim().lowercase()
                val bms =
                    bookmarks
                        .filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
                        .take(3)
                        .map { Triple(it.title, it.url, true) }
                val hists =
                    history
                        .filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
                        .take(4)
                        .map { Triple(it.title, it.url, false) }
                (bms + hists).distinctBy { it.second }.take(5)
            }
        }

    val renderSuggestions: @Composable () -> Unit = {
        if (suggestions.isNotEmpty()) {
            OmniboxSuggestions(
                suggestions = suggestions,
                onSelectSuggestion = { chosenUrl ->
                    val tabId = selected?.id ?: controller.tryNewTab()
                    if (tabId != null) {
                        focus.clearFocus()
                        keyboard?.hide()
                        controller.navigate(tabId, chosenUrl)
                    }
                },
            )
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("screen-browser"),
    ) {
        if (!ready || state.isClosed) {
            Text(stringResource(R.string.browser_preparing), Modifier.padding(16.dp))
            return@Box
        }
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Omnibox / TopBar
            BrowserTopBar(
                selectedTab = selected.takeUnless { isHomeVisible },
                addressFieldModifier = Modifier.onFocusChanged { addressFocused = it.isFocused },
                urlText = urlText,
                onUrlChange = { urlText = it },
                onSubmitUrl = { submitAddress(urlText) },
                onReload = { selected?.let { controller.reload(it.id) } },
                onStop = { selected?.let { controller.stop(it.id) } },
                onHome = {
                    focus.clearFocus()
                    keyboard?.hide()
                    controller.showHome()
                },
            )
            if (addressFocused) renderSuggestions()

            selected?.originSessionId?.takeUnless { isHomeVisible }?.let { origin ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.browser_task_page), Modifier.weight(1f))
                    if (onOpenSession != null) {
                        TextButton(
                            onClick = { onOpenSession(origin) },
                            modifier = Modifier.testTag("browser-origin-session"),
                        ) { Text(stringResource(R.string.browser_return_session)) }
                    }
                }
            }

            if (engineState == BrowserEngineState.FAILED) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.browser_engine_failed), Modifier.weight(1f))
                    TextButton(onClick = { controller.warmUpEngine(retry = true) }) {
                        Text(stringResource(R.string.browser_retry))
                    }
                }
            }

            if (isHomeVisible && hasSelectedPage) {
                TextButton(
                    onClick = { controller.showSelectedPage() },
                    modifier = Modifier.testTag("browser-return-page"),
                ) { Text(stringResource(R.string.browser_return_page)) }
            }

            // 2. Central Web Content or Via-style Home Page
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                when {
                    isHomeVisible -> {
                        BrowserHomePage(
                            speedDials = speedDials,
                            currentSearchEngine = SearchEngines.getById(preferences.searchEngineId),
                            blockedAdsCount = blockedAdsCount,
                            onSearchEngineSelect = { controller.setSearchEngine(it) },
                            onOpenUrl = { targetUrl ->
                                val tabId = selected?.id ?: controller.tryNewTab()
                                tabId?.let { controller.navigate(it, targetUrl) }
                            },
                            onAddSpeedDial = { title, url -> controller.addSpeedDial(title, url) },
                            onRemoveSpeedDial = { controller.removeSpeedDial(it) },
                            query = homeQuery,
                            onQueryChange = { homeQuery = it },
                            onSubmit = { submitAddress(homeQuery) },
                            searchFieldModifier = Modifier.onFocusChanged { homeSearchFocused = it.isFocused },
                            searchSuggestions = { if (homeSearchFocused) renderSuggestions() },
                        )
                    }

                    selected != null && selected.error != null -> {
                        ErrorPage(selected, controller)
                    }

                    selected != null && controller.hostView(selected.id) != null -> {
                        key(selected.id, controller.hostView(selected.id)) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { checkNotNull(controller.hostView(selected.id)) },
                                onRelease = {},
                            )
                        }
                    }

                    selected != null -> {
                        Column(Modifier.padding(16.dp)) {
                            Text(stringResource(R.string.browser_page_retired))
                            TextButton(
                                onClick = { controller.navigate(selected.id, selected.url) },
                                modifier = Modifier.testTag("browser-reopen-page"),
                            ) { Text(stringResource(R.string.browser_reopen_page)) }
                        }
                    }
                }
            }

            if (downloads.any { it.status != DownloadStatus.SAVED }) {
                TextButton(
                    onClick = { showDownloads = true },
                    modifier = Modifier.testTag("browser-downloads-shortcut"),
                ) {
                    Text(stringResource(R.string.browser_downloads_title))
                }
            }

            // 4. Find In Page Floating Bar
            if (findState.isSearching && selected != null) {
                BrowserFindInPageBar(
                    state = findState,
                    onQueryChange = { controller.findInPage(selected.id, it) },
                    onNext = { controller.findNext(selected.id, true) },
                    onPrevious = { controller.findNext(selected.id, false) },
                    onClose = { controller.closeFindInPage(selected.id) },
                )
            }

            // 6. Classic 5-Button Bottom Bar
            BrowserBottomBar(
                selectedTab =
                    if (isHomeVisible) {
                        selected?.copy(
                            canGoBack = hasSelectedPage,
                            canGoForward = false,
                        )
                    } else {
                        selected
                    },
                tabCount = state.tabs.size,
                onBack = {
                    if (isHomeVisible &&
                        hasSelectedPage
                    ) {
                        controller.showSelectedPage()
                    } else {
                        selected?.let { controller.goBack(it.id) }
                    }
                },
                onForward = { selected?.let { controller.goForward(it.id) } },
                onHome = { controller.showHome() },
                onTabsClick = { showTabSwitcher = true },
                onMenuClick = { showMenuSheet = true },
            )
        }

        // Modals & Sheets
        if (showTabSwitcher) {
            val recent by controller.recentlyClosed.collectAsStateWithLifecycle()
            BrowserTabSwitcher(
                state = state,
                onSelectTab = { controller.select(it) },
                onCloseTab = { controller.closeTab(it) },
                onNewTab = { isIncognito -> controller.tryNewTab(isIncognito) },
                onCloseAllTabs = { controller.closeAllTabs() },
                onDismiss = { showTabSwitcher = false },
                tabManagement = {
                    TabManagementActions(recent, state.tabs.size, controller::reopenClosedTab) {
                        showTabSwitcher = false
                    }
                },
            )
        }

        if (showDownloads) {
            AlertDialog(
                onDismissRequest = { showDownloads = false },
                title = { Text(stringResource(R.string.browser_downloads_title)) },
                text = {
                    if (downloads.isEmpty()) {
                        Text(stringResource(R.string.browser_downloads_empty))
                    } else {
                        DownloadsPanel(downloads, controller, onChooseSaveLocation)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showDownloads = false }) { Text(stringResource(android.R.string.ok)) }
                },
            )
        }

        if (showMenuSheet) {
            val isCurrentBookmarked =
                remember(selected?.url, bookmarks) {
                    selected?.url != null && controller.isBookmarked(selected.url)
                }

            BrowserMenuSheet(
                selectedTab = selected,
                preferences = preferences,
                isBookmarked = isCurrentBookmarked,
                onToggleBookmark = {
                    selected?.let { tab ->
                        if (isCurrentBookmarked) {
                            bookmarks.firstOrNull { it.url == tab.url }?.let {
                                controller.removeBookmark(it.id)
                            }
                        } else {
                            controller.addBookmark(tab.title ?: tab.url, tab.url)
                        }
                    }
                },
                onCopyUrl = {
                    selected?.url?.let { url ->
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("URL", url))
                        Toast
                            .makeText(
                                context,
                                urlCopiedMessage,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                },
                onShareUrl = {
                    selected?.url?.let { currentUrl ->
                        if (currentUrl.isNotBlank() && currentUrl != BrowserTabController.ABOUT_BLANK) {
                            val sendIntent =
                                Intent(Intent.ACTION_SEND).apply {
                                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                                    if (!selected.title.isNullOrBlank()) {
                                        putExtra(Intent.EXTRA_SUBJECT, selected.title)
                                    }
                                    type = "text/plain"
                                }
                            context.startActivity(Intent.createChooser(sendIntent, null))
                        }
                    }
                },
                onOpenBookmarks = {
                    bookmarksHistoryInitialTab = 0
                    showBookmarksHistory = true
                },
                onOpenHistory = {
                    bookmarksHistoryInitialTab = 1
                    showBookmarksHistory = true
                },
                onOpenDownloads = {
                    showDownloads = true
                },
                onStartFindInPage = {
                    selected?.let { controller.findInPage(it.id, "") }
                },
                onToggleDesktopMode = {
                    selected?.let {
                        controller.setDesktopMode(it.id, !it.isDesktopMode)
                    }
                },
                onToggleNightMode = {
                    controller.toggleNightMode()
                },
                onToggleNoImageMode = {
                    controller.toggleNoImageMode()
                },
                onToggleAdBlock = {
                    controller.toggleAdBlock()
                },
                onOpenUserScripts = {
                    showUserScripts = true
                },
                onOpenDevTools = {
                    selected?.let { controller.injectEruda(it.id) }
                },
                onViewSource = {
                    selected?.let { tab ->
                        controller.extractSource(tab.id) { source ->
                            sourceDialogContent = source
                        }
                    }
                },
                onReaderMode = {
                    selected?.let { tab ->
                        controller.extractReader(tab.id) { title, content ->
                            readerDialogContent = Pair(title, content)
                        }
                    }
                },
                onClearCookies = {
                    clearAction = BrowserDataClear.COOKIES
                    showMenuSheet = false
                },
                onClearCache = {
                    clearAction = BrowserDataClear.CACHE
                    showMenuSheet = false
                },
                onClearHistory = {
                    clearAction = BrowserDataClear.HISTORY
                    showMenuSheet = false
                },
                onDismiss = { showMenuSheet = false },
                onCloseBrowser = {
                    showMenuSheet = false
                    showCloseConfirmation = true
                },
            )
        }

        if (showCloseConfirmation) {
            AlertDialog(
                onDismissRequest = { showCloseConfirmation = false },
                title = { Text(stringResource(R.string.browser_close)) },
                text = { Text(stringResource(R.string.browser_close_details)) },
                confirmButton = {
                    TextButton(
                        modifier = Modifier.testTag("browser-close-confirm"),
                        onClick = {
                            showCloseConfirmation = false
                            scope.launch {
                                if (!controller.closeBrowser()) {
                                    Toast
                                        .makeText(
                                            context,
                                            R.string.browser_session_save_failed,
                                            Toast.LENGTH_LONG,
                                        ).show()
                                }
                                onExitBrowser()
                            }
                        },
                    ) { Text(stringResource(R.string.browser_close)) }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showCloseConfirmation = false },
                    ) { Text(stringResource(android.R.string.cancel)) }
                },
            )
        }

        BrowserDataClearDialog(clearAction, controller) { clearAction = null }

        if (showBookmarksHistory) {
            BrowserBookmarksHistoryDialog(
                initialTab = bookmarksHistoryInitialTab,
                bookmarks = bookmarks,
                history = history,
                onSelectUrl = { targetUrl ->
                    val tabId = selected?.id ?: controller.tryNewTab()
                    tabId?.let { controller.navigate(it, targetUrl) }
                    showBookmarksHistory = false
                },
                onDeleteBookmark = { controller.removeBookmark(it) },
                onDeleteHistoryItem = { controller.removeHistory(it) },
                onClearAllHistory = { controller.clearBrowsingHistory() },
                onDismiss = { showBookmarksHistory = false },
            )
        }

        if (showUserScripts) {
            BrowserUserScriptsDialog(
                scripts = scripts,
                onToggleScript = { controller.toggleUserScript(it) },
                onSaveScript = { controller.saveUserScript(it) },
                onDeleteScript = { controller.deleteUserScript(it) },
                onDismiss = { showUserScripts = false },
            )
        }

        sourceDialogContent?.let { source ->
            BrowserSourceViewerDialog(
                source = source,
                onDismiss = { sourceDialogContent = null },
            )
        }

        readerDialogContent?.let { (title, content) ->
            BrowserReaderView(
                title = title,
                content = content,
                onDismiss = { readerDialogContent = null },
            )
        }

        contextMenu?.let { menu ->
            ContextMenuDialog(
                menu = menu,
                context = context,
                controller = controller,
                onDismiss = { controller.clearContextMenu() },
            )
        }
    }
}

/**
 * The SAF CreateDocument picker shared by every download row.
 */
@Composable
@Suppress("FunctionName")
private fun rememberDownloadSaveLauncher(controller: BrowserController): (DownloadItem) -> Unit {
    val pendingSaveId = remember { mutableStateOf<String?>(null) }
    val saveLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            val id = pendingSaveId.value
            pendingSaveId.value = null
            if (uri != null && id != null) controller.saveDownload(id, uri)
        }
    return { item ->
        pendingSaveId.value = item.id
        saveLauncher.launch(item.fileName)
    }
}

@Composable
@Suppress("FunctionName")
private fun ErrorPage(
    tab: BrowserTab,
    controller: BrowserController,
) {
    val context = LocalContext.current
    val error = tab.error ?: return
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(24.dp)
                .testTag("browser-error-page"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(error.userMessage(context))
        if (error is LoadError) {
            Button(
                onClick = { controller.retry(tab.id) },
                modifier =
                    Modifier
                        .padding(top = 12.dp)
                        .testTag("browser-retry"),
            ) {
                Text(stringResource(R.string.browser_retry))
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun DownloadsPanel(
    downloads: List<DownloadItem>,
    controller: BrowserController,
    onSaveClick: (DownloadItem) -> Unit,
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("browser-downloads-list"),
    ) {
        items(downloads, key = { it.id }) { item ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .testTag("browser-download-${item.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(item.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        downloadStatusText(context, item),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (item.status == DownloadStatus.FAILED) {
                    TextButton(
                        onClick = { onSaveClick(item) },
                        modifier = Modifier.testTag("browser-download-retry-${item.id}"),
                    ) { Text(stringResource(R.string.browser_retry)) }
                }
                when (item.status) {
                    DownloadStatus.PENDING_CHOICE -> {
                        TextButton(
                            onClick = { onSaveClick(item) },
                            modifier = Modifier.testTag("browser-download-save-${item.id}"),
                        ) {
                            Text(stringResource(R.string.browser_choose_location))
                        }
                    }

                    DownloadStatus.SAVED, DownloadStatus.FAILED, DownloadStatus.DENIED -> {
                        TextButton(
                            onClick = { controller.dismissDownload(item.id) },
                            modifier = Modifier.testTag("browser-download-dismiss-${item.id}"),
                        ) {
                            Text(stringResource(R.string.browser_dismiss))
                        }
                    }

                    DownloadStatus.SAVING -> {
                        Unit
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName", "LongMethod")
private fun ContextMenuDialog(
    menu: ContextMenuData,
    context: Context,
    controller: BrowserController,
    onDismiss: () -> Unit,
) {
    val title =
        when (menu) {
            is ContextMenuData.Link -> menu.url
            is ContextMenuData.Image -> menu.imageUrl
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                when (menu) {
                    is ContextMenuData.Link -> {
                        TextButton(
                            onClick = {
                                val id = controller.tryNewTab()
                                id?.let { controller.navigate(it, menu.url) }
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.browser_context_open_in_new_tab))
                        }
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("URL", menu.url))
                                Toast.makeText(context, R.string.browser_url_copied, Toast.LENGTH_SHORT).show()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.browser_context_copy_link))
                        }
                        TextButton(
                            onClick = {
                                val sendIntent =
                                    Intent(Intent.ACTION_SEND).apply {
                                        putExtra(Intent.EXTRA_TEXT, menu.url)
                                        type = "text/plain"
                                    }
                                context.startActivity(Intent.createChooser(sendIntent, null))
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.browser_context_share_link))
                        }
                    }

                    is ContextMenuData.Image -> {
                        TextButton(
                            onClick = {
                                val id = controller.tryNewTab()
                                id?.let { controller.navigate(it, menu.imageUrl) }
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.browser_context_view_image))
                        }
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("Image URL", menu.imageUrl))
                                Toast.makeText(context, R.string.browser_url_copied, Toast.LENGTH_SHORT).show()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.browser_context_copy_image_url))
                        }
                        TextButton(
                            onClick = {
                                controller.requestDownload(
                                    DownloadRequest(
                                        url = menu.imageUrl,
                                        suggestedName = "image_${System.currentTimeMillis()}.png",
                                        mimeType = "image/*",
                                        contentLength = -1L,
                                    ),
                                )
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.browser_context_download_image))
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_cancel))
            }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun OmniboxSuggestions(
    suggestions: List<Triple<String, String, Boolean>>,
    onSelectSuggestion: (String) -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 6.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            suggestions.forEach { (title, url, isBm) ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSuggestion(url) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isBm) "★" else "🕒",
                        fontSize = 14.sp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

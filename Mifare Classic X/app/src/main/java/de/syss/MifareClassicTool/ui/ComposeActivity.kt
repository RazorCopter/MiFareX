package de.syss.MifareClassicTool.ui

import android.app.PendingIntent
import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.core.content.edit
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import de.syss.MifareClassicTool.data.backup.AutoBackupManager
import de.syss.MifareClassicTool.ui.auth.AuthResult
import de.syss.MifareClassicTool.ui.auth.BiometricAuthManager
import de.syss.MifareClassicTool.ui.auth.LockScreen
import de.syss.MifareClassicTool.ui.navigation.*
import de.syss.MifareClassicTool.ui.onboarding.OnboardingScreen
import de.syss.MifareClassicTool.ui.theme.MctxTheme
import de.syss.MifareClassicTool.ui.theme.ThemeMode
import de.syss.MifareClassicTool.ui.usermode.VendorWriteViewModel
import kotlinx.coroutines.launch
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

class ComposeActivity : FragmentActivity() {

    companion object {
        private const val LOCK_TIMEOUT_MS = 2 * 60 * 1000L // 2 minutes in background
        private const val KEY_IS_UNLOCKED = "mctx_is_unlocked"
        private const val KEY_LAST_STOPPED_AT = "mctx_last_stopped_at"
    }

    private var nfcAdapter: NfcAdapter? = null
    private var pendingIntent: PendingIntent? = null
    private var isActivityResumed: Boolean = false

    private val vendorWriteViewModel: VendorWriteViewModel by viewModels()

    private var isUnlocked by mutableStateOf(false)
    private var biometricLockEnabled by mutableStateOf(true)
    private var flagSecureEnabled by mutableStateOf(true)
    private var lastStoppedAt: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        // Install splash screen — must be called before setContent/super.onCreate
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        setupNfcForegroundDispatch()

        val prefs = getSharedPreferences("mfarex_prefs", MODE_PRIVATE)
        val onboardingDone = prefs.getBoolean("onboarding_done", false)
        biometricLockEnabled = prefs.getBoolean("biometric_lock_enabled", true)
        flagSecureEnabled = prefs.getBoolean("flag_secure_enabled", true)
        applyFlagSecure(flagSecureEnabled)

        val biometricAvailable = BiometricAuthManager.isAvailable(this)
        isUnlocked = savedInstanceState?.getBoolean(KEY_IS_UNLOCKED)
            ?: !(biometricLockEnabled && biometricAvailable)
        lastStoppedAt = savedInstanceState?.getLong(KEY_LAST_STOPPED_AT) ?: 0L

        setContent {
            val themeModeStr = prefs.getString("theme_mode", ThemeMode.AUTO.name) ?: ThemeMode.AUTO.name
            var themeMode by remember { mutableStateOf(ThemeMode.valueOf(themeModeStr)) }
            var useDynamicColor by remember { mutableStateOf(prefs.getBoolean("dynamic_color", true)) }

            MctxTheme(themeMode = themeMode, useDynamicColor = useDynamicColor) {
                var showOnboarding by remember { mutableStateOf(!onboardingDone) }
                var authError by remember { mutableStateOf<String?>(null) }

                when {
                    showOnboarding -> {
                        OnboardingScreen(onFinish = {
                            prefs.edit { putBoolean("onboarding_done", true) }
                            showOnboarding = false
                        })
                    }
                    !isUnlocked -> {
                        LockScreen(
                            errorMessage = authError,
                            onUnlockClick = {
                                authError = null
                                BiometricAuthManager.authenticate(this) { result ->
                                    when (result) {
                                        is AuthResult.Success -> {
                                            isUnlocked = true
                                            enableNfcForegroundDispatch()
                                        }
                                        is AuthResult.Cancelled -> Unit
                                        is AuthResult.Error -> authError = result.message
                                    }
                                }
                            }
                        )
                        LaunchedEffect(Unit) {
                            BiometricAuthManager.authenticate(this@ComposeActivity) { result ->
                                when (result) {
                                    is AuthResult.Success -> {
                                        isUnlocked = true
                                        enableNfcForegroundDispatch()
                                    }
                                    is AuthResult.Cancelled -> Unit
                                    is AuthResult.Error -> authError = result.message
                                }
                            }
                        }
                    }
                    else -> MctxApp(
                        vendorWriteViewModel = vendorWriteViewModel,
                        currentThemeMode = themeMode,
                        onThemeModeChanged = { newMode ->
                            themeMode = newMode
                            prefs.edit { putString("theme_mode", newMode.name) }
                        },
                        useDynamicColor = useDynamicColor,
                        onDynamicColorToggle = { enabled ->
                            useDynamicColor = enabled
                            prefs.edit { putBoolean("dynamic_color", enabled) }
                        },
                        biometricLockEnabled = biometricLockEnabled,
                        onBiometricLockToggle = { enabled ->
                            biometricLockEnabled = enabled
                            prefs.edit { putBoolean("biometric_lock_enabled", enabled) }
                        },
                        flagSecureEnabled = flagSecureEnabled,
                        onFlagSecureToggle = { enabled ->
                            flagSecureEnabled = enabled
                            prefs.edit { putBoolean("flag_secure_enabled", enabled) }
                            applyFlagSecure(enabled)
                        }
                    )
                }
            }
        }

        // Handle NFC tag delivered via cold-start intent (only if unlocked)
        if (isUnlocked) {
            handleNfcIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_IS_UNLOCKED, isUnlocked)
        outState.putLong(KEY_LAST_STOPPED_AT, lastStoppedAt)
    }

    override fun onStart() {
        super.onStart()
        if (biometricLockEnabled &&
            BiometricAuthManager.isAvailable(this) &&
            lastStoppedAt > 0L &&
            System.currentTimeMillis() - lastStoppedAt >= LOCK_TIMEOUT_MS
        ) {
            isUnlocked = false
        }
        lastStoppedAt = 0L
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            lastStoppedAt = System.currentTimeMillis()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        enableNfcForegroundDispatch()
        // Trigger auto-backup (best-effort, every 24h)
        lifecycleScope.launch { AutoBackupManager.runIfNeeded(this@ComposeActivity) }
    }

    override fun onPause() {
        isActivityResumed = false
        disableNfcForegroundDispatch()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isUnlocked) {
            handleNfcIntent(intent)
        }
    }

    private fun applyFlagSecure(enabled: Boolean) {
        if (enabled) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun setupNfcForegroundDispatch() {
        val intent = Intent(this, javaClass).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        pendingIntent = PendingIntent.getActivity(this, 0, intent, flags)
    }

    private fun enableNfcForegroundDispatch() {
        if (!isActivityResumed) return
        val adapter = nfcAdapter ?: return
        if (!adapter.isEnabled) return
        try {
            // Passing null filters & techLists intercepts all NFC intents (NDEF/TECH/TAG)
            // while MiFareX is in the foreground, preventing the system app chooser.
            adapter.enableForegroundDispatch(this, pendingIntent, null, null)
        } catch (_: IllegalStateException) {
        } catch (_: SecurityException) {
        }
    }

    private fun disableNfcForegroundDispatch() {
        val adapter = nfcAdapter ?: return
        if (!adapter.isEnabled) return
        try {
            adapter.disableForegroundDispatch(this)
        } catch (_: IllegalStateException) {
        } catch (_: SecurityException) {
        }
    }

    @Suppress("DEPRECATION")
    private fun handleNfcIntent(intent: Intent) {
        val tag: Tag? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }
        tag?.let { vendorWriteViewModel.onTagDiscovered(it) }
    }
}

@Composable
fun MctxApp(
    vendorWriteViewModel: VendorWriteViewModel,
    currentThemeMode: ThemeMode = ThemeMode.AUTO,
    onThemeModeChanged: (ThemeMode) -> Unit = {},
    useDynamicColor: Boolean = true,
    onDynamicColorToggle: (Boolean) -> Unit = {},
    biometricLockEnabled: Boolean = true,
    onBiometricLockToggle: (Boolean) -> Unit = {},
    flagSecureEnabled: Boolean = true,
    onFlagSecureToggle: (Boolean) -> Unit = {}
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val showBottomBar = currentRoute in listOf(
        Routes.VENDOR_GRID,
        Routes.AUTO_MODE_SCREEN,
        Routes.ADMIN_HUB
    )

    Scaffold(
        bottomBar = {
            AnimatedVisibility(
                visible = showBottomBar,
                enter = slideInVertically { it },
                exit = slideOutVertically { it }
            ) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 0.dp
                ) {
                    bottomNavItems.forEach { item ->
                        val selected = when (item.route) {
                            Routes.USER_MODE -> currentRoute == Routes.VENDOR_GRID ||
                                    currentRoute?.startsWith("vendor_detail") == true
                            Routes.AUTO_MODE -> currentRoute == Routes.AUTO_MODE_SCREEN
                            Routes.ADMIN_MODE -> currentRoute?.startsWith("vendor_editor") == true ||
                                    currentRoute == Routes.IMPORT_EXPORT ||
                                    currentRoute == Routes.UID_MANAGER ||
                                    currentRoute == Routes.ADMIN_HUB
                            else -> false
                        }

                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                val targetRoute = when (item.route) {
                                    Routes.USER_MODE -> Routes.VENDOR_GRID
                                    Routes.AUTO_MODE -> Routes.AUTO_MODE_SCREEN
                            Routes.ADMIN_MODE -> Routes.ADMIN_HUB
                                    else -> Routes.VENDOR_GRID
                                }
                                navController.navigate(targetRoute) {
                                    popUpTo(Routes.VENDOR_GRID) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                    contentDescription = item.label
                                )
                            },
                            label = { Text(item.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        MctxNavGraph(
            navController = navController,
            vendorWriteViewModel = vendorWriteViewModel,
            onNavigateToVendorDetail = { vendorId ->
                navController.navigate(Routes.vendorDetail(vendorId))
            },
            onNavigateToVendorEditor = { vendorId ->
                navController.navigate(Routes.vendorEditor(vendorId))
            },
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            currentThemeMode = currentThemeMode,
            onThemeModeChanged = onThemeModeChanged,
            useDynamicColor = useDynamicColor,
            onDynamicColorToggle = onDynamicColorToggle,
            biometricLockEnabled = biometricLockEnabled,
            onBiometricLockToggle = onBiometricLockToggle,
            flagSecureEnabled = flagSecureEnabled,
            onFlagSecureToggle = onFlagSecureToggle
        )
    }
}

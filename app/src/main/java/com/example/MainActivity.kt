package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.download.VideoDownloader
import com.example.data.local.AppDatabase
import com.example.data.local.AppSettingsDataStore
import com.example.data.remote.BackendClientFactory
import com.example.data.repository.VideoRepository
import com.example.ui.screens.ConfigScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.StudioScreen
import com.example.ui.theme.AiMasterTheme
import com.example.ui.viewmodel.StudioViewModel

private const val ROUTE_STUDIO = "studio"
private const val ROUTE_HISTORY = "history"
private const val ROUTE_CONFIG = "config"

private data class StudioDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val Destinations = listOf(
    StudioDestination(
        route = ROUTE_STUDIO,
        labelRes = R.string.nav_studio,
        selectedIcon = Icons.Filled.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome,
        testTag = "nav_studio"
    ),
    StudioDestination(
        route = ROUTE_HISTORY,
        labelRes = R.string.nav_history,
        selectedIcon = Icons.Filled.History,
        unselectedIcon = Icons.Outlined.History,
        testTag = "nav_history"
    ),
    StudioDestination(
        route = ROUTE_CONFIG,
        labelRes = R.string.nav_config,
        selectedIcon = Icons.Filled.Tune,
        unselectedIcon = Icons.Outlined.Tune,
        testTag = "nav_config"
    )
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val clientFactory = BackendClientFactory()
        val database = AppDatabase.getInstance(applicationContext)
        val settingsStore = AppSettingsDataStore(applicationContext)
        val downloader = VideoDownloader(applicationContext, clientFactory.downloadHttpClient)
        val repository = VideoRepository(
            clientFactory = clientFactory,
            historyDao = database.videoHistoryDao(),
            settingsStore = settingsStore,
            downloader = downloader
        )

        setContent {
            AiMasterTheme(darkTheme = true) {
                val viewModel: StudioViewModel = viewModel(
                    factory = StudioViewModel.Factory(repository)
                )
                AiMasterApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun AiMasterApp(viewModel: StudioViewModel) {
    val navController = rememberNavController()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val context = LocalContext.current

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openLocalVideo(uriString: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriString), "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Play Video"))
        }.onFailure {
            Toast.makeText(context, "No external video player found on device.", Toast.LENGTH_SHORT).show()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 700.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        Destinations.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        Destinations.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_STUDIO,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_STUDIO) {
                        StudioScreen(
                            state = state,
                            onPromptChange = viewModel::updatePrompt,
                            onAspectRatioSelected = viewModel::selectAspectRatio,
                            onDurationSelected = viewModel::selectDuration,
                            onGenerateClick = viewModel::generateVideo,
                            onResumeClick = viewModel::resumeJob,
                            onPauseTracking = viewModel::pauseJob,
                            onRetryClick = viewModel::retryGeneration,
                            onStopTracking = viewModel::stopTrackingCurrentJob,
                            onDownloadClick = viewModel::downloadVideo,
                            onOpenLocalVideo = ::openLocalVideo,
                            onOpenConfig = { navigateTo(ROUTE_CONFIG) }
                        )
                    }

                    composable(ROUTE_HISTORY) {
                        HistoryScreen(
                            history = state.history,
                            onPreviewJob = { job ->
                                viewModel.selectJobForPreview(job)
                                navigateTo(ROUTE_STUDIO)
                            },
                            onDownloadJob = { job ->
                                viewModel.selectJobForPreview(job)
                                viewModel.downloadVideo(job)
                                navigateTo(ROUTE_STUDIO)
                            },
                            onResumeJob = { jobId ->
                                viewModel.resumeJob(jobId)
                                navigateTo(ROUTE_STUDIO)
                            },
                            onRetryJob = { jobId ->
                                viewModel.retryGeneration(jobId)
                                navigateTo(ROUTE_STUDIO)
                            },
                            onDeleteJob = viewModel::deleteHistoryItem
                        )
                    }

                    composable(ROUTE_CONFIG) {
                        ConfigScreen(
                            state = state,
                            onSaveConfig = viewModel::saveBackendConfiguration,
                            onTestConnectivity = { url -> viewModel.refreshBackendStatus(url) }
                        )
                    }
                }
            }
        }
    }
}

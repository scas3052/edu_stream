package org.edustream.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.edustream.adguard.ui.AdGuardDebugScreen
import org.edustream.app.AppGraph
import org.edustream.app.ui.home.HomeContainer
import org.edustream.app.ui.onboarding.KeyEntryScreen
import org.edustream.app.ui.settings.AdBlockerDemoTools
import org.edustream.app.ui.settings.DeveloperScreen
import org.edustream.app.ui.settings.SettingsScreen
import org.edustream.app.ui.watch.WatchScreen
import org.edustream.app.ui.youtube.YouTubePlayerScreen

object Routes {
    const val KEY = "key?change={change}"
    const val HOME = "home"
    const val WATCH = "watch/{id}"
    const val SETTINGS = "settings"
    const val DEVELOPER = "developer"
    const val AD_BLOCKER = "adblocker"
    const val YOUTUBE_WATCH = "ytwatch/{id}"
    fun key(change: Boolean) = "key?change=$change"
    fun watch(id: String) = "watch/${android.net.Uri.encode(id)}"
    fun youtubeWatch(id: String) = "ytwatch/${android.net.Uri.encode(id)}"
}

@Composable
fun AppNavHost(graph: AppGraph) {
    val nav = rememberNavController()
    val start = remember { if (graph.secureKeys.hasKey()) Routes.HOME else Routes.KEY }
    NavHost(navController = nav, startDestination = start) {
        composable(Routes.KEY, arguments = listOf(navArgument("change") { type = NavType.BoolType; defaultValue = false })) { entry ->
            val changing = entry.arguments?.getBoolean("change") ?: false
            KeyEntryScreen(
                changing = changing,
                onBack = { nav.popBackStack() },
                onDone = {
                    nav.navigate(Routes.HOME) {
                        popUpTo(nav.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable(Routes.HOME) {
            HomeContainer(
                onOpenVideo = { nav.navigate(Routes.watch(it)) { launchSingleTop = true } },
                onOpenYouTubeVideo = { nav.navigate(Routes.youtubeWatch(it)) { launchSingleTop = true } },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                onChangeKey = { nav.navigate(Routes.key(change = true)) },
            )
        }
        composable(Routes.WATCH, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            WatchScreen(videoId = id, onBack = { nav.popBackStack() })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { nav.popBackStack() },
                onChangeKey = { nav.navigate(Routes.key(change = true)) },
                onOpenDeveloper = { nav.navigate(Routes.DEVELOPER) },
                onSignedOut = {
                    nav.navigate(Routes.key(change = false)) {
                        popUpTo(nav.graph.id) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.DEVELOPER) {
            DeveloperScreen(
                onBack = { nav.popBackStack() },
                onOpenAdBlocker = { nav.navigate(Routes.AD_BLOCKER) },
                onConnectionChanged = {
                    nav.navigate(Routes.key(change = false)) {
                        popUpTo(nav.graph.id) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.YOUTUBE_WATCH, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            YouTubePlayerScreen(videoId = entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
        }
        composable(Routes.AD_BLOCKER) {
            // AdGuard: the ad blocker's debug screen (+ demo-mode tools)
            AdGuardDebugScreen(graph.adGuard, onBack = { nav.popBackStack() }, extra = { AdBlockerDemoTools() })
        }
    }
}

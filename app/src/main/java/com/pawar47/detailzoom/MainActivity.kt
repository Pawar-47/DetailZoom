package com.pawar47.detailzoom

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pawar47.detailzoom.ui.CameraScreen
import com.pawar47.detailzoom.ui.CompareScreen
import com.pawar47.detailzoom.ui.GalleryScreen
import com.pawar47.detailzoom.ui.InfoScreen
import com.pawar47.detailzoom.ui.theme.DetailZoomTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT.toArgb()),
        )
        setContent {
            DetailZoomTheme {
                DetailZoomApp()
            }
        }
    }
}

@Composable
private fun DetailZoomApp(vm: DetailZoomViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.screen != AppScreen.CAMERA) {
        vm.onBack()
    }
    when (state.screen) {
        AppScreen.CAMERA -> CameraScreen(vm, state)
        AppScreen.GALLERY -> GalleryScreen(vm, state)
        AppScreen.COMPARE -> CompareScreen(vm, state)
        AppScreen.INFO -> InfoScreen(vm, state)
    }
}

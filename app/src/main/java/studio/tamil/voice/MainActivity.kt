package studio.tamil.voice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import studio.tamil.voice.ui.Studio

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val studio: StudioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Studio(studio) }
    }

    override fun onResume() {
        super.onResume()
        studio.refresh()
    }
}

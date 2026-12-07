package com.videodownloader.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Dibuka dari menu Share aplikasi lain. Menampilkan bottom sheet berisi
 * info video + pilihan kualitas, lalu menutup diri setelah download dimulai.
 */
class ShareActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent?.getStringExtra(Intent.EXTRA_SUBJECT)
        val url = extractUrl(text)

        if (url == null) {
            Toast.makeText(this, "Tidak ada link video yang dibagikan.", Toast.LENGTH_SHORT).show()
            finish(); return
        }

        setContent {
            AppTheme {
                ModalBottomSheet(
                    onDismissRequest = { finish() },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                ) {
                    Column(
                        Modifier
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 24.dp)
                            .navigationBarsPadding()
                    ) {
                        Text(
                            "Download video",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                        DownloadPanel(initialUrl = url, showInput = false, onQueued = {
                            Toast.makeText(this@ShareActivity, "Download dimulai — cek notifikasi", Toast.LENGTH_SHORT).show()
                            finish()
                        })
                    }
                }
            }
        }
    }
}

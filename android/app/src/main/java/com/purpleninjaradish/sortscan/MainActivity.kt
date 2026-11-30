package com.purpleninjaradish.sortscan

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.purpleninjaradish.sortscan.ui.SortScanApp
import com.purpleninjaradish.sortscan.ui.SortScanTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SortScanTheme {
                SortScanApp(viewModel)
            }
        }
    }
}

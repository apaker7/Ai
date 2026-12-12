package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.ui.NadiMainScreen
import com.example.ui.auth.AuthScreen
import com.example.ui.theme.NadiAiTheme
import com.example.viewmodel.NadiViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent BEFORE Compose UI or ViewModels
        configureAppCheck(this, intent)

        // STEP 2: Enable Edge-to-Edge layout
        enableEdgeToEdge()

        setContent {
            NadiAppRoot()
        }
    }
}

@Composable
private fun NadiAppRoot() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose {
            Firebase.auth.removeAuthStateListener(listener)
        }
    }

    val user = currentUser
    if (user == null) {
        NadiAiTheme(darkTheme = false) {
            AuthScreen(
                onAuthSuccess = {
                    currentUser = Firebase.auth.currentUser
                }
            )
        }
    } else {
        val uid = user.uid
        val context = LocalContext.current
        val databaseId = remember(context) { context.getString(R.string.firestore_database_id) }
        val imagesDir = remember(context) { File(context.filesDir, "nadi_images") }
        val displayName = user.displayName?.takeIf { it.isNotBlank() } ?: "Nadi User"

        // Scope composition & ViewModel by authenticated uid so account switches stay isolated
        key(uid) {
            val viewModel: NadiViewModel = viewModel(
                key = uid,
                factory = NadiViewModel.provideFactory(
                    databaseId = databaseId,
                    currentUserId = uid,
                    initialDisplayName = displayName,
                    imagesDir = imagesDir
                )
            )
            val profile by viewModel.profileState.collectAsStateWithLifecycle()
            NadiAiTheme(darkTheme = profile?.darkTheme ?: false) {
                NadiMainScreen(
                    viewModel = viewModel,
                    userDisplayName = profile?.displayName?.takeIf { it.isNotBlank() } ?: displayName,
                    userEmail = user.email
                )
            }
        }
    }
}

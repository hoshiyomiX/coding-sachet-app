package app.codingsachet

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.codingsachet.diagnostics.AppDiagnostics
import kotlinx.coroutines.launch

class SachetViewModel(app: Application) : AndroidViewModel(app) { val engine = Engine.get(app) }
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { val vm: SachetViewModel = viewModel(); SachetApp(vm.engine) }
    }
    override fun onStart() { super.onStart(); AppDiagnostics.event("app_resume") }
    override fun onStop() {
        AppDiagnostics.event("app_pause")
        lifecycleScope.launch {
            runCatching { Engine.get(applicationContext).flushDraft(); AppDiagnostics.flush() }.onFailure { AppDiagnostics.error(it, "storage") }
        }
        super.onStop()
    }
}

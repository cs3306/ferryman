package app.freeferry.tv

import androidx.compose.runtime.Composable
import app.freeferry.FerryActivity
import app.freeferry.ui.Host
import app.freeferry.ui.tv.TvApp

class MainActivity : FerryActivity(tv = true) {
    @Composable
    override fun Screen(host: Host) = TvApp(host)
}

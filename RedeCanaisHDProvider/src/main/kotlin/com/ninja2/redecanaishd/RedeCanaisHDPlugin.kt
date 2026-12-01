package com.ninja2.redecanaishd

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/** Plugin 3: Rede Canais HD (redecanaishd), instalado separadamente. */
@CloudstreamPlugin
class RedeCanaisHDPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(RedeCanaisHDProvider())
    }
}

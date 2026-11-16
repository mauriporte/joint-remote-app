package com.mau.remote.wear

import android.content.Context
import androidx.wear.tiles.TileService

/** The tile shows the picked device: redraw it. (wear-legacy, with no tiles on Android Wear 1.x, has its own no-op.) */
fun refreshTile(c: Context) = TileService.getUpdater(c).requestUpdate(RemoteTile::class.java)

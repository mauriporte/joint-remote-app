package com.mau.remote.wear

import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture

/**
 * The remote as a tile: Back ▲ Home / ◀ OK ▶ / Vol− ▼ Vol+, for the device last picked in the app (its name on top
 * opens the app to pick another). A press reloads the tile with that button's id, and we pass the key to the phone.
 */
class RemoteTile : TileService() {
    override fun onTileRequest(req: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val clicked = req.currentState.lastClickableId
        if (clicked in ICONS || clicked == "center") Phone.key(this, clicked)
        val t = Phone.target(this)
        val root = Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(label(t?.name ?: "Pick a device"))
        if (t != null) {
            root.addContent(gap(4f))
                .addContent(row(button("back"), button("up"), button("home"))).addContent(gap(3f))
                .addContent(row(button("left"), button("center"), button("right"))).addContent(gap(3f))
                .addContent(row(button("volume_down"), button("down"), button("volume_up")))
        }
        return done(TileBuilders.Tile.Builder().setResourcesVersion(RES).setFreshnessIntervalMillis(0)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root.build())).build())
    }

    override fun onTileResourcesRequest(req: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        done(ResourceBuilders.Resources.Builder().setVersion(RES).apply {
            ICONS.forEach { (id, res) ->
                addIdToImageMapping(id, ResourceBuilders.ImageResource.Builder().setAndroidResourceByResId(
                    ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build()).build())
            }
        }.build())

    /** The device's name; tapping it opens the app. */
    private fun label(s: String) = Text.Builder().setText(s).setMaxLines(1)
        .setFontStyle(FontStyle.Builder().setSize(sp(13f)).setColor(argb(GREY)).build())
        .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(ModifiersBuilders.Clickable.Builder().setId("open")
            .setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(ActionBuilders.AndroidActivity.Builder()
                .setPackageName(packageName).setClassName(WearActivity::class.java.name)
                .addKeyToExtraMapping(WearActivity.PICK, ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build()) // the list, not the remote
                .build()).build()).build()).build())
        .build()

    /** A round button; its id is the key it presses. */
    private fun button(key: String): Box {
        val content = if (key == "center") Text.Builder().setText("OK").setFontStyle(FontStyle.Builder().setSize(sp(14f)).setColor(argb(WHITE)).build()).build()
        else Image.Builder().setResourceId(key).setWidth(dp(20f)).setHeight(dp(20f)).build()
        return Box.Builder().setWidth(dp(SIZE)).setHeight(dp(SIZE))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setClickable(ModifiersBuilders.Clickable.Builder().setId(key).setOnClick(ActionBuilders.LoadAction.Builder().build()).build())
                .setBackground(ModifiersBuilders.Background.Builder().setColor(argb(if (key == "center") RAISED else SURFACE))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(SIZE / 2)).build()).build())
                .build())
            .addContent(content).build()
    }

    private fun row(vararg b: Box) = Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER).apply {
        b.forEachIndexed { i, x -> if (i > 0) addContent(Spacer.Builder().setWidth(dp(4f)).build()); addContent(x) }
    }.build()

    private fun gap(h: Float) = Spacer.Builder().setHeight(dp(h)).build()

    private fun <T> done(v: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(v); "tile" }

    companion object {
        private const val RES = "1"
        private const val SIZE = 44f
        private const val SURFACE = 0xFF1C1C1E.toInt()
        private const val RAISED = 0xFF2C2C2E.toInt()
        private const val GREY = 0xFF8E8E93.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private val ICONS = mapOf(
            "up" to R.drawable.ic_up, "down" to R.drawable.ic_down, "left" to R.drawable.ic_left, "right" to R.drawable.ic_right,
            "back" to R.drawable.ic_back, "home" to R.drawable.ic_home,
            "volume_down" to R.drawable.ic_vol_down, "volume_up" to R.drawable.ic_vol_up,
        )
    }
}

package world.datom.maps

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject

/** Stateless renderer: all decisions and displayed content come from mobile-core JSON. */
class ViewModelRenderer(private val context: Context, private val dispatch: (JSONObject) -> Unit) {
    fun text(value: String, size: Float = 14f, color: Int = Color.DKGRAY) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER_VERTICAL
    }
    fun button(label: String, event: JSONObject, background: Int = Color.WHITE) = TextView(context).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.rgb(25, 75, 66))
        setPadding(18, 11, 18, 11)
        this.background = GradientDrawable().apply { setColor(background); cornerRadius = 28f }
        elevation = 3f; setOnClickListener { dispatch(event) }
    }
    fun row(vararg views: View) = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; views.forEach { addView(it) } }
    fun column(vararg views: View) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; views.forEach { addView(it) } }
    fun renderCategories(model: JSONObject): HorizontalScrollView {
        val top = model.optJSONObject("top_bar") ?: JSONObject()
        val pills = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(12, 4, 12, 8) }
        val categories = top.optJSONArray("categories")
        if (categories != null) for (i in 0 until categories.length()) {
            val category = categories.optString(i)
            pills.addView(button(category, JSONObject().put("type", "category").put("value", category), if (category == top.optString("active_category")) 0xffd8eee8.toInt() else Color.WHITE))
        }
        val open = top.optBoolean("open_now")
        pills.addView(button(if (open) "Open now ✓" else "Open now", JSONObject().put("type", "open-now"), if (open) 0xffd8eee8.toInt() else Color.WHITE))
        val layer = top.optString("map_layer", "standard")
        listOf("standard" to "Map", "humanitarian" to "Humanitarian", "cycle" to "Cycle").forEach { (value, label) ->
            pills.addView(button(label, JSONObject().put("type", "map-layer").put("value", value), if (layer == value) 0xffd8eee8.toInt() else Color.WHITE))
        }
        return HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(pills) }
    }
    fun dispatch(event: JSONObject) = dispatch.invoke(event)
}

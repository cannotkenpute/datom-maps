package world.datom.maps

import android.content.Context
import android.widget.*
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONObject

class YouSheet(private val context: Context) {
    fun show(model: JSONObject, dismissed: () -> Unit = {}) {
        val data = model.optJSONObject("you_sheet")?.optJSONObject("wallet") ?: JSONObject()
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 32) }
        body.addView(TextView(context).apply { text = "Your account"; textSize = 22f })
        body.addView(TextView(context).apply { text = "${data.optString("mode", "guest")} · ${data.optString("address", "Not connected")}" })
        body.addView(TextView(context).apply { text = "Saved Places"; textSize = 20f; setPadding(0, 20, 0, 8) })
        val saved = model.optJSONObject("you_sheet")?.optJSONArray("saved_places")
        if (saved != null && saved.length() > 0) for (i in 0 until saved.length()) {
            val place = saved.optJSONObject(i) ?: continue
            body.addView(TextView(context).apply { text = "• ${place.optString("name")} · ${place.optString("address")}"; textSize = 15f })
        } else body.addView(TextView(context).apply { text = "No saved places yet." })
        BottomSheetDialog(context).apply { setContentView(body); setOnDismissListener { dismissed() }; show() }
    }
}

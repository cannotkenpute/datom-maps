package world.datom.maps

import android.app.Dialog
import android.content.Context
import android.view.*
import android.widget.*
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.json.JSONObject

class PlaceBottomSheet(private val context: Context, private val renderer: ViewModelRenderer, private val send: (JSONObject)->Unit) {
    private var dialog: BottomSheetDialog? = null
    private var shownId: String? = null
    fun show(model: JSONObject) {
        val sheet = model.optJSONObject("place_sheet") ?: return
        val place = sheet.optJSONObject("place") ?: return
        val id = place.optString("id")
        if (shownId == id && dialog?.isShowing == true) return
        dialog?.setOnDismissListener(null); dialog?.dismiss(); dialog = BottomSheetDialog(context); shownId = id
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(22, 16, 22, 24) }
        content.addView(renderer.text("━━━━", 14f)); content.addView(renderer.text(place.optString("name"), 22f))
        content.addView(renderer.text(place.optString("address")))
        val meters = sheet.optDouble("distance_meters", -1.0)
        if (meters >= 0) content.addView(renderer.text("${"%.0f".format(meters)} m · ${sheet.optInt("walk_minutes")} min walk · ${sheet.optInt("drive_minutes")} min drive"))
        if (place.has("phone")) content.addView(renderer.button("Call ${place.optString("phone")}", JSONObject().put("type", "open-contact").put("id", place.optString("id")).put("value", "phone")))
        if (place.has("website")) content.addView(renderer.button("Website", JSONObject().put("type", "open-contact").put("id", place.optString("id")).put("value", "website")))
        val rating = sheet.optJSONObject("rating_summary") ?: JSONObject()
        content.addView(renderer.text(if (rating.optInt("count") > 0) "★ ${"%.1f".format(rating.optDouble("average"))} · ${rating.optInt("count")} reviews" else "No ratings yet"))
        val actions = renderer.row(renderer.button("Directions", JSONObject().put("type", "open-directions").put("id", place.optString("id"))), renderer.button("Share", JSONObject().put("type", "share").put("id", place.optString("id"))), renderer.button("Contribute", JSONObject().put("type", "tab").put("value", "contribute")))
        content.addView(actions)
        content.addView(renderer.button(if (sheet.optBoolean("saved")) "Saved ✓" else "Save place", JSONObject().put("type", "toggle-save").put("id", place.optString("id"))))
        content.addView(renderer.text("Contributions", 18f))
        val list = sheet.optJSONArray("contributions")
        if (list != null) for (i in 0 until list.length()) content.addView(renderer.text(list.optJSONObject(i)?.toString() ?: ""))
        dialog?.setContentView(ScrollView(context).apply { addView(content) })
        dialog?.behavior?.peekHeight = (context.resources.displayMetrics.heightPixels * if (sheet.optString("detent") == "expanded") .78 else .38).toInt()
        dialog?.behavior?.isHideable = true
        dialog?.behavior?.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            private var lastDetent = sheet.optString("detent", "compact")
            override fun onStateChanged(bottomSheet: View, newState: Int) {}
            override fun onSlide(bottomSheet: View, slideOffset: Float) {
                val detent = if (slideOffset > .55f) "expanded" else "compact"
                if (detent != lastDetent) { lastDetent = detent; send(JSONObject().put("type", "detent").put("value", detent)) }
            }
        })
        dialog?.setOnDismissListener { shownId = null; send(JSONObject().put("type", "dismiss-place")) }
        dialog?.show()
    }
    fun dismiss() { dialog?.setOnDismissListener(null); dialog?.dismiss(); dialog = null; shownId = null }
}

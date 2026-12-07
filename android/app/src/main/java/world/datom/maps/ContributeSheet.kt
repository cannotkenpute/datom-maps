package world.datom.maps

import android.content.Context
import android.widget.*
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONObject

class ContributeSheet(private val context: Context, private val send: (JSONObject)->Unit) {
    fun show(model: JSONObject, dismissed: () -> Unit = {}) {
        val data = model.optJSONObject("contribute_sheet") ?: JSONObject()
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 22, 24, 32) }
        body.addView(TextView(context).apply { text = "Contribute"; textSize = 22f })
        body.addView(TextView(context).apply { text = data.optString("status", "Help keep this place accurate") })
        val rating = RatingBar(context).apply { numStars = 5; stepSize = 1f; setOnRatingBarChangeListener { _, value, _ -> send(JSONObject().put("type", "rating").put("value", value.toInt().coerceIn(1, 5))) } }
        body.addView(rating)
        val note = EditText(context).apply { hint = "Add a review"; minLines = 2; addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { send(JSONObject().put("type", "review").put("value", s.toString())) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }) }
        body.addView(note)
        body.addView(Button(context).apply { text = "Add a photo"; setOnClickListener { send(JSONObject().put("type", "pick-photo")) } })
        BottomSheetDialog(context).apply { setContentView(body); setOnDismissListener { dismissed() }; show() }
    }
}

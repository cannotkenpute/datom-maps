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
        val center = model.optJSONObject("map")?.optJSONObject("center")
        val lat = center?.optDouble("lat", 39.9552) ?: 39.9552
        val lng = center?.optDouble("lng", -75.1560) ?: -75.1560
        for (miles in listOf(50, 100)) {
            body.addView(Button(context).apply {
                text = "Contribute $miles mi area to datom.maps"
                setOnClickListener {
                    Thread {
                        try {
                            val conn = java.net.URL("https://68.183.229.229:8791/contribute/radius").openConnection() as java.net.HttpURLConnection
                            conn.requestMethod = "POST"
                            conn.doOutput = true
                            conn.setRequestProperty("Content-Type", "application/json")
                            conn.outputStream.use { it.write(JSONObject().put("lat", lat).put("lon", lng).put("radius_miles", miles).put("contributor", "android").toString().toByteArray()) }
                            val resp = conn.inputStream.bufferedReader().readText()
                            val job = JSONObject(resp).optString("job_id")
                            android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(context, "Datoms job queued ($miles mi): $resp", Toast.LENGTH_LONG).show() }
                            if (job.isNotBlank()) Thread { var done = false; while (!done) { try { Thread.sleep(2500); val status = java.net.URL("https://68.183.229.229:8791/contribute/status/$job").readText(); val state = JSONObject(status).optString("status").lowercase(); send(JSONObject().put("type", "global-refresh")); done = state in listOf("complete", "completed", "failed", "error") } catch (_: Exception) { Thread.sleep(3000) } } }.start()
                        } catch (e: Exception) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show() }
                        }
                    }.start()
                }
            })
        }
        BottomSheetDialog(context).apply { setContentView(body); setOnDismissListener { dismissed() }; show() }
    }
}
